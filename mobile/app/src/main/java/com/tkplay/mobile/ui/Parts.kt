package com.tkplay.mobile.ui

import com.tkplay.mobile.data.tx
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.asImage
import coil3.compose.AsyncImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.toBitmap
import com.tkplay.mobile.data.Kind
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.formatTime
import com.tkplay.mobile.engine.Downloads
import com.tkplay.mobile.engine.YouTube
import kotlinx.coroutines.delay

/** The slime dome of the app icon: the shape of the main play button and of empty screens. */
val SlimeShape = GenericShape { size, _ -> addPath(slimePath(size)) }

fun slimePath(size: Size) = Path().apply {
    val sx = size.width / 568f; val sy = size.height / 528f
    fun x(v: Float) = (v - 228f) * sx
    fun y(v: Float) = (v - 228f) * sy
    moveTo(x(512f), y(228f))
    cubicTo(x(660f), y(228f), x(792f), y(365f), x(796f), y(525f))
    cubicTo(x(800f), y(668f), x(704f), y(756f), x(512f), y(756f))
    cubicTo(x(320f), y(756f), x(224f), y(668f), x(228f), y(525f))
    cubicTo(x(232f), y(365f), x(364f), y(228f), x(512f), y(228f))
    close()
}

/** A slime button that spreads when pressed and springs back when released. */
@Composable
fun SlimeButton(size: Dp, icon: ImageVector, label: String, loading: Boolean = false, onClick: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val bounce = spring<Float>(dampingRatio = 0.32f, stiffness = Spring.StiffnessMediumLow)
    val quick = spring<Float>(stiffness = Spring.StiffnessHigh)
    val wide by animateFloatAsState(if (pressed) 1.14f else 1f, if (pressed) quick else bounce, label = "en")
    val tall by animateFloatAsState(if (pressed) 0.82f else 1f, if (pressed) quick else bounce, label = "boy")
    val c = MaterialTheme.colorScheme
    val look = LocalLook.current
    Box(
        Modifier
            .size(size * 1.08f, size)
            .graphicsLayer {
                scaleX = wide; scaleY = tall
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
            }
            .drawBehind {
                drawCircle(
                    Brush.radialGradient(listOf(look.glowA.copy(alpha = 0.45f), Color.Transparent), radius = this.size.width * 0.85f),
                    radius = this.size.width * 0.85f,
                )
            }
            .clip(SlimeShape)
            .background(Brush.radialGradient(0f to Color.White.copy(alpha = 0.55f), 0.28f to c.primary, 1f to look.glowA.copy(alpha = 0.75f)))
            .clickable(press, ripple(color = Color.White)) {
                haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                onClick()
            }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (loading) CircularProgressIndicator(Modifier.size(size * 0.42f), color = c.onPrimary, strokeWidth = 3.dp)
        else Icon(icon, null, Modifier.size(size * 0.54f), tint = c.onPrimary)
    }
}

/** Reads the embedded album cover from content:// addresses. */
data class LocalCover(val uri: String)

class LocalCoverFetcher(private val data: LocalCover, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val bitmap = android.media.MediaMetadataRetriever().use { r ->
            runCatching {
                r.setDataSource(options.context, android.net.Uri.parse(data.uri))
                r.embeddedPicture?.let {
                    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size, o)
                    o.inSampleSize = (minOf(o.outWidth, o.outHeight) / 720).coerceAtLeast(1)
                    o.inJustDecodeBounds = false
                    android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size, o)
                } ?: r.getScaledFrameAtTime(1_000_000, 0, 720, 720)
            }.getOrNull()
        } ?: return null
        return ImageFetchResult(bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    class Factory : Fetcher.Factory<LocalCover> {
        override fun create(data: LocalCover, options: Options, imageLoader: ImageLoader) = LocalCoverFetcher(data, options)
    }
}

fun coverLoader(context: PlatformContext) = ImageLoader.Builder(context).components { add(LocalCoverFetcher.Factory()) }.build()

fun coverModel(t: Track): Any? = t.thumb ?: t.localUri?.let(::LocalCover)

