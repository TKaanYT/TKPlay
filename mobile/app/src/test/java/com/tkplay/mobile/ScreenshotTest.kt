package com.tkplay.mobile

import android.app.Application
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import com.tkplay.mobile.data.tx
import com.tkplay.mobile.data.*
import com.tkplay.mobile.browser.Browser
import com.tkplay.mobile.engine.Copyright
import com.tkplay.mobile.engine.Cue
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Latest
import com.tkplay.mobile.engine.Update
import com.tkplay.mobile.engine.Updates
import com.tkplay.mobile.player.NowPlaying
import com.tkplay.mobile.player.PlayerState
import com.tkplay.mobile.remote.PcState
import com.tkplay.mobile.remote.PcTrack
import com.tkplay.mobile.remote.RemoteClient
import com.tkplay.mobile.ui.songName
import com.tkplay.mobile.ui.CaptionUi
import com.tkplay.mobile.ui.ConvertUi
import com.tkplay.mobile.ui.CopyrightUi
import com.tkplay.mobile.ui.EQ_PRESETS
import com.tkplay.mobile.ui.MenuFor
import com.tkplay.mobile.ui.Nav
import com.tkplay.mobile.ui.RecognizeUi
import com.tkplay.mobile.ui.Tool
import com.tkplay.mobile.ui.Search
import com.tkplay.mobile.ui.SearchUi
import com.tkplay.mobile.ui.Tab
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow

/** Draws the screens as PNG in their real size: -Dtkplay.shots=folder */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = ScreenshotTest.TestApp::class, sdk = [35], qualifiers = "w400dp-h866dp-xhdpi")
class ScreenshotTest {
    class TestApp : Application() {
        override fun onCreate() {
            super.onCreate()
            org.robolectric.Shadows.shadowOf(this).declareComponentUnbindable(android.content.ComponentName(this, com.tkplay.mobile.player.PlaybackService::class.java))
            Store.init(this); Store.settings { it.copy(language = System.getProperty("tkplay.lang") ?: "tr") }; Downloads.init(this); PlayerState.init(this)
            Browser.init(this); CopyrightUi.init(this); CaptionUi.init(this)
        }
    }

    private val out = System.getProperty("tkplay.shots")?.let(::File)
    private lateinit var activity: MainActivity

