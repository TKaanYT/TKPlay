package com.tkplay.mobile.ui

import com.tkplay.mobile.data.tx
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.tkplay.mobile.data.Clip
import com.tkplay.mobile.data.Track
import com.tkplay.mobile.data.wholeLink
import com.tkplay.mobile.engine.Engine
import com.tkplay.mobile.engine.Resolved
import com.tkplay.mobile.engine.Stream
import com.tkplay.mobile.player.PlayerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** Changing the chosen part; the ends never cross and never leave the video. */
internal object ClipMath {
    const val SHORTEST = 0.5
    private fun tenth(t: Double) = Math.round(t * 10) / 10.0

    fun from(c: Clip, t: Double) = c.copy(from = tenth(t.coerceAtMost(c.to - SHORTEST).coerceAtLeast(0.0)))
    fun to(c: Clip, t: Double, duration: Double) = c.copy(to = tenth(t.coerceAtLeast(c.from + SHORTEST).coerceAtMost(duration)))
    fun move(c: Clip, by: Double, duration: Double): Clip {
        val start = tenth((c.from + by).coerceAtMost(duration - c.length).coerceAtLeast(0.0))
        return Clip(start, tenth(start + c.length))
    }

    /** The clip with some room on both sides, for finer cuts. */
    fun near(c: Clip, duration: Double): Clip {
        val room = maxOf(2.0, c.length * 0.4)
        return Clip((c.from - room).coerceAtLeast(0.0), (c.to + room).coerceAtMost(duration))
    }
}

/** What a finger holds on the timeline. */
internal enum class Grip { FROM, TO, MIDDLE, PLACE }

/** The ends are outside the clip and win over the middle; [reach] is how far from them a finger still counts. */
internal fun gripAt(x: Float, left: Float, right: Float, reach: Float): Grip {
    val inner = minOf(reach / 2, (right - left) / 3)
    return when {
        x > left - reach && x < left + inner -> Grip.FROM
        x < right + reach && x > right - inner -> Grip.TO
        x in left..right -> Grip.MIDDLE
        else -> Grip.PLACE
    }
}