@Composable
fun Cover(model: Any?, modifier: Modifier = Modifier, iconSize: Dp = 24.dp, big: Boolean = false) {
    val look = LocalLook.current
    // Not every video has the large picture; the small one is used then.
    var shown by remember(model) { mutableStateOf(if (big && model is String) YouTube.bigThumb(model) else model) }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerLow).background(Brush.linearGradient(listOf(look.glowA.copy(alpha = 0.32f), look.glowB.copy(alpha = 0.32f)))), Alignment.Center) {
        Icon(Icons.Rounded.MusicNote, null, Modifier.size(iconSize), tint = Color.White.copy(alpha = 0.85f))
        if (model != null) AsyncImage(
            ImageRequest.Builder(LocalContext.current).data(shown)
                .apply { if (model is LocalCover) memoryCacheKey("kapak:" + model.uri) }.crossfade(200).build(),
            null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onError = { shown = model },
        )
    }
}

/** [block] runs only while the app is on the screen and [on]; it doesn't wake the phone in the background. */
@Composable
fun WhileVisible(on: Boolean, vararg keys: Any?, block: suspend () -> Unit) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(on, owner, *keys) { if (on) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { block() } }
}

/** The screen below the full-screen player: it isn't animated because it can't be seen. */
val LocalCovered = compositionLocalOf { false }

/** Three bars that move on the playing track. They stop when hidden or paused. */
@Composable
fun PlayingBars(playing: Boolean, color: Color, modifier: Modifier = Modifier) {
    var ms by remember { mutableLongStateOf(0L) }
    // At this size 30 frames per second are enough; the screen's 90–120 Hz isn't drawn for nothing.
    WhileVisible(playing && !LocalCovered.current) { while (true) { delay(33); ms += 33 } }
    Canvas(modifier.size(18.dp)) {
        val w = size.width / 4.2f
        BEATS.forEachIndexed { i, beat ->
            val at = (ms % (beat * 2)).toFloat() / beat
            val h = size.height * if (playing) 0.3f + 0.7f * (if (at > 1) 2 - at else at) else 0.35f
            drawRoundRect(color, Offset(i * w * 1.6f, size.height - h), Size(w, h), CornerRadius(w / 2))
        }
    }
}
private val BEATS = longArrayOf(420, 560, 490)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrackRow(
    t: Track,
    current: Boolean = false,
    playing: Boolean = false,
    downloaded: Boolean = false,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    onMenu: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val look = LocalLook.current
    Row(
        modifier.fillMaxWidth().combinedClickable(onLongClick = onMenu, onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = look.rowGap, bottom = look.rowGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (look.covers || current) Box(Modifier.padding(end = 13.dp)) {
            val shape = RoundedCornerShape(look.corner * 0.75f)
            if (look.covers) Cover(coverModel(t), Modifier.size(54.dp).clip(shape))
            if (current) Box(Modifier.size(if (look.covers) 54.dp else 24.dp).clip(shape).background(Color.Black.copy(alpha = if (look.covers) 0.55f else 0f)), Alignment.Center) {
                PlayingBars(playing, c.primary)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (current) c.primary else c.onSurface)
            Spacer(Modifier.height(2.dp))
            val info = listOfNotNull(t.artist.ifBlank { null }, if (t.seconds > 0) formatTime(t.seconds) else null, t.label.ifBlank { null })
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (downloaded) {
                    Icon(Icons.Rounded.Check, tx("Downloaded", "İndirildi"), Modifier.size(14.dp), tint = look.gold)
                    Spacer(Modifier.width(4.dp))
                }
                Text(info.joinToString("  ·  "), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = look.dim)
            }
        }
        if (trailing != null) trailing()
        if (onMenu != null) IconButton(onMenu) { Icon(Icons.Rounded.MoreVert, tx("Options", "Seçenekler"), tint = look.dim) }
    }
}

