package com.tkplay.mobile.ui

import com.tkplay.mobile.data.tx
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tkplay.mobile.data.DlOptions
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Media
import com.tkplay.mobile.data.Recognized
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.engine.Copyright
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Engine
import com.tkplay.mobile.engine.Ffmpeg
import com.tkplay.mobile.engine.ListenService
import com.tkplay.mobile.engine.Recorder
import com.tkplay.mobile.engine.Shazam
import com.tkplay.mobile.engine.Work
import com.tkplay.mobile.engine.friendly
import com.tkplay.mobile.engine.identify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** A tool's screen: the job that continues when the tab changes, what it does, and its error. */
abstract class ToolUi {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    protected var job: Job? = null
    var busy by mutableStateOf<String?>(null)
        protected set
    var progress by mutableStateOf<Float?>(null)
        protected set
    var error by mutableStateOf<String?>(null)

    protected fun work(label: String, fallback: String, block: suspend () -> Unit) {
        job?.cancel()
        busy = label; progress = null; error = null
        job = scope.launch {
            val me = coroutineContext[Job]
            try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { error = friendly(e, fallback) } finally { if (job === me) { busy = null; progress = null } }
        }
    }

    open fun stop() { job?.cancel(); job = null; busy = null; progress = null }
}

/** The file's visible name, without its extension. */
suspend fun fileName(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    runCatching { context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
        ?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: tx("File", "Dosya")
}

/** Reads a small text file. A song or video chosen by mistake would fill the phone's memory and close the app. */
fun readText(context: Context, uri: Uri): String {
    val limit = 20 * 1024 * 1024
    val out = java.io.ByteArrayOutputStream()
    context.contentResolver.openInputStream(uri)!!.use { input ->
        val part = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(part)
            if (n < 0) break
            out.write(part, 0, n)
            check(out.size() <= limit) { tx("This file is too big to be a text file.", "Bu dosya metin dosyası olamayacak kadar büyük.") }
        }
    }
    return out.toByteArray().decodeToString()
}

private class Info(val tool: Tool, val icon: ImageVector, val name: String, val text: String)

private val TOOLS = listOf(
    Info(Tool.RECOGNIZE, Icons.Rounded.Radar, tx("Music Finder", "Müzik Bul"), tx("Recognizes the playing song from the microphone, the phone's sound or a file", "Çalan şarkıyı mikrofondan, telefonun sesinden ya da dosyadan tanır")),
    Info(Tool.COPYRIGHT, Icons.Rounded.Gavel, tx("Copyright Check", "Telif Kontrolü"), tx("Shows how risky it is to use a song in your video", "Bir müziği videonda kullanmanın riskini gösterir")),
    Info(Tool.CAPTIONS, Icons.Rounded.Subtitles, tx("Subtitles", "Altyazı"), tx("Reads a video's subtitles, copies them and saves them to a file", "Videonun altyazısını okur, kopyalar ve dosyaya kaydeder")),
    Info(Tool.CONVERT, Icons.Rounded.Transform, tx("Converter", "Dönüştürücü"), tx("Turns video or sound on the phone into MP3, M4A, FLAC and more", "Telefondaki video ya da sesi MP3, M4A, FLAC ve diğerlerine çevirir")),
)

@Composable
fun ToolsScreen() {
    val tool by Nav.tool.collectAsStateWithLifecycle()
    val look = LocalLook.current
    val c = MaterialTheme.colorScheme
    when (tool) {
        Tool.RECOGNIZE -> RecognizeScreen()
        Tool.COPYRIGHT -> CopyrightScreen()
        Tool.CAPTIONS -> CaptionScreen()
        Tool.CONVERT -> ConvertScreen()
        null -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            ScreenTitle(tx("Tools", "Araçlar"))
            TOOLS.forEach { t ->
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(look.card).clickable { Nav.tool.value = t.tool }.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(54.dp, 50.dp).clip(SlimeShape).background(c.primary.copy(alpha = 0.18f)), Alignment.Center) { Icon(t.icon, null, tint = c.primary) }
                    Column(Modifier.weight(1f).padding(start = 16.dp)) {
                        Text(t.name, style = MaterialTheme.typography.titleMedium)
                        Text(t.text, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = look.dim)
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

/** A tool page: back button, title, scrolling content. */
@Composable
fun ToolPage(title: String, content: @Composable ColumnScope.() -> Unit) {
    BackHandler { Nav.tool.value = null }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ Nav.tool.value = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tx("Back to Tools", "Araçlara dön")) }
            Text(title, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.headlineSmall)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), Arrangement.spacedBy(14.dp), content = content)
    }
}

