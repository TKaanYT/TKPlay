package com.tkplay.mobile

import com.tkplay.mobile.engine.Catalog
import com.tkplay.mobile.engine.Catalog.Link
import com.tkplay.mobile.engine.Catalog.Song
import com.tkplay.mobile.engine.YouTube
import com.tkplay.mobile.data.json
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Lists of the services that lock their audio: the same cases as the desktop's catalog.rs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CatalogTest {
    @Test fun readsTheLinksPeoplePaste() {
        val id = "37i9dQZF1DXcBWIGoYBM5M"
        assertEquals(Link.Spotify("playlist", id), Catalog.link("https://open.spotify.com/playlist/$id?si=abc"))
        assertEquals(Link.Spotify("track", id), Catalog.link(" https://open.spotify.com/intl-tr/track/$id "))
        assertEquals(Link.Deezer("album", "302127"), Catalog.link("https://www.deezer.com/us/album/302127"))
        assertEquals(Link.AppleSong("tr", "1440857786"), Catalog.link("https://music.apple.com/tr/album/x/1440857781?i=1440857786"))
        assertEquals(Link.AppleSong("us", "1440857786"), Catalog.link("https://music.apple.com/us/song/x/1440857786"))
        assertEquals(Link.AppleList("https://music.apple.com/tr/playlist/x/pl.abc-1"), Catalog.link("https://music.apple.com/tr/playlist/x/pl.abc-1?l=en"))
        assertEquals(Link.TidalList("playlists", "36ea71a8-445e"), Catalog.link("https://tidal.com/browse/playlist/36ea71a8-445e"))
        assertEquals(Link.TidalSong("5"), Catalog.link("https://listen.tidal.com/track/5"))
        assertEquals(Link.Other, Catalog.link("https://open.spotify.com/collection/tracks"))
        assertNull(Catalog.link("https://www.youtube.com/playlist?list=PL1"))
        assertNull(Catalog.link("https://notspotify.com/playlist/1"))
        assertTrue(YouTube.isPlaylist("https://open.spotify.com/artist/$id"))
        assertFalse(YouTube.isPlaylist("https://music.apple.com/tr/album/x/1440857781?i=1440857786"))
    }

    @Test fun takesOnlyTheSameSongAndVersion() {
        fun fit(title: String, artist: String, seconds: Double, video: String, by: String, length: Long) = Catalog.fit(Song(title, artist, seconds), video, by, length)
        assertEquals(60, fit("Bohemian Rhapsody - Remastered 2011", "Queen", 354.0, "Bohemian Rhapsody", "Queen", 355))
        assertNotNull(fit("Şımarık", "Tarkan", 231.0, "Tarkan - Şımarık (Official Video)", "tarkan", 239))
        assertNotNull(fit("Bag\u0306\u0131s\u0327la", "Melike Özdemir", 236.0, "Bağışla", "Melike Özdemir", 237))
        assertNull("another length", fit("Şımarık", "Tarkan", 231.0, "Şımarık", "Tarkan", 400))
        assertNull("a cover", fit("Şımarık", "Tarkan", 231.0, "Şımarık (Cover)", "Tarkan", 231))
        assertNull("another artist", fit("Hello", "Adele", 295.0, "Hello", "Lionel Richie", 295))
        assertNull("another song", fit("Hello", "Adele", 295.0, "Skyfall", "Adele", 295))
    }

    @Test fun readsEachSite() {
        fun next(entity: String) = """<html><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":$entity}}}}}</script></html>"""
        val row = """{"uri":"spotify:track:abc","title":"Dai Dai","subtitle":"Shakira,\u00a0Burna Boy","duration":223000,"entityType":"track"}"""
        val list = Catalog.spotify(next("""{"type":"playlist","name":"My  List","trackList":[$row,{"uri":"spotify:episode:x","title":"Podcast","entityType":"episode"}]}"""))!!
        assertEquals("My List", list.title); assertFalse(list.cut); assertFalse(list.single)
        assertEquals(listOf(Song("Dai Dai", "Shakira, Burna Boy", 223.0, "https://open.spotify.com/track/abc")), list.songs)
        assertTrue(Catalog.spotify(next("""{"type":"playlist","name":"L","trackList":[${List(100) { row }.joinToString()}]}"""))!!.cut)
        assertTrue(Catalog.spotify(next("""{"type":"track","name":"A","uri":"spotify:track:x","artists":[{"name":"B"},{"name":"C"}],"duration":1000}"""))!!.let { it.single && it.songs[0].artist == "B, C" })
        assertNull(Catalog.spotify("<html>Page not found</html>"))

        val tidal = Catalog.tidalList("""<h1>Pop &amp; Hits</h1><list-item tabindex="1" product-id="5" product-type="track" ><span slot="title">Dai Dai</span>
            <span slot="artist"><a href="a">Shakira</a><a href="b">Burna Boy</a></span><time slot="duration">3:43</time></list-item>""")
        assertEquals(Catalog.SongList("Pop & Hits", listOf(Song("Dai Dai", "Shakira, Burna Boy", 223.0, "https://tidal.com/track/5"))), tidal)

        val apple = Catalog.appleList("""<script id=schema type="application/ld+json">{"@type":"MusicPlaylist","name":"Hits","numTracks":2}</script>
            <script type="application/json" id="serialized-server-data">[{"data":{"sections":[{"itemKind":"trackLockup","items":[{"title":"A","artistName":"B","duration":61000,"contentDescriptor":{"url":"https://music.apple.com/us/song/a/1"}}]}]}}]</script>""")!!
        assertEquals(listOf(Song("A", "B", 61.0, "https://music.apple.com/us/song/a/1")), apple.songs); assertEquals("Hits", apple.title); assertTrue(apple.cut)

        val other = Catalog.jsonLd("""<script type="application/ld+json">{"@type":"MusicAlbum","name":"Alb","byArtist":{"name":"X"},"track":{"itemListElement":[{"item":{"@type":"MusicRecording","name":"One","duration":"PT3M28S"}}]}}</script>""")!!
        assertEquals(Catalog.SongList("Alb", listOf(Song("One", "X", 208.0))), other)
        assertNull(Catalog.jsonLd("""<script type="application/ld+json">{"@type":"NewsArticle","name":"Hello"}</script>"""))
    }

    @Test fun readsYouTubeMusicRows() {
        val t = YouTube.song(json.parseToJsonElement("""{"playlistItemData":{"videoId":"dQw4w9WgXcQ"},
            "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://lh3.googleusercontent.com/a=w60-h60-l90-rj"},{"url":"https://lh3.googleusercontent.com/a=w120-h120-l90-rj"}]}}},
            "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Dai Dai"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Shakira"},{"text":" & "},{"text":"Burna Boy"},{"text":" • "},{"text":"Album"},{"text":" • "},{"text":"3:43"}]}}}]}"""))!!
        assertEquals(listOf("Dai Dai", "Shakira & Burna Boy", 223L, "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://lh3.googleusercontent.com/a=w544-h544-l90-rj"), listOf(t.title, t.artist, t.seconds, t.webUrl, t.thumb))
    }

    /** Needs the internet: -Dtkplay.list=<link of a short list>. */
    @Test fun findsARealList() = runBlocking {
        val url = System.getProperty("tkplay.list").orEmpty()
        assumeTrue(url.isNotEmpty())
        val f = Catalog.open(url)!!
        println("${f.title}: found ${f.tracks.size - f.unchecked}, missing ${f.missing.map { it.title }}, unchecked ${f.unchecked}")
        f.tracks.take(5).forEach { println("  ${it.artist} - ${it.title} ${it.seconds} ${it.webUrl}") }
        assertTrue(f.tracks.size > f.unchecked)
    }
}
