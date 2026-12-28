package com.tkplay.mobile.ui

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.tkplay.mobile.data.percent
import kotlin.math.roundToInt
import com.tkplay.mobile.data.tx
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tkplay.mobile.data.PairedPc
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.fold
import com.tkplay.mobile.data.formatTime
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.remote.FoundPc
import com.tkplay.mobile.remote.PcState
import com.tkplay.mobile.remote.RemoteClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun RemoteScreen() {
    val data by Store.data.collectAsStateWithLifecycle()
    val pc = data.pc
    if (pc == null) PairScreen() else ControlScreen(pc)
}

@Composable
private fun PairScreen() {
    val look = LocalLook.current
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var round by remember { mutableIntStateOf(0) }
    var found by remember { mutableStateOf<List<FoundPc>?>(null) }
    var address by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(round) {
        found = null
        val list = runCatching { RemoteClient.discover() }.getOrDefault(emptyList())
        found = list
        if (address.isBlank() && list.size == 1) address = list[0].address
    }
    fun connect() {
        if (busy || address.isBlank() || password.isBlank()) return
        busy = true; error = null
        scope.launch {
            runCatching { RemoteClient.pair(address, password) }.onFailure {
                error = when (it) {
                    is com.tkplay.mobile.remote.RemoteError -> it.message
                    is java.io.IOException -> tx("Couldn't reach this address. Is TKPlay open and the remote turned on?", "Bu adrese ulaşılamadı. TKPlay açık ve kumanda etkin mi?")
                    else -> tx("Couldn't connect. Check the address and the password.", "Bağlanılamadı. Adresi ve şifreyi kontrol et.")
                }
            }
            password = ""; busy = false
        }
    }

    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        ScreenTitle(tx("Remote", "Kumanda")) { IconButton({ round++ }, enabled = found != null) { Icon(Icons.Rounded.Refresh, tx("Search again", "Yeniden ara"), tint = look.dim) } }
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text(tx("Control TKPlay on your PC from here. On the PC, open the Mobile Remote page, set a password and turn the remote on.", "Bilgisayardaki TKPlay'i buradan yönet. Bilgisayarda Mobil Kumanda sayfasını aç, bir şifre belirle ve kumandayı etkinleştir."), color = look.dim, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(18.dp))
            Text(tx("On the same Wi-Fi", "Aynı Wi-Fi ağındakiler"), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            val list = found
            when {
                list == null -> Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp); Text(tx("Looking for PCs", "Bilgisayar aranıyor"), Modifier.padding(start = 14.dp), color = look.dim)
                }
                list.isEmpty() -> Text(tx("No PC found. Type the address shown on the Mobile Remote page below.", "Bilgisayar bulunamadı. Mobil Kumanda sayfasında yazan adresi aşağıya yaz."), color = look.dim, style = MaterialTheme.typography.bodyMedium)
                else -> list.forEach { pc ->
                    val on = address == pc.address
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(16.dp)).background(if (on) c.primary.copy(alpha = 0.16f) else look.card)
                            .clickable { address = pc.address }.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Computer, null, tint = c.primary)
                        Column(Modifier.padding(start = 14.dp)) {
                            Text(pc.name, style = MaterialTheme.typography.titleMedium)
                            Text(pc.address, style = MaterialTheme.typography.bodyMedium, color = look.dim)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                address, { address = it }, Modifier.fillMaxWidth(), label = { Text(tx("PC address", "Bilgisayar adresi")) }, placeholder = { Text("192.168.1.20:47821") },
                singleLine = true, shape = RoundedCornerShape(16.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                password, { password = it }, Modifier.fillMaxWidth(), label = { Text(tx("Connection password", "Bağlantı şifresi")) }, singleLine = true, shape = RoundedCornerShape(16.dp),
                visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { IconButton({ visible = !visible }) { Icon(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (visible) tx("Hide password", "Şifreyi gizle") else tx("Show password", "Şifreyi göster")) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { connect() }),
            )
            if (error != null) Text(error!!, Modifier.padding(top = 10.dp), color = c.error, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            Button(::connect, Modifier.fillMaxWidth().height(52.dp), enabled = !busy && address.isNotBlank() && password.isNotBlank()) {
                if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = c.onPrimary) else Text(tx("Connect", "Bağlan"))
            }
            Text(tx("The password never crosses the network; every command is end-to-end encrypted.", "Şifre ağdan geçmez; tüm komutlar uçtan uca şifrelidir."), Modifier.fillMaxWidth().padding(top = 12.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, color = look.dim)
        }
    }
}