/** The running job's name, progress and stop button; or the last error. */
@Composable
fun ToolStatus(ui: ToolUi, onStop: () -> Unit = ui::stop) {
    val busy = ui.busy
    val error = ui.error
    if (busy != null) Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
            Text(busy, Modifier.weight(1f).padding(horizontal = 14.dp), style = MaterialTheme.typography.bodyLarge)
            IconButton(onStop) { Icon(Icons.Rounded.Close, tx("Stop", "Durdur")) }
        }
        ui.progress?.let { LinearProgressIndicator({ it }, Modifier.fillMaxWidth().padding(top = 12.dp), trackColor = LocalLook.current.line, drawStopIndicator = {}) }
    } else if (error != null) Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.error.copy(alpha = 0.14f)).padding(start = 16.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(error, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
        IconButton({ ui.error = null }) { Icon(Icons.Rounded.Close, tx("Close error", "Hatayı kapat")) }
    }
}

// ------------------------------------------------------------------ Music finder

object RecognizeUi : ToolUi() {
    var result by mutableStateOf<Recognized?>(null)
    var phone by mutableStateOf(false)
        private set

    fun mic() = work(tx("Listening", "Dinleniyor"), "Dinlenemedi.") { result = null; finish(Result.success(identify())) }

    fun phoneSound(context: Context, permit: android.content.Intent) {
        stop(); result = null; error = null; phone = true; busy = tx("Listening to the phone's sound. Open the app that plays the music.", "Telefonun sesi dinleniyor. Müziği çalan uygulamayı aç.")
        ListenService.start(context, permit)
    }

    fun file(uri: String) = work(tx("Listening to the file", "Dosya dinleniyor"), tx("Couldn't read the file.", "Dosya okunamadı.")) { result = null; finish(Result.success(Ffmpeg.withFile(uri) { Shazam.recognizeFile(it) })) }

    fun finish(r: Result<Recognized?>) {
        val found = r.getOrNull()
        if (phone) { phone = false; busy = null }
        result = found
        if (found != null) Store.remember(found)
        else error = r.exceptionOrNull()?.let { friendly(it, tx("Couldn't reach Shazam.", "Shazam'a ulaşılamadı.")) } ?: tx("Shazam didn't recognize this sound. Try another part of the song, or move closer.", "Shazam bu sesi tanımadı. Şarkının başka bir yerinde ya da daha yakından tekrar dene.")
    }

