package com.tkplay.mobile.ui

import com.tkplay.mobile.data.tx
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.OndemandVideo
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tkplay.mobile.BuildConfig
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Media
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.engine.Covers
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Engine
import com.tkplay.mobile.player.PlayerState
import kotlinx.coroutines.launch

@Composable
fun Sheets() {
    val menu by Nav.menu.collectAsStateWithLifecycle()
    val download by Nav.download.collectAsStateWithLifecycle()
    val addTo by Nav.addTo.collectAsStateWithLifecycle()
    val settings by Nav.settingsOpen.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf<Track?>(null) }
    menu?.let { TrackMenu(it) { t -> deleting = t } }
    download?.let { key(it) { DownloadSheet(it) } }
    addTo?.let { AddToSheet(it) }
    if (settings) SettingsSheet()
    deleting?.let { t ->
        val context = LocalContext.current
        ConfirmDialog(tx("Delete the file?", "Dosya silinsin mi?"), tx("\"${t.title}\" is permanently deleted from the phone.", "\"${t.title}\" telefondan kalıcı olarak silinir."), tx("Delete file", "Dosyayı sil"), { deleting = null }) {
            if (Media.delete(context, t.localUri!!)) Store.update { d -> d.copy(library = d.library.filterNot { it.id == t.id }) }
            else Downloads.messages.tryEmit(tx("Couldn't delete the file", "Dosya silinemedi"))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, content: @Composable (close: () -> Unit) -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onClose, sheetState = state, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            content { scope.launch { state.hide() }.invokeOnCompletion { onClose() } }
        }
    }
}

@Composable
fun SheetRow(icon: ImageVector, text: String, detail: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(18.dp))
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = LocalLook.current.dim)
    }
}

