package com.tkplay.mobile.engine

import android.content.Context
import android.util.Log
import com.tkplay.mobile.data.Media
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.tx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request
import okio.Buffer

/** Saves only the cover picture of a video: the largest one the site has, without downloading the video (the desktop's covers.rs). */
object Covers {
    private const val MAX_BYTES = 25L * 1024 * 1024
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The addresses to try, the best first. Shorts have a full-height picture ("oardefault"); old videos only have the small ones. */
    internal fun addresses(t: Track): List<String> = buildList {
        // YouTube Music gives the square album cover in any size.
        t.thumb?.takeIf { "googleusercontent.com" in it }?.let { add(it.replace(Regex("=w\\d+-h\\d+.*"), "=w1200-h1200-l90-rj")) }
        t.webUrl?.let(YouTube::videoId)?.let { id -> listOf("oardefault", "maxresdefault", "sddefault", "hqdefault").forEach { add("https://i.ytimg.com/vi/$id/$it.jpg") } }
        t.thumb?.takeIf { it.startsWith("http") }?.let(::add)
    }.distinct()

    /** The file type from the picture itself; anything that isn't a picture is refused. */
    internal fun type(b: ByteArray): String? {
        fun at(i: Int, s: String) = b.size >= i + s.length && s.indices.all { b[i + it] == s[it].code.toByte() }
        return when {
            at(0, "\u00FF\u00D8\u00FF") -> "jpg"
            at(0, "\u0089PNG") -> "png"
            at(0, "GIF8") -> "gif"
            at(0, "RIFF") && at(8, "WEBP") -> "webp"
            else -> null
        }
    }

    private fun fetch(address: String): Pair<ByteArray, String>? = runCatching {
        http.newCall(Request.Builder().url(address).header("Accept", "image/jpeg,image/png,image/webp").build()).execute().use { r ->
            if (!r.isSuccessful) return null
            val all = Buffer()
            while (r.body.source().read(all, 64 * 1024) != -1L) if (all.size > MAX_BYTES) return null
            val bytes = all.readByteArray()
            type(bytes)?.let { bytes to it }
        }
    }.getOrNull()

    /** Videos outside YouTube often come without a picture; the video's own page has it. */
    internal suspend fun find(t: Track): Pair<ByteArray, String>? = addresses(t).firstNotNullOfOrNull(::fetch)
        ?: runCatching { Engine.resolve(t.webUrl!!, t.referer).track.thumb }.getOrNull()?.let(::fetch)

    fun save(context: Context, tracks: List<Track>, folder: String = "") {
        val app = context.applicationContext
        Downloads.messages.tryEmit(if (tracks.size > 1) tx("Downloading ${tracks.size} covers", "${tracks.size} kapak indiriliyor") else tx("Downloading the cover", "Kapak indiriliyor"))
        scope.launch {
            val turns = Semaphore(5)
            var problem: String? = null
            val saved = coroutineScope {
                tracks.map { t ->
                    async {
                        turns.withPermit {
                            try {
                                find(t)?.let { (bytes, type) -> Media.saveImage(app, bytes, t.title, type, folder) } != null
                            } catch (e: Exception) {
                                Log.w("TKPlay", tx("Couldn't save the cover", "Kapak kaydedilemedi"), e)
                                problem = friendly(e, tx("Couldn't save the cover.", "Kapak kaydedilemedi."))
                                false
                            }
                        }
                    }
                }.awaitAll().count { it }
            }
            Downloads.messages.tryEmit(
                when {
                    saved == 0 -> problem ?: tx("No cover picture was found. Check your internet connection.", "Kapak fotoğrafı bulunamadı. İnternet bağlantını kontrol et.")
                    tracks.size == 1 -> tx("Cover saved to Pictures/TKPlay", "Kapak Resimler/TKPlay klasörüne kaydedildi")
                    saved < tracks.size -> tx("$saved covers saved, ${tracks.size - saved} couldn't be found", "$saved kapak kaydedildi, ${tracks.size - saved} tanesi bulunamadı")
                    else -> tx("$saved covers saved to Pictures/TKPlay", "$saved kapak Resimler/TKPlay klasörüne kaydedildi")
                }
            )
        }
    }
}
