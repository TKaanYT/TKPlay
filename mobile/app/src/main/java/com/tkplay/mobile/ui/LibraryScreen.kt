package com.tkplay.mobile.ui

import com.tkplay.mobile.data.tx
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Media
import com.tkplay.mobile.data.Playlist
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.OnlineList
import com.tkplay.mobile.data.fold
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.player.PlayerState
import kotlinx.coroutines.CancellationException

private enum class Order(val label: String) { GIVEN(tx("Default", "Varsayılan")), NEW(tx("Newest", "En yeni")), NAME(tx("By name", "Ada göre")), PLAYS(tx("Most played", "En çok çalınan")) }

private enum class Shelf(val label: String) { MUSIC(tx("Music", "Müzik")), VIDEO("Video"), FAVORITES(tx("Favorites", "Favoriler")), LISTS(tx("Playlists", "Listeler")), DEVICE(tx("On the phone", "Telefondaki")), DEVICE_VIDEO(tx("Videos on the phone", "Telefondaki videolar")) }

@Composable
fun LibraryScreen() {
    val data by Store.data.collectAsStateWithLifecycle()
    val openId by Nav.playlist.collectAsStateWithLifecycle()
    val open = data.playlists.firstOrNull { it.id == openId }
    if (open != null) return PlaylistScreen(open)

    var shelf by rememberSaveable { mutableStateOf(Shelf.MUSIC) }
    val look = LocalLook.current
    Column(Modifier.fillMaxSize()) {
        ScreenTitle(tx("Library", "Kitaplık")) { IconButton({ Nav.settingsOpen.value = true }) { Icon(Icons.Rounded.Settings, tx("Settings", "Ayarlar"), tint = look.dim) } }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(Shelf.entries) { s ->
                FilterChip(
                    shelf == s, { shelf = s }, { Text(s.label) }, shape = RoundedCornerShape(14.dp),
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.primary, selectedLabelColor = MaterialTheme.colorScheme.onPrimary),
                )
            }
        }
        when (shelf) {
            Shelf.MUSIC -> TrackList(data.library.filter { it.kind == Kind.AUDIO }, tx("No songs yet", "Henüz şarkı yok"), tx("Find a song in the Search tab and download it. It plays without internet too.", "Ara sekmesinden bir şarkı bulup indir. İnternetsiz de çalar."))
            Shelf.VIDEO -> TrackList(data.library.filter { it.kind == Kind.VIDEO }, tx("No videos yet", "Henüz video yok"), tx("Choose Video when you download one.", "Bir videoyu indirirken Video seçeneğini seç."))
            Shelf.FAVORITES -> TrackList(data.favorites.map(Store::preferLocal), tx("No favorites", "Favori yok"), tx("Tap the heart in the player, or Add to favorites in a track's three-dot menu.", "Çaldaki kalbe ya da bir parçanın üç nokta menüsündeki Favorilere ekle'ye dokun."))
            Shelf.LISTS -> Playlists(data.playlists, data.online)
            Shelf.DEVICE -> DeviceFiles(Kind.AUDIO)
            Shelf.DEVICE_VIDEO -> DeviceFiles(Kind.VIDEO)
        }
    }
}

@Composable
private fun TrackList(tracks: List<Track>, emptyTitle: String, emptyText: String) {
    if (tracks.isEmpty()) return Empty(emptyTitle, emptyText) { Button({ Nav.tab.value = Tab.SEARCH }) { Text(tx("Go to search", "Aramaya git")) } }
    val now by PlayerState.now.collectAsStateWithLifecycle()
    val look = LocalLook.current
    val data by Store.data.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf(Order.GIVEN) }
    var folder by rememberSaveable { mutableStateOf<String?>(null) }
    val folders = remember(tracks) { tracks.map { it.folder }.filter { it.isNotEmpty() }.distinct().sorted() }
    val shown = remember(tracks, filter, order, folder, if (order == Order.PLAYS) data.plays else null) {
        val words = fold(filter)
        tracks.filter { (folder == null || it.folder == folder) && (words.isEmpty() || words in fold(it.title + " " + it.artist)) }.let { l ->
            when (order) {
                Order.GIVEN -> l
                Order.NEW -> l.sortedByDescending { it.addedAt }
                Order.NAME -> l.sortedWith(compareBy(java.text.Collator.getInstance()) { it.title })
                Order.PLAYS -> l.sortedByDescending { data.plays[it.key] ?: 0 }
            }
        }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            if (tracks.size > 8) SearchField(filter, { filter = it }, tx("Search ${tracks.size} tracks", "${tracks.size} parça içinde ara"), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            if (tracks.size > 3) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
                Order.entries.forEach { o -> FilterChip(order == o, { order = o }, { Text(o.label) }) }
                if (folders.size > 1) folders.forEach { f -> FilterChip(folder == f, { folder = if (folder == f) null else f }, { Text(f) }, leadingIcon = { Icon(Icons.Rounded.Folder, tx("Folder", "Klasör"), Modifier.size(18.dp)) }) }
            }
            PlayButtons(shown)
        }
        itemsIndexed(shown, key = { _, t -> t.id }) { i, t ->
            TrackRow(t, now.track?.id == t.id, now.playing, modifier = Modifier.animateItem(), onMenu = { Nav.menu.value = MenuFor(t) }) { PlayerState.play(shown, i) }
        }
    }
}

