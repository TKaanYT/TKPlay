package com.tkplay.mobile.engine

import com.tkplay.mobile.data.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import kotlin.math.abs

data class LyricLine(val atMs: Long, val text: String)
data class Lyrics(val synced: Boolean, val lines: List<LyricLine>)

object LyricsApi {
    private val stamp = Regex("\\[(\\d+):(\\d+)(?:[.:](\\d+))?]")
    private val noise = Regex(
        "\\((?:[^)]*(?:official|video|audio|lyric|klip|4k|hd|visuali[sz]er)[^)]*)\\)|\\[[^]]*]|\\b(?:official (?:music )?video|lyrics?)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun cleanTitle(title: String) = title.replace(noise, " ").replace(Regex("\\s+"), " ").trim(' ', '-', '|')

    fun parseLrc(lrc: String): List<LyricLine> = lrc.lineSequence().flatMap { line ->
        val text = line.replace(stamp, "").trim()
        stamp.findAll(line).map { m ->
            val (min, sec, frac) = m.destructured
            val ms = if (frac.isEmpty()) 0 else frac.padEnd(3, '0').take(3).toLong()
            LyricLine(min.toLong() * 60_000 + sec.toLong() * 1000 + ms, text)
        }
    }.sortedBy { it.atMs }.toList()

    suspend fun find(title: String, artist: String, seconds: Long, custom: String? = null): Lyrics? = withContext(Dispatchers.IO) {
        val t = cleanTitle(title)
        // If the title already says "Artist - Song", the channel's name spoils the search.
        val query = custom ?: if (" - " in t || artist.isBlank()) t else "$t ${artist.removeSuffix(" - Topic")}"
        val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder().addQueryParameter("q", query).build()
        val body = http.newCall(Request.Builder().url(url).header("User-Agent", "TKPlay-Android").build())
            .execute().use { if (it.isSuccessful) it.body.string() else return@withContext null }
        val items = (json.parseToJsonElement(body) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val best = items.maxByOrNull { o ->
            val base = if (o.str("syncedLyrics") != null) 1000.0 else if (o.str("plainLyrics") != null) 200.0 else 0.0
            val diff = o.num("duration")?.let { abs(it - seconds) }
            base + when { seconds == 0L || diff == null -> 0.0; diff <= 3 -> 150.0; diff <= 8 -> 80.0; else -> -minOf(diff, 100.0) }
        } ?: return@withContext null
        best.str("syncedLyrics")?.let(::parseLrc)?.takeIf { it.isNotEmpty() }?.let { return@withContext Lyrics(true, it) }
        best.str("plainLyrics")?.lines()?.map { LyricLine(0, it.trim()) }?.let { Lyrics(false, it) }
    }
}
