package com.tkplay.mobile.engine

import com.tkplay.mobile.data.Lang
import com.tkplay.mobile.data.tx
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.json
import com.tkplay.mobile.data.youTubeId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** YouTube refuses more searches from this connection for a while. */
class Limited : IllegalStateException(tx("YouTube is limiting searches from your connection for now. Wait a while and try again.", "YouTube bağlantından gelen aramaları şimdilik sınırlıyor. Bir süre bekleyip tekrar dene."))

/** YouTube search (the same way as the desktop's youtube_fast.rs: no key or account needed). */
object YouTube {
    private val idPattern = Regex("[A-Za-z0-9_-]{11}")

    /** The thumbnail without black bars at its edges; [bigThumb] is tried when shown large. */
    fun thumb(id: String) = "https://i.ytimg.com/vi/$id/mqdefault.jpg"

    fun bigThumb(url: String) = url.replace("/mqdefault.jpg", "/hq720.jpg")

    fun videoId(url: String): String? = youTubeId(url)

    /** Mixes (RD…) are endless; they count as a single video. */
    fun isPlaylist(url: String): Boolean = videoId(url) == null && listLink(url) != null

    /** The list's address if the page is a list or was opened from one; albums and sets outside YouTube count too. */
    fun listLink(url: String): String? {
        if (Catalog.knows(url)) return url.takeIf(Catalog::isList)
        val u = url.trim().toHttpUrlOrNull() ?: return null
        val list = u.queryParameter("list") ?: return url.takeIf { Regex("/(sets|album|playlist)s?/.").containsMatchIn(u.encodedPath) }
        return if (list.startsWith("RD")) null else "https://www.youtube.com/playlist?list=$list"
    }

    /** The endpoint YouTube's own site uses (search, next). */
    suspend fun raw(endpoint: String, language: String, music: Boolean = false, params: JsonObjectBuilder.() -> Unit): JsonElement = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            params()
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", if (music) "WEB_REMIX" else "WEB"); put("clientVersion", if (music) "1.20250101.01.00" else "2.20250101.00.00"); put("hl", language); if (Lang.turkish) put("gl", "TR")
                }
            }
        }.toString()
        val req = Request.Builder()
            .url("https://${if (music) "music" else "www"}.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        json.parseToJsonElement(http.newCall(req).execute().use {
            if (it.code == 403 || it.code == 429) throw Limited()
            check(it.isSuccessful) { tx("Couldn't search (HTTP ${it.code}).", "Arama yapılamadı (HTTP ${it.code}).") }
            it.body.string()
        })
    }

    suspend fun search(query: String): List<Track> {
        val out = LinkedHashMap<String, Track>()
        collect(raw("search", tx("en", "tr")) { put("query", query) }, out)
        return out.values.toList()
    }

    /** Songs from YouTube Music: the original recordings, with their artists and exact lengths. */
    suspend fun songs(query: String): List<Track> {
        // The "Songs" filter of the search page.
        val found = raw("search", "en", music = true) { put("query", query); put("params", "EgWKAQIIAWoKEAkQBRAKEAMQBA==") }
        return ArrayList<JsonElement>().also { Copyright.collect(found, "musicResponsiveListItemRenderer", it) }.mapNotNull(::song)
    }

    internal fun song(row: JsonElement): Track? {
        fun JsonElement?.at(path: String) = path.split('/').fold(this) { e, k -> if (e is JsonArray) e.getOrNull(k.toInt()) else (e as? JsonObject)?.get(k) }
        val id = (row.at("playlistItemData") as? JsonObject)?.str("videoId")?.takeIf(idPattern::matches) ?: return null
        fun column(i: Int) = runs(row.at("flexColumns/$i/musicResponsiveListItemFlexColumnRenderer/text"))
        // "Artist & Artist • Album • 3:22"
        val details = column(1)?.split(" • ") ?: return null
        val cover = ((row.at("thumbnail/musicThumbnailRenderer/thumbnail/thumbnails") as? JsonArray)?.lastOrNull() as? JsonObject)?.str("url")
        val url = "https://www.youtube.com/watch?v=$id"
        return Track("web:$url", column(0) ?: return null, details.first(), clock(details.last()) ?: 0, cover?.replace(Regex("=w\\d+-h\\d+.*"), "=w544-h544-l90-rj") ?: thumb(id), url)
    }

    /** "3:22" -> 202 */
    internal fun clock(label: String?): Long? =
        label?.split(':', '.')?.map { it.trim().toLongOrNull() ?: return null }?.fold(0L) { a, b -> a * 60 + b }

    private fun collect(node: JsonElement, out: MutableMap<String, Track>) {
        when (node) {
            is JsonArray -> node.forEach { collect(it, out) }
            is JsonObject -> {
                val v = node["videoRenderer"] as? JsonObject
                if (v == null) return node.values.forEach { collect(it, out) }
                val id = v.str("videoId")?.takeIf(idPattern::matches) ?: return
                val length = (v["lengthText"] as? JsonObject)?.str("simpleText")
                // Live streams have no length; they aren't listed because they can't be downloaded.
                val seconds = clock(length) ?: return
                val url = "https://www.youtube.com/watch?v=$id"
                out.getOrPut(id) {
                    Track(
                        id = "web:$url", title = runs(v["title"]) ?: tx("Untitled", "İsimsiz"),
                        artist = runs(v["ownerText"]) ?: runs(v["longBylineText"]) ?: "YouTube",
                        seconds = seconds, thumb = thumb(id), webUrl = url,
                    )
                }
            }
            else -> Unit
        }
    }

    private fun runs(e: JsonElement?): String? =
        ((e as? JsonObject)?.get("runs") as? JsonArray)?.joinToString("") { (it as? JsonObject)?.str("text").orEmpty() }
            ?.takeIf { it.isNotBlank() }
}
