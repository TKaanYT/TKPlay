package com.tkplay.mobile.ui

import com.tkplay.mobile.data.tx
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.os.Build
import android.view.ViewGroup
import android.view.textclassifier.TextClassifier
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tkplay.mobile.browser.Browser
import com.tkplay.mobile.browser.WebTab
import com.tkplay.mobile.data.DlOptions
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.OnlineList
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.linkKey
import com.tkplay.mobile.engine.Catalog
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Engine
import com.tkplay.mobile.engine.YouTube
import com.tkplay.mobile.engine.friendly
import com.tkplay.mobile.engine.http
import com.tkplay.mobile.player.PlayerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private class Site(val name: String, val url: String, val color: Long)

private val SITES = listOf(
    Site("Google", "https://www.google.com", 0xFF4285F4), Site("YouTube", "https://m.youtube.com", 0xFFEF4444),
    Site("YT Music", "https://music.youtube.com", 0xFFF97316), Site("SoundCloud", "https://soundcloud.com", 0xFFFB923C),
    Site("TikTok", "https://www.tiktok.com", 0xFF22D3EE), Site("Instagram", "https://www.instagram.com", 0xFFEC4899),
    Site("X", "https://x.com", 0xFF94A3B8), Site("Twitch", "https://m.twitch.tv", 0xFFA855F7),
    Site("Reddit", "https://www.reddit.com", 0xFFF43F5E), Site("Facebook", "https://www.facebook.com/watch", 0xFF3B82F6),
    Site("Vimeo", "https://vimeo.com", 0xFF38BDF8), Site("Dailymotion", "https://www.dailymotion.com", 0xFF6366F1),
    Site("Bandcamp", "https://bandcamp.com", 0xFF14B8A6), Site("DuckDuckGo", "https://duckduckgo.com", 0xFFEAB308),
)

private enum class Panel { NONE, MENU, TABS, MEDIA, SCRIPTS }

