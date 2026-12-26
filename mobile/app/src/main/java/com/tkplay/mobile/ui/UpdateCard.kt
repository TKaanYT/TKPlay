package com.tkplay.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tkplay.mobile.BuildConfig
import com.tkplay.mobile.data.DlStatus
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.percent
import com.tkplay.mobile.data.tx
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Updates
import kotlinx.coroutines.launch

/** Above the bottom bar: a newer version is downloaded, install it now or later. */
@Composable
fun UpdateCard() {
    val update by Updates.found.collectAsStateWithLifecycle()
    val later by Updates.later.collectAsStateWithLifecycle()
    val data by Store.data.collectAsStateWithLifecycle()
    val u = update?.takeIf { it.file != null && it.version != later } ?: return
    val look = LocalLook.current
    Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 6.dp)) {
        Text(tx("TKPlay ${u.version} is ready", "TKPlay ${u.version} hazır"), style = MaterialTheme.typography.titleMedium)
        if (u.notes.isNotEmpty()) Text(u.notes, Modifier.padding(top = 2.dp, end = 8.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Text(
            if (data.downloads.any { it.status == DlStatus.RUNNING || it.status == DlStatus.SAVING }) tx("Downloads are running. Wait for them to finish, because updating closes TKPlay.", "İndirmeler sürüyor. Güncelleme TKPlay'i kapatacağı için bitmelerini bekle.")
            else tx("TKPlay closes while it updates. Open it again afterwards.", "TKPlay güncellenirken kapanır. Bitince yeniden aç."),
            Modifier.padding(top = 2.dp, end = 8.dp), style = MaterialTheme.typography.bodyMedium, color = look.dim,
        )
        Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically) {
            TextButton({ Updates.later.value = u.version }) { Text(tx("Later", "Sonra")) }
            Button(Updates::install, Modifier.padding(start = 6.dp)) { Text(tx("Update", "Güncelle")) }
        }
    }
}

/** The version line of the settings: check by hand, follow the download, install. */
@Composable
fun UpdateRow() {
    val update by Updates.found.collectAsStateWithLifecycle()
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val u = update
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                u == null -> "TKPlay ${BuildConfig.VERSION_NAME}"
                u.file == null -> tx("Downloading ${u.version}: ${percent(u.progress)}", "${u.version} indiriliyor: ${percent(u.progress)}")
                else -> tx("TKPlay ${u.version} is ready", "TKPlay ${u.version} hazır")
            },
            Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = LocalLook.current.dim,
        )
        when {
            u?.file != null -> TextButton(Updates::install) { Text(tx("Update", "Güncelle")) }
            busy || u != null -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
            else -> TextButton({
                busy = true
                scope.launch {
                    runCatching { Updates.check() }
                        .onSuccess { if (it == null) Downloads.messages.tryEmit(tx("This is the newest version", "En yeni sürümü kullanıyorsun")) }
                        .onFailure { Downloads.messages.tryEmit(it.message.orEmpty()) }
                    busy = false
                }
            }) { Text(tx("Check for updates", "Güncellemeleri denetle")) }
        }
    }
}
