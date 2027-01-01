package com.tkplay.mobile.ui

import com.tkplay.mobile.data.tx
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tkplay.mobile.data.Aspect
import com.tkplay.mobile.data.DlOptions
import com.tkplay.mobile.data.Fit
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.engine.Covers
import com.tkplay.mobile.engine.Downloads

/** A title and chips to choose from. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Choices(title: String?, options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit) {
    if (title != null) Text(title, Modifier.padding(top = 14.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (v, label) -> FilterChip(v == selected, { onPick(v) }, { Text(label) }) }
    }
}

@Composable
fun Toggle(title: String, detail: String?, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { set(!on) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = LocalLook.current.dim)
        }
        Switch(on, set)
    }
}

val AUDIO_FORMATS = listOf("mp3" to "MP3", "m4a" to "M4A", "opus" to "OPUS", "flac" to "FLAC", "wav" to "WAV")
val HEIGHTS = listOf(360, 480, 720, 1080, 1440, 2160).map { it to if (it == 2160) "4K" else "${it}p" }

@Composable
fun AudioChoices(o: DlOptions, set: (DlOptions) -> Unit) {
    Choices(tx("Format", "Biçim"), AUDIO_FORMATS, o.audioFormat) { set(o.copy(audioFormat = it)) }
    if (o.audioFormat in listOf("mp3", "m4a", "opus")) Choices(tx("Quality", "Kalite"), listOf(320 to "320 kbps", 192 to "192 kbps", 128 to "128 kbps"), o.audioBitrate) { set(o.copy(audioBitrate = it)) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadSheet(tracks: List<Track>) = Sheet({ Nav.download.value = null }) { close ->
    val data by Store.data.collectAsStateWithLifecycle()
    val look = LocalLook.current
    val o = data.settings.download
    fun set(v: DlOptions) = Store.settings { it.copy(download = v) }
    var kind by remember { mutableStateOf(if (tracks.size == 1) tracks[0].kind else Kind.AUDIO) }
    var cover by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var more by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val missing = remember(data.library, data.downloads, kind, cover) { if (cover) tracks.filter { it.webUrl != null }.distinctBy { it.key } else Downloads.missing(tracks, kind) }
    var skipped by remember(kind, cover) { mutableStateOf(emptySet<String>()) }
    val chosen = missing.filter { it.key !in skipped }

    if (tracks.size == 1) SheetTrack(tracks[0])
    else Text(tx("Download ${tracks.size} tracks", "${tracks.size} parçayı indir"), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
    Column(Modifier.padding(horizontal = 24.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(Kind.AUDIO to tx("Music", "Müzik"), Kind.VIDEO to "Video", null to tx("Cover", "Kapak")).forEachIndexed { i, (k, label) ->
                SegmentedButton(if (k == null) cover else !cover && kind == k, { cover = k == null; if (k != null) kind = k }, SegmentedButtonDefaults.itemShape(i, 3)) { Text(label) }
            }
        }
        if (tracks.size > 1) {
            val have = tracks.size - missing.size
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (cover) tx("${chosen.size} covers to download", "${chosen.size} kapak inecek") else if (have > 0) tx("$have already here, ${chosen.size} tracks to download", "$have tanesi zaten var, ${chosen.size} parça inecek") else tx("${chosen.size} tracks to download", "${chosen.size} parça inecek"), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = look.dim)
                if (missing.size > 1) TextButton({ picking = !picking }) { Text(if (picking) tx("Hide the list", "Listeyi gizle") else tx("Choose tracks", "Parça seç")) }
            }
            if (picking) missing.forEach { t ->
                val on = t.key !in skipped
                fun flip() { skipped = if (on) skipped + t.key else skipped - t.key }
                Row(Modifier.fillMaxWidth().clickable { flip() }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(on, { flip() })
                    Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (cover) Text(
            tx("Only the cover picture is saved, in the largest size the site has. The video isn't downloaded.", "Yalnızca kapak fotoğrafı, sitedeki en büyük boyutuyla kaydedilir. Video indirilmez."),
            Modifier.padding(top = 14.dp), style = MaterialTheme.typography.bodyMedium, color = look.dim,
        )
        else if (kind == Kind.AUDIO) AudioChoices(o, ::set)
        else {
            Choices(tx("Resolution", "Çözünürlük"), HEIGHTS, o.videoHeight) { set(o.copy(videoHeight = it)) }
        }
        Row(Modifier.fillMaxWidth().clickable { more = !more }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tx("More options", "Diğer seçenekler"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Icon(if (more) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (more) tx("Hide", "Gizle") else tx("Show", "Göster"), tint = look.dim)
        }
        if (more) {
            if (cover) Unit
            else if (kind == Kind.VIDEO) {
                Choices(tx("File type", "Dosya türü"), listOf("mp4" to "MP4", "mkv" to "MKV", "webm" to "WEBM"), o.container) { set(o.copy(container = it)) }
                Choices(tx("Aspect ratio", "Görüntü oranı"), Aspect.entries.map { it to it.label }, o.aspect) { set(o.copy(aspect = it)) }
                if (o.aspect == Aspect.CUSTOM) Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(10.dp)) {
                    listOf(tx("Width", "Genişlik") to o.customWidth, tx("Height", "Yükseklik") to o.customHeight).forEachIndexed { i, (label, v) ->
                        OutlinedTextField(
                            v.toString(), { s -> s.toIntOrNull()?.let { n -> set(if (i == 0) o.copy(customWidth = n) else o.copy(customHeight = n)) } }, Modifier.weight(1f),
                            label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                }
                if (o.aspect != Aspect.ORIGINAL) {
                    Choices(tx("Fit", "Sığdırma"), Fit.entries.map { it to it.label }, o.fit) { set(o.copy(fit = it)) }
                    Text(tx("Changing the ratio re-encodes the video on the phone; long videos take a while.", "Oran değiştirmek videoyu telefonda yeniden kodlar; uzun videolarda zaman alır."), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium, color = look.dim)
                }
                Spacer(Modifier.height(8.dp))
                Toggle(tx("Add subtitles", "Altyazıları ekle"), tx("Turkish, English and Japanese subtitles go inside the video", "Türkçe, İngilizce ve Japonca altyazı videonun içine konur"), o.subtitles) { set(o.copy(subtitles = it)) }
            } else {
                Toggle(tx("Add cover image", "Kapak resmi ekle"), if (o.audioFormat == "wav") tx("WAV files can't hold a cover", "WAV dosyası kapak taşıyamaz") else null, o.cover) { set(o.copy(cover = it)) }
                Toggle(tx("Save the lyrics too", "Sözleri de kaydet"), tx("An SRT/LRC file goes to Downloads/TKPlay", "SRT/LRC dosyası İndirilenler/TKPlay klasörüne konur"), o.subtitles) { set(o.copy(subtitles = it)) }
            }
            if (!cover) Toggle(tx("Add song info", "Şarkı bilgilerini ekle"), tx("The title, artist and date are written to the file", "Ad, sanatçı ve tarih dosyaya yazılır"), o.tags) { set(o.copy(tags = it)) }
            OutlinedTextField(o.folder, { set(o.copy(folder = it.take(60))) }, Modifier.fillMaxWidth().padding(top = 6.dp), label = { Text(tx("Subfolder (optional)", "Alt klasör (isteğe bağlı)")) }, singleLine = true)
        }
        Spacer(Modifier.height(12.dp))
        val done = missing.isEmpty()
        Button({ close(); if (cover) Covers.save(context, chosen, o.folder) else Downloads.add(chosen, kind) }, Modifier.fillMaxWidth().height(52.dp), enabled = chosen.isNotEmpty()) {
            Icon(if (done) Icons.Rounded.CheckCircle else Icons.Rounded.Download, null); Spacer(Modifier.width(10.dp))
            Text(
                when {
                    cover -> if (tracks.size == 1) tx("Download cover", "Kapağı indir") else tx("Download covers", "Kapakları indir")
                    done && tracks.size == 1 && data.downloads.any { it.track.key == tracks[0].key && it.kind == kind } -> tx("In the download queue", "İndirme sırasında")
                    done -> if (tracks.size == 1) tx("Already downloaded", "Zaten indirildi") else tx("Everything is already downloaded", "Hepsi zaten indirildi")
                    kind == Kind.AUDIO -> tx("Download music", "Müziği indir")
                    else -> tx("Download video", "Videoyu indir")
                }
            )
        }
        Text(
            (if (cover) tx("Pictures", "Resimler") else if (kind == Kind.AUDIO) tx("Music", "Müzik") else tx("Movies", "Filmler")).plus("/TKPlay").plus(if (o.folder.isBlank()) "" else "/" + o.folder).let { tx("Saved to $it.", "$it klasörüne kaydedilir.") } + if (kind == Kind.VIDEO && !cover) tx(" If this quality isn't available, the closest lower one is used.", " Bu kalite yoksa en yakın düşüğü iner.") else "",
            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = look.dim,
        )
    }
}
