package com.tkplay.mobile.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.tkplay.mobile.data.Eq
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The player's equalizer. The phone's own sound effect differs from model to model, so the filters run here:
 * bands → bass → width → pre-gain → limiter. When it is off the sound stays the same bit for bit.
 */
@UnstableApi
class Equalizer : BaseAudioProcessor() {
    private class Target(val gains: DoubleArray, val wide: Double, val pre: Double)

    private val filters = filters()
    @Volatile private var target = target(Eq())
    private val gains = DoubleArray(filters.size)
    private var wide = 0.0
    private var pre = 0.0
    private var preGain = 1.0
    private var rate = 0
    private var channels = 0
    private var block = DoubleArray(0)
    private val side = DoubleArray(2)
    private var sideCoef = 0.0

    // Limiter: sees [ahead] samples into the future and softly lowers the sound before a peak arrives.
    private var ahead = 1
    private var hold = 1
    private var release = 0.0
    private var delay = DoubleArray(0)
    private var envRing = DoubleArray(0)
    private var envSum = 0.0
    private var env = 1.0
    private var lowValue = DoubleArray(0)
    private var lowAt = LongArray(0)
    private var lowHead = 0
    private var lowSize = 0
    private var time = 0L
    private var ringAt = 0

    /** At the start as many samples as the delay are held back, at the end they are added: the track's length doesn't change. */
    private var skip = 0

    /** Called from the screen; moves to the new setting without interrupting the sound. */
    fun set(eq: Eq) { target = target(eq) }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    override fun onFlush() {
        val f = inputAudioFormat
        if (f.sampleRate <= 0) return
        // For tracks of the same format in a row the filters continue where they were; no clicks in a gapless album.
        if (f.sampleRate != rate || f.channelCount != channels) {
            rate = f.sampleRate; channels = f.channelCount
            block = DoubleArray(BLOCK * channels)
            filters.forEach { it.tune(rate, channels) }
            sideCoef = exp(-2 * PI * 180 / rate); side.fill(0.0)
            ahead = rate / 200; hold = rate / 40
            release = 1 - exp(-1.0 / (0.15 * rate))
            delay = DoubleArray(ahead * channels); envRing = DoubleArray(ahead)
            lowValue = DoubleArray(hold + 1); lowAt = LongArray(hold + 1)
            env = 1.0
            val t = target
            t.gains.copyInto(gains); wide = t.wide; pre = t.pre; preGain = gain(pre)
            filters.forEachIndexed { i, b -> b.set(gains[i]) }
        }
        delay.fill(0.0); envRing.fill(env); envSum = env * ahead
        lowSize = 0; ringAt = 0
        skip = ahead - 1
    }

    override fun onReset() { rate = 0; channels = 0 }

    override fun queueInput(input: ByteBuffer) {
        val frames = input.remaining() / (2 * channels.coerceAtLeast(1))
        if (frames == 0) return
        val out = replaceOutputBuffer(frames * 2 * channels)
        var left = frames
        while (left > 0) {
            val n = min(left, BLOCK)
            for (i in 0 until n * channels) block[i] = input.getShort() / 32768.0
            process(n)
            limit(n, out)
            left -= n
        }
        out.flip()
    }

    override fun onQueueEndOfStream() {
        if (channels == 0) return
        val out = replaceOutputBuffer((ahead - 1) * 2 * channels)
        block.fill(0.0)
        var left = ahead - 1
        while (left > 0) { val n = min(left, BLOCK); limit(n, out); left -= n }
        out.flip()
    }

    private fun process(frames: Int) {
        val t = target
        val from = preGain
        for (i in filters.indices) {
            if (gains[i] != t.gains[i]) { gains[i] = glide(gains[i], t.gains[i], 0.15); filters[i].set(gains[i], smooth = true) }
            filters[i].run(block, frames)
        }
        if (pre != t.pre) { pre = glide(pre, t.pre, 0.15); preGain = gain(pre) }
        if (wide != t.wide) wide = glide(wide, t.wide, 0.01)
        if (channels == 2 && wide > 0) for (i in 0 until frames * 2 step 2) {
            // Only above 180 Hz is widened, so the bass stays in the middle.
            val s = (block[i] - block[i + 1]) / 2
            val high = sideCoef * (side[0] + s - side[1])
            side[0] = high; side[1] = s
            block[i] += wide * high; block[i + 1] -= wide * high
        }
        if (from != 1.0 || preGain != 1.0) {
            val step = (preGain - from) / frames
            for (i in 0 until frames) { val g = from + step * (i + 1); for (c in 0 until channels) block[i * channels + c] *= g }
        }
    }