    fun stopped() { if (phone) { phone = false; busy = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecognizeScreen() = ToolPage(tx("Music Finder", "Müzik Bul")) {
    val data by Store.data.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val look = LocalLook.current
    val ui = RecognizeUi
    var fromPhone by rememberSaveable { mutableStateOf(false) }
    val share = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> r.data?.takeIf { r.resultCode == android.app.Activity.RESULT_OK }?.let { ui.phoneSound(context, it) } }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let { u -> ui.file(u.toString()) } }
    fun listen() {
        if (!fromPhone) return ui.mic()
        val manager = context.getSystemService(MediaProjectionManager::class.java)
        share.launch(if (Build.VERSION.SDK_INT >= 34) manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) else manager.createScreenCaptureIntent())
    }
    val allow = rememberPermission(Manifest.permission.RECORD_AUDIO) { if (it) listen() }

    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        SegmentedButton(!fromPhone, { fromPhone = false }, SegmentedButtonDefaults.itemShape(0, 2), icon = { Icon(Icons.Rounded.Mic, null, Modifier.size(18.dp)) }) { Text(tx("Microphone", "Mikrofon")) }
        SegmentedButton(fromPhone, { fromPhone = true }, SegmentedButtonDefaults.itemShape(1, 2), icon = { Icon(Icons.Rounded.PhoneAndroid, null, Modifier.size(18.dp)) }) { Text(tx("Phone's sound", "Telefonun sesi")) }
    }
    Radar(ui.busy != null) { if (ui.busy != null) { if (ui.phone) ListenService.stop(context); ui.stopped(); ui.stop() } else allow() }
    Text(
        ui.busy ?: if (fromPhone) tx("Listens to the sound playing in another app. Android asks for permission to share the screen; the picture isn't captured, only the sound is heard.", "Başka bir uygulamada çalan sesi dinler. Android ekran paylaşma izni sorar; ekranın görüntüsü alınmaz, yalnızca ses dinlenir.") else tx("Tap and hold the phone close to the music.", "Dokun ve telefonu müziğe yaklaştır."),
        Modifier.fillMaxWidth().padding(horizontal = 12.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, color = look.dim,
    )
    if (ui.busy == null) ToolStatus(ui)
    ui.result?.let { Found(it) }
    OutlinedButton({ file.open("*/*") }, Modifier.fillMaxWidth(), enabled = ui.busy == null) { Icon(Icons.Rounded.AudioFile, null); Text(tx("  Find from a file", "  Dosyadan bul")) }
    val old = data.recognized.filter { it != ui.result }
    if (old.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tx("History", "Geçmiş"), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton({ Store.update { it.copy(recognized = emptyList()) } }) { Text(tx("Clear", "Temizle")) }
        }
        old.forEach { r ->
            Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { ui.result = r; ui.error = null }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(r.cover, Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)))
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Text(r.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(r.artist, style = MaterialTheme.typography.bodyMedium, color = look.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The listen button: rings that grow with the level. */
@Composable
private fun Radar(on: Boolean, onClick: () -> Unit) = Box(Modifier.fillMaxWidth().height(220.dp), Alignment.Center) {
    val c = MaterialTheme.colorScheme.primary
    val level by Recorder.level.collectAsStateWithLifecycle()
    val loud by animateFloatAsState(level, tween(120), label = "seviye")
    if (on) {
        val turn = rememberInfiniteTransition(label = "radar")
        val at by turn.animateFloat(0f, 1f, infiniteRepeatable(tween(2200), RepeatMode.Restart), label = "halka")
        Canvas(Modifier.fillMaxSize()) {
            for (i in 0..2) {
                val f = (at + i / 3f) % 1f
                drawCircle(c.copy(alpha = (1 - f) * 0.45f), 58.dp.toPx() + f * (34.dp.toPx() + loud * 40.dp.toPx()), style = Stroke(2.5.dp.toPx()))
            }
        }
    }
    SlimeButton(116.dp, if (on) Icons.Rounded.Close else Icons.Rounded.Mic, if (on) tx("Stop listening", "Dinlemeyi durdur") else tx("Listen", "Dinle"), onClick = onClick)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Found(r: Recognized) = Card {
    val look = LocalLook.current
    var words by remember(r) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Cover(r.cover, Modifier.size(88.dp).clip(MaterialTheme.shapes.medium), 34.dp)
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(r.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(r.artist, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(r.album, r.year, r.genre).joinToString("  ·  "), style = MaterialTheme.typography.bodyMedium, color = look.dim, maxLines = 2)
        }
    }
    FlowRow(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp)) {
        Button({ Nav.tab.value = Tab.SEARCH; Nav.browsing.value = false; Search.submit(r.query) }) { Icon(Icons.Rounded.Search, null, Modifier.size(20.dp)); Text(tx(" Play or download", " Çal ya da indir")) }
        OutlinedButton({ Nav.openTool(Tool.COPYRIGHT); CopyrightUi.check(r) }) { Icon(Icons.Rounded.Gavel, null, Modifier.size(20.dp)); Text(tx(" Copyright", " Telif")) }
        if (r.link != null) OutlinedButton({ Nav.browse(r.link, newTab = true) }) { Icon(Icons.Rounded.Language, null, Modifier.size(20.dp)); Text(" Shazam") }
        if (r.lyrics.isNotEmpty()) TextButton({ words = !words }) { Text(if (words) tx("Hide lyrics", "Sözleri gizle") else tx("Lyrics", "Sözler")) }
    }
    if (words) Text(r.lyrics.joinToString("\n"), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyLarge)
}

// -------------------------------------------------------------- Copyright check

object CopyrightUi : ToolUi() {
    var report by mutableStateOf<Copyright.Report?>(null)
        private set
    var link by mutableStateOf("")
    private lateinit var app: Context
    fun init(context: Context) { app = context.applicationContext }

    fun check(t: Track) { if (t.localUri != null) file(t.localUri) else t.webUrl?.let(::link) }

    fun check(r: Recognized) = work(tx("Looking up copyright info", "Telif bilgileri aranıyor"), tx("Couldn't get the copyright info.", "Telif bilgisi alınamadı.")) { report = null; report = Copyright.analyze(r) }

    fun file(uri: String) = work(tx("Recognizing the music", "Müzik tanınıyor"), tx("Couldn't read the file.", "Dosya okunamadı.")) { report = null; judge(Ffmpeg.withFile(uri) { Shazam.recognizeFile(it) }) }

    fun link(url: String) {
        link = url
        work(tx("Getting the link's sound", "Bağlantının sesi alınıyor"), tx("Couldn't open the link.", "Bağlantı açılamadı.")) {
            report = null
            val dir = File(app.cacheDir, "telif/${UUID.randomUUID()}").apply { mkdirs() }
            try {
                Engine.run(url, listOf("--no-playlist", "--no-warnings", "-f", "wa[abr>=40]/wa/w", "-o", "${dir.path}/ses.%(ext)s")) { p, _, _ -> scope.launch { progress = if (p in 0f..99.9f) p / 100 else null } }
                busy = tx("Recognizing the music", "Müzik tanınıyor"); progress = null
                judge(Shazam.recognizeFile((dir.listFiles()?.firstOrNull() ?: error(tx("Couldn't get the sound.", "Ses alınamadı."))).path))
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    private suspend fun judge(r: Recognized?) {
        checkNotNull(r) { tx("Shazam didn't recognize this sound. It may be little-known or copyright-free, but that doesn't mean you may use it.", "Shazam bu sesi tanımadı. Az bilinen ya da telifsiz olabilir ama bu, kullanım izni olduğu anlamına gelmez.") }
        Store.remember(r)
        busy = tx("Looking up copyright info: ${r.title}", "Telif bilgileri aranıyor: ${r.title}")
        report = Copyright.analyze(r)
    }
}

private class Verdict(val color: Color, val title: String, val text: String)

private fun verdict(l: Copyright.Level) = when (l) {
    Copyright.Level.ALLOWED -> Verdict(Color(0xFF34D399), tx("You can use it", "Kullanabilirsin"), tx("The owner allows use in videos. Follow their terms (usually credit in the description); otherwise you may still get a claim.", "Hak sahibi videolarda kullanıma izin veriyor. Koşullarına uy (çoğunlukla açıklamada atıf); uymazsan yine telif talebi gelebilir."))
    Copyright.Level.NON_COMMERCIAL -> Verdict(Color(0xFF38BDF8), tx("You can use it, but not earn money", "Kullanabilirsin ama para kazanamazsın"), tx("The permission is only for non-commercial use. Don't use it in a video that earns money.", "İzin yalnızca ticari olmayan kullanım için. Para kazanılan videoda kullanma."))
    Copyright.Level.CLAIM -> Verdict(Color(0xFFFBBF24), tx("You will probably not earn money from the video", "Para kazanma büyük olasılıkla kapanır"), tx("The track is copyrighted. The video usually stays up and its earnings go to the owner. The owner can also block it or have it removed.", "Parça telifli. Genelde video yayında kalır, geliri hak sahibine gider. Hak sahibi isterse videoyu engelleyebilir veya kaldırtabilir."))
    Copyright.Level.BLOCK -> Verdict(Color(0xFFFB7185), tx("High copyright risk", "Telif riski yüksek"), tx("The video may be blocked, or the channel may get a copyright strike. Don't use it without permission.", "Video engellenebilir veya kanal telif ihlali uyarısı alabilir. İzin almadan kullanma."))
    Copyright.Level.UNKNOWN -> Verdict(Color(0xFF94A3B8), tx("No clear information found", "Kesin bilgi bulunamadı"), tx("There is no evidence of permission. Treat it as copyrighted until you know otherwise.", "İzin verildiğine dair kanıt yok. Aksini öğrenene kadar telifli say."))
}

@Composable
private fun CopyrightScreen() = ToolPage(tx("Copyright Check", "Telif Kontrolü")) {
    val ui = CopyrightUi
    val look = LocalLook.current
    val file = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let { u -> ui.file(u.toString()) } }
    fun go() { val u = ui.link.trim(); if (u.startsWith("http")) ui.link(u) else ui.error = tx("The link must start with https://.", "Bağlantı https:// ile başlamalı.") }
    Text(tx("Recognizes the music, then looks for permission and owner info in public sources.", "Müziği tanır, sonra izin ve hak sahibi bilgilerini açık kaynaklarda arar."), style = MaterialTheme.typography.bodyMedium, color = look.dim)
    SearchField(ui.link, { ui.link = it }, tx("Video or song link", "Video ya da şarkı bağlantısı"), icon = Icons.Rounded.Link, action = androidx.compose.ui.text.input.ImeAction.Go, onGo = ::go)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(::go, Modifier.weight(1f), enabled = ui.busy == null && ui.link.isNotBlank()) { Text(tx("Check", "Kontrol et")) }
        OutlinedButton({ file.open("*/*") }, Modifier.weight(1f), enabled = ui.busy == null) { Icon(Icons.Rounded.AudioFile, null, Modifier.size(20.dp)); Text(tx(" Choose file", " Dosya seç")) }
    }
    ToolStatus(ui)
    ui.report?.let { CopyrightReport(it) }
}

@Composable
internal fun ColumnScope.CopyrightReport(r: Copyright.Report) {
    val context = LocalContext.current
    val look = LocalLook.current
    val v = verdict(r.level)
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(v.color.copy(alpha = 0.16f)).padding(16.dp)) {
        Text(v.title, style = MaterialTheme.typography.titleLarge, color = v.color)
        Text(v.text, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyLarge)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Cover(r.track.cover, Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)))
        Column(Modifier.padding(start = 14.dp)) {
            Text(r.track.title, style = MaterialTheme.typography.titleMedium)
            Text(listOfNotNull(r.track.artist, r.track.label).joinToString("  ·  "), style = MaterialTheme.typography.bodyMedium, color = look.dim)
        }
    }
    if (r.evidence.isNotEmpty()) Card {
        Text(tx("What was found", "Bulunan kanıtlar"), Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.titleMedium)
        r.evidence.forEach { e ->
            Row(Modifier.fillMaxWidth().then(if (e.url != null) Modifier.clickable { Nav.browse(e.url, newTab = true) } else Modifier).padding(vertical = 8.dp)) {
                val color = when (e.tone) { Copyright.Tone.GOOD -> Color(0xFF34D399); Copyright.Tone.BAD -> Color(0xFFFB7185); Copyright.Tone.INFO -> look.dim }
                Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(color))
                Text(e.text, Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
                if (e.url != null) Icon(Icons.Rounded.Language, tx("Open the source", "Kaynağı aç"), Modifier.size(18.dp), tint = look.dim)
            }
        }
    }
    r.credit?.let { credit ->
        Card {
            Text(tx("Credit to add to the video description", "Video açıklamasına eklenecek atıf"), style = MaterialTheme.typography.titleMedium)
            Text(credit, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
            OutlinedButton({ copyText(context, credit) }) { Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp)); Text(tx("  Copy credit", "  Atfı kopyala")) }
        }
    }
    Text(tx("This is an estimate. YouTube's Content ID rules aren't public; you only know for sure after uploading the video.", "Bu bir tahmindir. YouTube'un Content ID kuralları herkese açık değildir; kesin sonuç videoyu yükleyince belli olur."), style = MaterialTheme.typography.bodyMedium, color = look.dim)
}

