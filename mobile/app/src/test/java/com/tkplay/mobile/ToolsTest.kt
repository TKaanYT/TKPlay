package com.tkplay.mobile

import com.tkplay.mobile.data.DlOptions
import com.tkplay.mobile.data.Aspect
import com.tkplay.mobile.data.Fit
import com.tkplay.mobile.data.Recognized
import com.tkplay.mobile.engine.Captions
import com.tkplay.mobile.engine.Copyright
import com.tkplay.mobile.engine.Copyright.Level
import com.tkplay.mobile.engine.Copyright.Signals
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Ffmpeg
import com.tkplay.mobile.engine.Fft
import com.tkplay.mobile.engine.Shazam
import com.tkplay.mobile.engine.http
import com.tkplay.mobile.ui.ConvertUi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Sound tests need -Dtkplay.ffmpeg=path; the ones that use the internet -Dtkplay.live=1 */
class ToolsTest {
    private val ffmpeg = System.getProperty("tkplay.ffmpeg")

    @Test fun fftMatchesDefinition() {
        for (n in listOf(960, 2048, 4096)) {
            val r = Random(1); val x = FloatArray(n) { r.nextFloat() - 0.5f }
            val re = x.copyOf(); val im = FloatArray(n)
            val fft = Fft(n); fft.forward(re, im)
            for (k in listOf(0, 1, 7, n / 3, n / 2, n - 1)) {
                val a = (0 until n).sumOf { x[it] * cos(2 * PI * k * it / n) }; val b = (0 until n).sumOf { -x[it] * sin(2 * PI * k * it / n) }
                assertEquals(a, re[k].toDouble(), 1e-2); assertEquals(b, im[k].toDouble(), 1e-2)
            }
        }
    }

    @Test fun readsRollingCaptions() {
        val auto = """WEBVTT

00:00:00.000 --> 00:00:02.000
merhaba<00:00:00.500><c> arkadaşlar</c>

00:00:02.000 --> 00:00:02.010
merhaba arkadaşlar

00:00:02.010 --> 00:00:04.000
merhaba arkadaşlar
bugün size &amp; onlara

00:00:04.010 --> 00:00:06.000
bugün size &amp; onlara
şarkı söyleyeceğim
"""
        val c = Captions.parse(auto)
        assertEquals(listOf("merhaba arkadaşlar", "bugün size & onlara", "şarkı söyleyeceğim"), c.map { it.text })
        assertTrue(c.zipWithNext().all { (a, b) -> a.end <= b.start + 1e-6 })
        assertEquals(c.map { it.text }, Captions.parse(Captions.srt(c)).map { it.text })
        assertEquals(c.map { it.text }, Captions.parse(Captions.vtt(c)).map { it.text })
        assertEquals(c.map { it.text }, Captions.read(Captions.lrc(c)).map { it.text })
        assertTrue(Captions.srt(c).startsWith("1\n00:00:00,000 --> "))
        assertTrue(Captions.read("düz metin").isEmpty())
    }

    @Test fun decidesCopyrightRisk() {
        assertEquals(Level.UNKNOWN, Copyright.decide(Signals()))
        assertEquals(Level.CLAIM, Copyright.decide(Signals(commercial = true)))
        assertEquals(Level.ALLOWED, Copyright.decide(Signals(commercial = true, permitted = true)))
        assertEquals(Level.NON_COMMERCIAL, Copyright.decide(Signals(permitted = true, nonCommercial = true)))
        assertEquals(Level.BLOCK, Copyright.decide(Signals(permitted = true, denied = true)))
        assertEquals(Level.BLOCK, Copyright.decide(Signals(commercial = true, major = true, others = 0)))
        assertEquals(Level.CLAIM, Copyright.decide(Signals(commercial = true, major = true, others = 5)))
        assertTrue(Copyright.sameSong("On & On (feat. Daniel Levi)", "Cartoon - On & On [NCS Release]"))
        assertFalse(Copyright.sameSong("On & On", "On & On (Remix)"))
        val t = Copyright.readTerms("Artwork is free to use\nThis song is free to use in your videos, non-commercial only")
        assertNotNull(t.permission); assertTrue(t.nonCommercial); assertNull(t.denied)
        assertNotNull(Copyright.readTerms("You may NOT use this song without permission").denied)
        assertEquals("Epic" to "Sony Music Entertainment", Copyright.readOwner("Provided to YouTube by Epic\n\nX\n\n℗ 2019 Sony Music Entertainment"))
    }

    @Test fun shapesVideo() {
        assertEquals("scale=720:1280:force_original_aspect_ratio=increase,crop=720:1280,setsar=1", Downloads.shape(DlOptions(aspect = Aspect.TALL)))
        assertTrue("pad=960:720" in Downloads.shape(DlOptions(aspect = Aspect.CLASSIC, fit = Fit.PAD)))
        assertEquals("scale=500:300,setsar=1", Downloads.shape(DlOptions(aspect = Aspect.CUSTOM, fit = Fit.STRETCH, customWidth = 501, customHeight = 301)))
    }

    @Test fun convertsToEveryFormat() = runBlocking {
        assumeTrue(ffmpeg != null)
        Ffmpeg.testBinary = ffmpeg
        for (f in listOf("mp3", "m4a", "opus", "flac", "wav")) {
            val out = File.createTempFile("cevir", ".$f")
            Ffmpeg.run(listOf("-f", "lavfi", "-i", "sine=440:r=48000:d=5", "-vn", "-map", "0:a:0") + ConvertUi.codec(DlOptions(audioFormat = f)) + out.path)
            assertTrue(f, out.length() > 10_000); out.delete()
        }
    }

    @Test fun recognisesRealSongAndChecksCopyright() = runBlocking {
        assumeTrue(ffmpeg != null && System.getProperty("tkplay.live") != null)
        Ffmpeg.testBinary = ffmpeg
        val answer = http.newCall(okhttp3.Request.Builder().url("https://itunes.apple.com/search?term=the+weeknd+blinding+lights&entity=song&limit=10").build()).execute().use { it.body.string() }
        val preview = Regex("\"trackName\":\"Blinding Lights\".*?\"previewUrl\":\"([^\"]+)\"", RegexOption.DOT_MATCHES_ALL).find(answer)!!.groupValues[1]
        val r = Shazam.recognizeFile(preview)
        println("MÜZİK BUL: $r"); assertTrue(r != null && r.title.contains("Blinding Lights", true))
        val report = Copyright.analyze(r!!)
        println("TELİF: ${report.level}\n" + report.evidence.joinToString("\n")); assertTrue(report.level == Level.CLAIM || report.level == Level.BLOCK)
        val free = Copyright.analyze(Recognized("On & On (feat. Daniel Levi)", "Cartoon, Jéja"))
        println("TELİF (NCS): ${free.level}\n" + free.evidence.joinToString("\n") + "\n" + free.credit); assertTrue(free.evidence.isNotEmpty())
    }
}
