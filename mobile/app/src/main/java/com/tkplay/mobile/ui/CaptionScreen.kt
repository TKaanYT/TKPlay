package com.tkplay.mobile.ui

import com.tkplay.mobile.data.tx
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.tkplay.mobile.data.Media
import com.tkplay.mobile.data.formatTime
import com.tkplay.mobile.engine.Captions
import com.tkplay.mobile.engine.Cue
import com.tkplay.mobile.engine.Downloads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val LANGUAGES get() = listOf("tr" to tx("Turkish", "Türkçe"), "en" to tx("English", "İngilizce"), "ja" to tx("Japanese", "Japonca"), "de" to tx("German", "Almanca"), "fr" to tx("French", "Fransızca"), "es" to tx("Spanish", "İspanyolca"), "ru" to tx("Russian", "Rusça"), "ko" to tx("Korean", "Korece"), "ar" to tx("Arabic", "Arapça"), "az" to tx("Azerbaijani", "Azerice"))

object CaptionUi : ToolUi() {
    var link by mutableStateOf("")
    var language by mutableStateOf(tx("en", "tr"))
    var cues by mutableStateOf<List<Cue>>(emptyList())
        internal set
    private var name = "altyazi"
    private lateinit var app: Context
    fun init(context: Context) { app = context.applicationContext }

    fun load(url: String) {
        link = url
        work(tx("Getting the subtitles", "Altyazı alınıyor"), tx("Couldn't get the subtitles.", "Altyazı alınamadı.")) {
            cues = emptyList()
            // The language code that ends with "-orig" is the automatic subtitle in the video's own language.
            val found = Captions.fetch(app, url, listOf(language, "$language-orig"))
            checkNotNull(found) { tx("This video has no ${LANGUAGES.first { it.first == language }.second} subtitles. Try another language.", "Bu videoda ${LANGUAGES.first { it.first == language }.second} altyazı yok. Başka bir dil dene.") }
            name = "altyazi-${found.first.removeSuffix("-orig")}-${System.currentTimeMillis() / 1000}"
            cues = found.second
        }
    }

    fun file(uri: Uri) = work(tx("Reading the file", "Dosya okunuyor"), tx("Couldn't read the file.", "Dosya okunamadı.")) {
        name = fileName(app, uri)
        cues = withContext(Dispatchers.IO) { Captions.read(app.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString().removePrefix("\uFEFF") }) }
        check(cues.isNotEmpty()) { tx("No timed subtitles were found in the file. SRT, VTT and LRC are supported.", "Dosyada zamanlı altyazı bulunamadı. SRT, VTT ve LRC desteklenir.") }
    }

    fun save(ext: String) = work(tx("Saving", "Kaydediliyor"), tx("Couldn't save the file.", "Dosya kaydedilemedi.")) {
        val text = when (ext) { "srt" -> Captions.srt(cues); "vtt" -> Captions.vtt(cues); "lrc" -> Captions.lrc(cues); else -> Captions.text(cues) }
        withContext(Dispatchers.IO) { Media.saveText(app, "$name.$ext", text) }
        Downloads.messages.tryEmit(tx("Saved to Downloads/TKPlay", "İndirilenler/TKPlay klasörüne kaydedildi"))
    }
}

@Composable
fun CaptionScreen() = ToolPage(tx("Subtitles", "Altyazı")) {
    val ui = CaptionUi
    val context = LocalContext.current
    val look = LocalLook.current
    val file = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let(ui::file) }
    var all by remember(ui.cues) { mutableStateOf(false) }
    fun go() { val u = ui.link.trim(); if (u.startsWith("http")) ui.load(u) else ui.error = tx("The link must start with https://.", "Bağlantı https:// ile başlamalı.") }
    SearchField(ui.link, { ui.link = it }, tx("Video link", "Video bağlantısı"), icon = Icons.Rounded.Link, action = ImeAction.Go, onGo = ::go)
    Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        LANGUAGES.forEach { (code, label) -> FilterChip(ui.language == code, { ui.language = code; if (ui.link.startsWith("http")) ui.load(ui.link.trim()) }, { Text(label) }) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(::go, Modifier.weight(1f), enabled = ui.busy == null && ui.link.isNotBlank()) { Icon(Icons.Rounded.Subtitles, null, Modifier.size(20.dp)); Text(tx(" Get subtitles", " Altyazıyı al")) }
        OutlinedButton({ file.launch("*/*") }, Modifier.weight(1f), enabled = ui.busy == null) { Text(tx("Open file", "Dosya aç")) }
    }
    ToolStatus(ui)
    if (ui.cues.isNotEmpty()) {
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ copyText(context, Captions.text(ui.cues)) }) { Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp)); Text(tx(" Copy text", " Metni kopyala")) }
            listOf("srt", "vtt", "lrc", "txt").forEach { e -> OutlinedButton({ ui.save(e) }, enabled = ui.busy == null) { Text(e.uppercase()) } }
        }
        Column {
            (if (all) ui.cues else ui.cues.take(60)).forEach { q ->
                Row(Modifier.fillMaxWidth().clickable(onClickLabel = tx("Copy line", "Satırı kopyala")) { copyText(context, q.text) }.padding(vertical = 6.dp)) {
                    Text(formatTime(q.start.toLong()), Modifier.width(58.dp), style = MaterialTheme.typography.bodyMedium, color = look.dim)
                    Text(q.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                }
            }
            if (!all && ui.cues.size > 60) TextButton({ all = true }) { Text(tx("Show all (${ui.cues.size} lines)", "Tamamını göster (${ui.cues.size} satır)")) }
        }
    }
}
