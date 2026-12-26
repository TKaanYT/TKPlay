package com.tkplay.mobile.engine

import com.tkplay.mobile.data.tx
import android.content.Context
import android.util.Log
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.json
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

val http: OkHttpClient by lazy {
    OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
}

/** Only messages we wrote ourselves are shown to the user; technical errors become [fallback]. */
fun friendly(e: Throwable, fallback: String): String = when {
    e is IllegalStateException && e.message != null -> e.message!!
    generateSequence(e) { it.cause }.any { "ENOSPC" in it.message.orEmpty() } -> tx("The phone is out of space.", "Telefonda yer kalmadı.")
    e is java.io.IOException -> tx("No internet. Check your connection.", "İnternete ulaşılamadı. Bağlantını kontrol et.")
    else -> fallback
}

/** One playable sound/video address. */
data class Stream(val url: String, val headers: Map<String, String>, val formatId: String, val hls: Boolean)

data class Resolved(val track: Track, val audio: Stream?, val videos: Map<Int, Video>) {
    /** [muxed]: the sound is in the same stream. */
    data class Video(val stream: Stream, val muxed: Boolean)
}

/** The yt-dlp engine: resolving links, reading lists and updating (like the desktop's engine.rs). */
object Engine {
    private const val TAG = "TKPlay"
    /** The version of res/raw/ytdlp (it replaces the 2025 version inside the library). */
    private const val PACKED = "2026.12.06"
    private const val LINK_LIFE_MS = 60 * 60 * 1000L
    private const val UPDATE_EVERY_MS = 3 * 24 * 60 * 60 * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var app: Context
    private lateinit var ready: Deferred<Unit>
    private val cache = ConcurrentHashMap<String, Pair<Long, Resolved>>()
    private val gates = ConcurrentHashMap<String, Mutex>()
    private val running = MutableStateFlow(0)

    val version = MutableStateFlow("")
    val updating = MutableStateFlow(false)

    fun init(context: Context) {
        app = context.applicationContext
        ready = scope.async {
            try {
                YoutubeDL.init(app)
                FFmpeg.getInstance().init(app)
            } catch (e: Exception) {
                Log.e(TAG, tx("Couldn't open the engine", "Motor açılamadı"), e)
                throw IllegalStateException(tx("Couldn't start the download engine. Free some space on the phone and restart the app.", "İndirme motoru başlatılamadı. Telefonda yer aç ve uygulamayı yeniden başlat."), e)
            }
            version.value = YoutubeDL.version(app) ?: PACKED
        }
        scope.launch {
            // YouTube's rules change often: the engine updates itself every few days.
            if (System.currentTimeMillis() - Store.now.engineCheckedAt > UPDATE_EVERY_MS) runCatching { this@Engine.update() }
        }
    }

    suspend fun update(): Boolean = withContext(Dispatchers.IO) {
        ready.await()
        // The engine file isn't replaced while something is using it.
        running.first { it == 0 }
        updating.value = true
        try {
            val status = YoutubeDL.updateYoutubeDL(app, YoutubeDL.UpdateChannel._STABLE)
            version.value = YoutubeDL.version(app) ?: PACKED
            Store.update { it.copy(engineCheckedAt = System.currentTimeMillis()) }
            cache.clear()
            status == YoutubeDL.UpdateStatus.DONE
        } catch (e: Exception) {
            Log.w(TAG, tx("Couldn't update the engine", "Motor güncellenemedi"), e)
            throw IllegalStateException(tx("Couldn't update the engine. Check your internet connection.", "Motor güncellenemedi. İnternet bağlantını kontrol et."), e)
        } finally {
            updating.value = false
        }
    }

    suspend fun awaitReady() = ready.await()

    /** Runs yt-dlp. If the coroutine is cancelled, the process is killed too. */
    suspend fun run(
        url: String,
        options: List<String>,
        processId: String = UUID.randomUUID().toString(),
        onProgress: ((Float, Long, String) -> Unit)? = null,
    ): String {
        require(url.startsWith("http://") || url.startsWith("https://")) { tx("The link must start with http:// or https://.", "Bağlantı http:// veya https:// ile başlamalı.") }
        ready.await()
        withTimeoutOrNull(20_000) { updating.first { !it } }
        val login = if (Store.now.settings.useBrowserLogin) Cookies.export(app, url) else null
        val request = YoutubeDLRequest(url).apply {
            addOption("--cache-dir", File(app.filesDir, "ytcache").path)
            if (login != null) addOption("--cookies", login.path)
            addCommands(options)
        }
        val job = scope.async {
            running.update { it + 1 }
            try {
                YoutubeDL.execute(request, processId, false, onProgress).out
            } catch (e: YoutubeDLException) {
                throw IllegalStateException(humanize(e.message.orEmpty()), e)
            } finally {
                running.update { it - 1 }
            }
        }
        try {
            return job.await()
        } finally {
            if (!job.isCompleted) YoutubeDL.destroyProcessById(processId)
            login?.delete()
        }
    }