fun copyText(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("TKPlay", text))
    // Android 13 and later announce the copy themselves.
    if (Build.VERSION.SDK_INT < 33) Downloads.messages.tryEmit(tx("Copied", "Kopyalandı"))
}

// ---------------------------------------------------------------- Converter

object ConvertUi : ToolUi() {
    val files = androidx.compose.runtime.mutableStateListOf<Pair<Uri, String>>()

    /** Converts the chosen files in order; if one is broken the others are still converted. */
    fun start(context: Context, o: DlOptions) = work(tx("Converting", "Dönüştürülüyor"), tx("Couldn't convert.", "Dönüştürülemedi.")) {
        val app = context.applicationContext
        Work.run(app, tx("Converting", "Dönüştürülüyor")) {
            val lost = ArrayList<String>()
            for ((uri, name) in files.toList()) {
                busy = tx("Converting: $name", "Dönüştürülüyor: $name")
                try { convert(app, uri.toString(), name, o) { scope.launch { progress = it } }; files.removeAll { it.first == uri } } catch (e: CancellationException) { throw e } catch (e: Exception) { lost += "$name: ${friendly(e, "dönüştürülemedi")}" }
            }
            if (lost.isEmpty()) Downloads.messages.tryEmit(tx("Saved to Music/TKPlay", "Müzik/TKPlay klasörüne kaydedildi")) else error(lost.joinToString("\n"))
        }
    }