/** A video with a timeline: drag both ends, or hold the middle, to choose the part to download. */
@OptIn(UnstableApi::class)
@Composable
fun ClipEditor(track: Track, clip: Clip?, set: (Clip?) -> Unit) {
    val context = LocalContext.current
    val look = LocalLook.current
    val link = wholeLink(track.webUrl!!)
    var resolved by remember { mutableStateOf<Resolved?>(null) }
    var failed by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf(true) }
    var at by remember { mutableStateOf(0.0) }
    val player = remember { ExoPlayer.Builder(context).build().apply { setSeekParameters(SeekParameters.EXACT) } }
    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) { waiting = state == Player.STATE_BUFFERING }
            override fun onPlayerError(error: PlaybackException) { failed = true }
        }
        player.addListener(listener)
        onDispose { player.release() }
    }

    val duration = (resolved?.track?.seconds?.takeIf { it > 0 } ?: track.seconds).toDouble()
    val range = clip ?: Clip(0.0, duration)
    val now by rememberUpdatedState(range)
    // The whole video isn't a clip: it downloads the usual, faster way.
    val tell by rememberUpdatedState { c: Clip -> set(c.takeIf { it.length < duration }) }
    var view by remember(duration) { mutableStateOf(Clip(0.0, duration)) }

    LaunchedEffect(link) {
        try {
            val r = Engine.resolve(link, track.referer)
            resolved = r
            val video = preview(r)
            fun source(s: Stream) = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setUserAgent(s.headers["User-Agent"]).setDefaultRequestProperties(s.headers)
                .let { web -> MediaItem.fromUri(s.url).let { if (s.hls) HlsMediaSource.Factory(web).createMediaSource(it) else ProgressiveMediaSource.Factory(web).createMediaSource(it) } }
            player.setMediaSource(
                if (video == null) source(r.audio!!) else if (video.muxed || r.audio == null) source(video.stream) else MergingMediaSource(true, true, source(video.stream), source(r.audio))
            )
            player.prepare()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }

    // The pictures of the timeline: the nearest keyframes, which the site sends quickly.
    val frames = remember(view) { mutableStateListOf<Pair<Int, ImageBitmap>>() }
    LaunchedEffect(resolved, view) {
        val s = resolved?.let(::preview)?.stream?.takeIf { !it.hls } ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            runCatching {
                MediaMetadataRetriever().use { m ->
                    m.setDataSource(s.url, s.headers)
                    for (i in (0 until FRAMES).sortedBy { it % 2 }) {
                        ensureActive()
                        val t = view.from + view.length * (i + 0.5) / FRAMES
                        val b: Bitmap = m.getScaledFrameAtTime((t * 1e6).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 200, 200) ?: continue
                        withContext(Dispatchers.Main) { frames += i to b.asImageBitmap() }
                    }
                }
            }
        }
    }

    fun seek(t: Double) { at = t; player.seekTo((t * 1000).toLong()) }
    fun play() {
        PlayerState.pause()
        val p = player.currentPosition / 1000.0
        if (p < now.from - 0.05 || p >= now.to - 0.05) seek(now.from)
        player.play()
    }
    // The picture moves on with the player and goes back to the start at the end of the clip.
    LaunchedEffect(playing) {
        while (playing) {
            val p = player.currentPosition / 1000.0
            if (p >= now.to) seek(now.from) else at = p
            delay(40)
        }
    }

    Column {
        Box(
            Modifier.fillMaxWidth().padding(top = 12.dp).height(210.dp).clip(MaterialTheme.shapes.medium).background(Color.Black)
                .clickable(enabled = resolved != null && !failed) { if (playing) player.pause() else play() },
            Alignment.Center,
        ) {
            if (resolved == null || failed || resolved?.videos?.isEmpty() == true) Cover(coverModel(track), Modifier.fillMaxSize())
            else AndroidView({ PlayerView(it).apply { useController = false; setShutterBackgroundColor(android.graphics.Color.TRANSPARENT); this.player = player } }, Modifier.fillMaxSize(), onRelease = { it.player = null })
            if (failed) Text(
                tx("The preview couldn't be opened. You can still choose the part below and download it.", "Önizleme açılamadı. Yine de aşağıdan kısmı seçip indirebilirsin."),
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)).padding(24.dp), color = Color.White, style = MaterialTheme.typography.bodyMedium,
            )
            else if (resolved == null || waiting) CircularProgressIndicator(color = Color.White)
            else if (!playing) Icon(Icons.Rounded.PlayArrow, tx("Play the clip", "Klibi oynat"), Modifier.size(56.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(10.dp), tint = Color.White)
        }

        if (duration <= 0) return@Column Text(tx("Reading the video's length…", "Videonun uzunluğu okunuyor…"), Modifier.padding(vertical = 16.dp), color = look.dim)
        Timeline(range, view, duration, at, frames, { player.pause() }, { tell(it) }, ::seek)
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), Arrangement.SpaceBetween) {
            Text(Clip.clock(view.from), style = MaterialTheme.typography.labelMedium, color = look.dim)
            Text(Clip.clock(at), style = MaterialTheme.typography.labelMedium)
            Text(Clip.clock(view.to), style = MaterialTheme.typography.labelMedium, color = look.dim)
        }

        Row(Modifier.fillMaxWidth().padding(top = 10.dp), Arrangement.spacedBy(10.dp)) {
            EndBox(tx("Start", "Baş"), range.from, Modifier.weight(1f), { player.pause(); ClipMath.from(now, now.from + it).let { c -> tell(c); seek(c.from) } }) { tell(ClipMath.from(now, at)) }
            EndBox(tx("End", "Son"), range.to, Modifier.weight(1f), { player.pause(); ClipMath.to(now, now.to + it, duration).let { c -> tell(c); seek(c.to) } }) { tell(ClipMath.to(now, at, duration)) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(tx("Length ", "Uzunluk ") + Clip.clock(range.length), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            val near = view.length < duration
            FilterChip(!near, { view = Clip(0.0, duration) }, { Text(tx("Whole", "Tümü")) })
            FilterChip(near, { view = ClipMath.near(now, duration) }, { Text(tx("Zoom in", "Yaklaş")) })
        }
        Text(
            tx("Drag both ends to shorten it, or hold the middle to move it.", "İki ucundan sürükleyip kısalt ya da ortasından tutup kaydır."),
            Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = look.dim,
        )
    }
}

private const val FRAMES = 8

/** A small picture is enough to choose the part; the download takes the chosen quality. */
private fun preview(r: Resolved) = r.videos.filterKeys { it <= 480 }.maxByOrNull { it.key }?.value ?: r.videos.minByOrNull { it.key }?.value

@Composable
private fun EndBox(label: String, value: Double, modifier: Modifier, step: (Double) -> Unit, here: () -> Unit) {
    val look = LocalLook.current
    Column(modifier.clip(MaterialTheme.shapes.medium).background(look.card).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = look.dim)
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            IconButton({ step(-0.1) }) { Icon(Icons.Rounded.Remove, tx("$label: 0.1 seconds earlier", "$label: 0,1 saniye önce")) }
            Text(Clip.clock(value), style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
            IconButton({ step(0.1) }) { Icon(Icons.Rounded.Add, tx("$label: 0.1 seconds later", "$label: 0,1 saniye sonra")) }
        }
        TextButton(here) { Text(tx("Set here", "Buraya al")) }
    }
}