@Composable
fun BrowserScreen() {
    val t = Browser.current
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    var panel by remember { mutableStateOf(Panel.NONE) }

    // The "choose file" button of sites.
    var waiting by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        waiting?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data)); waiting = null
    }
    DisposableEffect(context) {
        Browser.attach(context)
        Browser.chooser = { intent, answer -> waiting?.onReceiveValue(null); waiting = answer; runCatching { pick.launch(intent) }.onFailure { answer.onReceiveValue(null); waiting = null } }
        Browser.show(true)
        onDispose { Browser.exitFull(); Browser.chooser = null; Browser.show(false) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { Browser.show(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { Browser.show(false) }
    BackHandler { if (!Browser.back()) Nav.browsing.value = false }

    if (t.url.isEmpty()) Home { panel = it }
    else Box(Modifier.fillMaxSize().imePadding()) {
        Column(Modifier.fillMaxSize()) {
            AddressBar(t) { panel = it }
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (t.progress < 100) LinearProgressIndicator({ t.progress / 100f }, Modifier.fillMaxWidth().height(2.dp), trackColor = Color.Transparent, drawStopIndicator = {})
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                key(t.id, Browser.round) { WebPage(t) }
                t.error?.let { e ->
                    Box(Modifier.fillMaxSize().background(c.background)) {
                        Empty(tx("Couldn't open the page", "Sayfa açılamadı"), e) { Button({ Browser.retry() }) { Text(tx("Try again", "Yeniden dene")) } }
                    }
                }
            }
        }
        if (t.error == null) BadgedBox(
            { if (t.found.isNotEmpty()) Badge(containerColor = LocalLook.current.gold, contentColor = Color.Black) { Text("${t.found.size}") } },
            Modifier.align(Alignment.BottomEnd).padding(18.dp),
        ) {
            ExtendedFloatingActionButton({ panel = Panel.MEDIA }, containerColor = c.primary, contentColor = c.onPrimary) { Icon(Icons.Rounded.Download, null); Text(tx("  Download", "  İndir")) }
        }
    }

    when (panel) {
        Panel.MENU -> PageMenu(t, { panel = Panel.NONE }) { panel = Panel.SCRIPTS }
        Panel.TABS -> TabSheet { panel = Panel.NONE }
        Panel.MEDIA -> MediaSheet(t) { panel = Panel.NONE }
        Panel.SCRIPTS -> ScriptSheet { panel = Panel.NONE }
        Panel.NONE -> Unit
    }
    Browser.file?.let { f ->
        ConfirmDialog(
            tx("Download this file?", "Dosya indirilsin mi?"), "${f.name}\n${if (f.size > 0) android.text.format.Formatter.formatShortFileSize(context, f.size) + "  ·  " else ""}${Uri.parse(f.url).host}\n\n${tx("Saved to Downloads/TKPlay.", "İndirilenler/TKPlay klasörüne kaydedilir.")}",
            tx("Download", "İndir"), { Browser.file = null }, danger = false,
        ) { Browser.save(f) }
    }
    Browser.pressed?.let { LinkMenu(it) { Browser.pressed = null } }
}

@Composable
private fun WebPage(t: WebTab) = AndroidView(
    { FrameLayout(it) }, Modifier.fillMaxSize(), onRelease = { it.removeAllViews() },
    update = { box ->
        // Android's web component may be updating or turned off at that moment.
        val v = runCatching { Browser.view(t) }.getOrElse {
            Log.e("TKPlay", tx("Couldn't set up the page view", "Sayfa görünümü kurulamadı"), it)
            t.error = tx("Android's web component (Android System WebView) couldn't be opened. Update it in the Play Store and try again.", "Android'in web bileşeni (Android System WebView) açılamadı. Play Store'dan güncelleyip yeniden dene.")
            return@AndroidView
        }
        if (v.parent !== box) {
            (v.parent as? ViewGroup)?.removeView(v)
            box.removeAllViews()
            box.addView(v, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
    },
)

/** The video a site made full screen stays above the whole app. */
@Composable
fun WebFullscreen() {
    val v = Browser.full ?: return
    BackHandler { Browser.exitFull() }
    Fullscreen(true)
    AndroidView({ FrameLayout(it).apply { setBackgroundColor(android.graphics.Color.BLACK) } }, Modifier.fillMaxSize(), onRelease = { it.removeAllViews() }, update = { box ->
        if (v.parent !== box) { (v.parent as? ViewGroup)?.removeView(v); box.removeAllViews(); box.addView(v) }
    })
}

@Composable
private fun AddressBar(t: WebTab, open: (Panel) -> Unit) {
    val look = LocalLook.current
    val c = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    var editing by remember(t) { mutableStateOf(false) }
    var text by remember(t) { mutableStateOf(TextFieldValue()) }
    // After the touch places the cursor, the whole address is selected: typing replaces the old one.
    LaunchedEffect(editing) { if (editing) { kotlinx.coroutines.delay(80); text = TextFieldValue(t.url, TextRange(0, t.url.length)) } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ Browser.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tx("Back", "Geri")) }
        Row(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(22.dp)).background(look.card).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                when { t.secret -> Icons.Rounded.VisibilityOff; t.url.startsWith("https") -> Icons.Rounded.Lock; else -> Icons.Rounded.Language },
                when { t.secret -> tx("Private tab", "Gizli sekme"); t.url.startsWith("https") -> tx("Secure connection", "Güvenli bağlantı"); else -> tx("Connection isn't secure", "Güvenli olmayan bağlantı") }, Modifier.size(16.dp), tint = if (t.secret) look.gold else look.dim,
            )
            Spacer(Modifier.width(10.dp))
            BasicTextField(
                if (editing) text else TextFieldValue(Uri.parse(t.url).host.orEmpty().removePrefix("www.")), { text = it },
                Modifier.weight(1f).onFocusChanged {
                    if (it.isFocused && !editing) text = TextFieldValue(t.url, TextRange(0, t.url.length))
                    editing = it.isFocused
                },
                singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.onSurface), cursorBrush = SolidColor(c.primary),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { val go = text.text; focus.clearFocus(); if (go.isNotBlank()) Browser.open(go) }),
            )
            if (editing) Icon(Icons.Rounded.Close, tx("Clear", "Temizle"), Modifier.size(20.dp).clickable { text = TextFieldValue() }, tint = look.dim)
            else Icon(Icons.Rounded.Refresh, tx("Reload", "Yenile"), Modifier.size(20.dp).clickable { Browser.reload() }, tint = look.dim)
        }
        TabCount { open(Panel.TABS) }
        IconButton({ open(Panel.MENU) }) { Icon(Icons.Rounded.MoreVert, tx("Browser menu", "Tarayıcı menüsü")) }
    }
}

