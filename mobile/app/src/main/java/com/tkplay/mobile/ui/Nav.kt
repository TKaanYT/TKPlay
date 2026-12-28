package com.tkplay.mobile.ui

import android.content.ActivityNotFoundException
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import com.tkplay.mobile.data.tx
import com.tkplay.mobile.browser.Browser
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.linkKey
import com.tkplay.mobile.engine.Catalog
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Engine
import com.tkplay.mobile.engine.Found
import com.tkplay.mobile.engine.YouTube
import com.tkplay.mobile.engine.friendly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

enum class Tab { SEARCH, LIBRARY, DOWNLOADS, TOOLS, REMOTE }
enum class Tool { RECOGNIZE, COPYRIGHT, CAPTIONS, CONVERT }

/** Which screen and which panel is open. */
object Nav {
    val tab = MutableStateFlow(Tab.SEARCH)
    val playerOpen = MutableStateFlow(false)

    /** The video plays in the small window. */
    val pip = MutableStateFlow(false)
    val settingsOpen = MutableStateFlow(false)
    val playlist = MutableStateFlow<String?>(null)

    /** Whether the browser is open in the Search tab. */
    val browsing = MutableStateFlow(false)
    val tool = MutableStateFlow<Tool?>(null)

    /** Menus that open from the bottom. */
    val menu = MutableStateFlow<MenuFor?>(null)
    val download = MutableStateFlow<List<Track>?>(null)
    val addTo = MutableStateFlow<List<Track>?>(null)

    fun browse(address: String, newTab: Boolean = false) {
        playerOpen.value = false
        tab.value = Tab.SEARCH
        browsing.value = true
        Browser.open(address, newTab)
    }

    fun openTool(t: Tool) {
        playerOpen.value = false
        tab.value = Tab.TOOLS
        tool.value = t
    }

    fun openLink(url: String) {
        tab.value = Tab.SEARCH
        browsing.value = false
        playerOpen.value = false
        Search.submit(url)
    }

    fun openDownloads() {
        playerOpen.value = false
        tab.value = Tab.DOWNLOADS
    }

    fun save(to: Bundle) {
        to.putString("tab", tab.value.name)
        to.putString("tool", tool.value?.name)
        to.putString("playlist", playlist.value)
        to.putBoolean("settings", settingsOpen.value)
    }

    fun restore(from: Bundle) {
        Tab.entries.firstOrNull { it.name == from.getString("tab") }?.let { tab.value = it }
        tool.value = Tool.entries.firstOrNull { it.name == from.getString("tool") }
        playlist.value = from.getString("playlist")
        settingsOpen.value = from.getBoolean("settings")
    }
}

/** Opens the phone's file or photo picker; some phones have none or don't allow it, and that must not close the app. */
fun <I> ActivityResultLauncher<I>.open(input: I) {
    val refused = try { launch(input); false } catch (_: ActivityNotFoundException) { true } catch (_: SecurityException) { true }
    if (refused) Downloads.messages.tryEmit(tx("This phone has no app to choose files with", "Bu telefonda dosya seçecek uygulama yok"))
}

class MenuFor(val track: Track, val playlistId: String? = null)

data class SearchUi(
    val query: String = "",
    val results: List<Track> = emptyList(),
    val listTitle: String? = null,
    /** Songs of a Spotify-like list that aren't on YouTube. */
    val missing: List<Track> = emptyList(),
    /** The site shows only the first part of this list. */
    val cut: Boolean = false,
    /** Songs that are searched on YouTube only when they are downloaded or played. */
    val unchecked: Int = 0,
    val loading: Boolean = false,
    val error: String? = null,
    val done: Boolean = false,
)

object Search {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    val state = MutableStateFlow(SearchUi())

    fun type(q: String) = state.update { it.copy(query = q) }

    fun clear() {
        job?.cancel()
        state.value = SearchUi()
    }

    fun submit(raw: String = state.value.query) {
        val q = raw.trim()
        if (q.isEmpty()) return
        val link = q.startsWith("http://") || q.startsWith("https://")
        if (!link && Browser.isSite(q)) return Nav.browse(q)
        val links = Regex("https?://\\S+").findAll(q).map { it.value }.distinctBy(::linkKey).toList()
        job?.cancel()
        state.value = SearchUi(query = q, loading = true)
        job = scope.launch {
            try {
                val list = when {
                    links.size > 1 -> many(links)
                    !link -> null
                    YouTube.isPlaylist(q) || Catalog.knows(q) -> Engine.playlist(q) ?: error(tx("This playlist is empty or private.", "Bu liste boş ya da gizli."))
                    else -> try { Found("", listOf(Engine.resolve(q).track), single = true) } catch (e: CancellationException) { throw e } catch (e: Exception) { Catalog.openPage(q) ?: throw e }
                }
                val found = list?.tracks ?: YouTube.search(q)
                state.value = SearchUi(q, found, list?.title.takeIf { list?.single == false }, list?.missing.orEmpty(), list?.cut == true, list?.unchecked ?: 0, done = true)
                if (links.isEmpty() && found.isNotEmpty()) Store.rememberSearch(q)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.value = SearchUi(q, error = friendly(e, tx("Couldn't search. Try again.", "Arama yapılamadı. Yeniden dene.")))
            }
        }
    }

    /** When several links are pasted all of them are read; the ones that don't open are skipped. */
    private suspend fun many(links: List<String>): Found = coroutineScope {
        val gate = Semaphore(3)
        val found = links.map { l -> async { gate.withPermit { try { if (Catalog.knows(l)) Engine.playlist(l) else Found("", listOf(Engine.resolve(l).track)) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } } } }.awaitAll()
        val lost = found.count { it == null }
        if (lost > 0) Downloads.messages.tryEmit(tx("Couldn't open $lost links", "$lost bağlantı açılamadı"))
        val lists = found.filterNotNull()
        Found(
            tx("${links.size} links", "${links.size} bağlantı"), lists.flatMap { it.tracks }.distinctBy { it.key }, lists.flatMap { it.missing },
            lists.any { it.cut }, lists.sumOf { it.unchecked },
        )
    }
}
