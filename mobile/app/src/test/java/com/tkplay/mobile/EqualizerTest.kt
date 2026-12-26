package com.tkplay.mobile

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import com.tkplay.mobile.data.Eq
import com.tkplay.mobile.player.Equalizer
import com.tkplay.mobile.ui.EQ_PRESETS
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Measures the equalizer with real samples. */
class EqualizerTest {
    private val rock = EQ_PRESETS.first { it.first == "Rock" }.second

    private fun start(eq: Eq, rate: Int = 48_000, channels: Int = 2) = Equalizer().apply {
        set(eq); configure(AudioFormat(rate, channels, C.ENCODING_PCM_16BIT)); flush()
    }

    private fun drain(e: Equalizer, to: MutableList<Short>) { val b = e.output; while (b.hasRemaining()) to.add(b.getShort()) }

    /** Feeds it in blocks of changing size, like ExoPlayer. */
    private fun feed(e: Equalizer, x: ShortArray, channels: Int = 2, end: Boolean = true, before: (Int) -> Unit = {}): ShortArray {
        val r = Random(7); val out = ArrayList<Short>(x.size); var at = 0
        while (at < x.size) {
            before(at / channels)
            val n = minOf(r.nextInt(1, 2000) * channels, x.size - at)
            val b = ByteBuffer.allocateDirect(n * 2).order(ByteOrder.nativeOrder())
            for (i in 0 until n) b.putShort(x[at + i]); b.flip()
            e.queueInput(b); assertEquals(0, b.remaining()); drain(e, out); at += n
        }
        if (end) { e.queueEndOfStream(); drain(e, out); assertTrue(e.isEnded) }
        return out.toShortArray()
    }

    private fun tone(hz: Double, amp: Double, seconds: Double, rate: Int = 48_000) = ShortArray((seconds * rate).toInt() * 2) { i -> (sin(2 * PI * hz * (i / 2) / rate) * amp * 32767).toInt().toShort() }

    /** The power of the left channel's [hz] part and of everything else (distortion). */
    private fun measure(x: ShortArray, hz: Double, rate: Int = 48_000): Pair<Double, Double> {
        val from = x.size / 2 / 2; val period = rate / hz
        val n = ((x.size / 2 - from - 300) / period).toInt().let { (it * period).toInt() }
        var a = 0.0; var b = 0.0; var all = 0.0; var dc = 0.0
        for (i in 0 until n) { val v = x[(from + i) * 2] / 32768.0; a += v * sin(2 * PI * hz * i / rate); b += v * cos(2 * PI * hz * i / rate); all += v * v; dc += v }
        val amp = 2 * sqrt(a * a + b * b) / n
        val rest = (all / n - amp * amp / 2 - (dc / n) * (dc / n)).coerceAtLeast(1e-12)
        return amp to sqrt(rest / (amp * amp / 2))
    }

    private fun db(v: Double) = 20 * log10(v)

    @Test fun offLeavesSoundUntouched() {
        val r = Random(3); val x = ShortArray(96_000) { r.nextInt(-32768, 32768).toShort() }
        assertArrayEquals(x, feed(start(Eq()), x))
        assertArrayEquals(x, feed(start(Eq(on = true)), x))
        val mono = x.copyOf(44_100)
        assertArrayEquals(mono, feed(start(Eq(), 44_100, 1), mono, 1))
        // A very short track doesn't lose anything either.
        assertArrayEquals(x.copyOf(20), feed(start(Eq()), x.copyOf(20)))
    }

    @Test fun everyBandGivesTheChosenValue() {
        for ((name, gains) in EQ_PRESETS) {
            val c = Equalizer.curve(Eq(true, gains), Equalizer.BANDS.map { it.toDouble() })
            gains.forEachIndexed { i, g -> assertEquals("$name ${Equalizer.BANDS[i]} Hz", g, c[i], 0.15f) }
        }
        // The curve on the screen must match what is really heard.
        for (eq in listOf(Eq(true, rock), Eq(true, rock, bass = 60), Eq(true, List(10) { if (it % 2 == 0) 6f else -6f })))
            for (rate in listOf(48_000, 44_100)) {
                val hz = listOf(40.0, 62.0, 100.0, 250.0, 500.0, 1000.0, 3000.0, 4000.0, 8000.0)
                val shown = Equalizer.curve(eq, hz)
                val heard = hz.map { h -> db(measure(feed(start(eq, rate), tone(h, 0.05, 1.5, rate)), h, rate).first / 0.05) }
                val off = heard[5] - shown[5]
                println("EKOLAYZER ${eq.bass}/$rate ön kazanç ${"%.2f".format(off)} dB: " + hz.indices.joinToString { "${hz[it].toInt()}Hz ${"%.1f".format(shown[it])}→${"%.1f".format(heard[it] - off)}" })
                hz.indices.forEach { assertEquals("${hz[it]} Hz", shown[it].toDouble(), heard[it] - off, 0.35) }
            }
    }

