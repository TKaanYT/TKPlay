package com.tkplay.mobile.engine

import com.tkplay.mobile.data.Clip
import com.tkplay.mobile.data.Download
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Media
import com.tkplay.mobile.data.Aspect
import com.tkplay.mobile.data.tx
import com.tkplay.mobile.ui.ConvertUi
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.Locale

/** Downloads only the chosen part of a video: FFmpeg reads just that part from the site and encodes it, so the cut is exact. */
object Clips {
    private fun seconds(t: Double) = String.format(Locale.US, "%.1f", t)

    suspend fun make(d: Download, clip: Clip, url: String, dir: File, onTime: (Double) -> Unit): File {
        val out = File(dir, "${Media.clean(d.track.title.replace(':', '.')).take(120)}.${if (d.kind == Kind.AUDIO) d.options.audioFormat else d.options.container}")
        val cover = if (d.kind == Kind.AUDIO && d.options.cover && d.options.audioFormat in listOf("mp3", "m4a", "flac"))
            Covers.find(d.track)?.let { (bytes, ext) -> File(dir, "kapak.$ext").apply { writeBytes(bytes) } } else null
        suspend fun cut() {
            val r = Engine.resolve(url, d.track.referer)
            check(d.kind == Kind.AUDIO || r.videos.isNotEmpty()) { tx("There is no video at this link.", "Bu bağlantıda video yok.") }
            val video = if (d.kind == Kind.AUDIO) null else r.videos.filterKeys { it <= d.options.videoHeight }.maxByOrNull { it.key }?.value
                ?: r.videos.minByOrNull { it.key }?.value
            Ffmpeg.run(args(d, clip, video?.stream, if (video?.muxed == true) null else r.audio, cover, out), onTime)
        }
        try {
            cut()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The addresses are short-lived: once more with new ones.
            Engine.forget(url)
            cut()
        }
        return out
    }

    internal fun args(d: Download, clip: Clip, video: Stream?, audio: Stream?, cover: File?, out: File): List<String> = buildList {
        val o = d.options
        fun input(s: Stream) {
            val headers = s.headers.filterKeys { !it.equals("Accept-Encoding", true) }
            if (headers.isNotEmpty()) addAll(listOf("-headers", headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" }))
            addAll(listOf("-ss", seconds(clip.from), "-t", seconds(clip.length), "-i", s.url))
        }
        video?.let(::input)
        audio?.let(::input)
        if (video != null) {
            addAll(listOf("-map", "0:v:0", "-map", if (audio == null) "0:a:0?" else "1:a:0"))
            if (o.aspect != Aspect.ORIGINAL) addAll(listOf("-vf", Downloads.shape(o)))
            val (codec, sound) = Downloads.wanted(o)
            addAll(Downloads.encoder(codec ?: "h264"))
            if (codec == "h265" && o.container == "mp4") addAll(listOf("-tag:v", "hvc1"))
            addAll(Downloads.sound(sound ?: "aac"))
        } else {
            if (cover != null) addAll(listOf("-i", cover.path))
            addAll(listOf("-map", "0:a:0"))
            // The cover should be square: the middle of the video's thumbnail is used.
            if (cover != null) addAll(listOf("-map", "1:v:0", "-c:v", "mjpeg", "-vf", "crop='min(iw,ih)':'min(iw,ih)'", "-disposition:v:0", "attached_pic"))
            addAll(ConvertUi.codec(o))
        }
        if (o.tags) addAll(listOf("-metadata", "title=${d.track.title}", "-metadata", "artist=${d.track.artist}"))
        if (out.extension in listOf("mp4", "m4a")) addAll(listOf("-movflags", "+faststart"))
        add(out.path)
    }
}