    private fun limit(frames: Int, out: ByteBuffer) {
        for (i in 0 until frames) {
            var peak = 0.0
            for (c in 0 until channels) peak = max(peak, abs(block[i * channels + c]))
            // The smallest gain of the last [hold] samples; the level doesn't wobble inside a bass wave.
            if (lowSize > 0 && lowAt[lowHead] <= time - hold) { lowHead = (lowHead + 1) % lowAt.size; lowSize-- }
            if (peak > 1.0) {
                val g = 1 / peak
                while (lowSize > 0 && lowValue[(lowHead + lowSize - 1) % lowAt.size] >= g) lowSize--
                val at = (lowHead + lowSize) % lowAt.size
                lowValue[at] = g; lowAt[at] = time; lowSize++
            }
            val low = if (lowSize > 0) lowValue[lowHead] else 1.0
            env = if (low <= env) low else { val e = env + (low - env) * release; if (low - e < 1e-5) low else e }
            envSum += env - envRing[ringAt]; envRing[ringAt] = env
            time++

            for (c in 0 until channels) delay[ringAt * channels + c] = block[i * channels + c]
            ringAt = if (ringAt + 1 == ahead) 0 else ringAt + 1
            if (skip > 0) { skip--; continue }
            val g = envSum / ahead * 32768
            for (c in 0 until channels) {
                val v = delay[ringAt * channels + c] * g
                out.putShort((if (v >= 0) v + 0.5 else v - 0.5).toInt().coerceIn(-32768, 32767).toShort())
            }
        }
    }

    companion object {
        /** The middle frequencies of the bands (Hz). */
        val BANDS = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
        const val MAX = 12f
        private const val BLOCK = 64

        private fun filters() = BANDS.dropLast(1).map { Biquad(it.toDouble(), Shape.BELL) } +
            // The top band is a shelf: the air above 16 kHz opens with it.
            Biquad(11_300.0, Shape.HIGH) + Biquad(95.0, Shape.LOW)
        private fun gain(db: Double) = 10.0.pow(db / 20)
        private fun glide(from: Double, to: Double, most: Double): Double {
            val d = to - from
            return if (abs(d) < most / 50) to else from + (d * 0.08).coerceIn(-most, most)
        }

        /** Neighboring bands also raise each other; the filters are tuned so that each band sounds exactly as chosen. */
        private fun gainsOf(eq: Eq): DoubleArray {
            val want = DoubleArray(BANDS.size) { eq.gains.getOrElse(it) { 0f }.coerceIn(-MAX, MAX).toDouble() }
            val set = want.copyOf(BANDS.size + 1)
            if (want.any { it != 0.0 }) {
                val bands = filters().dropLast(1).onEach { it.tune(48_000, 1) }
                repeat(14) {
                    bands.forEachIndexed { i, b -> b.set(set[i]) }
                    val off = DoubleArray(BANDS.size) { i -> want[i] - bands.sumOf { it.response(BANDS[i].toDouble()) } }
                    for (i in off.indices) set[i] = (set[i] + 0.7 * off[i]).coerceIn(-20.0, 20.0)
                }
            }
            set[BANDS.size] = eq.bass.coerceIn(0, 100) * 0.09
            return set
        }

        private fun target(eq: Eq): Target {
            if (!eq.on) return Target(DoubleArray(BANDS.size + 1), 0.0, 0.0)
            // Raised sound shouldn't clip: part of it is lowered beforehand, and the limiter takes the remaining peaks.
            val peak = curve(eq, List(80) { 20 * 1000.0.pow(it / 79.0) }).max()
            return Target(gainsOf(eq), eq.wide.coerceIn(0, 100) / 100.0, -0.75 * (peak - 4).coerceAtLeast(0f))
        }

        /** How many dB the sound changes at the given frequencies (the curve on the screen). */
        fun curve(eq: Eq, hz: List<Double>, rate: Int = 48_000): FloatArray {
            val g = gainsOf(eq)
            val on = filters().filterIndexed { i, f -> f.tune(rate, 1); f.set(g[i]); g[i] != 0.0 }
            return FloatArray(hz.size) { i -> on.sumOf { it.response(hz[i]) }.toFloat() }
        }
    }
}