    private suspend fun dump(url: String, options: List<String>): JsonObject {
        val out = run(url, listOf("--dump-single-json", "--no-warnings", "--skip-download", "--socket-timeout", "15") + options)
        val start = out.indexOf('{')
        check(start >= 0) { tx("Couldn't read the link's info.", "Bağlantı bilgisi okunamadı.") }
        return json.parseToJsonElement(out.substring(start)).jsonObject
    }

    /** Resolves the link. Simultaneous requests for the same track run as one job. */
    suspend fun resolve(url: String, referer: String? = null): Resolved {
        cached(url)?.let { return it }
        return gates.getOrPut(url) { Mutex() }.withLock {
            cached(url)?.let { return@withLock it }
            Catalog.song(url)?.let { song -> return@withLock resolve(song.webUrl!!).copy(track = song).also { cache[url] = System.currentTimeMillis() to it } }
            val single = listOf("--no-playlist") + referer?.let { listOf("--referer", it) }.orEmpty()
            // On YouTube the fast client goes first; if its address gives nothing after the first 1 MB (403), the full way is tried.
            val quick = if (YouTube.videoId(url) == null) null else runCatching {
                parse(url, dump(url, single + listOf("--extractor-args", "youtube:player_client=visionos;skip=translated_subs,hls")))
                    .takeIf { it.audio != null && playsPastFirstChunk(it.audio) }
            }.onFailure { Log.i(TAG, tx("The fast way failed: ${it.message}", "Hızlı yol olmadı: ${it.message}")) }.getOrNull()
            val result = quick ?: parse(url, dump(url, single + listOf("--extractor-args", "youtube:skip=translated_subs")))
            check(result.audio != null || result.videos.isNotEmpty()) { tx("There is no playable sound or video at this link.", "Bu bağlantıda çalınabilir ses ya da video yok.") }
            cache[url] = System.currentTimeMillis() to result
            result
        }.also { gates.remove(url) }
    }

    fun forget(url: String) { cache.remove(url)?.second?.track?.webUrl?.let(cache::remove) }

    fun prefetch(url: String) { scope.launch { runCatching { resolve(url) } } }

    private fun cached(url: String) =
        cache[url]?.takeIf { System.currentTimeMillis() - it.first < LINK_LIFE_MS }?.second

