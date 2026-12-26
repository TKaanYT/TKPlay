package com.tkplay.mobile.browser

import com.tkplay.mobile.data.tx
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.tkplay.mobile.R
import com.tkplay.mobile.data.Bookmark
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.UserScript
import com.tkplay.mobile.data.youTubeId
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.YouTube
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/** A sound/video stream the page loaded. */
data class Found(val url: String, val type: String, val audio: Boolean)

/** An ordinary file the site wants to download; it is downloaded once the user agrees. */
data class SiteFile(val url: String, val name: String, val size: Long, val mime: String?, val agent: String?, val cookie: String?, val referer: String)

class WebTab(val secret: Boolean = false, url: String = "", title: String = "") {
    val id: String = UUID.randomUUID().toString()

    /** Empty: the tab is on the start page. */
    var url by mutableStateOf(url)
    var title by mutableStateOf(title)
    var progress by mutableIntStateOf(100)
    var icon by mutableStateOf<Bitmap?>(null)
    var error by mutableStateOf<String?>(null)
    var canForward by mutableStateOf(false)
    var blocked by mutableIntStateOf(0)
    val found = mutableStateListOf<Found>()
    internal var view: WebView? = null

    val name get() = title.ifBlank { Uri.parse(url).host.orEmpty() }.ifBlank { tx("New tab", "Yeni sekme") }

    /** The page itself: yt-dlp finds the video from the link. */
    fun page(kind: Kind = Kind.AUDIO) = Track(
        "web:$url", cleanTitle(title).ifBlank { Uri.parse(url).host.orEmpty() }, webUrl = url, kind = kind, thumb = youTubeId(url)?.let(YouTube::thumb),
    )

    fun stream(f: Found) = Track("web:${f.url}", cleanTitle(title).ifBlank { "Video" }, webUrl = f.url, kind = if (f.audio) Kind.AUDIO else Kind.VIDEO, referer = url)

    private fun cleanTitle(t: String) = t.replace(Regex("^\\(\\d+\\)\\s*"), "").replace(Regex("\\s*[-|·]\\s*(YouTube( Music)?|TikTok|Instagram|SoundCloud|Vimeo|Dailymotion|Facebook)\\s*$"), "").trim()
}

/** The built-in browser: tabs, ad blocking, catching media (the desktop's browser.rs and extensions.rs). */
object Browser {
    val ENGINES = linkedMapOf(
        "google" to ("Google" to "https://www.google.com/search?q="), "duckduckgo" to ("DuckDuckGo" to "https://duckduckgo.com/?q="),
        "youtube" to ("YouTube" to "https://m.youtube.com/results?search_query="), "bing" to ("Bing" to "https://www.bing.com/search?q="),
    )
    private const val SECRET = "gizli"
    /** Pages kept in memory at the same time; an older one loads again when it is chosen. */
    private const val LIVE = 5

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private lateinit var ads: Set<String>
    private var context: MutableContextWrapper? = null
    private val live = ArrayDeque<WebTab>()

    val tabs = mutableStateListOf<WebTab>()
    var current by mutableStateOf(WebTab())
        private set
    var file by mutableStateOf<SiteFile?>(null)

    /** The video a site made full screen. */
    var full by mutableStateOf<View?>(null)
        private set
    private var leaveFull: WebChromeClient.CustomViewCallback? = null

    /** The link that was long-pressed. */
    var pressed by mutableStateOf<String?>(null)
    var chooser: ((Intent, ValueCallback<Array<Uri>>) -> Unit)? = null

    val canHide get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    fun init(c: Context) {
        app = c.applicationContext
        ads = text(R.raw.ad_domains).lines().toSet()
        tabs.clear()
        tabs += Store.now.browser.openTabs.map { WebTab(url = it.url, title = it.name) }
        if (tabs.isEmpty()) tabs += WebTab()
        current = tabs.last()
    }

    private fun text(id: Int) = app.resources.openRawResource(id).bufferedReader().use { it.readText() }

    /** When the screen (Activity) changes, the pages move to the new one without closing. */
    fun attach(activity: Context) { context?.setBaseContext(activity) ?: run { context = MutableContextWrapper(activity) } }
    fun detach() { exitFull(); context?.setBaseContext(app); chooser = null }

    fun isSite(input: String) = ' ' !in input.trim() && Regex(
        "(?i)(localhost|(\\d{1,3}\\.){3}\\d{1,3}|([\\w-]+\\.)+(com|net|org|tv|io|co|app|me|gg|fm|be|dev|info|xyz|tr|de|uk|fr|jp|ru|nl|to|cc|gov|edu|site|online|store|blog|live|video|music))(:\\d+)?([/?#]\\S*)?"
    ).matches(input.trim())