@Composable
private fun ControlScreen(pc: PairedPc) {
    val s by RemoteClient.state.collectAsStateWithLifecycle()
    val online by RemoteClient.connected.collectAsStateWithLifecycle()
    val error by RemoteClient.error.collectAsStateWithLifecycle()
    val cover by RemoteClient.cover.collectAsStateWithLifecycle()
    val look = LocalLook.current
    val c = MaterialTheme.colorScheme
    var leaving by remember { mutableStateOf(false) }
    WhileVisible(true, pc.sealedKey) { RemoteClient.watch() }
    if (leaving) ConfirmDialog(tx("Remove the connection?", "Bağlantı kaldırılsın mı?"), tx("You need to enter the password again to reconnect.", "Yeniden bağlanmak için şifreyi tekrar girmen gerekir."), tx("Remove", "Kaldır"), { leaving = false }, onConfirm = RemoteClient::forget)

    // Time keeps running between requests.
    var pos by remember { mutableFloatStateOf(0f) }
    WhileVisible(true, s) {
        pos = s.position.toFloat()
        while (s.isPlaying && pos < s.duration) { delay(250); pos += 0.25f }
    }
    var queue by remember { mutableStateOf(false) }
    if (queue) PcQueue(s) { queue = false }
    fun mode(action: String, known: Boolean?) {
        if (known == null) Downloads.messages.tryEmit(tx("For this, update TKPlay on the PC to 1.8.14", "Bunun için bilgisayardaki TKPlay'i 1.8.14'e güncelle")) else RemoteClient.command(action)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (online) Color(0xFF34D399) else look.dim))
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(pc.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (online) tx("Connected", "Bağlı") else error ?: tx("Connecting", "Bağlanıyor"), style = MaterialTheme.typography.bodyMedium, color = if (error != null) c.error else look.dim)
                }
                IconButton({ leaving = true }) { Icon(Icons.Rounded.LinkOff, tx("Remove connection", "Bağlantıyı kaldır"), tint = look.dim) }
            }
            if (s.trackId == null) Empty(tx("Nothing is playing on the PC", "Bilgisayarda çalan yok"), if (online) tx("When you open a track on the PC, it shows here.", "Bilgisayarda bir parça açınca burada görünür.") else tx("Waiting for the connection.", "Bağlantı bekleniyor."))
            else Column(Modifier.padding(horizontal = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(18.dp))
                Cover(
                    cover?.takeIf { it.first == s.trackId }?.second ?: s.thumbnail?.takeIf { it.startsWith("https://") },
                    Modifier.widthIn(max = 260.dp).aspectRatio(1f).clip(RoundedCornerShape(26.dp)), 60.dp,
                )
                Spacer(Modifier.height(18.dp))
                Text(s.title ?: tx("Untitled", "İsimsiz"), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(s.artist.orEmpty(), color = look.dim, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                var held by remember(s.trackId) { mutableStateOf<Float?>(null) }
                val total = s.duration.toFloat().coerceAtLeast(1f)
                ThinSlider(held ?: (pos / total), { held = it }, { held?.let { RemoteClient.command("seek", (it * total).toDouble()) }; held = null }, Modifier.padding(top = 10.dp))
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Text(formatTime((held?.times(total) ?: pos).toLong()), style = MaterialTheme.typography.labelMedium, color = look.dim)
                    Text(formatTime(s.duration.toLong()), style = MaterialTheme.typography.labelMedium, color = look.dim)
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    IconButton({ RemoteClient.command("seekRelative", -10.0) }) { Icon(Icons.Rounded.Replay10, tx("Back 10 seconds", "10 saniye geri"), tint = look.dim) }
                    IconButton({ RemoteClient.command("prev") }, Modifier.size(56.dp)) { Icon(Icons.Rounded.SkipPrevious, tx("Previous", "Önceki"), Modifier.size(40.dp)) }
                    SlimeButton(76.dp, if (s.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (s.isPlaying) tx("Pause", "Duraklat") else tx("Play", "Oynat")) { RemoteClient.command("toggle") }
                    IconButton({ RemoteClient.command("next") }, Modifier.size(56.dp)) { Icon(Icons.Rounded.SkipNext, tx("Next", "Sonraki"), Modifier.size(40.dp)) }
                    IconButton({ RemoteClient.command("seekRelative", 10.0) }) { Icon(Icons.Rounded.Forward10, tx("Forward 10 seconds", "10 saniye ileri"), tint = look.dim) }
                }
                Row(Modifier.fillMaxWidth().padding(top = 14.dp)) {
                    ToolButton(Icons.Rounded.Shuffle, tx("Shuffle", "Karışık"), s.shuffle == true, Modifier.weight(1f)) { mode("shuffle", s.shuffle) }
                    ToolButton(Icons.Rounded.Repeat, tx("Repeat", "Tekrarla"), s.loop == true, Modifier.weight(1f)) { mode("loop", s.loop) }
                    ToolButton(Icons.AutoMirrored.Rounded.QueueMusic, if (s.queue.isEmpty()) tx("Queue", "Sıra") else tx("Queue (${s.queue.size})", "Sıra (${s.queue.size})"), modifier = Modifier.weight(1f)) { queue = true }
                }
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ RemoteClient.command("mute") }) {
                        Icon(if (s.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, if (s.muted) tx("Unmute", "Sesi aç") else tx("Mute", "Sesi kapat"), tint = look.dim)
                    }
                    var vol by remember { mutableStateOf<Float?>(null) }
                    ThinSlider(vol ?: if (s.muted) 0f else s.volume.toFloat(), { vol = it }, { vol?.let { RemoteClient.command("volume", it.toDouble()) }; vol = null }, Modifier.weight(1f), look.gold)
                    PercentField(((vol ?: if (s.muted) 0f else s.volume.toFloat()) * 100).roundToInt()) { RemoteClient.command("volume", it / 100.0) }
                }
            }
    }
}