    @Test fun boostNeverCracks() {
        for ((hz, eq) in listOf(50.0 to Eq(true, List(10) { 0f }, bass = 100), 50.0 to Eq(true, List(10) { 12f }, bass = 100), 1000.0 to Eq(true, List(10) { 12f }), 100.0 to Eq(true, rock, bass = 50))) {
            val out = feed(start(eq), tone(hz, 1.0, 2.0))
            val (amp, bad) = measure(out, hz)
            println("SINIR $hz Hz: seviye ${"%.2f".format(db(amp))} dBFS, bozulma %${"%.4f".format(bad * 100)}")
            assertTrue(amp > 0.9); assertTrue(bad < 0.002)
        }
        // A full, hard, music-like sound: no overflow and no clipped samples in a row.
        val r = Random(5)
        val x = ShortArray(192_000) { i -> ((sin(2 * PI * 55 * (i / 2) / 48_000.0) * 0.6 + (r.nextDouble() - 0.5) * 0.8).coerceIn(-1.0, 1.0) * 32767).toInt().toShort() }
        val out = feed(start(Eq(true, EQ_PRESETS[1].second, bass = 100, wide = 100)), x)
        assertEquals(x.size, out.size)
        val flat = (4 until out.size).count { abs(out[it].toInt()) >= 32767 && out[it] == out[it - 2] && out[it] == out[it - 4] }
        assertEquals(0, flat)
    }

    /** After a pure tone is filtered out only clicks remain. */
    private fun click(x: ShortArray, hz: Double, from: Int = 1000, to: Int = x.size / 2 - 400): Int {
        val k = 2 * cos(2 * PI * hz / 48_000)
        return (from until to).maxOf { abs(x[it * 2 + 2] - k * x[it * 2] + x[it * 2 - 2]).toInt() }
    }

    @Test fun changesWithoutClicks() {
        val x = tone(200.0, 0.4, 3.0)
        val e = start(Eq())
        val out = feed(e, x) { at ->
            when (at / 24_000) { 1 -> e.set(Eq(true, rock)); 2 -> e.set(Eq(true, List(10) { -12f }, wide = 100)); 3 -> e.set(Eq(true, List(10) { 12f }, bass = 100)); 4 -> e.set(Eq()) }
        }
        val hard = x.copyOf().also { for (i in it.size / 2 until it.size) it[i] = (it[i] / 2).toShort() }
        println("GEÇİŞ: en büyük iz ${click(out, 200.0)} ${(1..5).map { click(out, 200.0, it * 24_000 - 3000, it * 24_000 + 20_000) }} (ani yarıya inişte ${click(hard, 200.0)}, değişmeyen seste ${click(x, 200.0)})")
        assertEquals(x.size, out.size); assertTrue(click(out, 200.0) < 40)
        // Switched off, the sound is the same bit for bit again.
        assertArrayEquals(x.copyOfRange(x.size - 24_000, x.size), out.copyOfRange(x.size - 24_000, x.size))
    }

    @Test fun gaplessTracksStayGapless() {
        val x = tone(110.0, 0.3, 2.0)
        val whole = feed(start(Eq(true, rock, bass = 40)), x)
        val e = start(Eq(true, rock, bass = 40)); val cut = 70_001 * 2 / 2 * 2
        val first = feed(e, x.copyOf(cut)); e.flush()
        val both = first + feed(e, x.copyOfRange(cut, x.size))
        assertEquals(whole.size, both.size)
        assertTrue(whole.indices.all { abs(whole[it] - both[it]) <= 1 })
    }

    @Test fun widensOnlyStereo() {
        val wide = Eq(true, wide = 100)
        val same = tone(1000.0, 0.3, 1.0)
        assertArrayEquals(same, feed(start(wide), same))
        val left = same.copyOf().also { for (i in 1 until it.size step 2) it[i] = 0 }
        val out = feed(start(wide), left)
        assertEquals(1.5, measure(out, 1000.0).first / 0.3, 0.05)
    }

    @Test fun costsAlmostNothing() {
        val r = Random(1); val x = ShortArray(48_000 * 2 * 20) { r.nextInt(-20000, 20000).toShort() }
        val e = start(Eq(true, rock, bass = 50, wide = 50)); val b = ByteBuffer.allocateDirect(4096 * 4).order(ByteOrder.nativeOrder())
        fun run() { for (at in 0 until x.size - 8192 step 8192) { b.clear(); for (i in 0 until 8192) b.putShort(x[at + i]); b.flip(); e.queueInput(b); e.output } }
        run()
        val t = System.nanoTime(); run(); val ms = (System.nanoTime() - t) / 1e6
        println("HIZ: 20 sn ses ${"%.0f".format(ms)} ms (çekirdeğin %${"%.2f".format(ms / 200)}'i)"); assertTrue(ms < 1500)
    }
}
