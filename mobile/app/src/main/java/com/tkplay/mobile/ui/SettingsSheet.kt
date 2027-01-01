package com.tkplay.mobile.ui

import com.tkplay.mobile.data.Lang
import com.tkplay.mobile.data.percent
import com.tkplay.mobile.data.tx
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tkplay.mobile.data.Background
import com.tkplay.mobile.data.Settings
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Engine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val SOLIDS = listOf(0xFF10131C, 0xFF0B1F2A, 0xFF1A1030, 0xFF2A0F1C, 0xFF0E2417, 0xFF2A1A0B, 0xFF1C1C1E, 0xFF000000)

/** Name, value and a thin slider. */
@Composable
fun ValueSlider(title: String, text: String, value: Float, range: ClosedFloatingPointRange<Float>, step: Float, hint: String? = null, set: (Float) -> Unit) {
    val span = range.endInclusive - range.start
    Column(Modifier.padding(top = 10.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        if (hint != null) Text(hint, style = MaterialTheme.typography.bodyMedium, color = LocalLook.current.dim)
        ThinSlider((value - range.start) / span, { set((range.start + (it * span / step).roundToInt() * step).coerceIn(range)) }, {})
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsSheet() = Sheet({ Nav.settingsOpen.value = false }) { close ->
    val data by Store.data.collectAsStateWithLifecycle()
    val s = data.settings
    val look = LocalLook.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun set(change: (Settings) -> Settings) = Store.settings(change)
    @Composable fun Section(t: String) = Text(t, Modifier.padding(top = 26.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)

    val image = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            set { it.copy(background = Background.IMAGE, backgroundImage = uri.toString()) }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val ok = runCatching { withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Store.backup().toByteArray()) } } }.isSuccess
            Downloads.messages.tryEmit(if (ok) tx("Backup saved", "Yedek kaydedildi") else tx("Couldn't save the backup", "Yedek kaydedilemedi"))
        }
    }
    var restoring by remember { mutableStateOf<android.net.Uri?>(null) }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { restoring = it }
    restoring?.let { uri ->
        ConfirmDialog(tx("Restore the backup?", "Yedek geri yüklensin mi?"), tx("Your playlists, favorites and settings are replaced with the ones in the backup. Downloaded files aren't touched.", "Listelerin, favorilerin ve ayarların yedektekilerle değişir. İndirilen dosyalara dokunulmaz."), tx("Restore", "Geri yükle"), { restoring = null }) {
            scope.launch {
                val ok = runCatching { withContext(Dispatchers.IO) { Store.restore(readText(context, uri)) } }.isSuccess
                Downloads.messages.tryEmit(if (ok) tx("Backup restored", "Yedek geri yüklendi") else tx("This file isn't a TKPlay backup", "Bu dosya TKPlay yedeği değil"))
            }
        }
    }

    Column(Modifier.padding(horizontal = 24.dp)) {
        Text(tx("Settings", "Ayarlar"), style = MaterialTheme.typography.headlineSmall)
        Choices("Language / Dil", listOf("auto" to tx("Automatic", "Otomatik"), "en" to "English", "tr" to "Türkçe"), s.language) { v -> set { it.copy(language = v) } }
        var category by remember(Lang.turkish) { mutableStateOf((THEMES.firstOrNull { it.id == s.theme } ?: THEMES[0]).category) }
        Choices(tx("Theme", "Tema"), THEMES.map { it.category }.distinct().map { it to it }, category) { category = it }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
            THEMES.filter { it.category == category }.forEach { t ->
                val on = s.theme == t.id
                Column(Modifier.width(74.dp).clickable(onClickLabel = t.name) { set { it.copy(theme = t.id) } }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Color(t.primary), Color(t.glowB), Color(t.bg2))))
                            .border(if (on) 3.dp else 1.dp, if (on) Color.White else look.line, CircleShape),
                        Alignment.Center,
                    ) { if (on) Icon(Icons.Rounded.Check, tx("Selected", "Seçili"), tint = Color.White) }
                    Text(t.name, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = look.dim, textAlign = TextAlign.Center, minLines = 2, maxLines = 2)
                }
            }
        }
        Toggle(tx("Pure black (AMOLED)", "Tam siyah (AMOLED)"), tx("Saves battery on OLED screens", "OLED ekranlarda pil tasarrufu sağlar"), s.amoled) { v -> set { it.copy(amoled = v) } }
        if (!s.amoled) {
            Choices(tx("Background", "Arka plan"), Background.entries.map { it to it.label }, s.background) { v ->
                if (v == Background.IMAGE) image.open(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) else set { it.copy(background = v) }
            }
            if (s.background == Background.SOLID) FlowRow(Modifier.padding(top = 10.dp), Arrangement.spacedBy(10.dp)) {
                SOLIDS.forEach { v ->
                    Box(Modifier.size(38.dp).clip(CircleShape).background(Color(v)).border(if (s.solidColor == v) 3.dp else 1.dp, if (s.solidColor == v) Color.White else look.line, CircleShape).clickable(onClickLabel = tx("Choose color", "Renk seç")) { set { it.copy(solidColor = v) } })
                }
            }
            if (s.background == Background.IMAGE || s.background == Background.ART) {
                ValueSlider(tx("Dimming", "Karartma"), percent(s.dim), s.dim.toFloat(), 0f..90f, 5f) { v -> set { it.copy(dim = v.toInt()) } }
                if (android.os.Build.VERSION.SDK_INT >= 31) ValueSlider(tx("Blur", "Bulanıklık"), "${s.blur}", s.blur.toFloat(), 0f..30f, 1f) { v -> set { it.copy(blur = v.toInt()) } }
            }
            ValueSlider(tx("Card opacity", "Kart opaklığı"), percent(s.cardOpacity), s.cardOpacity.toFloat(), 20f..100f, 5f) { v -> set { it.copy(cardOpacity = v.toInt()) } }
        }
        Choices(tx("Corners", "Köşeler"), listOf(0 to tx("Sharp", "Keskin"), 1 to tx("Balanced", "Dengeli"), 2 to tx("Soft", "Yumuşak")), s.corners) { v -> set { it.copy(corners = v) } }
        Choices(tx("List density", "Liste sıklığı"), listOf(0 to tx("Compact", "Sıkı"), 1 to "Normal", 2 to tx("Roomy", "Ferah")), s.density) { v -> set { it.copy(density = v) } }
        Toggle(tx("Show covers in lists", "Listelerde kapak göster"), null, s.showCovers) { v -> set { it.copy(showCovers = v) } }

        Section(tx("Download", "İndirme"))
        AudioChoices(s.download) { v -> set { it.copy(download = v) } }
        Choices(tx("Video resolution", "Video çözünürlüğü"), HEIGHTS, s.download.videoHeight) { v -> set { it.copy(download = it.download.copy(videoHeight = v)) } }
        Choices(tx("Downloads at the same time", "Aynı anda inen parça"), (1..5).map { it to "$it" }, s.parallel) { v -> set { it.copy(parallel = v) }; Downloads.pump() }
        Choices(tx("Retry after an error", "Hata olunca yeniden dene"), listOf(0 to tx("Tries", "Deneme"), 2 to tx("2 times", "2 kez"), 5 to tx("5 times", "5 kez")), s.retries) { v -> set { it.copy(retries = v) } }
        Choices(tx("Speed limit", "Hız sınırı"), listOf(0 to tx("None", "Yok"), 512 to tx("512 KB/s", "512 KB/sn"), 1024 to tx("1 MB/s", "1 MB/sn"), 2048 to tx("2 MB/s", "2 MB/sn"), 5120 to tx("5 MB/s", "5 MB/sn")), s.speedLimit) { v -> set { it.copy(speedLimit = v) } }
        Toggle(tx("Download only on Wi-Fi", "Yalnızca Wi-Fi ile indir"), tx("Downloads don't start on mobile data", "Mobil veriyle indirme başlatılmaz"), s.wifiOnly) { v -> set { it.copy(wifiOnly = v) } }
        Toggle(tx("Use the browser sign-in", "Tarayıcı oturumunu kullan"), tx("For age-restricted videos, the download engine gets the sign-in you made in the browser. Your account could be restricted; keep this off unless you need it.", "Yaş sınırlı videolar için tarayıcıda açtığın oturum indirme motoruna verilir. Hesabının kısıtlanma olasılığı vardır; gerekmedikçe kapalı tut."), s.useBrowserLogin) { v -> set { it.copy(useBrowserLogin = v) } }
        Toggle(tx("Suggest the copied link", "Kopyalanan bağlantıyı öner"), tx("If the clipboard has a link, it shows on the Search screen", "Panoda bağlantı varsa Ara ekranında gösterilir"), s.watchClipboard) { v -> set { it.copy(watchClipboard = v) } }

        Section(tx("Playback", "Çalma"))
        Choices(tx("Online video quality", "Çevrimiçi video kalitesi"), HEIGHTS.take(4), s.streamHeight) { v -> set { it.copy(streamHeight = v) } }
        Toggle(tx("Keep playing when a video opens", "Video açılınca müzik durmasın"), tx("The music goes on together with the sound of other apps. It still pauses for calls and alarms.", "Müzik diğer uygulamaların sesiyle birlikte çalar. Arama ve alarmda yine durur."), s.mixAudio) { v -> set { it.copy(mixAudio = v) } }

        Section(tx("Backup", "Yedek"))
        Text(tx("Playlists, favorites, bookmarks and settings are kept in one file.", "Listeler, favoriler, yer imleri ve ayarlar tek dosyada saklanır."), style = MaterialTheme.typography.bodyMedium, color = look.dim)
        Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(10.dp)) {
            OutlinedButton({ save.open("TKPlay-yedek.json") }) { Text(tx("Back up", "Yedekle")) }
            OutlinedButton({ load.open(arrayOf("application/json", "application/octet-stream", "text/plain")) }) { Text(tx("Restore", "Geri yükle")) }
        }

        Section(tx("Download engine", "İndirme motoru"))
        val version by Engine.version.collectAsStateWithLifecycle()
        val updating by Engine.updating.collectAsStateWithLifecycle()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("yt-dlp ${version.ifEmpty { tx("getting ready", "hazırlanıyor") }}\n" + tx("Update it if songs don't open.", "Şarkılar açılmıyorsa güncelle."), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = look.dim)
            if (updating) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
            else TextButton({
                scope.launch {
                    runCatching { Engine.update() }
                        .onSuccess { Downloads.messages.tryEmit(if (it) tx("Engine updated", "Motor güncellendi") else tx("The engine is already up to date", "Motor zaten güncel")) }
                        .onFailure { Downloads.messages.tryEmit(it.message ?: tx("Couldn't update", "Güncellenemedi")) }
                }
            }) { Text(tx("Update", "Güncelle")) }
        }
        Section(tx("TKPlay version", "TKPlay sürümü"))
        Toggle(tx("Automatic updates", "Otomatik güncelleme"), tx("New versions are found on GitHub and downloaded over Wi-Fi. You choose when to install.", "Yeni sürümler GitHub'da bulunup Wi-Fi ile indirilir. Ne zaman kurulacağını sen seçersin."), s.autoUpdate) { v -> set { it.copy(autoUpdate = v) } }
        UpdateRow()
        TextButton(close, Modifier.align(Alignment.End).padding(top = 14.dp)) { Text(tx("Close", "Kapat")) }
    }
}