    fun address(input: String): String {
        val q = input.trim()
        return when {
            q.startsWith("http://", true) || q.startsWith("https://", true) -> q
            isSite(q) -> "https://$q"
            else -> (ENGINES[Store.now.browser.engine] ?: ENGINES.values.first()).second + Uri.encode(q)
        }
    }

    fun open(input: String, newTab: Boolean = false, secret: Boolean = false) {
        if (newTab) add(WebTab(secret))
        val t = current
        t.url = address(input); t.error = null
        t.view?.loadUrl(t.url)
        save()
    }

    fun add(t: WebTab) { tabs += t; select(t) }

    fun select(t: WebTab) {
        exitFull()
        current = t
        main.post { t.view?.onResume(); tabs.forEach { if (it !== current) it.view?.let(::hush) } }
    }

    fun close(t: WebTab) {
        val at = tabs.indexOf(t)
        tabs.remove(t)
        drop(t)
        if (tabs.isEmpty()) tabs += WebTab()
        if (current === t) select(tabs[at.coerceIn(tabs.indices)])
        if (t.secret && tabs.none { it.secret }) forgetSecret()
        save()
    }

    fun home() {
        val t = current
        exitFull(); drop(t)
        t.url = ""; t.title = ""; t.icon = null; t.error = null; t.found.clear(); t.blocked = 0; t.progress = 100; t.canForward = false
        save()
    }

    /** Opens the start page when there is no page to go back to; false when already there. */
    fun back(): Boolean {
        val t = current
        when {
            full != null -> exitFull()
            t.url.isEmpty() -> return false
            t.view?.canGoBack() == true -> t.view?.goBack()
            else -> home()
        }
        return true
    }

    fun forward() { current.view?.goForward() }
    fun reload() { current.error = null; current.view?.reload() }

    /** A crashed page has no view; it is built again. */
    fun retry() { if (current.view != null) reload() else rulesChanged() }

    /** When the browser leaves the screen all pages stop: video, sound, animation and the timers of scripts. */
    fun show(on: Boolean) {
        if (on) { live.firstOrNull()?.view?.resumeTimers(); current.view?.onResume() }
        else { live.forEach { it.view?.let(::hush) }; live.firstOrNull()?.view?.pauseTimers() }
    }