    internal suspend fun convert(app: Context, uri: String, name: String, o: DlOptions, onProgress: (Float) -> Unit) {
        val dir = File(app.cacheDir, "donusum/${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val out = File(dir, name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").trim().take(100).ifEmpty { "ses" } + "." + o.audioFormat)
            val seconds = withContext(Dispatchers.IO) {
                runCatching { android.media.MediaMetadataRetriever().use { it.setDataSource(app, Uri.parse(uri)); it.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() / 1000 } }.getOrDefault(0)
            }
            Ffmpeg.withFile(uri) { input -> Ffmpeg.run(listOf("-i", input, "-vn", "-map", "0:a:0") + codec(o) + out.path) { if (seconds > 0) onProgress((it / seconds).toFloat().coerceIn(0f, 1f)) } }
            withContext(Dispatchers.IO) {
                val saved = Media.publish(app, out, Kind.AUDIO, name, "").toString()
                Store.addToLibrary(Track(saved, name, seconds = seconds, localUri = saved, addedAt = System.currentTimeMillis(), label = o.audioFormat.uppercase()))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    internal fun codec(o: DlOptions) = when (o.audioFormat) {
        "m4a" -> listOf("-c:a", "aac", "-b:a", "${o.audioBitrate.coerceAtMost(256)}k")
        "opus" -> listOf("-c:a", "libopus", "-b:a", "${o.audioBitrate.coerceAtMost(256)}k")
        "flac" -> listOf("-c:a", "flac")
        "wav" -> listOf("-c:a", "pcm_s16le")
        else -> listOf("-c:a", "libmp3lame", "-b:a", "${o.audioBitrate}k")
    }
}

@Composable
private fun ConvertScreen() = ToolPage(tx("Converter", "Dönüştürücü")) {
    val ui = ConvertUi
    val data by Store.data.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val look = LocalLook.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var o by remember { mutableStateOf(data.settings.download) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { list -> scope.launch { list.forEach { u -> if (ui.files.none { it.first == u }) ui.files += u to fileName(context, u) } } }
    Text(tx("Takes the sound out of a video on the phone, or turns music into another format. The original file isn't changed.", "Telefondaki bir videonun sesini alır ya da müziği başka biçime çevirir. Özgün dosyaya dokunulmaz."), style = MaterialTheme.typography.bodyMedium, color = look.dim)
    OutlinedButton({ pick.open("*/*") }, Modifier.fillMaxWidth(), enabled = ui.busy == null) { Icon(Icons.Rounded.AudioFile, null); Text(tx("  Choose files", "  Dosya seç")) }
    ui.files.forEach { f ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(f.second, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (ui.busy == null) IconButton({ ui.files.remove(f) }) { Icon(Icons.Rounded.Close, tx("Remove from list", "Listeden çıkar"), tint = look.dim) }
        }
    }
    Column { AudioChoices(o) { o = it } }
    ToolStatus(ui)
    if (ui.busy == null) Button({ ui.start(context, o) }, Modifier.fillMaxWidth().height(52.dp), enabled = ui.files.isNotEmpty()) { Text(if (ui.files.size > 1) tx("Convert ${ui.files.size} files", "${ui.files.size} dosyayı dönüştür") else tx("Convert", "Dönüştür")) }
}