@Composable
private fun PlayButtons(tracks: List<Track>) {
    if (tracks.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(10.dp)) {
        Button({ PlayerState.play(tracks, 0, shuffle = false) }, Modifier.weight(1f)) { Icon(Icons.Rounded.PlayArrow, null); Text(tx(" Play all", " Tümünü çal"), maxLines = 1) }
        OutlinedButton({ PlayerState.play(tracks, tracks.indices.random(), shuffle = true) }, Modifier.weight(1f)) { Icon(Icons.Rounded.Shuffle, null); Text(tx(" Shuffle", " Karışık"), maxLines = 1) }
    }
}

@Composable
private fun Playlists(lists: List<Playlist>, online: List<OnlineList>) {
    var naming by remember { mutableStateOf(false) }
    val look = LocalLook.current
    if (naming) NameDialog(tx("New playlist", "Yeni liste"), "", { naming = false }) { Store.createPlaylist(it) }
    if (lists.isEmpty() && online.isEmpty()) return Empty(tx("No playlists", "Liste yok"), tx("Collect the tracks you love in a playlist.", "Sevdiğin parçaları bir listede topla.")) { Button({ naming = true }) { Text(tx("Create playlist", "Liste oluştur")) } }
    LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
        item {
            Row(Modifier.fillMaxWidth().clickable { naming = true }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(60.dp).clip(RoundedCornerShape(14.dp)).background(look.card), Alignment.Center) { Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary) }
                Text(tx("New playlist", "Yeni liste"), Modifier.padding(start = 14.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
        items(lists, key = { it.id }) { p ->
            Row(
                Modifier.animateItem().fillMaxWidth().clickable { Nav.playlist.value = p.id }.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(p.tracks.firstOrNull()?.let(::coverModel), Modifier.size(60.dp).clip(RoundedCornerShape(14.dp)))
                Column(Modifier.padding(start = 14.dp)) {
                    Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(tx("${p.tracks.size} tracks", "${p.tracks.size} parça"), style = MaterialTheme.typography.bodyMedium, color = look.dim)
                }
            }
        }
        if (online.isNotEmpty()) item { SectionTitle(tx("Online playlists", "Çevrimiçi listeler")) }
        items(online, key = { it.id }) { o ->
            Row(
                Modifier.animateItem().fillMaxWidth().clickable { Nav.openLink(o.url) }.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(o.thumb, Modifier.size(60.dp).clip(RoundedCornerShape(14.dp)))
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(o.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(tx("${o.count} tracks  ·  plays without downloading", "${o.count} parça  ·  indirmeden çalar"), style = MaterialTheme.typography.bodyMedium, color = look.dim, maxLines = 1)
                }
                IconButton({ Store.update { d -> d.copy(online = d.online - o) } }) { Icon(Icons.Rounded.Delete, tx("Remove online playlist", "Çevrimiçi listeyi kaldır"), tint = look.dim) }
            }
        }
    }
}

@Composable
private fun PlaylistScreen(p: Playlist) {
    BackHandler { Nav.playlist.value = null }
    val now by PlayerState.now.collectAsStateWithLifecycle()
    val look = LocalLook.current
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    if (renaming) NameDialog(tx("Rename playlist", "Listeyi yeniden adlandır"), p.name, { renaming = false }) { n -> Store.editPlaylist(p.id) { it.copy(name = n) } }
    if (deleting) ConfirmDialog(tx("Delete \"${p.name}\"?", "\"${p.name}\" silinsin mi?"), tx("The playlist is deleted; downloaded files stay on the phone.", "Liste silinir; indirilen dosyalar telefonda kalır."), tx("Delete playlist", "Listeyi sil"), { deleting = false }) {
        Nav.playlist.value = null
        Store.deletePlaylist(p.id)
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ Nav.playlist.value = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tx("Back", "Geri")) }
                Spacer(Modifier.weight(1f))
                if (p.tracks.any { it.webUrl != null }) IconButton({ Nav.download.value = p.tracks }) { Icon(Icons.Rounded.Download, tx("Download playlist", "Listeyi indir"), tint = look.dim) }
                IconButton({ renaming = true }) { Icon(Icons.Rounded.Edit, tx("Rename", "Yeniden adlandır"), tint = look.dim) }
                IconButton({ deleting = true }) { Icon(Icons.Rounded.Delete, tx("Delete playlist", "Listeyi sil"), tint = look.dim) }
            }
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(p.tracks.firstOrNull()?.let(::coverModel), Modifier.size(104.dp).clip(RoundedCornerShape(20.dp)), 36.dp)
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(p.name, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(tx("${p.tracks.size} tracks", "${p.tracks.size} parça"), color = look.dim)
                }
            }
            Spacer(Modifier.height(8.dp))
            PlayButtons(p.tracks)
        }
        if (p.tracks.isEmpty()) item { Empty(tx("This playlist is empty", "Bu liste boş"), tx("Choose \"Add to playlist\" in a song's three-dot menu.", "Bir şarkının üç nokta menüsünden \"Listeye ekle\" de.")) }
        itemsIndexed(p.tracks, key = { _, t -> t.id }) { i, t ->
            TrackRow(t, now.track?.key == t.key, now.playing, modifier = Modifier.animateItem(), onMenu = { Nav.menu.value = MenuFor(t, p.id) }) {
                PlayerState.play(p.tracks, i)
            }
        }
    }
}

