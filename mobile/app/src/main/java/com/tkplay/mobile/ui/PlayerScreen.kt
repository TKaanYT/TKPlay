package com.tkplay.mobile.ui

import com.tkplay.mobile.data.isClip
import com.tkplay.mobile.data.tx
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.OndemandVideo
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Media
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.formatTime
import com.tkplay.mobile.engine.Captions
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.Lyrics
import com.tkplay.mobile.engine.LyricsApi
import com.tkplay.mobile.player.NowPlaying
import com.tkplay.mobile.player.PlayerState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun PlayerScreen() {
    val now by PlayerState.now.collectAsStateWithLifecycle()
    val t = now.track ?: return
    val video = t.kind == Kind.VIDEO
    var full by rememberSaveable { mutableStateOf(false) }
    var lyrics by rememberSaveable { mutableStateOf(false) }
    var queue by remember { mutableStateOf(false) }
    var equalizer by remember { mutableStateOf(false) }
    val bg = MaterialTheme.colorScheme.background
    val tint by animateColorAsState(rememberCoverColor(coverModel(t), LocalLook.current.glowB.copy(alpha = 1f)), tween(700), label = "renk")

    BackHandler { if (full && video) full = false else Nav.playerOpen.value = false }
    Fullscreen(full && video)
    KeepScreenOn(video && now.playing)
    val small by Nav.pip.collectAsStateWithLifecycle()
    if (small && video) return Box(Modifier.fillMaxSize().background(Color.Black)) { VideoSurface(Modifier.fillMaxSize()) }
    if (full && video) return FullVideo(now) { full = false }

    Box(
        Modifier.fillMaxSize().background(bg)
            .background(Brush.verticalGradient(0f to tint.copy(alpha = 0.62f), 0.55f to tint.copy(alpha = 0.14f), 1f to Color.Transparent))
            .clickable(remember { MutableInteractionSource() }, null) {}
            .systemBarsPadding(),
    ) {
        val wide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val art: @Composable (Modifier) -> Unit = { m ->
            AnimatedContent(lyrics && !video, m, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(140)) }, label = "sözler") { on ->
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    when {
                        on -> LyricsPanel(t, now)
                        video -> Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(18.dp)).background(Color.Black)) {
                            VideoSurface(Modifier.fillMaxSize())
                            if (now.loading) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
                            IconButton({ full = true }, Modifier.align(Alignment.BottomEnd)) { Icon(Icons.Rounded.Fullscreen, tx("Full screen", "Tam ekran"), tint = Color.White) }
                        }
                        else -> Artwork(t, now.playing)
                    }
                }
            }
        }
        val panel: @Composable (Modifier) -> Unit = { m -> Controls(t, now, lyrics, { lyrics = !lyrics }, { equalizer = true }, { queue = true }, m) }
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp).pointerInput(Unit) { detectVerticalDragGestures { _, dy -> if (dy > 14) Nav.playerOpen.value = false } },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton({ Nav.playerOpen.value = false }) { Icon(Icons.Rounded.KeyboardArrowDown, tx("Minimize", "Küçült"), Modifier.size(32.dp)) }
                Text(
                    if (now.queue.size > 1) "${now.index + 1} / ${now.queue.size}" else tx("Playing", "Çalıyor"), Modifier.weight(1f),
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge, color = LocalLook.current.dim,
                )
                val data by Store.data.collectAsStateWithLifecycle()
                val loved = data.favorites.any { it.key == t.key }
                IconButton({ Store.toggleFavorite(t) }) { Icon(if (loved) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (loved) tx("Remove from favorites", "Favorilerden çıkar") else tx("Add to favorites", "Favorilere ekle"), tint = if (loved) Color(0xFFFB7185) else LocalLook.current.dim) }
                IconButton({ Nav.menu.value = MenuFor(t) }) { Icon(Icons.Rounded.MoreVert, tx("Options", "Seçenekler")) }
            }
            if (wide) Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), Arrangement.spacedBy(28.dp), Alignment.CenterVertically) {
                art(Modifier.weight(1f).fillMaxHeight().padding(bottom = 12.dp))
                panel(Modifier.weight(1.1f))
            } else {
                art(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 26.dp, vertical = 10.dp))
                panel(Modifier.fillMaxWidth().padding(horizontal = 26.dp).padding(bottom = 14.dp))
            }
        }
    }
    if (queue) QueueSheet(now) { queue = false }
    if (equalizer) EqSheet { equalizer = false }
}