    /** The tracks if the link is a list, otherwise null. */
    suspend fun playlist(url: String): Found? {
        Catalog.open(url)?.let { return it }
        val d = dump(url, listOf("--flat-playlist", "--yes-playlist"))
        val entries = d["entries"] as? JsonArray ?: return null
        val tracks = entries.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val link = o.str("webpage_url") ?: o.str("url") ?: return@mapNotNull null
            if (!link.startsWith("http")) return@mapNotNull null
            Track(
                id = "web:$link", title = o.str("title") ?: tx("Untitled", "İsimsiz"),
                artist = o.str("channel") ?: o.str("uploader") ?: "",
                seconds = o.num("duration")?.toLong() ?: 0, webUrl = link,
                thumb = YouTube.videoId(link)?.let(YouTube::thumb) ?: o.str("thumbnail"),
            )
        }
        return if (tracks.isEmpty()) null else Found(d.str("title") ?: tx("Playlist", "Liste"), tracks)
    }

    private suspend fun playsPastFirstChunk(s: Stream): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(s.url).header("Range", "bytes=1048576-1048576")
            s.headers.forEach { (k, v) -> req.header(k, v) }
            http.newCall(req.build()).execute().use { it.code != 403 }
        }.getOrDefault(false)
    }

    internal fun parse(url: String, d: JsonObject): Resolved {
        val formats = (d["formats"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: listOf(d)
        fun JsonObject.has(k: String) = str(k).let { it != null && it != "none" }
        fun JsonObject.isHls() = str("protocol")?.contains("m3u8") == true
        fun JsonObject.usable() = str("url") != null && str("ext") != "mhtml" && str("protocol")?.contains("dash") != true
        fun JsonObject.stream() = Stream(
            str("url")!!,
            (get("http_headers") as? JsonObject)?.mapValues { (it.value as? JsonPrimitive)?.contentOrNull.orEmpty() }.orEmpty(),
            str("format_id") ?: "0", isHls(),
        )

        val usable = formats.filter { it.usable() }
        val audioOnly = usable.filter { !it.has("vcodec") && it.has("acodec") }
            .maxByOrNull { f ->
                (f.num("abr") ?: f.num("tbr") ?: 0.0) +
                    (if (f.str("ext") == "m4a") 100 else 0) - (if (f.isHls()) 300 else 0) -
                    (if (f.str("format_id")?.contains("drc") == true) 50 else 0)
            }
        val videos = usable.filter { it.has("vcodec") && (it.has("acodec") || audioOnly != null) && (it.num("height") ?: 0.0) >= 144 }
            .groupBy { it.num("height")!!.toInt() }
            .mapValues { (_, list) ->
                // H.264, which phones decode in hardware, goes first; a combined sound+video stream opens faster.
                val best = list.maxBy { f ->
                    (if (f.str("vcodec")!!.startsWith("avc")) 40 else 0) + (if (f.has("acodec")) 30 else 0) +
                        (if (f.str("ext") == "mp4") 10 else 0) - (if (f.isHls()) 60 else 0)
                }
                Resolved.Video(best.stream(), best.has("acodec"))
            }
        val muxedAudio = usable.filter { it.has("acodec") || !it.has("vcodec") }.minByOrNull { it.num("height") ?: 9999.0 }
        val link = d.str("webpage_url") ?: url
        val track = Track(
            id = "web:$url", title = d.str("track") ?: d.str("title") ?: tx("Untitled", "İsimsiz"),
            artist = d.str("artist") ?: d.str("channel") ?: d.str("uploader") ?: "",
            seconds = d.num("duration")?.toLong() ?: 0, webUrl = url,
            thumb = YouTube.videoId(link)?.let(YouTube::thumb) ?: d.str("thumbnail"),
        )
        return Resolved(track, (audioOnly ?: muxedAudio)?.stream(), videos)
    }

    private fun humanize(raw: String): String {
        val m = raw.lowercase()
        return when {
            "sign in to confirm your age" in m || "age-restricted" in m -> tx("This video is age-restricted. Sign in in the browser, then turn on \"Use the browser sign-in\" in Settings.", "Bu video yaş sınırlı. Tarayıcıda oturum açıp Ayarlar'dan \"Tarayıcı oturumunu kullan\"ı aç.")
            "not a bot" in m || "http error 429" in m -> tx("YouTube turned the request down for now. Try again in a few minutes.", "YouTube şu an isteği geri çevirdi. Birkaç dakika sonra tekrar dene.")
            "private video" in m -> tx("This video is private.", "Bu video gizli.")
            "video unavailable" in m || "has been removed" in m -> tx("This video is gone or isn't available in your country.", "Bu video artık yok ya da ülkende kapalı.")
            "drm" in m -> tx("This content is protected (DRM) and can't be played or downloaded.", "Bu içerik korumalı (DRM), çalınamaz ve indirilemez.")
            "unsupported url" in m -> tx("This link isn't supported.", "Bu bağlantı desteklenmiyor.")
            "requested format is not available" in m -> tx("This video doesn't have the chosen quality.", "Seçilen kalite bu videoda yok.")
            "no space left" in m -> tx("The phone is out of space.", "Telefonda yer kalmadı.")
            "unable to resolve host" in m || "failed to resolve" in m || "network is unreachable" in m || "timed out" in m ->
                tx("No internet. Check your connection.", "İnternete ulaşılamadı. Bağlantını kontrol et.")
            else -> raw.lineSequence().firstOrNull { it.startsWith("ERROR") }?.removePrefix("ERROR:")?.trim()?.take(220)
                ?: tx("Couldn't finish.", "İşlem tamamlanamadı.")
        }
    }
}

internal fun JsonObject.str(k: String) = (get(k) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
internal fun JsonObject.num(k: String) = (get(k) as? JsonPrimitive)?.doubleOrNull
