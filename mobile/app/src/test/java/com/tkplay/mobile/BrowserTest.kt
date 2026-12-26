package com.tkplay.mobile

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.tkplay.mobile.browser.Browser
import com.tkplay.mobile.browser.WebTab
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.linkKey
import com.tkplay.mobile.engine.YouTube
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class BrowserTest {
    @Before fun start() { val app: Application = ApplicationProvider.getApplicationContext(); Store.init(app); Browser.init(app) }

    @Test fun tellsAddressFromSearch() {
        listOf("youtube.com", "www.sozcu.com.tr/haber", "m.site.net:8080/a?b=c", "localhost:3000", "192.168.1.5").forEach { assertTrue(it, Browser.isSite(it)) }
        listOf("tarkan kuzu kuzu", "tarkan", "dr.dre", "mr. brightside", "3.14").forEach { assertFalse(it, Browser.isSite(it)) }
        assertEquals("https://youtube.com", Browser.address("youtube.com"))
        assertEquals("https://www.google.com/search?q=m%C3%BCzik%20dinle", Browser.address("müzik dinle"))
        assertEquals("http://a.b/c", Browser.address(" http://a.b/c "))
    }

    @Test fun blocksAdHostsOnly() {
        assertTrue(Browser.isAd("doubleclick.net")); assertTrue(Browser.isAd("ad.g.doubleclick.net"))
        listOf("youtube.com", "www.google.com", "notdoubleclick.net", "soundcloud.com", "net").forEach { assertFalse(it, Browser.isAd(it)) }
    }

    @Test fun catchesMediaButNotPieces() {
        fun type(u: String) = Browser.media(Uri.parse(u))?.type
        assertEquals("HLS", type("https://x/a/master.m3u8?t=1")); assertEquals("MP4", type("https://x/video.MP4?x=1")); assertEquals("MP3", type("https://x/s.mp3"))
        assertTrue(Browser.media(Uri.parse("https://x/s.mp3"))!!.audio)
        listOf("https://x/seg-12.mp4", "https://x/init_1.m4a", "https://x/chunk-3.webm", "https://x/a.js", "https://x/p.jpg").forEach { assertNull(it, type(it)) }
    }

    @Test fun readsUserScripts() {
        val s = Browser.readScript("// ==UserScript==\n// @name  Deneme\n// @match https://a.com/*\n// @match *://b.org/*\n// ==/UserScript==\nalert(1)", "x")
        assertEquals("Deneme", s.name); assertEquals("https://a.com/*,*://b.org/*", s.match); assertTrue("alert" in s.js && s.css.isEmpty())
        val css = Browser.readScript("body { color: red }", "stil.css")
        assertEquals("stil.css", css.name); assertTrue(css.js.isEmpty() && "red" in css.css)
        // A script's name and match rule can't break out into code.
        assertTrue("\\\"" in Browser.wrap(s.copy(match = "\"); alert(2); (\"")))
    }

    @Test fun tabsOpenCloseAndGoHome() {
        assertEquals(1, Browser.tabs.size)
        Browser.open("a.com"); Browser.open("b.com", newTab = true)
        assertEquals(listOf("https://a.com", "https://b.com"), Browser.tabs.map { it.url })
        assertEquals(2, Store.now.browser.openTabs.size)
        Browser.add(WebTab(secret = true)); Browser.open("gizli.com")
        assertEquals("gizli sekme kaydedilmez", 2, Store.now.browser.openTabs.size)
        Browser.close(Browser.current); assertEquals("https://b.com", Browser.current.url)
        assertTrue(Browser.back()); assertEquals("", Browser.current.url); assertFalse(Browser.back())
        Browser.tabs.toList().forEach(Browser::close); assertEquals(1, Browser.tabs.size)
    }

    @Test fun findsListsAndKeys() {
        assertEquals("https://www.youtube.com/playlist?list=PL1", YouTube.listLink("https://m.youtube.com/watch?v=dQw4w9WgXcQ&list=PL1"))
        assertNull(YouTube.listLink("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=RDdQw4w9WgXcQ")); assertNull(YouTube.listLink("https://soundcloud.com/a/b"))
        assertEquals("https://soundcloud.com/a/sets/b", YouTube.listLink("https://soundcloud.com/a/sets/b"))
        assertEquals(linkKey("https://www.tiktok.com/@a/video/1?_r=1&utm_source=x"), linkKey("https://m.tiktok.com/@a/video/1/"))
        assertFalse(linkKey("https://x.com/v?id=1") == linkKey("https://x.com/v?id=2"))
    }
}