@Composable
private fun TabCount(onClick: () -> Unit) = IconButton(onClick) {
    Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(LocalLook.current.line), Alignment.Center) {
        Text("${Browser.tabs.size}", style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun Home(open: (Panel) -> Unit) {
    val data by Store.data.collectAsStateWithLifecycle()
    val look = LocalLook.current
    val b = data.browser
    var text by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenTitle(tx("Search", "Ara")) {
            TabCount { open(Panel.TABS) }
            IconButton({ open(Panel.MENU) }) { Icon(Icons.Rounded.MoreVert, tx("Browser menu", "Tarayıcı menüsü"), tint = look.dim) }
            IconButton({ Nav.settingsOpen.value = true }) { Icon(Icons.Rounded.Settings, tx("Settings", "Ayarlar"), tint = look.dim) }
        }
        ModeSwitch(true)
        SearchField(text, { text = it }, if (Browser.current.secret) tx("Search or type an address in a private tab", "Gizli sekmede ara ya da adres yaz") else tx("Search the web or type an address", "Web'de ara ya da adres yaz"), Modifier.padding(horizontal = 16.dp, vertical = 6.dp), Icons.Rounded.Language, ImeAction.Go) {
            focus.clearFocus(); if (text.isNotBlank()) { Browser.open(text); text = "" }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
            Browser.ENGINES.forEach { (id, e) -> FilterChip(b.engine == id, { Store.browser { it.copy(engine = id) } }, { Text(e.first) }) }
        }
        LazyVerticalGrid(GridCells.Adaptive(78.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
            items(SITES) { s -> Tile(s.name, Color(s.color), {}) { Browser.open(s.url) } }
            if (b.bookmarks.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { Text(tx("Bookmarks", "Yer imleri"), Modifier.padding(6.dp, 14.dp, 6.dp, 4.dp), style = MaterialTheme.typography.titleLarge) }
                items(b.bookmarks, key = { it.url }) { m ->
                    Tile(m.name, look.glowB, { Store.browser { x -> x.copy(bookmarks = x.bookmarks - m) }; Downloads.messages.tryEmit(tx("Bookmark removed", "Yer imi silindi")) }) { Browser.open(m.url) }
                }
            }
            if (b.shield && b.blocked > 0) item(span = { GridItemSpan(maxLineSpan) }) {
                Row(Modifier.padding(6.dp, 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Shield, null, Modifier.size(18.dp), tint = look.gold)
                    Text(tx("  Ciel Shield blocked ${b.blocked} ads and trackers", "  Ciel Shield ${b.blocked} reklam ve izleyici engelledi"), style = MaterialTheme.typography.bodyMedium, color = look.dim)
                }
            }
        }
    }
}

@kotlin.OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun Tile(name: String, color: Color, onLong: () -> Unit, onClick: () -> Unit) = Column(
    Modifier.clip(RoundedCornerShape(16.dp)).combinedClickable(onLongClick = onLong, onClick = onClick).padding(vertical = 10.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally,
) {
    Box(Modifier.size(52.dp, 48.dp).clip(SlimeShape).background(color.copy(alpha = 0.24f)), Alignment.Center) {
        Text(name.take(1).uppercase(), style = MaterialTheme.typography.titleLarge, color = color)
    }
    Text(name, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium, color = LocalLook.current.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun PageMenu(t: WebTab, onClose: () -> Unit, onScripts: () -> Unit) = Sheet(onClose) { close ->
    val data by Store.data.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val b = data.browser
    val look = LocalLook.current
    val open = t.url.isNotEmpty()
    if (open) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.SpaceBetween) {
        IconButton({ Browser.back(); close() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tx("Back", "Geri")) }
        IconButton({ Browser.forward(); close() }, enabled = t.canForward) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, tx("Forward", "İleri")) }
        IconButton({ Browser.reload(); close() }) { Icon(Icons.Rounded.Refresh, tx("Reload", "Yenile")) }
        IconButton({ Browser.home(); close() }) { Icon(Icons.Rounded.Home, tx("Start page", "Başlangıç sayfası")) }
        val marked = b.bookmarks.any { it.url == t.url }
        IconButton(Browser::toggleBookmark) { Icon(if (marked) Icons.Rounded.Star else Icons.Rounded.StarBorder, if (marked) tx("Remove bookmark", "Yer imini kaldır") else tx("Add bookmark", "Yer imi ekle"), tint = look.gold) }
        IconButton({ close(); context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t.url), null)) }) { Icon(Icons.Rounded.Share, tx("Share page", "Sayfayı paylaş")) }
    }
    SheetRow(Icons.Rounded.Add, tx("New tab", "Yeni sekme")) { close(); Browser.add(WebTab()) }
    if (Browser.canHide) SheetRow(Icons.Rounded.VisibilityOff, tx("New private tab", "Yeni gizli sekme")) { close(); Browser.add(WebTab(secret = true)) }
    @Composable fun Toggle(title: String, detail: String, on: Boolean, set: (Boolean) -> Unit) = Row(
        Modifier.fillMaxWidth().clickable { set(!on) }.padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = look.dim)
        }
        Switch(on, set)
    }
    Toggle("Ciel Shield", if (open && b.shield) tx("${t.blocked} ads blocked on this page", "Bu sayfada ${t.blocked} reklam engellendi") else tx("Blocks ads and trackers", "Reklam ve izleyicileri engeller"), b.shield) { v -> Store.browser { it.copy(shield = v) }; Browser.rulesChanged() }
    Toggle(tx("Hide cookie notices", "Çerez uyarılarını gizle"), tx("Consent banners don't show on pages", "Onay şeritleri sayfada görünmez"), b.cleanWeb) { v -> Store.browser { it.copy(cleanWeb = v) }; Browser.rulesChanged() }
    SheetRow(Icons.Rounded.Code, tx("Extensions", "Eklentiler"), b.scripts.count { it.enabled }.let { if (it > 0) tx("$it on", "$it açık") else null }) { close(); onScripts() }
    SheetRow(Icons.Rounded.Delete, tx("Clear cookies and site data", "Çerezleri ve site verilerini sil")) { close(); Browser.clearData() }
}

