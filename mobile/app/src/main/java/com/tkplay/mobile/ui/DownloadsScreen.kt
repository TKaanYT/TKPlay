package com.tkplay.mobile.ui

import com.tkplay.mobile.data.percent
import com.tkplay.mobile.data.tx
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tkplay.mobile.data.DlStatus
import com.tkplay.mobile.data.Download
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.player.PlayerState

@Composable
fun DownloadsScreen() {
    val data by Store.data.collectAsStateWithLifecycle()
    val now by PlayerState.now.collectAsStateWithLifecycle()
    val recent = data.library.take(30)
    Column(Modifier.fillMaxSize()) {
        ScreenTitle(tx("Downloads", "İndirmeler")) {
            val waiting = data.downloads.count { it.status == DlStatus.PAUSED || it.status == DlStatus.FAILED }
            if (waiting > 0) TextButton(Downloads::resumeAll) { Text(tx("Resume", "Sürdür")) }
            if (data.downloads.size > waiting) TextButton(Downloads::pauseAll) { Text(tx("Pause", "Duraklat")) }
            IconButton({ Nav.settingsOpen.value = true }) { Icon(Icons.Rounded.Settings, tx("Settings", "Ayarlar"), tint = LocalLook.current.dim) }
        }
        if (data.downloads.isEmpty() && recent.isEmpty())
            return@Column Empty(tx("No downloads", "İndirme yok"), tx("Tap the download button next to a song. Files are saved to Music/TKPlay.", "Bir şarkının yanındaki indirme düğmesine dokun. Dosyalar Müzik/TKPlay klasörüne kaydedilir.")) { Button({ Nav.tab.value = Tab.SEARCH }) { Text(tx("Go to search", "Aramaya git")) } }
        LazyColumn(contentPadding = PaddingValues(bottom = 20.dp)) {
            items(data.downloads, key = { it.id }) { DownloadRow(it, Modifier.animateItem()) }
            if (recent.isNotEmpty()) {
                item { SectionTitle(tx("Finished", "Tamamlananlar")) }
                itemsIndexed(recent, key = { _, t -> t.id }) { i, t ->
                    TrackRow(t, now.track?.id == t.id, now.playing, modifier = Modifier.animateItem(), onMenu = { Nav.menu.value = MenuFor(t) }) { PlayerState.play(recent, i) }
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(d: Download, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val look = LocalLook.current
    val context = LocalContext.current
    val failed = d.status == DlStatus.FAILED
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(coverModel(d.track), Modifier.size(54.dp).clip(RoundedCornerShape(12.dp)))
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(d.track.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            when {
                failed || d.status == DlStatus.QUEUED -> Unit
                d.status == DlStatus.RUNNING && d.progress <= 0f || d.status == DlStatus.SAVING ->
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(4.dp), trackColor = look.line)
                else -> LinearProgressIndicator({ d.progress }, Modifier.fillMaxWidth().height(4.dp), trackColor = look.line, drawStopIndicator = {})
            }
            Spacer(Modifier.height(5.dp))
            val kind = if (d.kind == Kind.AUDIO) d.options.audioFormat.uppercase() else "Video ${d.options.videoHeight}p"
            val status = when (d.status) {
                DlStatus.QUEUED -> tx("In the queue", "Sırada")
                DlStatus.RUNNING -> if (d.progress > 0f && d.progress < 1f) "${percent((d.progress * 100).toInt())}  ·  ${d.detail}" else d.detail
                else -> d.detail
            }
            Text("$kind  ·  $status", style = MaterialTheme.typography.bodyMedium, maxLines = if (failed) 5 else 1, overflow = TextOverflow.Ellipsis, color = if (failed) c.error else look.dim)
            if (failed) TextButton({ copyText(context, songName(d.track)) }, contentPadding = PaddingValues(0.dp)) { Text(tx("Copy song name", "Şarkının adını kopyala")) }
        }
        when (d.status) {
            DlStatus.QUEUED, DlStatus.RUNNING -> IconButton({ Downloads.pause(d.id) }) { Icon(Icons.Rounded.Pause, tx("Pause", "Duraklat")) }
            DlStatus.PAUSED -> IconButton({ Downloads.resume(d.id) }) { Icon(Icons.Rounded.PlayArrow, tx("Resume", "Sürdür"), tint = c.primary) }
            DlStatus.FAILED -> IconButton({ Downloads.resume(d.id) }) { Icon(Icons.Rounded.Refresh, tx("Try again", "Yeniden dene"), tint = c.primary) }
            DlStatus.SAVING -> Unit
        }
        if (d.status != DlStatus.SAVING) IconButton({ Downloads.remove(d.id) }) { Icon(Icons.Rounded.Close, tx("Cancel", "İptal et"), tint = look.dim) }
    }
}