@Composable
fun SheetTrack(t: Track) {
    Row(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(coverModel(t), Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)))
        Column(Modifier.padding(start = 14.dp)) {
            Text(t.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(t.artist, style = MaterialTheme.typography.bodyMedium, color = LocalLook.current.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun TrackMenu(m: MenuFor, onDelete: (Track) -> Unit) = Sheet({ Nav.menu.value = null }) { close ->
    val t = m.track
    val context = LocalContext.current
    SheetTrack(t)
    if (t.webUrl != null) SheetRow(Icons.Rounded.OndemandVideo, tx("Watch as video", "Video olarak izle")) {
        close(); PlayerState.play(listOf(t.online(Kind.VIDEO)), 0); Nav.playerOpen.value = true
    }
    val loved = Store.isFavorite(t)
    SheetRow(if (loved) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (loved) tx("Remove from favorites", "Favorilerden çıkar") else tx("Add to favorites", "Favorilere ekle")) { close(); Store.toggleFavorite(t) }
    SheetRow(Icons.AutoMirrored.Rounded.PlaylistPlay, tx("Play next", "Sıradaki olarak çal")) { close(); PlayerState.playNext(t) }
    SheetRow(Icons.AutoMirrored.Rounded.QueueMusic, tx("Add to the end of the queue", "Sıranın sonuna ekle")) { close(); PlayerState.enqueue(listOf(t)) }
    SheetRow(Icons.AutoMirrored.Rounded.PlaylistAdd, tx("Add to playlist", "Listeye ekle")) { close(); Nav.addTo.value = listOf(t) }
    if (t.webUrl != null) {
        val audio = Store.shelf.find(t, Kind.AUDIO) != null
        val video = Store.shelf.find(t, Kind.VIDEO) != null
        // A format that is downloaded isn't offered again; only the missing one can be downloaded.
        if (!audio || !video) SheetRow(Icons.Rounded.Download, if (audio) tx("Download the video too", "Videosunu da indir") else if (video) tx("Download as music too", "Müzik olarak da indir") else tx("Download", "İndir")) {
            close(); Nav.download.value = listOf(if (audio || video) t.online(if (audio) Kind.VIDEO else Kind.AUDIO) else t)
        }
    }
    if (t.webUrl != null) SheetRow(Icons.Rounded.Image, tx("Download cover", "Kapağı indir")) { close(); Covers.save(context, listOf(t)) }
    SheetRow(Icons.Rounded.Gavel, tx("Check copyright", "Telifini kontrol et")) { close(); Nav.openTool(Tool.COPYRIGHT); CopyrightUi.check(t) }
    if (t.webUrl != null) SheetRow(Icons.Rounded.Subtitles, tx("Read subtitles", "Altyazısını oku")) { close(); Nav.openTool(Tool.CAPTIONS); CaptionUi.load(t.webUrl) }
    if (t.localUri != null) SheetRow(Icons.Rounded.Transform, tx("Convert to another format", "Başka biçime dönüştür")) { close(); Nav.openTool(Tool.CONVERT); ConvertUi.files.add(android.net.Uri.parse(t.localUri) to t.title) }
    if (t.webUrl != null || t.localUri != null) SheetRow(Icons.Rounded.Share, if (t.isLocal) tx("Share file", "Dosyayı paylaş") else tx("Share link", "Bağlantıyı paylaş")) {
        close()
        val send = Intent(Intent.ACTION_SEND)
        if (t.localUri != null) {
            val uri = Uri.parse(t.localUri)
            send.setType(if (t.kind == Kind.VIDEO) "video/*" else "audio/*").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(t.title, uri)
        } else send.setType("text/plain").putExtra(Intent.EXTRA_TEXT, t.webUrl)
        context.startActivity(Intent.createChooser(send, null))
    }
    if (m.playlistId != null) SheetRow(Icons.Rounded.RemoveCircleOutline, tx("Remove from this playlist", "Bu listeden çıkar")) {
        close(); Store.editPlaylist(m.playlistId) { p -> p.copy(tracks = p.tracks.filterNot { it.key == t.key && it.kind == t.kind }) }
    } else if (Store.now.library.any { it.id == t.id }) SheetRow(Icons.Rounded.Delete, tx("Delete file", "Dosyayı sil")) { close(); onDelete(t) }
}

@Composable
private fun AddToSheet(tracks: List<Track>) = Sheet({ Nav.addTo.value = null }) { close ->
    val data by Store.data.collectAsStateWithLifecycle()
    var naming by remember { mutableStateOf(false) }
    if (naming) NameDialog(tx("New playlist", "Yeni liste"), "", { naming = false }) {
        Store.createPlaylist(it, tracks.distinctBy(Track::id)); Downloads.messages.tryEmit(tx("Added to the playlist", "Listeye eklendi")); close()
    }
    Text(tx("Add to playlist", "Listeye ekle"), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
    SheetRow(Icons.Rounded.Add, tx("New playlist", "Yeni liste")) { naming = true }
    data.playlists.forEach { p ->
        SheetRow(Icons.AutoMirrored.Rounded.QueueMusic, p.name, tx("${p.tracks.size} tracks", "${p.tracks.size} parça")) {
            Store.addToPlaylist(p.id, tracks); Downloads.messages.tryEmit(tx("Added to ${p.name}", "${p.name} listesine eklendi")); close()
        }
    }
}

@Composable
fun NameDialog(title: String, initial: String, onClose: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onClose, title = { Text(title) },
        text = { OutlinedTextField(name, { name = it.take(60) }, singleLine = true, label = { Text(tx("Playlist name", "Liste adı")) }) },
        confirmButton = { TextButton({ onClose(); onSave(name.trim()) }, enabled = name.isNotBlank()) { Text(tx("Save", "Kaydet")) } },
        dismissButton = { TextButton(onClose) { Text(tx("Cancel", "Vazgeç")) } },
    )
}

@Composable
fun ConfirmDialog(title: String, text: String, action: String, onClose: () -> Unit, danger: Boolean = true, onConfirm: () -> Unit) = AlertDialog(
    onClose, title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton({ onClose(); onConfirm() }) { Text(action, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) } },
    dismissButton = { TextButton(onClose) { Text(tx("Cancel", "Vazgeç")) } },
)
