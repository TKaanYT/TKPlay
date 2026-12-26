package com.tkplay.mobile

import com.tkplay.mobile.data.json
import com.tkplay.mobile.engine.Engine
import com.tkplay.mobile.engine.LyricsApi
import com.tkplay.mobile.engine.YouTube
import com.tkplay.mobile.player.PlaybackService
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTest {
    private fun fmt(id: String, ext: String, v: String, a: String, h: Int?, abr: Double? = null, proto: String = "https") =
        """{"format_id":"$id","ext":"$ext","vcodec":"$v","acodec":"$a","height":$h,"abr":$abr,"protocol":"$proto","url":"https://x/$id","http_headers":{"User-Agent":"UA"}}"""

    @Test fun picksPhoneFriendlyStreams() {
        val dump = json.parseToJsonElement(
            """{"title":"Şarkı","channel":"Kanal","duration":200,"formats":[""" + listOf(
                fmt("sb0", "mhtml", "none", "none", 90),
                fmt("251", "webm", "none", "opus", null, 140.0), fmt("140", "m4a", "none", "mp4a.40.2", null, 129.0),
                fmt("140-drc", "m4a", "none", "mp4a.40.2", null, 129.5), fmt("18", "mp4", "avc1.42001E", "mp4a.40.2", 360, 96.0),
                fmt("243", "webm", "vp9", "none", 360), fmt("136", "mp4", "avc1.4d401f", "none", 720), fmt("247", "webm", "vp9", "none", 720),
                fmt("95", "mp4", "avc1.4d401f", "mp4a.40.2", 720, null, "m3u8_native"),
            ).joinToString(",") + "]}"
        ).jsonObject
        val r = Engine.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ", dump)
        assertEquals("140", r.audio!!.formatId)
        assertEquals("UA", r.audio.headers["User-Agent"])
        assertEquals("18", r.videos[360]!!.stream.formatId); assertTrue(r.videos[360]!!.muxed)
        assertEquals("136", r.videos[720]!!.stream.formatId); assertFalse(r.videos[720]!!.muxed)
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg", r.track.thumb)
        assertEquals("360", PlaybackService.pick(mapOf(360 to "360", 720 to "720"), 480))
        assertEquals("720", PlaybackService.pick(mapOf(720 to "720"), 480))
    }

    @Test fun singleFormatSites() {
        val r = Engine.parse("https://site/v", json.parseToJsonElement("""{"title":"T","ext":"mp4","url":"https://x/v.mp4","height":480,"vcodec":"h264","acodec":"aac"}""").jsonObject)
        assertEquals("https://x/v.mp4", r.audio!!.url)
        assertTrue(r.videos[480]!!.muxed)
    }

    @Test fun readsLinks() {
        listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=3", "https://youtu.be/dQw4w9WgXcQ?si=x", "https://m.youtube.com/shorts/dQw4w9WgXcQ",
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVM",
        ).forEach { assertEquals(it, "dQw4w9WgXcQ", YouTube.videoId(it)) }
        assertNull(YouTube.videoId("https://evil.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(YouTube.isPlaylist("https://www.youtube.com/playlist?list=PL123"))
        assertFalse(YouTube.isPlaylist("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PL123"))
    }

    @Test fun readsLyrics() {
        val l = LyricsApi.parseLrc("[ar:X]\n[00:12.50]Bir\n[00:05.1][01:00.123]İki")
        assertEquals(listOf(5100L to "İki", 12500L to "Bir", 60123L to "İki"), l.map { it.atMs to it.text })
        assertEquals("Tarkan - Kuzu Kuzu", LyricsApi.cleanTitle("Tarkan - Kuzu Kuzu (Official Video) [HD]"))
    }
}