@Composable
private fun Timeline(clip: Clip, view: Clip, duration: Double, at: Double, frames: List<Pair<Int, ImageBitmap>>, hold: () -> Unit, set: (Clip) -> Unit, seek: (Double) -> Unit) {
    val look = LocalLook.current
    val color = MaterialTheme.colorScheme.primary
    val haptic = LocalHapticFeedback.current
    val now by rememberUpdatedState(clip)
    val shown by rememberUpdatedState(view)
    val tell by rememberUpdatedState(set)
    val go by rememberUpdatedState(seek)
    val stop by rememberUpdatedState(hold)
    val edge = 18.dp
    Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp)) {
        Canvas(
            Modifier.fillMaxWidth().height(68.dp).pointerInput(duration) {
                val pad = edge.toPx()
                val width = size.width - 2 * pad
                fun x(t: Double) = pad + ((t - shown.from) / shown.length * width).toFloat()
                fun time(x: Float) = (shown.from + (x - pad) / width * shown.length).coerceIn(0.0, duration)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    // The sheet behind doesn't scroll while the timeline is held.
                    down.consume()
                    val start = now
                    val grip = gripAt(down.position.x, x(start.from), x(start.to), 30.dp.toPx())
                    if (grip == Grip.FROM || grip == Grip.TO) { stop(); haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                    if (grip == Grip.PLACE) go(time(down.position.x))
                    var moved = false
                    horizontalDrag(down.id) { change ->
                        val px = change.position.x - down.position.x
                        change.consume()
                        if (!moved && abs(px) < 6.dp.toPx()) return@horizontalDrag
                        moved = true
                        val by = px / width * shown.length
                        when (grip) {
                            Grip.FROM -> ClipMath.from(start, start.from + by).let { tell(it); go(it.from) }
                            Grip.TO -> ClipMath.to(start, start.to + by, duration).let { tell(it); go(it.to) }
                            Grip.MIDDLE -> ClipMath.move(start, by, duration).let { tell(it); go(it.from) }
                            Grip.PLACE -> go(time(change.position.x))
                        }
                    }
                    if (!moved && grip == Grip.MIDDLE) go(time(down.position.x))
                }
            }
        ) {
            val pad = edge.toPx()
            val width = size.width - 2 * pad
            val top = 6.dp.toPx()
            val tall = size.height - 2 * top
            fun x(t: Double) = (pad + ((t - view.from) / view.length * width).toFloat()).coerceIn(pad, pad + width)
            drawRect(look.card, Offset(pad, top), Size(width, tall))
            val w = width / FRAMES
            frames.forEach { (i, b) -> frame(b, pad + i * w, top, w, tall) }
            val (left, right) = x(clip.from) to x(clip.to)
            val dark = Color.Black.copy(alpha = 0.68f)
            drawRect(dark, Offset(pad, top), Size(left - pad, tall))
            drawRect(dark, Offset(right, top), Size(pad + width - right, tall))
            val line = 3.dp.toPx()
            drawRect(color, Offset(left, top - line), Size(right - left, line))
            drawRect(color, Offset(left, top + tall), Size(right - left, line))
            val grip = Size(15.dp.toPx(), tall + 2 * line)
            fun end(at: Float) {
                drawRoundRect(color, Offset(at, top - line), grip, CornerRadius(5.dp.toPx()))
                val mid = at + grip.width / 2
                drawLine(Color.Black.copy(alpha = 0.6f), Offset(mid, size.height / 2 - 9.dp.toPx()), Offset(mid, size.height / 2 + 9.dp.toPx()), 2.dp.toPx(), StrokeCap.Round)
            }
            if (clip.from >= view.from - 0.01) end(left - grip.width)
            if (clip.to <= view.to + 0.01) end(right)
            if (at in view.from..view.to) drawLine(Color.White, Offset(x(at), 0f), Offset(x(at), size.height), 2.5.dp.toPx(), StrokeCap.Round)
        }
        // For screen readers: both ends as sliders.
        Row(Modifier.fillMaxWidth().height(68.dp)) {
            listOf(true, false).forEach { start ->
                Box(Modifier.weight(1f).fillMaxSize().semantics {
                    contentDescription = if (start) tx("Start of the clip", "Klibin başı") else tx("End of the clip", "Klibin sonu")
                    progressBarRangeInfo = ProgressBarRangeInfo((if (start) clip.from else clip.to).toFloat(), 0f..duration.toFloat())
                    setProgress { v -> tell(if (start) ClipMath.from(now, v.toDouble()) else ClipMath.to(now, v.toDouble(), duration)); true }
                })
            }
        }
    }
}

/** The middle of a picture, filling its place. */
private fun DrawScope.frame(b: ImageBitmap, x: Float, y: Float, w: Float, h: Float) {
    val scale = maxOf(w / b.width, h / b.height)
    val cut = IntSize((w / scale).roundToInt().coerceIn(1, b.width), (h / scale).roundToInt().coerceIn(1, b.height))
    drawImage(b, IntOffset((b.width - cut.width) / 2, (b.height - cut.height) / 2), cut, IntOffset(x.roundToInt(), y.roundToInt()), IntSize(w.roundToInt() + 1, h.roundToInt()))
}
