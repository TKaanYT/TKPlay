package com.tkplay.mobile.ui

import com.tkplay.mobile.data.tx
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.engine.Catalog
import com.tkplay.mobile.player.PlayerState

/** The two sides of the Search tab. */
@Composable
fun ModeSwitch(browsing: Boolean) = SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
    listOf(false to tx("Search for a song", "Şarkı ara"), true to tx("Browser", "Tarayıcı")).forEachIndexed { i, (on, label) ->
        SegmentedButton(browsing == on, { Nav.browsing.value = on }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(label) }
    }
}

@Composable
fun SearchScreen() {
    val browsing by Nav.browsing.collectAsStateWithLifecycle()
    if (browsing) return BrowserScreen()
    val ui by Search.state.collectAsStateWithLifecycle()
    val data by Store.data.collectAsStateWithLifecycle()
    val now by PlayerState.now.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val look = LocalLook.current
    fun go(q: String) { focus.clearFocus(); Search.submit(q) }

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenTitle(tx("Search", "Ara")) { IconButton({ Nav.settingsOpen.value = true }) { Icon(Icons.Rounded.Settings, tx("Settings", "Ayarlar"), tint = look.dim) } }
        ModeSwitch(false)
        SearchField(ui.query, { if (it.isEmpty()) Search.clear() else Search.type(it) }, tx("Song, artist or link", "Şarkı, sanatçı ya da bağlantı"), Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) { go(ui.query) }
        CopiedLink()
        when {
            ui.loading -> Column(Modifier.fillMaxWidth().padding(top = 72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(16.dp))
                val songs by Catalog.progress.collectAsStateWithLifecycle()
                Text(
                    songs?.let { (n, all) -> tx("Finding the songs on YouTube: $n / $all", "Şarkılar YouTube'da aranıyor: $n / $all") }
                        ?: if (ui.query.startsWith("http")) tx("Opening the link", "Bağlantı açılıyor") else tx("Searching", "Aranıyor"),
                    color = look.dim,
                )
            }
            ui.error != null -> Empty(tx("That didn't work", "Olmadı"), ui.error!!) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (ui.query.startsWith("http")) OutlinedButton({ Nav.browse(ui.query) }) { Text(tx("Open in browser", "Tarayıcıda aç")) }
                    Button({ Search.submit() }) { Text(tx("Try again", "Yeniden dene")) }
                }
            }
            ui.done && ui.results.isEmpty() && ui.missing.isEmpty() -> Empty(tx("No results", "Sonuç yok"), tx("Try another spelling or the artist's name.", "Farklı bir yazımla ya da sanatçı adıyla dene."))
            ui.results.isNotEmpty() || ui.missing.isNotEmpty() -> {
                LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
                    ui.listTitle?.let { title ->
                        item {
                            Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                                Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(tx("${ui.results.size} tracks", "${ui.results.size} parça"), color = look.dim)
                                Spacer(Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button({ PlayerState.play(ui.results, 0) }) { Icon(Icons.Rounded.PlayArrow, null); Text(tx(" Play", " Çal")) }
                                    // The missing ones go along: Downloads shows them with the reason, and they can be tried again there.
                                    OutlinedButton({ Nav.download.value = ui.results + ui.missing }) { Icon(Icons.Rounded.Download, null); Text(tx(" Download", " İndir")) }
                                    IconButton({ Nav.addTo.value = ui.results }) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, tx("Add to playlist", "Listeye ekle")) }
                                }
                            }
                        }
                    }
                    if (ui.missing.isNotEmpty() || ui.cut || ui.unchecked > 0) item { ListWarning(ui) }
                    itemsIndexed(ui.results, key = { i, t -> "$i${t.id}" }) { i, t ->
                        TrackRow(
                            t, current = now.track?.key == t.key, playing = now.playing, trailing = { DownloadButton(t) },
                            onMenu = { Nav.menu.value = MenuFor(t) },
                        ) { focus.clearFocus(); PlayerState.play(ui.results, i) }
                    }
                }
            }
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
                val fresh = data.library.take(12)
                if (fresh.isNotEmpty()) {
                    item { SectionTitle(tx("Recent downloads", "Son indirilenler")) }
                    item {
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            itemsIndexed(fresh, key = { _, t -> t.id }) { i, t ->
                                Column(Modifier.width(132.dp).clip(RoundedCornerShape(16.dp)).clickable { PlayerState.play(fresh, i) }) {
                                    Cover(coverModel(t), Modifier.size(132.dp).clip(RoundedCornerShape(16.dp)), 36.dp)
                                    Spacer(Modifier.height(8.dp))
                                    Text(t.title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(t.artist, Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp), style = MaterialTheme.typography.bodyMedium, color = look.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                if (data.searches.isNotEmpty()) {
                    item { SectionTitle(tx("Recent searches", "Son aramalar")) }
                    items(data.searches, key = { it }) { q ->
                        Row(
                            Modifier.fillMaxWidth().clickable { go(q) }.padding(start = 20.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.History, null, tint = look.dim)
                            Text(q, Modifier.weight(1f).padding(horizontal = 16.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            IconButton({ Store.update { d -> d.copy(searches = d.searches - q) } }) { Icon(Icons.Rounded.Close, tx("Remove search", "Aramayı sil"), Modifier.size(18.dp), tint = look.dim) }
                        }
                    }
                } else if (fresh.isEmpty()) item {
                    Empty(tx("What do you want to hear?", "Ne dinlemek istersin?"), tx("Type a song name, or paste a link from YouTube, Spotify, TikTok and others. A site address opens in the browser.", "Şarkı adı yaz ya da YouTube, Spotify, TikTok gibi bir yerden bağlantı yapıştır. Site adresi yazarsan tarayıcıda açılır."))
                }
            }
        }
    }
}

fun songName(t: Track) = if (t.artist.isEmpty()) t.title else "${t.artist} - ${t.title}"

/** What of a Spotify-like list can't be downloaded, and why. */
@Composable
private fun ListWarning(ui: SearchUi) {
    val look = LocalLook.current
    val context = LocalContext.current
    var all by remember(ui.missing) { mutableStateOf(false) }
    val n = ui.missing.size
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(16.dp)).background(look.gold.copy(alpha = 0.13f)).padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 8.dp),
    ) {
        @Composable fun Line(text: String) = Row(Modifier.padding(end = 8.dp, bottom = 6.dp)) {
            Icon(Icons.Rounded.WarningAmber, null, Modifier.size(20.dp), tint = look.gold)
            Text(text, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium)
        }
        if (ui.cut) Line(tx("This site shows only the first part of long lists (100 songs on Spotify). For the rest, move those songs to a second list there and paste its link too.", "Bu site uzun listelerin yalnızca başını gösteriyor (Spotify'da 100 şarkı). Kalanlar için o şarkıları orada ikinci bir listeye taşıyıp onun bağlantısını da yapıştır."))
        if (ui.unchecked > 0) Line(tx("Songs not searched on YouTube yet: ${ui.unchecked}. They are searched while they download; any that aren't there will show in Downloads.", "YouTube'da henüz aranmayan şarkı: ${ui.unchecked}. İndirilirken aranırlar; bulunamayanlar İndirmeler'de görünür."))
        if (n > 0) {
            Line(
                if (n == 1) tx("1 song wasn't found on YouTube, so it can't be downloaded. Copy its name and search for it yourself.", "1 şarkı YouTube'da bulunamadığı için indirilemiyor. Adını kopyalayıp kendin arayabilirsin.")
                else tx("$n songs weren't found on YouTube, so they can't be downloaded. Copy a name and search for it yourself.", "$n şarkı YouTube'da bulunamadığı için indirilemiyor. Adını kopyalayıp kendin arayabilirsin.")
            )
            (if (all) ui.missing else ui.missing.take(3)).forEach { t ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(songName(t), Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    IconButton({ copyText(context, songName(t)) }) { Icon(Icons.Rounded.ContentCopy, tx("Copy song name", "Şarkının adını kopyala"), Modifier.size(20.dp), tint = look.gold) }
                }
            }
            if (n > 1) Row {
                if (n > 3) TextButton({ all = !all }) { Text(if (all) tx("Show less", "Daha az göster") else tx("Show all $n", "$n şarkıyı göster")) }
                TextButton({ copyText(context, ui.missing.joinToString("\n", transform = ::songName)) }) { Text(tx("Copy all names", "Tüm adları kopyala")) }
            }
        }
    }
}