@Composable
private fun TabSheet(onClose: () -> Unit) = Sheet(onClose) { close ->
    val look = LocalLook.current
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(tx("Tabs", "Sekmeler"), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        if (Browser.canHide) IconButton({ close(); Browser.add(WebTab(secret = true)) }) { Icon(Icons.Rounded.VisibilityOff, tx("New private tab", "Yeni gizli sekme")) }
        IconButton({ close(); Browser.add(WebTab()) }) { Icon(Icons.Rounded.Add, tx("New tab", "Yeni sekme")) }
    }
    Browser.tabs.toList().forEach { t ->
        Row(
            Modifier.fillMaxWidth().background(if (t === Browser.current) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent)
                .clickable { close(); Browser.select(t) }.padding(start = 24.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val icon = t.icon
            if (icon != null) Image(icon.asImageBitmap(), null, Modifier.size(24.dp).clip(CircleShape)) else Icon(if (t.secret) Icons.Rounded.VisibilityOff else Icons.Rounded.Language, null, tint = if (t.secret) look.gold else look.dim)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(t.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (t.url.isNotEmpty()) Text(Uri.parse(t.url).host.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = look.dim, maxLines = 1)
            }
            IconButton({ Browser.close(t) }) { Icon(Icons.Rounded.Close, tx("Close tab", "Sekmeyi kapat"), tint = look.dim) }
        }
    }
}

/** Plays or downloads the video or music on the page; opens all of it if it is a list. */
@Composable
private fun MediaSheet(t: WebTab, onClose: () -> Unit) = Sheet(onClose) { close ->
    val look = LocalLook.current
    val scope = rememberCoroutineScope()
    val page = t.page()
    val list = YouTube.listLink(t.url)
    var saving by remember { mutableStateOf(false) }
    @Composable fun Actions(video: Track, audio: Track) = Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 12.dp), Arrangement.spacedBy(8.dp)) {
        Button({ close(); PlayerState.play(listOf(video), 0) }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) { Icon(Icons.Rounded.PlayArrow, null); Text(tx(" Play", " Çal")) }
        OutlinedButton({ close(); Downloads.add(listOf(audio), Kind.AUDIO, DlOptions()) }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) { Icon(Icons.Rounded.MusicNote, null); Text(" MP3") }
        OutlinedButton({ close(); Nav.download.value = listOf(audio) }, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) { Icon(Icons.Rounded.Download, null); Text(tx(" Download", " İndir")) }
    }
    Text(tx("This page", "Bu sayfa"), Modifier.padding(horizontal = 24.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge, color = look.dim)
    SheetTrack(page.copy(artist = Uri.parse(t.url).host.orEmpty()))
    if (!Catalog.isList(t.url)) Actions(page, page)
    if (list != null) {
        SheetRow(Icons.AutoMirrored.Rounded.PlaylistPlay, tx("Show all tracks in the playlist", "Listedeki tüm parçaları göster")) { close(); Nav.openLink(list) }
        SheetRow(Icons.Rounded.Add, if (saving) tx("Reading the playlist", "Liste okunuyor") else tx("Save the playlist to the library", "Listeyi kitaplığa kaydet")) {
            if (!saving) scope.launch {
                saving = true
                Online.save(list)
                saving = false; close()
            }
        }
    }
    if (t.found.isNotEmpty()) {
        Text(tx("Found on the page", "Sayfada yakalananlar"), Modifier.padding(start = 24.dp, top = 8.dp, bottom = 8.dp), style = MaterialTheme.typography.labelLarge, color = look.dim)
        t.found.toList().forEach { f ->
            Text("${f.type}  ·  ${Uri.parse(f.url).host}/…/${Uri.parse(f.url).lastPathSegment.orEmpty().take(40)}", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Actions(t.stream(f), t.stream(f))
        }
    } else Text(
        tx("Streams the site loads also show here once the video starts playing.", "Video çalmaya başlayınca sitenin yüklediği akışlar da burada görünür."), Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodyMedium, color = look.dim,
    )
}

@Composable
private fun LinkMenu(link: String, onClose: () -> Unit) = Sheet(onClose) { close ->
    val context = LocalContext.current
    val t = Browser.current
    Text(link, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = LocalLook.current.dim, maxLines = 3, overflow = TextOverflow.Ellipsis)
    SheetRow(Icons.AutoMirrored.Rounded.OpenInNew, tx("Open in a new tab", "Yeni sekmede aç")) { close(); Browser.open(link, newTab = true, secret = t.secret) }
    SheetRow(Icons.Rounded.Download, tx("Download with TKPlay", "TKPlay ile indir")) { close(); Nav.openLink(link) }
    SheetRow(Icons.Rounded.ContentCopy, tx("Copy link", "Bağlantıyı kopyala")) {
        close(); context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(tx("Link", "Bağlantı"), link))
    }
}