    private fun hush(v: WebView) {
        v.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m) { m.pause() })", null)
        v.onPause()
    }

    /** Whether any page is open in memory. */
    val awake get() = live.isNotEmpty()

    /** When the app goes to sleep the pages leave memory; the tabs stay, and the chosen one loads again. */
    fun sleep() { if (live.isNotEmpty()) { live.toList().forEach(::drop); round++ } }

    fun exitFull() { if (full != null) { full = null; leaveFull?.onCustomViewHidden(); leaveFull = null } }

    private fun drop(t: WebTab) {
        live.remove(t)
        t.view?.run { stopLoading(); (parent as? ViewGroup)?.removeView(this); destroy() }
        t.view = null
    }

    private fun save() = Store.browser { b -> b.copy(openTabs = tabs.filter { !it.secret && it.url.isNotEmpty() }.takeLast(20).map { Bookmark(it.title, it.url) }) }

    /** When the last private tab closes, that profile's cookies and records are deleted. */
    private fun forgetSecret() = runCatching {
        ProfileStore.getInstance().getProfile(SECRET)?.run { cookieManager.removeAllCookies(null); webStorage.deleteAllData() }
    }

    fun clearData() {
        CookieManager.getInstance().removeAllCookies(null)
        android.webkit.WebStorage.getInstance().deleteAllData()
        current.view?.clearCache(true)
        Downloads.messages.tryEmit(tx("Browsing data cleared", "Tarama verileri silindi"))
    }

    /** When the shield or a script changes, open pages are built again with the new rules. */
    fun rulesChanged() { live.toList().forEach(::drop); current.error = null; round++ }
    var round by mutableIntStateOf(0)
        private set

    fun toggleBookmark() {
        val t = current
        Store.browser { b -> b.copy(bookmarks = if (b.bookmarks.any { it.url == t.url }) b.bookmarks.filterNot { it.url == t.url } else b.bookmarks + Bookmark(t.name, t.url)) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun view(t: WebTab): WebView {
        live.remove(t); live.addLast(t)
        while (live.size > LIVE) drop(live.first())
        t.view?.let { return it }
        val v = WebView(context ?: MutableContextWrapper(app).also { context = it })
        if (t.secret && canHide) WebViewCompat.setProfile(v, ProfileStore.getInstance().getOrCreateProfile(SECRET).name)
        v.settings.run {
            javaScriptEnabled = true
            domStorageEnabled = true
            setSupportMultipleWindows(true)
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            allowContentAccess = false
            // Sites should give the normal phone page instead of the embedded one.
            userAgentString = userAgentString.replace("; wv", "").replace(Regex("Version/\\S+ "), "")
        }
        scripts().let { s ->
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) s.forEach { WebViewCompat.addDocumentStartJavaScript(v, it, setOf("*")) }
        }
        v.webViewClient = Client(t)
        v.webChromeClient = Chrome(t)
        v.setDownloadListener { url, agent, disposition, mime, length ->
            if (!url.startsWith("http")) { Downloads.messages.tryEmit(tx("This file can only be opened inside the site", "Bu dosya yalnızca sitenin içinde açılabiliyor")); return@setDownloadListener }
            file = SiteFile(url, URLUtil.guessFileName(url, disposition, mime), length, mime, agent, cookies(t)?.getCookie(url), t.url)
        }
        v.setOnLongClickListener {
            val hit = v.hitTestResult
            val link = when (hit.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE -> hit.extra
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    v.requestFocusNodeHref(Handler(Looper.getMainLooper()) { m -> m.data.getString("url")?.let { pressed = it }; true }.obtainMessage()); null
                }
                else -> null
            }
            if (link != null) pressed = link
            link != null || hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        }
        // The process of a page that isn't visible is unimportant: when the phone needs memory it closes first.
        v.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, true)
        // Timers are shared by all pages; a page opened while the previous one was paused must run too.
        v.resumeTimers()
        t.view = v
        if (t.url.isNotEmpty()) v.loadUrl(t.url)
        return v
    }

    private fun cookies(t: WebTab): CookieManager? =
        if (t.secret && canHide) ProfileStore.getInstance().getProfile(SECRET)?.cookieManager else CookieManager.getInstance()

    fun save(f: SiteFile) {
        val request = DownloadManager.Request(Uri.parse(f.url)).setTitle(f.name).setMimeType(f.mime)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "TKPlay/${f.name}")
            .addRequestHeader("Referer", f.referer)
        f.agent?.let { request.addRequestHeader("User-Agent", it) }
        f.cookie?.let { request.addRequestHeader("Cookie", it) }
        val ok = runCatching { app.getSystemService(DownloadManager::class.java).enqueue(request) }.isSuccess
        Downloads.messages.tryEmit(if (ok) tx("Downloading: ${f.name}", "İndiriliyor: ${f.name}") else tx("Couldn't download the file", "Dosya indirilemedi"))
    }

    fun isAd(host: String): Boolean = generateSequence(host.lowercase()) { h -> h.substringAfter('.', "").ifEmpty { null } }.any { it in ads }

    /** The media type from the address; pieces of a stream are skipped. */
    fun media(url: Uri): Found? {
        val path = url.path.orEmpty().lowercase()
        val name = path.substringAfterLast('/')
        val ext = name.substringAfterLast('.', "")
        val type = when {
            ".m3u8" in path -> "HLS"
            ext == "mpd" -> "DASH"
            Regex("(^|[-_.])(init|seg|segment|frag|chunk)[-_.\\d]").containsMatchIn(name) -> return null
            ext in setOf("mp4", "webm", "mov", "m4v", "mkv", "mp3", "m4a", "ogg", "opus", "flac", "wav", "aac") -> ext.uppercase()
            else -> return null
        }
        return Found(url.toString(), type, ext in setOf("mp3", "m4a", "ogg", "opus", "flac", "wav", "aac"))
    }

    // --- Scripts added to pages

    private const val HELPERS = """
  function match(patterns) {
    var href = location.href, host = location.hostname.toLowerCase();
    var list = patterns.split(',').map(function(s) { return s.trim(); }).filter(Boolean);
    return !list.length || list.some(function(p) {
      if (p === '*' || p === '<all_urls>' || p === '*://*/*') return true;
      var body = p.replace(/[.+?^${'$'}{}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*');
      return new RegExp('^' + body + '$', 'i').test(href) || host.indexOf(p.replace(/\*/g, '').toLowerCase()) >= 0;
    });
  }
  function style(id, css) {
    function apply() {
      var target = document.head || document.documentElement;
      if (!target || document.getElementById(id)) return;
      var s = document.createElement('style'); s.id = id; s.textContent = css; target.appendChild(s);
    }
    if (document.head || document.documentElement) apply(); else document.addEventListener('DOMContentLoaded', apply);
  }
"""

    /** Each extension is its own script: a typing error in one doesn't stop the others. */
    fun wrap(s: UserScript): String {
        fun q(v: String) = JsonPrimitive(v).toString()
        return "(function() {\n$HELPERS\n  if (!match(${q(s.match)})) return;\n" +
            (if (s.css.isBlank()) "" else "  try { style(${q("tk-" + s.id)}, ${q(s.css)}); } catch (e) {}\n") +
            (if (s.js.isBlank()) "" else "  try {\n${s.js}\n  } catch (e) { console.warn('[TKPlay]', e); }\n") + "})();"
    }

    internal fun scripts(): List<String> {
        val b = Store.now.browser
        return buildList {
            if (b.shield) add(wrap(UserScript("shield", "Ciel Shield", js = text(R.raw.adshield_js), css = text(R.raw.adshield_css))))
            if (b.cleanWeb) add(wrap(UserScript("cleanweb", tx("Cookie cleaner", "Çerez temizleyici"), css = text(R.raw.cleanweb_css))))
            b.scripts.filter { it.enabled }.forEach { add(wrap(it)) }
        }
    }

    /** Reads the ==UserScript== header; .css content counts as a plain style. */
    fun readScript(code: String, fallback: String): UserScript {
        val header = code.lines().take(80).mapNotNull { Regex("^\\s*//\\s*@(\\w+)\\s+(.+)$").find(it)?.destructured?.let { (k, v) -> k to v.trim() } }
        val css = header.isEmpty() && Regex("[{][^}]*:[^}]*[}]").containsMatchIn(code) && !Regex("\\b(function|var|let|const|document|window)\\b").containsMatchIn(code)
        return UserScript(
            UUID.randomUUID().toString(), header.firstOrNull { it.first == "name" }?.second ?: fallback,
            header.filter { it.first == "match" || it.first == "include" }.joinToString(",") { it.second }.ifEmpty { "*" },
            js = if (css) "" else code, css = if (css) code else "",
        )
    }

    // --- WebView events

    private class Client(private val t: WebTab) : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url
            if (!request.isForMainFrame && Store.now.browser.shield && isAd(url.host.orEmpty())) {
                main.post { t.blocked++ }
                Store.browser { it.copy(blocked = it.blocked + 1) }
                return WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), "".byteInputStream())
            }
            media(url)?.let { f ->
                main.post { if (t.found.none { it.url == f.url }) { if (f.type == "HLS") t.found.add(0, f) else t.found.add(f); if (t.found.size > 15) t.found.removeAt(t.found.lastIndex) } }
            }
            return null
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            if (url.scheme == "http" || url.scheme == "https") return false
            // A link that tries to open an app: go to its web version if there is one.
            val web = if (url.scheme == "intent") runCatching { Intent.parseUri(url.toString(), Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url") }.getOrNull() else null
            if (web?.startsWith("http") == true) view.loadUrl(web)
            else if (request.hasGesture() && url.scheme in setOf("mailto", "tel", "market", "geo"))
                runCatching { app.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            t.url = url; t.error = null; t.icon = null; t.blocked = 0; t.found.clear()
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) scripts().forEach { view.evaluateJavascript(it, null) }
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            t.url = url; t.canForward = view.canGoForward()
            Browser.save()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) t.error = when (error.errorCode) {
                ERROR_HOST_LOOKUP -> tx("There is no site at this address, or your internet is off.", "Bu adreste bir site yok ya da internet bağlantın kapalı.")
                ERROR_CONNECT, ERROR_TIMEOUT, ERROR_IO -> tx("Couldn't reach the site. Check your connection.", "Siteye ulaşılamadı. Bağlantını kontrol et.")
                else -> tx("Couldn't open the page (${error.description}).", "Sayfa açılamadı (${error.description}).")
            }
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            if (error.url == t.url) t.error = tx("This site's security certificate isn't valid; the connection was closed.", "Bu sitenin güvenlik sertifikası geçersiz; bağlantı kesildi.")
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            drop(t)
            // A page closed to free memory isn't an error; it loads again when it comes to the screen.
            if (detail.didCrash()) t.error = tx("The page closed unexpectedly.", "Sayfa beklenmedik şekilde kapandı.") else round++
            return true
        }
    }

    private class Chrome(private val t: WebTab) : WebChromeClient() {
        override fun onProgressChanged(view: WebView, value: Int) { t.progress = value }
        override fun onReceivedTitle(view: WebView, title: String?) { t.title = title.orEmpty(); Browser.save() }
        override fun onReceivedIcon(view: WebView, icon: Bitmap?) { t.icon = icon }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, result: Message): Boolean {
            // Windows that open without a touch are ads.
            if (!isUserGesture) { t.blocked++; return false }
            val fresh = WebTab(t.secret)
            (result.obj as WebView.WebViewTransport).webView = Browser.view(fresh)
            result.sendToTarget()
            add(fresh)
            return true
        }

        override fun onCloseWindow(window: WebView) { tabs.firstOrNull { it.view === window }?.let(::close) }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) { exitFull(); full = view; leaveFull = callback }
        override fun onHideCustomView() { full = null; leaveFull = null }

        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            val open = chooser ?: return false
            open(params.createIntent(), callback)
            return true
        }
    }
}