private enum class Shape { BELL, LOW, HIGH }

/** A second-order filter (RBJ): bell, low shelf or high shelf. */
private class Biquad(private val hz: Double, private val shape: Shape) {
    private var rate = 48_000
    private var cosW = 0.0
    private var alpha = 0.0

    /** b0, b1, b2, a1, a2: the current values and the ones being approached. */
    private val now = DoubleArray(5)
    private val next = DoubleArray(5)
    private var moving = false
    private var z = DoubleArray(0)
    private var idle = true
    private var flat = true

    fun tune(rate: Int, channels: Int) {
        this.rate = rate
        val w = 2 * PI * hz / rate
        cosW = cos(w); alpha = sin(w) / (2 * if (shape == Shape.BELL) 1.2 else sqrt(0.5))
        z = DoubleArray(channels * 2); idle = true
    }

    /** [smooth]: moves to the new value sample by sample during the next block; no clicks. */
    fun set(db: Double, smooth: Boolean = false) {
        // A band that a recording with a low sample rate doesn't have is skipped.
        flat = db == 0.0 || hz > rate * 0.45
        val a = if (flat) 1.0 else 10.0.pow(db / 40)
        if (shape != Shape.BELL) {
            // The high shelf is the mirror image of the low shelf.
            val m = if (shape == Shape.LOW) 1 else -1
            val c = cosW * m
            val r = 2 * sqrt(a) * alpha
            val n = (a + 1) + (a - 1) * c + r
            next[0] = a * ((a + 1) - (a - 1) * c + r) / n
            next[1] = 2 * m * a * ((a - 1) - (a + 1) * c) / n
            next[2] = a * ((a + 1) - (a - 1) * c - r) / n
            next[3] = -2 * m * ((a - 1) + (a + 1) * c) / n
            next[4] = ((a + 1) + (a - 1) * c - r) / n
        } else {
            val n = 1 + alpha / a
            next[0] = (1 + alpha * a) / n; next[1] = -2 * cosW / n; next[2] = (1 - alpha * a) / n
            next[3] = next[1]; next[4] = (1 - alpha / a) / n
        }
        moving = smooth
        if (!smooth) next.copyInto(now)
        if (!flat) idle = false
    }

    fun run(x: DoubleArray, frames: Int) {
        if (idle) return
        val channels = z.size / 2
        var rest = 0.0
        for (c in 0 until channels) {
            var z1 = z[c * 2]; var z2 = z[c * 2 + 1]
            var b0 = now[0]; var b1 = now[1]; var b2 = now[2]; var a1 = now[3]; var a2 = now[4]
            var i = c
            if (moving) {
                val d0 = (next[0] - b0) / frames; val d1 = (next[1] - b1) / frames; val d2 = (next[2] - b2) / frames
                val e1 = (next[3] - a1) / frames; val e2 = (next[4] - a2) / frames
                repeat(frames) {
                    b0 += d0; b1 += d1; b2 += d2; a1 += e1; a2 += e2
                    val v = x[i]; val y = b0 * v + z1
                    z1 = b1 * v - a1 * y + z2; z2 = b2 * v - a2 * y
                    x[i] = y; i += channels
                }
            } else repeat(frames) {
                val v = x[i]; val y = b0 * v + z1
                z1 = b1 * v - a1 * y + z2; z2 = b2 * v - a2 * y
                x[i] = y; i += channels
            }
            z[c * 2] = z1; z[c * 2 + 1] = z2
            rest = max(rest, abs(z1) + abs(z2))
        }
        if (moving) { next.copyInto(now); moving = false }
        // If the gain is back at zero, the filter is switched off once its tail fades.
        else if (flat && rest < 1e-7) { z.fill(0.0); idle = true }
    }

    fun response(at: Double): Double {
        val c = cos(2 * PI * at.coerceAtMost(rate / 2.0) / rate)
        fun power(p0: Double, p1: Double, p2: Double) = p0 * p0 + p1 * p1 + p2 * p2 + 2 * (p0 * p1 + p1 * p2) * c + 2 * p0 * p2 * (2 * c * c - 1)
        return 10 * log10(power(now[0], now[1], now[2]) / power(1.0, now[3], now[4]))
    }
}
