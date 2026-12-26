package com.tkplay.mobile.engine

import com.tkplay.mobile.data.tx
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.ContextCompat
import com.tkplay.mobile.data.Aspect
import com.tkplay.mobile.data.DlOptions
import com.tkplay.mobile.data.DlStatus
import com.tkplay.mobile.data.Download
import com.tkplay.mobile.data.Fit
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Media
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/** The download queue. The state is in [Store], the running jobs are here; [DownloadService] keeps the app alive. */
object Downloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<String, Job>()
    private lateinit var app: Context

    /** Short notices for the user. */
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    fun init(context: Context) { app = context.applicationContext }

    /** Tracks that aren't downloaded or in the queue yet. */
    fun missing(tracks: List<Track>, kind: Kind): List<Track> {
        val shelf = Store.shelf
        val queued = Store.now.downloads.filter { it.kind == kind }.map { it.track.key }.toSet()
        return tracks.filter { it.webUrl != null }.distinctBy { it.key }.filter { it.key !in queued && shelf.find(it, kind) == null }
    }

    fun add(tracks: List<Track>, kind: Kind, options: DlOptions = Store.now.settings.download) {
        val fresh = missing(tracks, kind)
        if (fresh.isEmpty()) {
            messages.tryEmit(if (tracks.size > 1) tx("Everything is already downloaded or in the queue", "Hepsi zaten indirilmiş ya da sırada") else tx("Already downloaded or in the queue", "Zaten indirilmiş ya da sırada"))
            return
        }
        Store.update { d -> d.copy(downloads = d.downloads + fresh.map { Download(UUID.randomUUID().toString(), it, kind, options) }) }
        val skipped = tracks.size - fresh.size
        messages.tryEmit(
            when {
                fresh.size == 1 && skipped == 0 -> tx("Download started", "İndirme başladı")
                skipped > 0 -> tx("${fresh.size} tracks in the queue, $skipped already here", "${fresh.size} parça sırada, $skipped tanesi zaten var")
                else -> tx("${fresh.size} tracks added to the download queue", "${fresh.size} parça indirme sırasına alındı")
            }
        )
        pump()
    }

    fun pause(id: String) {
        set(id) { it.copy(status = DlStatus.PAUSED, detail = tx("Paused", "Duraklatıldı")) }
        stop(id)
        pump()
    }

    fun pauseAll() = active.filter { it.status != DlStatus.SAVING }.forEach { d ->
        set(d.id) { it.copy(status = DlStatus.PAUSED, detail = tx("Paused", "Duraklatıldı")) }
        stop(d.id)
    }

    fun resume(id: String) {
        set(id) { it.copy(status = DlStatus.QUEUED, detail = "") }
        pump()
    }

    fun resumeAll() {
        Store.update { d ->
            d.copy(downloads = d.downloads.map {
                if (it.status == DlStatus.PAUSED || it.status == DlStatus.FAILED) it.copy(status = DlStatus.QUEUED, detail = "") else it
            })
        }
        pump()
    }

    fun remove(id: String) {
        Store.update { d -> d.copy(downloads = d.downloads.filterNot { it.id == id }) }
        stop(id)
        scope.launch { folder(id).deleteRecursively() }
        pump()
    }

    val active get() = Store.now.downloads.filter { it.status in listOf(DlStatus.QUEUED, DlStatus.RUNNING, DlStatus.SAVING) }

    private fun stop(id: String) = synchronized(jobs) { jobs.remove(id)?.cancel() }

    private fun set(id: String, change: (Download) -> Download) =
        Store.update { d -> d.copy(downloads = d.downloads.map { if (it.id == id) change(it) else it }) }

    private fun folder(id: String) = File(app.cacheDir, "indirme/$id")

    fun pump() {
        if (Store.now.settings.wifiOnly && !onWifi()) {
            Store.update { d ->
                d.copy(downloads = d.downloads.map {
                    if (it.status == DlStatus.QUEUED) it.copy(status = DlStatus.PAUSED, detail = tx("Waiting for Wi-Fi", "Wi-Fi bekleniyor")) else it
                })
            }
            return
        }
        synchronized(jobs) {
            jobs.values.removeAll { !it.isActive }
            for (next in Store.now.downloads) {
                if (jobs.size >= Store.now.settings.parallel) break
                if (next.status != DlStatus.QUEUED || next.id in jobs) continue
                set(next.id) { it.copy(status = DlStatus.RUNNING, detail = tx("Getting ready", "Hazırlanıyor")) }
                jobs[next.id] = scope.launch {
                    work(next)
                    synchronized(jobs) { jobs.remove(next.id) }
                    pump()
                }
            }
        }
        if (active.isNotEmpty()) runCatching {
            ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        }
    }

    // A late progress line of a paused job can't turn its state back to "downloading".
    private fun live(id: String, change: (Download) -> Download) =
        set(id) { if (it.status == DlStatus.RUNNING || it.status == DlStatus.SAVING) change(it) else it }

    private suspend fun work(d: Download) {
        for (attempt in 0..Store.now.settings.retries) {
            try {
                return fetch(d)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = friendly(e, tx("Couldn't download. Try again.", "İndirilemedi. Yeniden dene."))
                // Only temporary problems are retried by themselves.
                if (attempt == Store.now.settings.retries || !(text.startsWith(tx("No internet", "İnternete")) || text.startsWith(tx("YouTube turned", "YouTube şu an"))))
                    return live(d.id) { it.copy(status = DlStatus.FAILED, detail = text) }
                live(d.id) { it.copy(detail = tx("Trying again (${attempt + 1})", "Yeniden deneniyor (${attempt + 1})")) }
                delay(4000L * (attempt + 1))
            }
        }
    }

    /** While YouTube refuses searches the rest of the queue would be refused too, so it waits instead of failing song by song. */
    private suspend fun onYouTube(d: Download): Track? {
        repeat(30) {
            try {
                return Catalog.song(d.track.webUrl!!)
            } catch (_: Limited) {
                live(d.id) { it.copy(detail = tx("YouTube is limiting searches. Trying again in 2 minutes", "YouTube aramaları sınırlıyor. 2 dakika sonra yeniden denenecek")) }
                delay(Catalog.LIMIT_PAUSE_MS)
            }
        }
        return Catalog.song(d.track.webUrl!!)
    }

    private suspend fun fetch(asked: Download) {
        // A Spotify-like link: the sound comes from the song's YouTube version.
        val song = onYouTube(asked)
        val d = if (song == null) asked else asked.copy(track = asked.track.copy(title = song.title, artist = song.artist, seconds = song.seconds))
        val dir = folder(d.id).apply { mkdirs() }
        Engine.run(song?.webUrl ?: d.track.webUrl!!, options(d, dir), processId = d.id) { percent, eta, line ->
            val converting = listOf("[ExtractAudio]", "[Merger]", "[EmbedThumbnail]", "[Metadata]", "[EmbedSubtitle]").any(line::startsWith)
            live(d.id) {
                when {
                    converting -> it.copy(progress = 1f, detail = tx("Converting", "Dönüştürülüyor"))
                    percent > 0 -> it.copy(
                        progress = (percent / 100f).coerceIn(0f, 1f),
                        detail = if (eta > 0) tx("${eta / 60}:${"%02d".format(eta % 60)} left", "${eta / 60}:${"%02d".format(eta % 60)} kaldı") else tx("Downloading", "İndiriliyor"),
                    )
                    else -> it
                }
            }
        }
        var file = dir.listFiles()?.filter { it.isFile && it.extension.lowercase() in setOf("mp3", "m4a", "opus", "flac", "wav", "mp4", "mkv", "webm") }
            ?.maxByOrNull { it.length() } ?: error(tx("The downloaded file wasn't found.", "İnen dosya bulunamadı."))
        val seconds = d.track.seconds.takeIf { it > 0 } ?: lengthOf(file)
        if (d.kind == Kind.VIDEO && d.options.aspect != Aspect.ORIGINAL) {
            live(d.id) { it.copy(progress = 0f, detail = tx("Changing the aspect ratio", "Görüntü oranı ayarlanıyor")) }
            file = reshape(file, d.options) { at -> if (seconds > 0) live(d.id) { it.copy(progress = (at / seconds).toFloat().coerceIn(0f, 1f), detail = tx("Changing the aspect ratio", "Görüntü oranı ayarlanıyor")) } }
        }
        live(d.id) { it.copy(status = DlStatus.SAVING, progress = 1f, detail = tx("Saving", "Kaydediliyor")) }
        val uri = Media.publish(app, file, d.kind, d.track.title, d.track.artist, d.options.folder).toString()
        if (d.kind == Kind.AUDIO && d.options.subtitles) saveWords(d.track.copy(seconds = seconds), dir, file.nameWithoutExtension)
        Store.addToLibrary(
            d.track.copy(
                id = uri, localUri = uri, thumb = null, kind = d.kind, addedAt = System.currentTimeMillis(), seconds = seconds, folder = d.options.folder,
                label = file.extension.uppercase() + if (d.kind == Kind.VIDEO) " · ${d.options.videoHeight}p" else "",
            )
        )
        Store.update { s -> s.copy(downloads = s.downloads.filterNot { it.id == d.id }) }
        dir.deleteRecursively()
        messages.tryEmit(tx("Downloaded: ${d.track.title}", "İndirildi: ${d.track.title}"))
    }

    private fun lengthOf(file: File): Long = runCatching {
        MediaMetadataRetriever().use { it.setDataSource(file.path); it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() / 1000 }
    }.getOrDefault(0)

    /** A lyrics file next to the song: the site's subtitles if it has any, otherwise the lyrics archive. The download is fine without it. */
    private suspend fun saveWords(t: Track, dir: File, name: String) {
        try {
            val cues = dir.listFiles()?.filter { it.extension == "srt" }?.minByOrNull { f -> listOf(".tr", ".en", ".ja").indexOfFirst { it in f.name }.let { if (it < 0) 9 else it } }
                ?.let { Captions.parse(it.readText()) }.orEmpty()
            if (cues.isNotEmpty()) {
                Media.saveText(app, "$name.srt", Captions.srt(cues))
                Media.saveText(app, "$name.lrc", Captions.lrc(cues))
            } else LyricsApi.find(t.title, t.artist, t.seconds)?.takeIf { it.synced }?.let { Media.saveText(app, "$name.lrc", Captions.lrc(it.lines)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("TKPlay", tx("Couldn't save the lyrics file", "Söz dosyası kaydedilemedi"), e)
        }
    }

    internal fun shape(o: DlOptions): String {
        fun even(n: Int) = n / 2 * 2
        val h = o.videoHeight.coerceIn(240, 2160)
        val (tw, th) = when (o.aspect) {
            Aspect.TALL -> if (h >= 1080) 1080 to 1920 else if (h >= 720) 720 to 1280 else 480 to 854
            Aspect.CUSTOM -> even(o.customWidth.coerceIn(128, 3840)) to even(o.customHeight.coerceIn(128, 3840))
            else -> even(h * o.aspect.w / o.aspect.h) to even(h)
        }
        return when (o.fit) {
            Fit.PAD -> "scale=$tw:$th:force_original_aspect_ratio=decrease,pad=$tw:$th:(ow-iw)/2:(oh-ih)/2:black,setsar=1"
            Fit.STRETCH -> "scale=$tw:$th,setsar=1"
            Fit.CROP -> "scale=$tw:$th:force_original_aspect_ratio=increase,crop=$tw:$th,setsar=1"
        }
    }

    private suspend fun reshape(input: File, o: DlOptions, onTime: (Double) -> Unit): File {
        val out = File(input.parentFile, "oran/${input.nameWithoutExtension}.${input.extension}").apply { parentFile!!.mkdirs() }
        val codec = if (input.extension == "webm") listOf("-c:v", "libvpx-vp9", "-deadline", "realtime", "-cpu-used", "8", "-row-mt", "1", "-b:v", "0", "-crf", "32")
        else listOf("-c:v", "libx264", "-preset", "veryfast", "-crf", "20")
        Ffmpeg.run(
            listOf("-i", input.path, "-map", "0:v:0", "-map", "0:a?", "-map", "0:s?", "-vf", shape(o)) + codec +
                listOf("-pix_fmt", "yuv420p", "-c:a", "copy", "-c:s", "copy", out.path), onTime,
        )
        input.delete()
        return out
    }

    internal fun options(d: Download, dir: File): List<String> = buildList {
        val o = d.options
        // A caught stream's name says nothing (master.m3u8); the page's title is used.
        val name = if (d.track.referer == null) "%(title).120B" else d.track.title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").trim().take(80).ifEmpty { "video" }.replace("%", "%%")
        addAll(listOf("--no-playlist", "--no-warnings", "--newline", "--continue", "--retries", "5", "--fragment-retries", "10"))
        addAll(listOf("--no-mtime", "-o", "${dir.path.replace("%", "%%")}/$name.%(ext)s"))
        if (o.tags) add("--embed-metadata")
        d.track.referer?.let { addAll(listOf("--referer", it)) }
        Store.now.settings.speedLimit.takeIf { it > 0 }?.let { addAll(listOf("--limit-rate", "${it}K")) }
        if (o.subtitles) addAll(listOf("--write-subs", "--write-auto-subs", "--sub-langs", tx("en,tr,ja", "tr,en,ja"), "--convert-subs", "srt"))
        if (d.kind == Kind.AUDIO) {
            addAll(listOf("-f", if (o.audioFormat == "opus") "ba[acodec=opus]/ba/b" else "ba[ext=m4a]/ba/b", "-x", "--audio-format", o.audioFormat))
            if (o.audioFormat in listOf("mp3", "m4a", "opus")) addAll(listOf("--audio-quality", "${o.audioBitrate}K"))
            // A WAV file can't carry a cover.
            if (o.cover && o.audioFormat != "wav") addAll(
                listOf(
                    "--embed-thumbnail", "--convert-thumbnails", "jpg",
                    // The cover should be square: the middle of the video's thumbnail is used.
                    "--ppa", "ThumbnailsConvertor+ffmpeg_o:-c:v mjpeg -vf crop=\"'min(iw,ih)':'min(iw,ih)'\"",
                )
            )
        } else {
            val h = o.videoHeight
            addAll(
                when (o.container) {
                    "webm" -> listOf("-f", "bv*[height<=$h][ext=webm]+ba[ext=webm]/b[height<=$h][ext=webm]/bv*[height<=$h]+ba/b[height<=$h]/b", "--merge-output-format", "webm/mkv")
                    "mkv" -> listOf("-f", "bv*[height<=$h]+ba/b[height<=$h]/b", "--merge-output-format", "mkv", "--remux-video", "mkv")
                    else -> {
                        // There is no H.264 above 1080p; another codec is allowed at that quality.
                        val above = if (h > 1080) "bv*[height<=$h][height>1080]+ba[ext=m4a]/" else ""
                        listOf("-f", "${above}bv*[height<=$h][vcodec^=avc]+ba[ext=m4a]/bv*[height<=$h]+ba/b[height<=$h]/b", "--merge-output-format", "mp4")
                    }
                }
            )
            if (o.subtitles) add("--embed-subs")
        }
    }

    internal fun onWifi(): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}