/** The volume as a number next to the slider: touch it, type 0–100 and confirm on the keyboard. */
@Composable
private fun PercentField(value: Int, onSet: (Int) -> Unit) {
    val look = LocalLook.current
    val focus = LocalFocusManager.current
    // Empty until something is typed; the real volume is only drawn behind it. (Changing the text while the field gets the focus crashes Compose.)
    var draft by remember { mutableStateOf("") }
    var typing by remember { mutableStateOf(false) }
    val style = MaterialTheme.typography.labelLarge.copy(color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
    val label = tx("Volume percentage", "Ses yüzdesi")
    BasicTextField(
        draft, { draft = it.filter(Char::isDigit).take(3) },
        Modifier.padding(start = 8.dp).width(64.dp).height(48.dp).clip(RoundedCornerShape(14.dp)).background(look.card)
            .semantics { contentDescription = label; stateDescription = percent(value) }
            .onFocusChanged {
                typing = it.isFocused
                if (!typing) { draft.toIntOrNull()?.let { n -> onSet(n.coerceAtMost(100)) }; draft = "" }
            },
        textStyle = style, singleLine = true, cursorBrush = SolidColor(look.gold),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions { focus.clearFocus() },
        decorationBox = { field ->
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                if (draft.isEmpty()) Text(percent(value), style = style, color = if (typing) look.dim else style.color)
                field()
            }
        },
    )
}

/** The queue on the PC: opens separately, closes with one touch; the control buttons stay below. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PcQueue(s: PcState, onClose: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onClose, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        PcQueueList(s) { scope.launch { sheet.hide() }.invokeOnCompletion { onClose() } }
    }
}

@Composable
internal fun PcQueueList(s: PcState, close: () -> Unit) {
    val look = LocalLook.current
    val c = MaterialTheme.colorScheme
    var filter by remember { mutableStateOf("") }
    val words = fold(filter)
    val shown = remember(s.queue, words) { s.queue.withIndex().filter { (_, q) -> words.isEmpty() || words in fold(q.title + " " + q.artist) } }
    val list = rememberLazyListState((s.queueIndex - 2).coerceAtLeast(0))
    // Typing a search starts from the top, clearing it continues from the playing track.
    LaunchedEffect(words) { list.scrollToItem(if (words.isEmpty()) (s.queueIndex - 2).coerceAtLeast(0) else 0) }
    Column(Modifier.fillMaxHeight(0.92f).imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tx("Queue on the PC", "Bilgisayardaki sıra"), style = MaterialTheme.typography.titleLarge)
                Text(tx("${s.queue.size} tracks", "${s.queue.size} parça"), style = MaterialTheme.typography.bodyMedium, color = look.dim)
            }
            FilledTonalButton(close) { Icon(Icons.Rounded.KeyboardArrowDown, null); Text(tx(" Close", " Kapat")) }
        }
        SearchField(filter, { filter = it }, tx("Search the queue", "Sırada ara"), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        LazyColumn(Modifier.weight(1f), list) {
            items(shown, key = { "${it.index}${it.value.id}" }) { (i, q) ->
                val on = i == s.queueIndex
                Row(
                    Modifier.fillMaxWidth().background(if (on) c.primary.copy(alpha = 0.12f) else Color.Transparent).clickable { RemoteClient.command("playIndex", i.toDouble()) }.padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(40.dp)) { if (on) PlayingBars(s.isPlaying, c.primary) else Text("${i + 1}", color = look.dim, style = MaterialTheme.typography.bodyMedium) }
                    Column(Modifier.weight(1f)) {
                        Text(q.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (on) c.primary else c.onSurface)
                        Text(q.artist, style = MaterialTheme.typography.bodyMedium, color = look.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    q.duration?.let { Text(formatTime(it.toLong()), style = MaterialTheme.typography.bodyMedium, color = look.dim) }
                }
            }
            if (shown.isEmpty()) item { Text(tx("There is no such track in the queue", "Sırada böyle bir parça yok"), Modifier.fillMaxWidth().padding(40.dp), textAlign = TextAlign.Center, color = look.dim) }
        }
        Row(Modifier.fillMaxWidth().background(c.surfaceContainerHigh).navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(s.title.orEmpty(), Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton({ RemoteClient.command("prev") }) { Icon(Icons.Rounded.SkipPrevious, tx("Previous", "Önceki")) }
            IconButton({ RemoteClient.command("toggle") }) { Icon(if (s.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (s.isPlaying) tx("Pause", "Duraklat") else tx("Play", "Oynat"), Modifier.size(32.dp), tint = c.primary) }
            IconButton({ RemoteClient.command("next") }) { Icon(Icons.Rounded.SkipNext, tx("Next", "Sonraki")) }
        }
    }
}
