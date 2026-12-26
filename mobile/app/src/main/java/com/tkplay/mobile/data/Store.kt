package com.tkplay.mobile.data

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

/** Recognizes downloaded tracks by their link, and files without a known link by name and length. */
class Shelf(library: List<Track>) {
    private val byKey = HashMap<String, Track>()
    private val byName = HashMap<String, Track>()

    init {
        library.asReversed().forEach { t ->
            if (t.webUrl != null) byKey["${t.kind}|${t.key}"] = t else byName["${t.kind}|${fold(t.title)}"] = t
        }
    }

    fun find(t: Track, kind: Kind = t.kind): Track? {
        byKey["$kind|${t.key}"]?.let { return it }
        val name = fold(t.title)
        if (name.length < 3) return null
        return byName["$kind|$name"]?.takeIf { it.seconds == 0L || t.seconds == 0L || kotlin.math.abs(it.seconds - t.seconds) <= 3 }
    }
}

/** The app's saved data: one state in memory, one JSON file on disk. */
object Store {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var file: AtomicFile
    private val state = MutableStateFlow(AppData())
    val data: StateFlow<AppData> = state
    val now get() = state.value
    private var shelfOf: Pair<List<Track>, Shelf>? = null

    /** The same index is used until the library changes. */
    val shelf: Shelf
        @Synchronized get() {
            val library = now.library
            return shelfOf?.takeIf { it.first === library }?.second ?: Shelf(library).also { shelfOf = library to it }
        }

    @OptIn(FlowPreview::class)
    fun init(context: Context) {
        val path = File(context.filesDir, "tkplay.json")
        file = AtomicFile(path)
        val loaded = runCatching { json.decodeFromString<AppData>(file.readFully().decodeToString()) }
            .onFailure {
                // Data that can't be read isn't silently deleted: it is put aside.
                if (path.exists()) path.copyTo(File(path.path + ".bozuk"), overwrite = true)
            }
            .getOrDefault(AppData())
        Lang.apply(loaded.settings.language)
        state.value = loaded.copy(
            deviceId = loaded.deviceId.ifEmpty { "android-" + UUID.randomUUID().toString().replace("-", "") },
            // A download left unfinished when the app closed continues when the user asks.
            downloads = loaded.downloads.map {
                if (it.status == DlStatus.RUNNING || it.status == DlStatus.SAVING || it.status == DlStatus.QUEUED)
                    it.copy(status = DlStatus.PAUSED, detail = tx("Stopped when the app closed", "Uygulama kapanınca durdu")) else it
            },
        )
        save()
        scope.launch { state.drop(1).debounce(400).collect { save() } }
    }

    fun update(change: (AppData) -> AppData) {
        state.update(change)
        Lang.apply(now.settings.language)
    }

    fun settings(change: (Settings) -> Settings) = update { it.copy(settings = change(it.settings)) }

    @Synchronized
    fun save() {
        runCatching {
            val out = file.startWrite()
            try {
                out.write(json.encodeToString(AppData.serializer(), state.value).encodeToByteArray())
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }.onFailure { Log.e("TKPlay", tx("Couldn't save the data", "Veri kaydedilemedi"), it) }
    }

    fun rememberSearch(q: String) = update { d ->
        d.copy(searches = (listOf(q) + d.searches.filterNot { it.equals(q, true) }).take(12))
    }

    fun addToLibrary(track: Track) = update { d ->
        d.copy(library = listOf(track) + d.library.filterNot { it.id == track.id || (it.webUrl != null && it.kind == track.kind && it.key == track.key) })
    }

    fun browser(change: (BrowserData) -> BrowserData) = update { it.copy(browser = change(it.browser)) }

    fun isFavorite(t: Track) = now.favorites.any { it.key == t.key }

    fun toggleFavorite(t: Track) = update { d ->
        d.copy(favorites = if (d.favorites.any { it.key == t.key }) d.favorites.filterNot { it.key == t.key } else listOf(t) + d.favorites)
    }

    fun countPlay(t: Track) = update { d -> d.copy(plays = d.plays + (t.key to (d.plays[t.key] ?: 0) + 1)) }

    fun remember(r: Recognized) = update { d ->
        d.copy(recognized = (listOf(r) + d.recognized.filterNot { it.title == r.title && it.artist == r.artist }).take(25))
    }

    /** Restores a backup; this phone's identity and its paired PC are kept. */
    fun restore(text: String) {
        val saved = json.decodeFromString<AppData>(text)
        update { saved.copy(deviceId = it.deviceId, pc = it.pc, downloads = it.downloads, settings = saved.settings.copy(backgroundImage = it.settings.backgroundImage)) }
        save()
    }

    /** The pairing key isn't written to the backup. */
    fun backup(): String = json.encodeToString(AppData.serializer(), now.copy(pc = null, deviceId = "", downloads = emptyList(), browser = now.browser.copy(openTabs = emptyList())))

    fun createPlaylist(name: String, tracks: List<Track> = emptyList()): Playlist {
        val list = Playlist(UUID.randomUUID().toString(), name.trim().ifEmpty { tx("New Playlist", "Yeni Liste") }, tracks)
        update { it.copy(playlists = it.playlists + list) }
        return list
    }

    fun addToPlaylist(playlistId: String, tracks: List<Track>) = editPlaylist(playlistId) { p ->
        p.copy(tracks = p.tracks + tracks.filter { t -> p.tracks.none { it.key == t.key && it.kind == t.kind } })
    }

    fun editPlaylist(id: String, change: (Playlist) -> Playlist) =
        update { d -> d.copy(playlists = d.playlists.map { if (it.id == id) change(it) else it }) }

    fun deletePlaylist(id: String) = update { d -> d.copy(playlists = d.playlists.filterNot { it.id == id }) }

    /** A downloaded copy plays without using the internet; if its file was deleted, the online version is used. */
    fun preferLocal(t: Track): Track {
        if (t.webUrl == null) return t
        return shelf.find(t) ?: if (t.isLocal) t.online() else t
    }
}