    private fun settle(ms: Long) = repeat((ms / 16).toInt()) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(16))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun shot(name: String, window: Window = activity.window) {
        settle(1500)
        val v = window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(window, b, {}, Handler(Looper.getMainLooper()))
        settle(32)
        out!!.mkdirs()
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Does the screen change by itself? */
    private fun moves(): Boolean {
        settle(1000)
        fun pixels(): IntArray {
            val v = activity.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            PixelCopy.request(activity.window, b, {}, Handler(Looper.getMainLooper())); settle(32)
            return IntArray(v.width * v.height).also { b.getPixels(it, 0, v.width, 0, 0, v.width, v.height) }
        }
        val first = pixels()
        return (1..4).any { settle(170); !first.contentEquals(pixels()) }
    }

    /** Menus that open from the bottom are in a separate window. */
    private fun sheet(name: String) { settle(900); shot(name, ShadowDialog.getLatestDialog().window!!) }

    private fun songs() = listOf(
        "Kuzu Kuzu" to "Tarkan", "Firuze" to "Sezen Aksu", "Senden Daha Güzel" to "Duman", "Bir Derdim Var" to "mor ve ötesi",
        "Gülpembe" to "Barış Manço", "Blinding Lights" to "The Weeknd", "Yalnızlık Paylaşılmaz" to "Müslüm Gürses", "Papatya" to "Teoman",
        "Çok uzun adı olan bir şarkı başlığı satıra sığmıyor" to "Uzun İsimli Sanatçı ve Arkadaşları", "Elfida" to "Haluk Levent",
    ).mapIndexed { i, (t, a) -> Track("web:https://www.youtube.com/watch?v=0000000000$i", t, a, 180L + i * 23, webUrl = "https://www.youtube.com/watch?v=0000000000$i") }

    private fun playing(n: NowPlaying) {
        val f = PlayerState::class.java.getDeclaredField("state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(PlayerState) as MutableStateFlow<NowPlaying>).value = n
    }

    @Test fun allScreens() {
        assumeTrue(out != null)
        System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        // Endless animations (the playing bars) shouldn't lock the test: frames move with the clock.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val s = songs()
        val lib = s.mapIndexed { i, t -> t.copy(id = "content://$i", localUri = "content://$i", label = "MP3") }
        shot("01_ilk")
        // The scripts added to pages are also tried with node.
        Store.browser { it.copy(scripts = listOf(Browser.readScript("window.eklenti = 1", "Deneme"), Browser.readScript("body { color: red }", "Stil"))) }
        Browser.scripts().forEachIndexed { i, code -> File(out, "betik$i.js").writeText(code) }
        Store.browser { it.copy(scripts = emptyList()) }
        Search.state.value = SearchUi("türkçe rock", s, done = true)
        playing(NowPlaying(s[2], playing = true, durationMs = 226_000, queue = s, index = 2))
        Store.update { it.copy(library = lib.take(3), downloads = listOf(Download("a", s[4], Kind.AUDIO, status = DlStatus.RUNNING, progress = 0.42f))) }
        shot("02_arama")
        // The playing bars move while playing and stop when paused (they don't heat the phone).
        assertTrue("Çubuklar oynamıyor", moves())
        PlayerState.now.value.let { n -> playing(n.copy(playing = false)); assertTrue("Duraklayınca çizim sürüyor", !moves()); playing(n) }
        Nav.download.value = listOf(s[8]); sheet("03_indir_menusu"); Nav.download.value = listOf(s[1]); sheet("03b_indirilmis"); Nav.download.value = s; sheet("03c_toplu"); click(tx("Cover", "Kapak"), ShadowDialog.getLatestDialog().window!!.decorView); sheet("03f_kapak"); Nav.download.value = null
        Nav.menu.value = MenuFor(s[1]); sheet("03d_parca_menusu"); Nav.menu.value = null
        Nav.download.value = listOf(s[8].online(Kind.VIDEO)); settle(900); click(tx("More options", "Diğer seçenekler"), ShadowDialog.getLatestDialog().window!!.decorView); sheet("03e_video_secenekleri"); Nav.download.value = null; settle(900)
        cutClip(s[8].online(Kind.VIDEO))
        Nav.playerOpen.value = true; shot("04_calar")
        dragBands(); Store.settings { it.copy(eq = Eq()) }
        equalizer("04c_ekolayzer_rock") { it.copy(on = true, gains = EQ_PRESETS.first { p -> p.first == "Rock" }.second) }
        val own = listOf(8f, 6.5f, 3f, 0f, -4.5f, -3f, 1f, 5f, 9f, 12f)
        equalizer("04d_ekolayzer_kendi") { it.copy(on = true, gains = own, custom = own, bass = 40, wide = 25) }
        shot("04e_calar_eq_acik"); Store.settings { it.copy(eq = Eq()) }; Nav.playerOpen.value = false
        // A Spotify list: some of its songs aren't on YouTube.
        val lost = listOf("Kapitel 12" to "Bibi und Tina", "Bir Kayıp Şarkı" to "Uzun İsimli Sanatçı ve Arkadaşları", "Demo 4" to "Garaj", "Intro" to "X").map { (t, by) -> Track("web:https://open.spotify.com/track/$t", t, by, webUrl = "https://open.spotify.com/track/$t") }
        Search.state.value = SearchUi("https://open.spotify.com/playlist/1", loading = true); settle(300) // Opening a link always loads first.
        Search.state.value = SearchUi("https://open.spotify.com/playlist/1", s, "Yol Şarkıları", lost, cut = true, unchecked = 12, done = true); shot("04f_liste_uyarisi")
        Search.state.value = SearchUi("https://open.spotify.com/playlist/1", loading = true); settle(300) // Opening a link always loads first.
        Search.state.value = SearchUi("https://open.spotify.com/playlist/1", s, "Yol Şarkıları", lost.take(1), done = true); shot("04g_tek_uyari")
        Search.state.value = SearchUi("https://open.spotify.com/playlist/1", loading = true); com.tkplay.mobile.engine.Catalog.progress.value = 34 to 100; shot("04h_araniyor"); com.tkplay.mobile.engine.Catalog.progress.value = null
        Search.clear()
        Store.update { it.copy(library = lib, searches = listOf("tarkan", "sezen aksu firuze", "duman")) }
        shot("05_ana")
        Nav.tab.value = Tab.LIBRARY; shot("06_kitaplik")
        Store.createPlaylist("Yol şarkıları", s.take(5)); Store.createPlaylist("Gece", s.drop(5))
        Nav.playlist.value = Store.now.playlists[0].id; shot("07_liste"); Nav.playlist.value = null
        Store.update { it.copy(downloads = listOf(
            Download("a", s[3], Kind.AUDIO, status = DlStatus.RUNNING, progress = 0.42f, detail = "0:12 kaldı"),
            Download("b", s[4], Kind.VIDEO),
            Download("c", s[5], Kind.AUDIO, status = DlStatus.FAILED, detail = "Bu video artık yok ya da ülkende kapalı."),
            Download("d", lost[1], Kind.AUDIO, status = DlStatus.FAILED, detail = tx("\"${songName(lost[1])}\" wasn't found on YouTube, so it couldn't be downloaded. Copy its name and search for it yourself.", "\"${songName(lost[1])}\" YouTube'da bulunamadığı için indirilemedi. Şarkının adını kopyalayıp kendin arayabilirsin.")),
        )) }
        Nav.tab.value = Tab.DOWNLOADS; shot("08_indirmeler")
        Nav.tab.value = Tab.REMOTE; shot("09_kumanda_esles")
        RemoteClient.connected.value = true
        RemoteClient.state.value = PcState("x", "Senden Daha Güzel", "Duman", isPlaying = true, position = 71.0, duration = 226.0, volume = 0.7, queueIndex = 2, shuffle = true, loop = false,
            queue = s.map { PcTrack(it.id, it.title, it.artist, it.seconds.toDouble()) })
        Store.update { it.copy(pc = PairedPc("h", "SALON-PC", "192.168.1.20:47821", "d", "AAAA")) }
        shot("10_kumanda")
        typeVolume()
        queueSheet()
        Nav.settingsOpen.value = true; sheet("11_ayarlar"); Nav.settingsOpen.value = false
        Updates.found.value = Update(Latest("9.9.9", mapOf("en" to "Sleep timer and faster search.", "tr" to "Uyku zamanlayıcısı ve daha hızlı arama.")), 100, java.io.File("x")); shot("11b_guncelleme"); Updates.found.value = null
        Store.settings { it.copy(theme = "milim-crimson") }
        Nav.tab.value = Tab.LIBRARY; shot("12_tema")
        Store.settings { it.copy(theme = "ciel-tempest", background = Background.ART, cardOpacity = 70, corners = 2) }
        Nav.tab.value = Tab.TOOLS; shot("20_araclar")
        val found = Recognized("Blinding Lights", "The Weeknd", "After Hours", "2020", "R&B", "Universal", at = 1)
        Store.update { it.copy(recognized = listOf(found, found.copy(title = "Firuze", artist = "Sezen Aksu"))) }
        Nav.tool.value = Tool.RECOGNIZE; shot("21_muzik_bul"); RecognizeUi.result = found; shot("22_bulundu")
        Nav.tool.value = Tool.COPYRIGHT; CopyrightUi::class.java.getDeclaredMethod("setReport", Copyright.Report::class.java).apply { isAccessible = true }
            .invoke(CopyrightUi, Copyright.Report(found, Copyright.Level.CLAIM, listOf(Copyright.Evidence(Copyright.Tone.BAD, "Ticari kayıt: Universal"), Copyright.Evidence(Copyright.Tone.INFO, "YouTube'da başka kanallar da kullanıyor", "https://youtube.com")), "Music: X"))
        shot("23_telif")
        Nav.tool.value = Tool.CAPTIONS; CaptionUi.cues = List(9) { Cue(it * 4.0, it * 4.0 + 3.5, "Altyazı satırı ${it + 1}") }; shot("26_altyazi")
        Nav.tool.value = Tool.CONVERT; ConvertUi.files += android.net.Uri.parse("content://1") to "Tatil videosu"; shot("27_donustur"); Nav.tool.value = null
        Store.settings { it.copy(background = Background.GLOW, cardOpacity = 100, corners = 1) }
        Store.browser { it.copy(bookmarks = listOf(Bookmark("Ekşi", "https://eksisozluk.com")), blocked = 1240) }
        Nav.tab.value = Tab.SEARCH; Nav.browsing.value = true; shot("30_tarayici")
        Browser.open("https://m.youtube.com/watch?v=dQw4w9WgXcQ"); Browser.current.title = "Firuze - YouTube"
        Browser.current.found += Browser.media(android.net.Uri.parse("https://cdn.site.com/v/master.m3u8"))!!
        shot("31_sayfa"); click(tx("Browser menu", "Tarayıcı menüsü")); sheet("33_tarayici_menusu"); org.robolectric.shadows.ShadowDialog.getLatestDialog().let { d -> d.onBackPressed(); settle(900) }
        click(tx("Download", "İndir")); sheet("32_sayfa_indir")
        ShadowDialog.getLatestDialog().let { d -> d.onBackPressed(); settle(900) }
        reopen("dar", "w360dp-h640dp-xhdpi"); reopen("yan", "w800dp-h360dp-land-xhdpi")
    }

    private fun equalizer(name: String, change: (Eq) -> Eq) {
        Store.settings { it.copy(eq = change(it.eq)) }
        settle(300); click("EQ"); settle(900); sheet(name); ShadowDialog.getLatestDialog().let { d -> d.onBackPressed(); settle(900) }
    }

    /** The volume box: a typed number is sent when confirmed, and too large a number becomes 100. */
    private fun typeVolume() {
        fun nodes(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::nodes)
        fun box() = nodes((find(activity.window.decorView) as androidx.compose.ui.node.RootForTest).semanticsOwner.unmergedRootSemanticsNode).first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(tx("Volume percentage", "Ses yüzdesi")) == true }
        fun type(text: String) {
            box().config[SemanticsActions.RequestFocus].action!!(); settle(300)
            box().config[SemanticsActions.SetText].action!!(AnnotatedString(text)); settle(300)
            if (text == "35") shot("10c_ses_yaz")
            box().config[SemanticsActions.OnImeAction].action!!(); settle(300)
        }
        type("35"); assertEquals(0.35, RemoteClient.state.value.volume, 0.001)
        type("999"); assertEquals(1.0, RemoteClient.state.value.volume, 0.001)
        type(""); assertEquals(1.0, RemoteClient.state.value.volume, 0.001)
        type("70"); assertEquals(0.7, RemoteClient.state.value.volume, 0.001)
    }

    /** Dragging must move the band; pulling down must not close the menu. */
    /** The clip editor with pictures on its timeline; a finger drags both ends and then the middle. */
    private fun cutClip(t: Track) {
        val stream = com.tkplay.mobile.engine.Stream("https://example.com/v.mp4", emptyMap(), "18", false)
        @Suppress("UNCHECKED_CAST")
        val cache = com.tkplay.mobile.engine.Engine::class.java.getDeclaredField("cache").apply { isAccessible = true }.get(com.tkplay.mobile.engine.Engine) as MutableMap<String, Pair<Long, com.tkplay.mobile.engine.Resolved>>
        cache[t.webUrl!!] = System.currentTimeMillis() to com.tkplay.mobile.engine.Resolved(t, stream, mapOf(360 to com.tkplay.mobile.engine.Resolved.Video(stream, true)))
        val source = org.robolectric.shadows.util.DataSource.toDataSource(stream.url, stream.headers)
        for (i in 0 until 8) {
            val b = Bitmap.createBitmap(200, 112, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(b).apply {
                drawColor(android.graphics.Color.HSVToColor(floatArrayOf(i * 45f, 0.6f, 0.8f)))
                drawCircle(40f + i * 17, 56f, 26f, android.graphics.Paint().apply { color = android.graphics.Color.WHITE })
            }
            org.robolectric.shadows.ShadowMediaMetadataRetriever.addScaledFrame(source, (t.seconds * (i + 0.5) / 8 * 1e6).toLong(), 200, 200, b)
        }
        Nav.download.value = listOf(t); settle(900)
        val view = ShadowDialog.getLatestDialog().window!!.decorView
        click(tx("Clip", "Klip"), view); settle(900); Thread.sleep(600); sheet("03g_klip")
        val root = find(view) as androidx.compose.ui.node.RootForTest
        fun node(n: SemanticsNode, name: String): SemanticsNode? = if (n.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(name) == true) n else n.children.firstNotNullOfOrNull { node(it, name) }
        val left = node(root.semanticsOwner.rootSemanticsNode, tx("Start of the clip", "Klibin başı"))!!.boundsInWindow
        val right = node(root.semanticsOwner.rootSemanticsNode, tx("End of the clip", "Klibin sonu"))!!.boundsInWindow
        val pad = 18 * view.resources.displayMetrics.density; val width = right.right - left.left - 2 * pad; val y = left.center.y
        fun drag(from: Float, to: Float) {
            val down = android.os.SystemClock.uptimeMillis()
            fun send(action: Int, x: Float) { android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, x, y, 0).let { view.dispatchTouchEvent(it); it.recycle() }; settle(16) }
            send(android.view.MotionEvent.ACTION_DOWN, from)
            for (i in 1..20) send(android.view.MotionEvent.ACTION_MOVE, from + (to - from) * i / 20)
            send(android.view.MotionEvent.ACTION_UP, to); settle(300)
        }
        fun x(part: Double) = left.left + pad + (width * part).toFloat()
        drag(x(0.0) - 8, x(0.25) - 8); drag(x(1.0) + 8, x(0.75) + 8); drag(x(0.5), x(0.6)); sheet("03h_klip_secildi")
        click(tx("Download clip", "Klibi indir"), view); settle(900)
        val d = Store.now.downloads.single { it.clip != null }; println("KLİP: ${d.clip} ${d.track.title}")
        assertEquals(t.seconds * 0.35, d.clip!!.from, 2.0); assertEquals(t.seconds * 0.5, d.clip!!.length, 2.0); assertEquals(Kind.VIDEO, d.kind)
        Store.update { s -> s.copy(downloads = s.downloads.filter { it.clip == null }) }
        Nav.download.value = null; settle(900)
    }

    private fun dragBands() {
        click("EQ"); sheet("04b_ekolayzer_kapali") // Positions are known only after drawing.
        val view = ShadowDialog.getLatestDialog().window!!.decorView
        val root = find(view) as androidx.compose.ui.node.RootForTest
        fun band(n: androidx.compose.ui.semantics.SemanticsNode, name: String): androidx.compose.ui.semantics.SemanticsNode? =
            if (n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)?.contains(name) == true) n else n.children.firstNotNullOfOrNull { band(it, name) }
        fun drag(name: String, by: Float) {
            val at = band(root.semanticsOwner.rootSemanticsNode, name)!!.boundsInWindow.center
            val down = android.os.SystemClock.uptimeMillis()
            fun send(action: Int, y: Float) { android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, at.x, y, 0).let { view.dispatchTouchEvent(it); it.recycle() }; settle(16) }
            send(android.view.MotionEvent.ACTION_DOWN, at.y)
            for (i in 1..20) send(android.view.MotionEvent.ACTION_MOVE, at.y + by * i / 20)
            send(android.view.MotionEvent.ACTION_UP, at.y + by); settle(600)
        }
        drag("1000 Hz", -120f); drag("62 Hz", 160f)
        val eq = Store.now.settings.eq
        println("SÜRÜKLEME: $eq")
        assertTrue(eq.on && eq.gains[5] in 4f..9f && eq.gains[1] in -12f..-6f && eq.custom == eq.gains)
        assertTrue(ShadowDialog.getLatestDialog().isShowing)
        ShadowDialog.getLatestDialog().let { d -> d.onBackPressed(); settle(900) }
    }

    /** The app is closed and opened again on a screen of another size: the buttons must fit and the menu must open again. */
    private fun reopen(tag: String, screen: String) {
        activity.finish(); settle(500)
        org.robolectric.RuntimeEnvironment.setQualifiers(screen)
        activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        Nav.playerOpen.value = true
        shot("40_calar_$tag"); equalizer("41_ekolayzer_$tag") { it.copy(on = true, gains = EQ_PRESETS[1].second) }
        Store.settings { it.copy(eq = Eq()) }; Nav.playerOpen.value = false
    }

    /** Touches the button through the accessibility tree. */
    private fun click(text: String, inside: android.view.View = activity.window.decorView) {
        val root = find(inside) as androidx.compose.ui.node.RootForTest
        fun walk(n: androidx.compose.ui.semantics.SemanticsNode): androidx.compose.ui.semantics.SemanticsNode? {
            val label = n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.joinToString("") { it.text } ?: n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)?.joinToString("")
            if (label?.trim()?.startsWith(text) == true && n.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick) != null) return n
            return n.children.firstNotNullOfOrNull(::walk)
        }
        walk(root.semanticsOwner.rootSemanticsNode)!!.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!.invoke()
    }

    private fun find(v: android.view.View): android.view.View? =
        if (v is androidx.compose.ui.node.RootForTest) v else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }

    private fun queueSheet() {
        settle(200); click(tx("Queue (", "Sıra (")); sheet("10b_sira")
        org.robolectric.shadows.ShadowDialog.getLatestDialog().let { d -> d.onBackPressed(); settle(900) }
    }
}