/** The user's own scripts (Tampermonkey style .user.js) and styles. */
@Composable
private fun ScriptSheet(onClose: () -> Unit) = Sheet(onClose) { _ ->
    val data by Store.data.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val look = LocalLook.current
    var adding by remember { mutableStateOf(false) }
    fun install(code: String, name: String) {
        if (code.isBlank()) return
        Store.browser { it.copy(scripts = it.scripts + Browser.readScript(code, name)) }
        Browser.rulesChanged(); Downloads.messages.tryEmit(tx("Extension installed", "Eklenti yüklendi"))
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } } }
                .onSuccess { install(it, uri.lastPathSegment.orEmpty().substringAfterLast('/')) }.onFailure { Downloads.messages.tryEmit(tx("Couldn't read the file", "Dosya okunamadı")) }
        }
    }
    if (adding) ScriptDialog({ adding = false }) { text ->
        if (text.startsWith("http")) scope.launch {
            runCatching { withContext(Dispatchers.IO) { http.newCall(okhttp3.Request.Builder().url(text).build()).execute().use { check(it.isSuccessful); it.body.string() } } }
                .onSuccess { install(it, Uri.parse(text).lastPathSegment ?: tx("Extension", "Eklenti")) }.onFailure { Downloads.messages.tryEmit(tx("Couldn't download the extension", "Eklenti indirilemedi")) }
        } else install(text, tx("My extension", "Kendi eklentim"))
    }
    Text(tx("Extensions", "Eklentiler"), Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.titleLarge)
    Text(tx("Your own scripts and styles that run on websites. Only add them from sources you trust: an extension can read the pages you open.", "Sitelerde çalışacak kendi betiklerin ve stillerin. Yalnızca güvendiğin kaynaklardan ekle: eklenti, girdiğin sayfaları okuyabilir."), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = look.dim)
    SheetRow(Icons.Rounded.Link, tx("Paste a link or code", "Bağlantı ya da kod yapıştır")) { adding = true }
    SheetRow(Icons.Rounded.Code, tx("Load from a file (.user.js, .css)", "Dosyadan yükle (.user.js, .css)")) { file.launch("*/*") }
    data.browser.scripts.forEach { s ->
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (s.match == "*") tx("All sites", "Tüm siteler") else s.match, style = MaterialTheme.typography.bodyMedium, color = look.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Switch(s.enabled, { on -> Store.browser { b -> b.copy(scripts = b.scripts.map { if (it.id == s.id) it.copy(enabled = on) else it }) }; Browser.rulesChanged() })
            IconButton({ Store.browser { b -> b.copy(scripts = b.scripts - s) }; Browser.rulesChanged() }) { Icon(Icons.Rounded.Delete, tx("Delete extension", "Eklentiyi sil"), tint = look.dim) }
        }
    }
}