/** A download button if it isn't downloaded, progress if it is in the queue, a check mark if it is downloaded. */
@Composable
fun DownloadButton(t: Track) {
    val data by Store.data.collectAsStateWithLifecycle()
    val look = LocalLook.current
    val owned = remember(data.library, t) { Store.shelf.run { find(t, Kind.AUDIO) ?: find(t, Kind.VIDEO) } != null }
    val queued = data.downloads.firstOrNull { it.track.key == t.key }
    when {
        owned -> IconButton({ Downloads.messages.tryEmit(tx("This track is already downloaded", "Bu parça zaten indirildi")) }) { Icon(Icons.Rounded.CheckCircle, tx("Downloaded", "İndirildi"), tint = look.gold) }
        queued != null -> IconButton(Nav::openDownloads) {
            if (queued.progress > 0f) CircularProgressIndicator({ queued.progress }, Modifier.size(22.dp), strokeWidth = 2.5.dp, trackColor = look.line)
            else CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
        }
        else -> IconButton({ Nav.download.value = listOf(t) }) { Icon(Icons.Rounded.Download, tx("Download", "İndir"), tint = MaterialTheme.colorScheme.primary) }
    }
}

/** A filled one-line text field with round corners. */
@Composable
fun SearchField(
    value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, icon: ImageVector = Icons.Rounded.Search,
    action: ImeAction = ImeAction.Search, onGo: () -> Unit = {},
) {
    val look = LocalLook.current
    TextField(
        value, onChange, modifier.fillMaxWidth(), placeholder = { Text(hint, color = look.dim, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(icon, null, tint = look.dim) },
        trailingIcon = { if (value.isNotEmpty()) IconButton({ onChange("") }) { Icon(Icons.Rounded.Close, tx("Clear", "Temizle"), tint = look.dim) } },
        singleLine = true, shape = RoundedCornerShape(18.dp), keyboardOptions = KeyboardOptions(imeAction = action), keyboardActions = KeyboardActions { onGo() },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = look.card, unfocusedContainerColor = look.card,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(LocalLook.current.card).padding(16.dp), content = content)

@Composable
fun Empty(title: String, text: String, action: (@Composable () -> Unit)? = null) {
    val look = LocalLook.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(92.dp, 84.dp).clip(SlimeShape)
                .background(Brush.linearGradient(listOf(look.glowA.copy(alpha = 0.55f), look.glowB.copy(alpha = 0.35f)))),
            Alignment.Center,
        ) { Icon(Icons.Rounded.MusicNote, null, Modifier.size(34.dp), tint = Color.White) }
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = look.dim, textAlign = TextAlign.Center)
        if (action != null) { Spacer(Modifier.height(20.dp)); action() }
    }
}

@Composable
fun ScreenTitle(text: String, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 6.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
        trailing()
    }
}

@Composable
fun SectionTitle(text: String, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 4.dp),
        Arrangement.SpaceBetween, Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.titleLarge)
        trailing()
    }
}

/** The cover's main color: the player's background is painted to match the track. */
@Composable
fun rememberCoverColor(model: Any?, fallback: Color): Color {
    val context = LocalContext.current
    val color by produceState(fallback, model) {
        if (model == null) { value = fallback; return@produceState }
        val r = coil3.SingletonImageLoader.get(context).execute(ImageRequest.Builder(context).data(model).size(48).allowHardware(false).build())
        val image = r.image ?: run { value = fallback; return@produceState }
        value = dominant(image.toBitmap(48, 48)) ?: fallback
    }
    return color
}

private fun dominant(b: android.graphics.Bitmap): Color? {
    val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
    val weight = FloatArray(24); val sums = Array(24) { FloatArray(3) }
    val hsv = FloatArray(3)
    for (p in px) {
        android.graphics.Color.colorToHSV(p, hsv)
        if (hsv[2] < 0.15f || hsv[1] < 0.18f) continue
        val i = (hsv[0] / 15f).toInt().coerceIn(0, 23); val w = hsv[1] * hsv[2]
        weight[i] += w
        sums[i][0] += hsv[0] * w; sums[i][1] += hsv[1] * w; sums[i][2] += hsv[2] * w
    }
    val i = weight.indices.maxBy { weight[it] }
    if (weight[i] < 12f) return null
    return Color.hsv(sums[i][0] / weight[i], (sums[i][1] / weight[i]).coerceIn(0.4f, 0.8f), (sums[i][2] / weight[i]).coerceIn(0.45f, 0.75f))
}