/** The cover: swiping sideways changes the track, pausing makes it smaller. */
@Composable
private fun Artwork(t: Track, playing: Boolean) {
    val drag = remember(t.id) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val scale by animateFloatAsState(if (playing) 1f else 0.9f, spring(dampingRatio = 0.55f, stiffness = 260f), label = "kapak")
    Cover(
        coverModel(t),
        Modifier.widthIn(max = 420.dp).aspectRatio(1f)
            .offset { IntOffset(drag.value.roundToInt(), 0) }
            .graphicsLayer { scaleX = scale; scaleY = scale; rotationZ = drag.value / 60f; alpha = 1f - (kotlin.math.abs(drag.value) / 1400f).coerceAtMost(0.6f) }
            .shadow(26.dp, RoundedCornerShape(28.dp)).clip(RoundedCornerShape(28.dp))
            .pointerInput(t.id) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        val far = size.width * 0.28f
                        when { drag.value < -far -> PlayerState.next(); drag.value > far -> PlayerState.previous() }
                        scope.launch { drag.animateTo(0f, spring(dampingRatio = 0.6f)) }
                    },
                    onDragCancel = { scope.launch { drag.animateTo(0f) } },
                ) { _, dx -> scope.launch { drag.snapTo(drag.value + dx) } }
            },
        72.dp, big = true,
    )
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Controls(t: Track, now: NowPlaying, lyrics: Boolean, onLyrics: () -> Unit, onEqualizer: () -> Unit, onQueue: () -> Unit, modifier: Modifier) {
    val look = LocalLook.current
    val c = MaterialTheme.colorScheme
    val video = t.kind == Kind.VIDEO
    Column(modifier) {
        Text(t.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(t.artist.ifEmpty { " " }, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.titleMedium, color = look.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (now.error != null) Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(now.error, Modifier.weight(1f), color = c.error, style = MaterialTheme.typography.bodyMedium)
            TextButton(PlayerState::toggle) { Text(tx("Try again", "Yeniden dene")) }
        }
        SeekBar(now)
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            IconButton(PlayerState::toggleShuffle) { Icon(Icons.Rounded.Shuffle, if (now.shuffle) tx("Shuffle on", "Karışık açık") else tx("Shuffle off", "Karışık kapalı"), tint = if (now.shuffle) c.primary else look.dim) }
            IconButton(PlayerState::previous, Modifier.size(60.dp)) { Icon(Icons.Rounded.SkipPrevious, tx("Previous", "Önceki"), Modifier.size(42.dp)) }
            SlimeButton(78.dp, if (now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (now.playing) tx("Pause", "Duraklat") else tx("Play", "Oynat"), now.loading, PlayerState::toggle)
            IconButton(PlayerState::next, Modifier.size(60.dp)) { Icon(Icons.Rounded.SkipNext, tx("Next", "Sonraki"), Modifier.size(42.dp)) }
            IconButton(PlayerState::cycleRepeat) {
                Icon(
                    if (now.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    when (now.repeat) { Player.REPEAT_MODE_ONE -> tx("Repeat one", "Tek parça tekrar"); Player.REPEAT_MODE_ALL -> tx("Repeat all", "Tümünü tekrar"); else -> tx("Repeat off", "Tekrar kapalı") },
                    tint = if (now.repeat != Player.REPEAT_MODE_OFF) c.primary else look.dim,
                )
            }
        }
        val data by Store.data.collectAsStateWithLifecycle()
        Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            val cell = Modifier.weight(1f)
            if (t.webUrl != null) ToolButton(if (video) Icons.Rounded.MusicNote else Icons.Rounded.OndemandVideo, if (video) tx("Audio", "Sese geç") else "Video", modifier = cell) {
                PlayerState.switchKind(if (video) Kind.AUDIO else Kind.VIDEO)
            }
            if (!video) ToolButton(Icons.Rounded.Lyrics, tx("Lyrics", "Sözler"), lyrics, cell, onLyrics)
            else if (!t.isLocal) QualityTool(cell)
            ToolButton(Icons.Rounded.Equalizer, "EQ", data.settings.eq.on, cell, onEqualizer)
            var speeds by remember { mutableStateOf(false) }
            Box(cell) {
                ToolButton(Icons.Rounded.Speed, if (now.speed == 1f) tx("Speed", "Hız") else "${now.speed}x", now.speed != 1f, Modifier.fillMaxWidth()) { speeds = true }
                DropdownMenu(speeds, { speeds = false }) {
                    listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { v ->
                        DropdownMenuItem({ Text("${v}x", color = if (v == now.speed) c.primary else c.onSurface) }, { speeds = false; PlayerState.setSpeed(v) })
                    }
                }
            }
            if (t.webUrl != null) {
                val owned = remember(data.library, t) { t.isLocal || Store.shelf.find(t) != null }
                if (owned) ToolButton(Icons.Rounded.CheckCircle, tx("Saved", "İndirildi"), true, cell) { Downloads.messages.tryEmit(tx("This track is on your phone; it plays without internet too", "Bu parça telefonunda; internetsiz de çalar")) }
                else ToolButton(Icons.Rounded.Download, if (data.downloads.any { it.track.key == t.key }) tx("Queued", "Sırada") else tx("Save", "İndir"), modifier = cell) { Nav.download.value = listOf(t) }
            }
            ToolButton(Icons.AutoMirrored.Rounded.QueueMusic, tx("Queue", "Sıra"), modifier = cell, onClick = onQueue)
        }
    }
}

@Composable
private fun QualityTool(modifier: Modifier) {
    val data by Store.data.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        ToolButton(Icons.Rounded.HighQuality, "${data.settings.streamHeight}p", modifier = Modifier.fillMaxWidth()) { open = true }
        DropdownMenu(open, { open = false }) {
            listOf(1080, 720, 480, 360).forEach { h ->
                DropdownMenuItem({ Text("${h}p", color = if (h == data.settings.streamHeight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) }, {
                    open = false; Store.settings { it.copy(streamHeight = h) }; PlayerState.switchKind(Kind.VIDEO, h)
                })
            }
        }
    }
}

@Composable
fun ToolButton(icon: ImageVector, label: String, on: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val color = if (on) MaterialTheme.colorScheme.primary else LocalLook.current.dim
    Column(modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = color)
        Text(label, Modifier.padding(top = 3.dp), style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThinSlider(value: Float, onChange: (Float) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val touch = remember { MutableInteractionSource() }
    val colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color, inactiveTrackColor = Color.White.copy(alpha = 0.18f))
    Slider(
        value.coerceIn(0f, 1f), onChange, modifier, onValueChangeFinished = onDone, interactionSource = touch, colors = colors,
        thumb = { Box(Modifier.size(20.dp), Alignment.Center) { Box(Modifier.size(14.dp).clip(SlimeShape).background(color)) } },
        track = { SliderDefaults.Track(it, Modifier.height(5.dp), colors = colors, drawStopIndicator = null, thumbTrackGapSize = 0.dp) },
    )
}

@Composable
private fun SeekBar(now: NowPlaying) {
    val pos = rememberPosition()
    var held by remember { mutableStateOf<Float?>(null) }
    val total = now.durationMs.coerceAtLeast(1)
    val shown = held ?: (pos.toFloat() / total)
    // The slider shouldn't jump back when released: it is held until the new position arrives.
    LaunchedEffect(pos) { val h = held; if (h != null && kotlin.math.abs(pos.toFloat() / total - h) < 0.02f) held = null }
    var sent by remember { mutableStateOf(0) }
    LaunchedEffect(sent) { if (sent > 0) { delay(1500); held = null } }
    Column(Modifier.padding(top = 10.dp)) {
        ThinSlider(shown, { held = it }, { held?.let { PlayerState.seekTo((it * total).toLong()) }; sent++ })
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            val dim = LocalLook.current.dim
            Text(formatTime((shown.coerceIn(0f, 1f) * now.durationMs / 1000).toLong()), style = MaterialTheme.typography.labelMedium, color = dim)
            Text(formatTime(now.durationMs / 1000), style = MaterialTheme.typography.labelMedium, color = dim)
        }
    }
}

@Composable
private fun LyricsPanel(t: Track, now: NowPlaying) {
    val look = LocalLook.current
    var failed by remember(t.id) { mutableStateOf(false) }
    var custom by remember(t.id) { mutableStateOf<String?>(null) }
    var typing by remember(t.id) { mutableStateOf("") }
    val context = LocalContext.current
    val lyrics by produceState<Lyrics?>(null, t.id, custom) {
        value = null; failed = false
        // The times of the whole song's lyrics don't fit a clip.
        val found = if (isClip(t.webUrl) && custom == null) null else runCatching { LyricsApi.find(t.title, t.artist, t.seconds, custom) }.getOrNull()
        failed = found == null
        value = found
    }
    val l = lyrics
    if (l == null) return Box(Modifier.fillMaxSize(), Alignment.Center) {
        if (failed) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(tx("No lyrics found for this song", "Bu şarkının sözleri bulunamadı"), color = look.dim)
            SearchField(typing, { typing = it }, tx("Search by artist and song name", "Sanatçı ve şarkı adıyla ara"), Modifier.padding(vertical = 12.dp)) { if (typing.isNotBlank()) custom = typing.trim() }
        } else CircularProgressIndicator()
    }
    val pos = rememberPosition()
    val active = if (l.synced) l.lines.indexOfLast { it.atMs <= pos + 250 } else -1
    val list = rememberLazyListState()
    LaunchedEffect(active) {
        if (active >= 0 && !list.isScrollInProgress) list.animateScrollToItem(active, -(list.layoutInfo.viewportSize.height * 0.36f).toInt())
    }
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(vertical = 36.dp)) {
        itemsIndexed(l.lines) { i, line ->
            val color by animateColorAsState(
                when { !l.synced -> Color.White.copy(alpha = 0.9f); i == active -> Color.White; else -> Color.White.copy(alpha = 0.42f) }, label = "satır",
            )
            Text(
                line.text.ifEmpty { "♪" },
                Modifier.fillMaxWidth().clickable(l.synced) { PlayerState.seekTo(line.atMs) }.padding(vertical = 8.dp),
                color = color, style = MaterialTheme.typography.titleLarge, fontWeight = if (i == active) FontWeight.ExtraBold else FontWeight.SemiBold,
            )
        }
        item {
            TextButton({
                val name = t.title.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().take(80)
                val ok = runCatching { Media.saveText(context, if (l.synced) "$name.lrc" else "$name.txt", if (l.synced) Captions.lrc(l.lines) else l.lines.joinToString("\n") { it.text }) }.isSuccess
                Downloads.messages.tryEmit(if (ok) tx("Lyrics saved to Downloads/TKPlay", "Sözler İndirilenler/TKPlay klasörüne kaydedildi") else tx("Couldn't save the lyrics", "Sözler kaydedilemedi"))
            }) { Text(tx("Save the lyrics to a file", "Sözleri dosyaya kaydet")) }
        }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueSheet(now: NowPlaying, onClose: () -> Unit) = ModalBottomSheet(onClose, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
    Text(tx("Queue", "Sıra"), Modifier.padding(horizontal = 24.dp, vertical = 6.dp), style = MaterialTheme.typography.titleLarge)
    LazyColumn(Modifier.navigationBarsPadding(), rememberLazyListState((now.index - 1).coerceAtLeast(0))) {
        itemsIndexed(now.queue, key = { i, t -> "$i${t.id}" }) { i, t ->
            TrackRow(
                t, i == now.index, now.playing,
                trailing = { if (i != now.index) IconButton({ PlayerState.removeAt(i) }) { Icon(Icons.Rounded.Close, tx("Remove from queue", "Sıradan çıkar"), tint = LocalLook.current.dim) } },
            ) { PlayerState.jumpTo(i) }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoSurface(modifier: Modifier) {
    AndroidView(
        { PlayerView(it).apply { useController = false; setShutterBackgroundColor(android.graphics.Color.BLACK) } },
        modifier, onRelease = { it.player = null }, update = { it.player = PlayerState.player },
    )
}

@Composable
private fun FullVideo(now: NowPlaying, onExit: () -> Unit) {
    var controls by remember { mutableStateOf(true) }
    LaunchedEffect(controls, now.playing) { if (controls && now.playing) { delay(3200); controls = false } }
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
        detectTapGestures(
            onTap = { controls = !controls },
            onDoubleTap = { p -> PlayerState.seekTo((PlayerState.positionMs + if (p.x > size.width / 2) 10_000 else -10_000).coerceAtLeast(0)) },
        )
    }) {
        VideoSurface(Modifier.fillMaxSize())
        if (now.loading) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
        if (controls) Column(
            Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent, Color.Black.copy(alpha = 0.75f)))).padding(horizontal = 32.dp, vertical = 14.dp),
            Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(now.track?.title.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onExit) { Icon(Icons.Rounded.Close, tx("Exit full screen", "Tam ekrandan çık")) }
            }
            Box(Modifier.fillMaxWidth(), Alignment.Center) {
                if (!now.loading) SlimeButton(72.dp, if (now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (now.playing) tx("Pause", "Duraklat") else tx("Play", "Oynat"), onClick = PlayerState::toggle)
            }
            SeekBar(now)
        }
    }
}

@Composable
fun Fullscreen(on: Boolean) {
    val activity = LocalContext.current as? Activity ?: return
    val view = LocalView.current
    DisposableEffect(on) {
        val bars = WindowCompat.getInsetsController(activity.window, view)
        if (on) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            bars.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
private fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on) { view.keepScreenOn = on; onDispose { view.keepScreenOn = false } }
}