private fun readPermission(kind: Kind) = when {
    Build.VERSION.SDK_INT < 33 -> Manifest.permission.READ_EXTERNAL_STORAGE
    kind == Kind.AUDIO -> Manifest.permission.READ_MEDIA_AUDIO
    else -> Manifest.permission.READ_MEDIA_VIDEO
}

fun mayRead(context: Context, kind: Kind) = ContextCompat.checkSelfPermission(context, readPermission(kind)) == PackageManager.PERMISSION_GRANTED

@Composable
private fun DeviceFiles(kind: Kind) {
    val context = LocalContext.current
    val permission = readPermission(kind)
    var allowed by remember(kind) { mutableStateOf(mayRead(context, kind)) }
    var files by remember(kind) { mutableStateOf<List<Track>?>(null) }
    val ask = rememberPermission(permission) { allowed = it }
    LaunchedEffect(allowed, kind) {
        if (!allowed) return@LaunchedEffect
        runCatching { Media.adopt(context) }
        files = try { Media.device(context, kind) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            Log.e("TKPlay", "Couldn't list the files on the phone", e)
            Downloads.messages.tryEmit(tx("Couldn't read the files on the phone", "Telefondaki dosyalar okunamadı")); emptyList()
        }
    }
    val list = files
    val audio = kind == Kind.AUDIO
    when {
        !allowed -> Empty(if (audio) tx("Music on the phone", "Telefondaki müzikler") else tx("Videos on the phone", "Telefondaki videolar"), if (audio) tx("Permission is needed to play the songs already on your phone here.", "Telefonunda zaten olan şarkıları burada çalabilmek için izin gerekiyor.") else tx("Permission is needed to play the videos already on your phone here.", "Telefonunda zaten olan videoları burada çalabilmek için izin gerekiyor.")) { Button(ask) { Text(tx("Allow", "İzin ver")) } }
        list == null -> Box(Modifier.fillMaxWidth().padding(top = 72.dp), Alignment.Center) { CircularProgressIndicator() }
        audio -> TrackList(list, tx("No music found", "Müzik bulunamadı"), tx("There are no music files longer than 30 seconds on the phone.", "Telefonda 30 saniyeden uzun müzik dosyası yok."))
        else -> TrackList(list, tx("No videos found", "Video bulunamadı"), tx("There are no video files on the phone.", "Telefonda video dosyası yok."))
    }
}

/** Asks for permission; if it was refused for good Android shows no question, so the app's settings open. */
@Composable
fun rememberPermission(permission: String, onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        onResult(ok)
        if (!ok && (context as? android.app.Activity)?.shouldShowRequestPermissionRationale(permission) == false) context.startActivity(
            android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))
        )
    }
    return { ask.launch(permission) }
}