@Composable
private fun ScriptDialog(onClose: () -> Unit, onAdd: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onClose, title = { Text(tx("Add extension", "Eklenti ekle")) },
        text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().height(180.dp), label = { Text("https://… ya da kod") }) },
        confirmButton = { TextButton({ onClose(); onAdd(text.trim()) }, enabled = text.isNotBlank()) { Text(tx("Add", "Ekle")) } },
        dismissButton = { TextButton(onClose) { Text(tx("Cancel", "Vazgeç")) } },
    )
}

/** A link on the clipboard opens with one touch. The content is read only after the touch. */
@Composable
fun CopiedLink() {
    val context = LocalContext.current
    val data by Store.data.collectAsStateWithLifecycle()
    val board = remember { context.getSystemService(ClipboardManager::class.java) }
    var seen by rememberSaveable { mutableStateOf(0L) }
    var at by remember { mutableStateOf(0L) }
    fun look() {
        val d = runCatching { board.primaryClipDescription }.getOrNull()
        val link = d != null && d.hasMimeType("text/*") && if (Build.VERSION.SDK_INT >= 31)
            d.classificationStatus == ClipDescription.CLASSIFICATION_COMPLETE && d.getConfidenceScore(TextClassifier.TYPE_URL) > 0.7f
        else board.primaryClip?.getItemAt(0)?.text?.trim()?.startsWith("http") == true
        at = if (link) d.timestamp else 0L
    }
    // Android shows the clipboard only while the window is in front.
    val front = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(front) { if (front) look() }
    if (!data.settings.watchClipboard || at == 0L || at == seen) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
            .clickable {
                seen = at
                board.primaryClip?.getItemAt(0)?.coerceToText(context)?.let { Regex("https?://\\S+").find(it)?.value }?.let(Search::submit)
            }.padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Link, null, tint = MaterialTheme.colorScheme.primary)
        Text(tx("Open the link you copied", "Kopyaladığın bağlantıyı aç"), Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.bodyLarge)
        IconButton({ seen = at }) { Icon(Icons.Rounded.Close, tx("Hide", "Gizle"), tint = LocalLook.current.dim) }
    }
}

/** Online lists saved to the library. */
object Online {
    /** Reads the list and saves or refreshes it. */
    suspend fun save(url: String): List<Track>? = try {
        val (name, tracks, missing) = Engine.playlist(url) ?: error(tx("This playlist is empty or private.", "Bu liste boş ya da gizli."))
        val old = Store.now.online.firstOrNull { linkKey(it.url) == linkKey(url) }
        val fresh = OnlineList(old?.id ?: UUID.randomUUID().toString(), name, url, tracks.size, tracks.firstNotNullOfOrNull { it.thumb })
        Store.update { d -> d.copy(online = if (old == null) listOf(fresh) + d.online else d.online.map { if (it.id == old.id) fresh else it }) }
        if (old == null) Downloads.messages.tryEmit(tx("Playlist saved: $name", "Liste kaydedildi: $name"))
        if (missing.isNotEmpty()) Downloads.messages.tryEmit(tx("${missing.size} songs weren't found on YouTube", "${missing.size} şarkı YouTube'da bulunamadı"))
        tracks
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Downloads.messages.tryEmit(friendly(e, tx("Couldn't read the playlist.", "Liste okunamadı."))); null
    }
}
