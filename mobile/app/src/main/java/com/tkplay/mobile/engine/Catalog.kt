package com.tkplay.mobile.engine

import android.content.Context
import android.os.SystemClock
import androidx.core.text.HtmlCompat
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.fold
import com.tkplay.mobile.data.json
import com.tkplay.mobile.data.tx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Spotify, Deezer, Apple Music and Tidal lock their audio, but anyone can see their song lists.
 * TKPlay reads the public list, then finds each song on YouTube (same rules as the desktop's catalog.rs).
 */
object Catalog {
    data class Song(val title: String, val artist: String, val seconds: Double? = null, val url: String? = null) {
        val name get() = if (artist.isEmpty()) title else "$artist - $title"
    }

    /** [single]: the link is one song. [cut]: the service shows only the beginning of this list. */
    data class SongList(val title: String, val songs: List<Song>, val single: Boolean = false, val cut: Boolean = false)

    sealed interface Link {
        data class Spotify(val kind: String, val id: String) : Link
        data class Deezer(val kind: String, val id: String) : Link
        data class AppleSong(val country: String, val id: String) : Link
        data class AppleList(val url: String) : Link
        data class TidalSong(val id: String) : Link
        data class TidalList(val kind: String, val id: String) : Link
        /** A share link that forwards to the real page. */
        data class Short(val url: String) : Link
        /** One of these services, but not a page with public songs. */
        data object Other : Link
    }

    /** Spotify shows visitors only the first 100 songs of a playlist. */
    private const val SPOTIFY_LIMIT = 100
    private const val MAX_SONGS = 2000
    /** Longer lists are searched on YouTube up to here; the rest when they are downloaded or played. */
    private const val CHECK_FIRST = 200
    private const val KEEP_MS = 30L * 24 * 3600 * 1000
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    /** Songs searched so far and the total, while a list is being read. */
    val progress = MutableStateFlow<Pair<Int, Int>?>(null)

    fun link(url: String): Link? {
        val u = url.trim().toHttpUrlOrNull() ?: return null
        val segs = u.pathSegments.filter { it.isNotEmpty() }
        fun find(kinds: List<String>, valid: (Char) -> Boolean) = segs.zipWithNext().firstOrNull { (k, id) -> k in kinds && id.all(valid) }
        fun ascii(c: Char) = c in '0'..'9' || c in 'a'..'z' || c in 'A'..'Z'
        val lists = listOf("track", "album", "playlist", "artist")
        return when (u.host.removePrefix("www.")) {
            "open.spotify.com", "play.spotify.com" -> find(lists, ::ascii)?.let { (k, id) -> Link.Spotify(k, id) }
            "deezer.com" -> find(lists) { it in '0'..'9' }?.let { (k, id) -> Link.Deezer(k, id) }
            "music.apple.com", "geo.music.apple.com" -> {
                fun digits(s: String?) = s?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }
                val song = digits(u.queryParameter("i")) ?: digits(segs.lastOrNull()).takeIf { "song" in segs }
                when {
                    song != null -> Link.AppleSong(segs.first().takeIf { it.length == 2 } ?: "us", song)
                    "album" in segs || "playlist" in segs -> Link.AppleList("https://music.apple.com${u.encodedPath}")
                    else -> null
                }
            }
            "tidal.com", "listen.tidal.com", "embed.tidal.com" ->
                find(listOf("track", "tracks", "album", "albums", "playlist", "playlists")) { ascii(it) || it == '-' }?.let { (k, id) ->
                    val kind = k.removeSuffix("s")
                    if (kind == "track") Link.TidalSong(id) else Link.TidalList("${kind}s", id)
                }
            "spotify.link", "spotify.app.link", "link.deezer.com", "deezer.page.link" -> Link.Short(u.toString())
            else -> return null
        } ?: Link.Other
    }

    /** Spotify writes a non-breaking space between artists. */
    private val spaces = Regex("[\\s\u00a0]+")

    fun knows(url: String) = link(url) != null

    fun isList(url: String) = when (val l = link(url)) {
        is Link.Spotify -> l.kind != "track"
        is Link.Deezer -> l.kind != "track"
        is Link.AppleList, is Link.TidalList -> true
        else -> false
    }

    private fun notPublic(): Nothing = error(
        tx("This list or song couldn't be opened. It may be private: make it public on its site and copy the link again.", "Bu liste ya da şarkı açılamadı. Gizli olabilir: kendi sitesinde herkese açık yapıp bağlantıyı yeniden kopyala.")
    )

    private suspend fun <T> get(url: String, read: (okhttp3.Response) -> T): T = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use {
            if (it.code in 400..499) notPublic()
            check(it.isSuccessful) { tx("The site didn't answer. Try again later.", "Site cevap vermedi. Daha sonra yeniden dene.") }
            read(it)
        }
    }

    private suspend fun page(url: String) = get(url) { it.body.string() }
    private suspend fun data(url: String) = json.parseToJsonElement(page(url)) as? JsonObject ?: notPublic()

    private fun JsonElement?.obj(key: String) = (this as? JsonObject)?.get(key)
    private fun JsonElement?.at(path: String) = path.split('/').fold(this) { e, k -> if (e is JsonArray) e.getOrNull(k.toInt()) else e.obj(k) }
    private fun JsonElement?.text(key: String) = (this as? JsonObject)?.str(key)?.trim()?.replace(spaces, " ").orEmpty()
    private fun JsonElement?.seconds(key: String, scale: Double = 1.0) = (this as? JsonObject)?.num(key)?.let { it / scale }?.takeIf { it > 0 }
    private fun JsonElement?.items() = this as? JsonArray ?: emptyList()

    /** Reads the song list behind a link; null when the link belongs to another kind of site. */
    suspend fun read(url: String): SongList? {
        var link = link(url) ?: return null
        if (link is Link.Short) link = get(link.url) { r ->
            // The app's share links either forward to the page or name it inside.
            val names = sequenceOf(r.request.url.toString()) + Regex("https://(?:open\\.spotify\\.com|www\\.deezer\\.com)/[A-Za-z0-9/_-]+").findAll(r.body.string()).map { it.value }
            names.mapNotNull(::link).firstOrNull { it !is Link.Short && it != Link.Other } ?: notPublic()
        }
        val list = when (link) {
            is Link.Spotify -> spotify(page("https://open.spotify.com/embed/${link.kind}/${link.id}"))
            is Link.Deezer -> deezer(link.kind, link.id)
            is Link.AppleSong -> data("https://itunes.apple.com/lookup?id=${link.id}&entity=song&country=${link.country}").at("results").items()
                .firstOrNull { it.text("wrapperType") == "track" }?.let {
                    val s = Song(it.text("trackName"), it.text("artistName"), it.seconds("trackTimeMillis", 1000.0), "https://music.apple.com/${link.country}/song/${link.id}")
                    SongList(s.title, listOf(s), single = true)
                }
            is Link.AppleList -> appleList(page(link.url))
            is Link.TidalSong -> "https://tidal.com/track/${link.id}".let { own -> jsonLd(page(own))?.run { copy(songs = songs.map { it.copy(url = own) }) } }
            is Link.TidalList -> tidalList(page("https://embed.tidal.com/${link.kind}/${link.id}"))
            is Link.Short, Link.Other -> error(
                tx("TKPlay can read song, album, artist and public playlist links from this site. Open one of those and copy its link.", "TKPlay bu siteden şarkı, albüm, sanatçı ve herkese açık liste bağlantılarını okuyabilir. Bunlardan birini açıp bağlantısını kopyala.")
            )
        }
        val songs = list?.songs.orEmpty().filter { it.title.isNotEmpty() }.take(MAX_SONGS)
        return list?.copy(songs = songs.ifEmpty { notPublic() }) ?: notPublic()
    }

    /** The JSON of `<script …[marker]…>`. */
    private fun script(page: String, marker: String): JsonElement? {
        val at = page.indexOf(marker).takeIf { it >= 0 } ?: return null
        val body = page.substring(page.indexOf('>', at) + 1).substringBefore("</script>")
        return runCatching { json.parseToJsonElement(body) }.getOrNull()
    }

    internal fun spotify(page: String): SongList? {
        val e = script(page, "id=\"__NEXT_DATA__\"").at("props/pageProps/state/data/entity") as? JsonObject ?: return null
        fun link(t: JsonElement?) = t.text("uri").takeIf { it.startsWith("spotify:track:") }?.let { "https://open.spotify.com/track/${it.removePrefix("spotify:track:")}" }
        val name = e.text("name")
        if (e.text("type") == "track") {
            val artists = e["artists"].items().joinToString(", ") { it.text("name") }
            return SongList(name, listOf(Song(name, artists, e.seconds("duration", 1000.0), link(e))), single = true)
        }
        val rows = e["trackList"] as? JsonArray ?: return null
        return SongList(
            name, rows.filter { it.text("entityType") == "track" }.map { Song(it.text("title"), it.text("subtitle"), it.seconds("duration", 1000.0), link(it)) },
            cut = e.text("type") == "playlist" && rows.size >= SPOTIFY_LIMIT,
        )
    }

    private suspend fun deezer(kind: String, id: String): SongList {
        val api = "https://api.deezer.com/$kind/$id"
        val info = data(api)
        if ("error" in info) notPublic()
        fun song(t: JsonElement) = Song(t.text("title"), t.at("artist").text("name"), t.seconds("duration"), "https://www.deezer.com/track/${t.text("id")}")
        if (kind == "track") return SongList(info.text("title"), listOf(song(info)), single = true)
        val songs = ArrayList<Song>()
        while (true) {
            val part = data("$api/${if (kind == "artist") "top?limit=50" else "tracks?limit=500"}&index=${songs.size}")
            val rows = part["data"].items()
            songs += rows.map(::song)
            if (kind == "artist" || rows.isEmpty() || part.text("next").isEmpty() || songs.size >= MAX_SONGS) break
        }
        return SongList(info.text("title").ifEmpty { info.text("name") }, songs)
    }

    internal fun appleList(page: String): SongList? {
        val sections = ArrayList<JsonElement>().also { Copyright.collect(script(page, "id=\"serialized-server-data\"") ?: return null, "sections", it) }
        val songs = sections.flatMap { it.items() }.filter { it.text("itemKind") == "trackLockup" }.flatMap { it.at("items").items() }
            .map { Song(it.text("title"), it.text("artistName"), it.seconds("duration", 1000.0), it.at("contentDescriptor").text("url").ifEmpty { null }) }
        // The page's description for search engines knows the list's name and full length.
        val about = script(page, "application/ld+json").let { if (it is JsonArray) it.firstOrNull() else it }
        return SongList(about.text("name").ifEmpty { "Apple Music" }, songs, cut = (about.seconds("numTracks") ?: 0.0) > songs.size)
    }

    private fun plain(html: String?) = HtmlCompat.fromHtml(html.orEmpty().replace("</a><a", "</a>, <a"), HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim().replace(spaces, " ")

    internal fun tidalList(page: String): SongList {
        fun String.slot(name: String) = Regex("(?s)slot=\"$name\">(.*?)</(?:span|time)>").find(this)?.groupValues?.get(1)
        val rows = Regex("(?s)<list-item[^>]*product-id=\"(\\d+)\"[^>]*product-type=\"track\"[^>]*>(.*?)</list-item>").findAll(page)
        return SongList(
            plain(Regex("(?s)<h[12][^>]*>(.*?)</h[12]>").find(page)?.groupValues?.get(1)).ifEmpty { "Tidal" },
            rows.map { val (id, row) = it.destructured; Song(plain(row.slot("title")), plain(row.slot("artist")), YouTube.clock(row.slot("duration"))?.toDouble(), "https://tidal.com/track/$id") }.toList(),
        )
    }

    /** A list or song described for search engines (schema.org). */
    internal fun jsonLd(page: String): SongList? {
        val nodes = Regex("(?s)<script[^>]*application/ld\\+json[^>]*>(.*?)</script>").findAll(page)
            .mapNotNull { runCatching { json.parseToJsonElement(it.groupValues[1]) }.getOrNull() }
            .flatMap { (it.obj("@graph") as? JsonArray ?: it as? JsonArray ?: listOf(it)).asSequence() }.toList()
        fun names(e: JsonElement?) = if (e is JsonArray) e.map { it.text("name") }.filter { it.isNotEmpty() }.joinToString(", ") else e.text("name")
        fun song(n: JsonElement, owner: String = ""): Song {
            val time = Regex("PT(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)(?:\\.\\d+)?S)?").matchEntire(n.text("duration"))
            val seconds = time?.groupValues?.drop(1)?.fold(0.0) { a, b -> a * 60 + (b.toIntOrNull() ?: 0) }?.takeIf { it > 0 }
            return Song(n.text("name"), names(n.obj("byArtist")).ifEmpty { owner }, seconds)
        }
        for (n in nodes.filter { it.text("@type") in listOf("MusicPlaylist", "MusicAlbum") }) {
            // Only an album's artist also belongs to its songs; a playlist's author is just whoever made it.
            val owner = if (n.text("@type") == "MusicAlbum") names(n.obj("byArtist")) else ""
            val rows = listOf(n.obj("track"), n.obj("tracks"), n.at("track/itemListElement")).firstNotNullOfOrNull { it as? JsonArray }.items()
            val songs = rows.map { song(it.obj("item") as? JsonObject ?: it, owner) }.filter { it.title.isNotEmpty() && it.artist.isNotEmpty() }
            if (songs.isNotEmpty()) return SongList(n.text("name"), songs)
        }
        val one = song(nodes.firstOrNull { it.text("@type") == "MusicRecording" } ?: return null)
        return if (one.title.isEmpty() || one.artist.isEmpty()) null else SongList(one.title, listOf(one), single = true)
    }

    // ---------------------------------------------------------------- Matching

    /** "Bohemian Rhapsody - Remastered 2011 (Live)" -> "bohemian rhapsody" */
    private fun base(title: String) = fold(title.split('(', '[').first().substringBefore(" - ")).ifEmpty { fold(title) }

    /** How well a video fits; null: it is another song or another version of it. */
    internal fun fit(song: Song, title: String, by: String, seconds: Long): Int? {
        val want = fold(song.title); val have = fold(title)
        val a = base(song.title); val b = base(title)
        val name = when {
            a == b -> 30
            Copyright.has(have, a) || Copyright.has(want, b) -> 15
            else -> return null
        }
        if (Copyright.VARIANTS.any { Copyright.has(want, it) != Copyright.has(have, it) }) return null
        val artists = Copyright.artistParts(song.artist)
        if (artists.isNotEmpty() && artists.none { Copyright.has("${fold(by)} $have", it) }) return null
        if (song.seconds == null || seconds == 0L) return name
        return name + when (abs(song.seconds - seconds)) {
            in 0.0..3.0 -> 30
            in 3.0..10.0 -> 20
            in 10.0..30.0 -> 5
            else -> return null
        }
    }

    /** The search puts the most relevant one first; of equal ones the first wins. */
    private fun best(song: Song, found: List<Track>) = found.mapNotNull { t -> fit(song, t.title, t.artist, t.seconds)?.let { it to t } }.maxByOrNull { it.first }?.second

    @Serializable
    private data class Hit(val at: Long, val video: Track)

    /** Songs found before: opening a saved list again doesn't search it again. */
    private val known = ConcurrentHashMap<String, Hit>()
    private var file: File? = null

    fun init(context: Context) { file = File(context.filesDir, "songs.json") }

    private suspend fun load() = withContext(Dispatchers.IO) {
        val f = file?.takeIf { known.isEmpty() && it.exists() } ?: return@withContext
        runCatching { json.decodeFromString<Map<String, Hit>>(f.readText()) }.onSuccess { all -> known += all.filterValues { System.currentTimeMillis() - it.at < KEEP_MS } }
    }

    private suspend fun save() = withContext(Dispatchers.IO) { runCatching { file?.writeText(json.encodeToString(known.toMap())) } }

    /** Many quick searches make YouTube refuse this connection for a while, so they wait for their turn. */
    private val gate = Mutex()
    private suspend fun turn() = gate.withLock { delay(300) }

    /** While YouTube refuses, nothing is asked for this long. */
    const val LIMIT_PAUSE_MS = 120_000L
    @Volatile private var limitedAt = 0L

    /** Null: not on YouTube. An exception means nothing is known, the song may well be there. */
    private suspend fun find(song: Song): Track? {
        val key = "${song.name}|${song.seconds?.toInt()}"
        known[key]?.let { return it.video }
        if (SystemClock.elapsedRealtime() - limitedAt < LIMIT_PAUSE_MS && limitedAt > 0) throw Limited()
        val hit = try { search(song) } catch (e: Limited) { limitedAt = SystemClock.elapsedRealtime(); throw e } ?: return null
        return hit.copy(title = song.title, artist = song.artist).also { known[key] = Hit(System.currentTimeMillis(), it) }
    }

    private suspend fun search(song: Song): Track? {
        val query = "${song.artist} ${song.title}".trim()
        turn()
        // YouTube Music has the original recordings; normal videos are the second choice.
        val songs = try { YouTube.songs(query) } catch (_: IOException) { delay(2000); YouTube.songs(query) }
        return best(song, songs) ?: run { turn(); best(song, YouTube.search(query)) }
    }

    /** The YouTube version of a song link; null when the link can be opened as it is. */
    suspend fun song(url: String): Track? {
        if (!knows(url)) return null
        check(!isList(url)) { tx("This link is a list. Paste it into Search to choose its songs.", "Bu bağlantı bir liste. Şarkılarını seçmek için Ara'ya yapıştır.") }
        load()
        val song = read(url)!!.songs.first()
        val hit = find(song) ?: error(tx("\"${song.name}\" wasn't found on YouTube, so it couldn't be downloaded. Copy its name and search for it yourself.", "\"${song.name}\" YouTube'da bulunamadığı için indirilemedi. Şarkının adını kopyalayıp kendin arayabilirsin."))
        save()
        return hit
    }

    /** Reads a list and finds its songs on YouTube; null when the link belongs to another kind of site. */
    suspend fun open(url: String): Found? {
        return found(read(url) ?: return null)
    }

    /** Unknown sites: many describe their songs for search engines. */
    suspend fun openPage(url: String): Found? {
        val list = try { jsonLd(page(url)) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        return found(list ?: return null)
    }

    private suspend fun found(list: SongList): Found {
        load()
        return try { match(list) } finally { progress.value = null; withContext(kotlinx.coroutines.NonCancellable) { save() } }
    }

    private suspend fun match(list: SongList): Found = withContext(Dispatchers.Default) {
        val total = minOf(list.songs.size, CHECK_FIRST)
        val done = AtomicInteger()
        val slots = Semaphore(4)
        var refused: Exception? = null
        val found = coroutineScope {
            list.songs.mapIndexed { i, song ->
                async {
                    if (i >= CHECK_FIRST) return@async null
                    slots.withPermit {
                        if (refused != null) return@withPermit null
                        try { Result.success(find(song)) } catch (e: CancellationException) { throw e } catch (e: Exception) { refused = e; null }
                            .also { progress.value = done.incrementAndGet() to total }
                    }
                }
            }.awaitAll()
        }
        fun own(s: Song) = Track("web:${s.url}", s.title, s.artist, s.seconds?.toLong() ?: 0, webUrl = s.url)
        val pairs = list.songs.zip(found)
        val unchecked = pairs.count { it.second == null }
        // No internet: say so instead of showing an empty promise. (A limit ends by itself; downloads wait for that.)
        refused?.takeIf { it !is Limited }?.let { if (pairs.none { p -> p.second?.getOrNull() != null }) throw it }
        Found(
            title = list.title,
            tracks = pairs.mapNotNull { (s, r) -> if (r == null) own(s).takeIf { s.url != null } else r.getOrNull() }.distinctBy { it.webUrl },
            missing = pairs.filter { (_, r) -> r != null && r.getOrNull() == null }.map { own(it.first) },
            cut = list.cut, unchecked = unchecked, single = list.single,
        )
    }
}

/** An opened list. [missing]: songs that aren't on YouTube. [unchecked]: songs searched only when they are downloaded or played. */
data class Found(
    val title: String, val tracks: List<Track>, val missing: List<Track> = emptyList(),
    val cut: Boolean = false, val unchecked: Int = 0, val single: Boolean = false,
)
