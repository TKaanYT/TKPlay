package com.tkplay.mobile

import android.app.Application
import com.tkplay.mobile.data.Aspect
import com.tkplay.mobile.data.Clip
import com.tkplay.mobile.data.DlOptions
import com.tkplay.mobile.data.Download
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.isClip
import com.tkplay.mobile.data.linkKey
import com.tkplay.mobile.data.wholeLink
import com.tkplay.mobile.engine.Clips
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Ffmpeg
import com.tkplay.mobile.engine.Stream
import com.tkplay.mobile.ui.ClipMath
import com.tkplay.mobile.ui.Grip
import com.tkplay.mobile.ui.gripAt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/** Cutting a part out of a video. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ClipsTest {
    private val song = Track("web:a", "Demo", "Someone", 212, webUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
    private val tool = System.getenv("PATH").split(File.pathSeparator).map { File(it, "ffmpeg.exe") }.firstOrNull { it.exists() }?.path

    @Test fun aClipIsNotTheWholeSong() {
        val before = Locale.getDefault()
        // Turkish writes 65,5: the link must still have a dot.
        Locale.setDefault(Locale.forLanguageTag("tr"))
        try {
            val c = Clip(65.0, 72.5).of(song)
            assertEquals("Demo (1:05–1:12.5)", c.title); assertEquals("${song.webUrl}#t=65.0,72.5", c.webUrl)
            assertTrue(isClip(c.webUrl)); assertFalse(isClip(song.webUrl)); assertEquals(song.webUrl, wholeLink(c.webUrl!!))
            assertNotEquals(song.key, c.key); assertEquals(linkKey("https://youtu.be/dQw4w9WgXcQ#t=65.0,72.5"), c.key)
            assertEquals("${song.webUrl}#t=1.0,2.0", Clip(1.0, 2.0).of(c).webUrl)
            assertEquals("1:02:03.4", Clip.clock(3723.4))
        } finally { Locale.setDefault(before) }
    }

    @Test fun theEndsStayInOrder() {
        val c = Clip(10.0, 20.0)
        assertEquals(Clip(19.5, 20.0), ClipMath.from(c, 50.0)); assertEquals(Clip(0.0, 20.0), ClipMath.from(c, -5.0))
        assertEquals(Clip(10.0, 10.5), ClipMath.to(c, 1.0, 60.0)); assertEquals(Clip(10.0, 60.0), ClipMath.to(c, 99.0, 60.0))
        assertEquals(Clip(50.0, 60.0), ClipMath.move(c, 99.0, 60.0)); assertEquals(Clip(0.0, 10.0), ClipMath.move(c, -99.0, 60.0))
        assertEquals(Clip(6.0, 24.0), ClipMath.near(c, 60.0))
        assertEquals(listOf(Grip.PLACE, Grip.FROM, Grip.MIDDLE, Grip.TO, Grip.PLACE), listOf(50f, 95f, 200f, 305f, 360f).map { gripAt(it, 100f, 300f, 40f) })
        // Both ends of a very short clip can still be held.
        assertEquals(listOf(Grip.FROM, Grip.TO), listOf(95f, 107f).map { gripAt(it, 100f, 102f, 40f) })
    }

    /** The real FFmpeg commands, with a video on disk in place of the site. */
    @Test fun cutsExactly() = runBlocking {
        assumeTrue(tool != null); Ffmpeg.testBinary = tool
        val dir = File.createTempFile("klip", "").apply { delete(); mkdirs() }
        try {
            val picture = File(dir, "v.mp4"); val sound = File(dir, "a.m4a"); val cover = File(dir, "c.jpg")
            Ffmpeg.run(listOf("-f", "lavfi", "-i", "testsrc2=s=320x180:r=25:d=20", "-c:v", "libx264", "-g", "250", picture.path))
            Ffmpeg.run(listOf("-f", "lavfi", "-i", "sine=440:r=48000:d=20", "-c:a", "aac", sound.path))
            Ffmpeg.run(listOf("-f", "lavfi", "-i", "testsrc2=s=320x180", "-frames:v", "1", cover.path))
            fun stream(f: File) = Stream(f.path, emptyMap(), "1", false)
            val clip = Clip(7.3, 11.5)
            suspend fun cut(kind: Kind, o: DlOptions): String {
                val out = File(dir, "out.${if (kind == Kind.AUDIO) o.audioFormat else o.container}"); var last = 0.0
                Ffmpeg.run(Clips.args(Download("x", clip.of(song), kind, o, clip = clip), clip, stream(picture).takeIf { kind == Kind.VIDEO }, stream(sound), cover.takeIf { kind == Kind.AUDIO && o.audioFormat in listOf("mp3", "m4a", "flac") }, out)) { last = maxOf(last, it) }
                // With a cover, the last report tells the picture's time.
                if (kind == Kind.VIDEO || o.audioFormat in listOf("opus", "wav")) assertTrue("$last", last > 3.5)
                val log = Ffmpeg.run(listOf("-i", out.path, "-map", "0:a:0", "-f", "null", "-"))
                val long = Regex("Duration: 00:00:(\\d+\\.\\d+)").find(log)!!.groupValues[1].toDouble()
                assertEquals(out.name, 4.2, long, 0.12); assertTrue(log, Regex("title\\s*: Demo \\(0:07\\.3").containsMatchIn(log) || out.extension == "wav")
                return log
            }
            assertTrue("h264" in cut(Kind.VIDEO, DlOptions()))
            assertTrue("640x480" in cut(Kind.VIDEO, DlOptions(aspect = Aspect.CLASSIC, videoHeight = 480)))
            cut(Kind.VIDEO, DlOptions(container = "mkv")); assertTrue("vp9" in cut(Kind.VIDEO, DlOptions(container = "webm")))
            assertTrue("hevc" in cut(Kind.VIDEO, DlOptions(videoCodec = "h265", soundCodec = "mp3")))
            for (f in listOf("mp3", "m4a", "opus", "flac", "wav")) assertEquals(f, f in listOf("mp3", "m4a", "flac"), "attached pic" in cut(Kind.AUDIO, DlOptions(audioFormat = f)))
        } finally { dir.deleteRecursively() }
    }

    /** Real files: only what differs from the choice is encoded again. */
    @Test fun givesTheChosenCodecs() = runBlocking {
        assumeTrue(tool != null); Ffmpeg.testBinary = tool
        val dir = File.createTempFile("kodek", "").apply { delete(); mkdirs() }
        try {
            val site = File(dir, "site.mkv")
            File(dir, "a.srt").writeText("1\n00:00:00,500 --> 00:00:01,500\nHi\n")
            Ffmpeg.run(listOf("-f", "lavfi", "-i", "testsrc2=s=320x180:r=25:d=2", "-f", "lavfi", "-i", "sine=440:r=48000:d=2", "-i", "$dir/a.srt", "-map", "0", "-map", "1", "-map", "2", "-c:v", "libvpx-vp9", "-c:a", "aac", "-c:s", "srt", site.path))
            suspend fun info(f: File) = Ffmpeg.run(listOf("-i", f.path, "-t", "0", "-f", "null", "-")).substringBefore("Stream mapping")
            val from = info(site)
            suspend fun made(o: DlOptions, video: String, sound: String, encodes: Boolean) {
                val work = Downloads.conversion(from, "mkv", o)!!
                assertEquals("$o", encodes, "-c:v copy" !in work.joinToString(" "))
                val out = File(dir, "out.${o.container}")
                Ffmpeg.run(listOf("-i", site.path, "-map", "0:v:0", "-map", "0:a?", "-map", "0:s?") + work + out.path)
                val got = info(out)
                assertTrue("$o\n$got", "Video: $video" in got && "Audio: $sound" in got && "Subtitle:" in got)
                assertEquals("done twice", null, Downloads.conversion(got, o.container, o.copy(aspect = Aspect.ORIGINAL)))
            }
            assertEquals(null, Downloads.conversion(from, "mkv", DlOptions(container = "mkv")))
            assertEquals(null, Downloads.conversion(from, "mkv", DlOptions(container = "mkv", videoCodec = "vp9", soundCodec = "aac")))
            made(DlOptions(), "vp9", "aac", false)
            made(DlOptions(videoCodec = "h264"), "h264", "aac", true); made(DlOptions(videoCodec = "h265", soundCodec = "mp3"), "hevc", "mp3", true)
            made(DlOptions(videoCodec = "av1", soundCodec = "opus"), "av1", "opus", true); made(DlOptions(container = "webm", videoCodec = "h264"), "vp9", "opus", false)
            made(DlOptions(container = "webm", aspect = Aspect.CLASSIC, videoHeight = 360), "vp9", "opus", true)
        } finally { dir.deleteRecursively() }
    }

    @Test fun asksTheSiteForTheCodec() {
        Store.init(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        fun asked(o: DlOptions) = Downloads.options(Download("x", song, Kind.VIDEO, o), File("d")).joinToString(" ")
        assertTrue("-S lang,res,fps,hdr:sdr,vcodec:h264,acodec:aac" in asked(DlOptions(videoCodec = "h264", videoHeight = 2160)))
        assertTrue("vcodec:av01,acodec:opus --merge-output-format webm/mkv" in asked(DlOptions(videoCodec = "av1", container = "webm")))
        assertFalse(" -S " in asked(DlOptions()))
    }
}
