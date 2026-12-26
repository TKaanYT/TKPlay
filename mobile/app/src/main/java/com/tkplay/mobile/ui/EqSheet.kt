package com.tkplay.mobile.ui

import com.tkplay.mobile.data.tx
import androidx.annotation.OptIn
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import com.tkplay.mobile.data.Eq
import com.tkplay.mobile.data.Store
import com.tkplay.mobile.player.Equalizer
import kotlin.math.pow
import kotlin.math.roundToInt

/** Presets: ten bands from 31 Hz to 16 kHz in dB. */
internal val EQ_PRESETS get() = listOf(
    tx("Flat", "Düz") to listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
    tx("Bass", "Bas") to listOf(6f, 5.5f, 4.5f, 2.5f, 0.5f, 0f, 0f, 0f, 0f, 0f),
    tx("Treble", "Tiz") to listOf(0f, 0f, 0f, 0f, 0f, 1f, 2.5f, 4f, 5f, 5.5f),
    "Pop" to listOf(-1.5f, -0.5f, 0.5f, 2f, 3f, 3f, 2f, 0.5f, 1f, 1.5f),
    "Rock" to listOf(4.5f, 4f, 3f, 1f, -1f, -0.5f, 1f, 2.5f, 3.5f, 4f),
    "Hip-hop" to listOf(5f, 5f, 3f, 1.5f, -1f, -0.5f, 1f, 0.5f, 2f, 2.5f),
    tx("Electronic", "Elektronik") to listOf(4.5f, 4.5f, 2f, 0f, -1.5f, 0.5f, 0.5f, 2f, 4f, 4.5f),
    tx("Acoustic", "Akustik") to listOf(3f, 3f, 2.5f, 1f, 1.5f, 1.5f, 2.5f, 3f, 2.5f, 2f),
    tx("Vocal", "Vokal") to listOf(-3f, -2.5f, -1.5f, 0.5f, 2.5f, 4f, 4f, 2.5f, 1f, 0f),
    tx("Jazz", "Caz") to listOf(3f, 2.5f, 1.5f, 2f, -1f, -1f, 0.5f, 1.5f, 2.5f, 3f),
    tx("Classical", "Klasik") to listOf(3.5f, 3f, 2f, 1f, -0.5f, -0.5f, 0f, 1.5f, 2.5f, 3f),
)

private fun db(v: Float) = (if (v > 0) "+" else "") + if (v % 1 == 0f) "${v.toInt()}" else "$v".replace(".", tx(".", ","))

@OptIn(UnstableApi::class)
@Composable
fun EqSheet(onClose: () -> Unit) = Sheet(onClose) {
    val data by Store.data.collectAsStateWithLifecycle()
    val eq = data.settings.eq
    val look = LocalLook.current
    fun set(change: (Eq) -> Eq) = Store.settings { it.copy(eq = change(it.eq)) }

    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tx("Equalizer", "Ekolayzer"), style = MaterialTheme.typography.titleLarge)
            Text(tx("Applies to everything that plays on this phone", "Bu telefonda çalan her şeye uygulanır"), style = MaterialTheme.typography.bodyMedium, color = look.dim)
        }
        Switch(eq.on, { on -> set { it.copy(on = on) } }, Modifier.semantics { contentDescription = tx("Equalizer", "Ekolayzer") })
    }

    // Touching a preset or a slider also turns the equalizer on.
    val mine = eq.custom?.let { listOf(tx("My setting", "Kendi ayarım") to it) }.orEmpty()
    val options = mine + EQ_PRESETS
    val chosen = EQ_PRESETS.firstOrNull { it.second == eq.gains }?.first ?: mine.firstOrNull()?.first
    val row = rememberLazyListState((options.indexOfFirst { it.first == chosen } - 1).coerceAtLeast(0))
    LazyRow(state = row, contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(options, key = { it.first }) { (name, gains) ->
            FilterChip(eq.on && name == chosen, { set { it.copy(on = true, gains = gains) } }, { Text(name) })
        }
    }

    Board(eq) { band, v ->
        set { e -> val g = List(Equalizer.BANDS.size) { if (it == band) v else e.gains.getOrElse(it) { 0f } }; e.copy(on = true, gains = g, custom = g) }
    }

    Column(Modifier.padding(horizontal = 24.dp)) {
        fun percent(v: Int) = if (v == 0) tx("Off", "Kapalı") else com.tkplay.mobile.data.percent(v)
        ValueSlider(tx("Bass boost", "Bas güçlendirme"), percent(eq.bass), eq.bass.toFloat(), 0f..100f, 5f) { v -> set { it.copy(on = true, bass = v.toInt()) } }
        ValueSlider(tx("Wide sound", "Geniş ses"), percent(eq.wide), eq.wide.toFloat(), 0f..100f, 5f, tx("Spreads the sound to both sides on headphones", "Kulaklıkta sesi iki yana açar")) { v -> set { it.copy(on = true, wide = v.toInt()) } }
        TextButton(
            { set { it.copy(gains = EQ_PRESETS[0].second, bass = 0, wide = 0) } }, Modifier.align(Alignment.CenterHorizontally),
            enabled = eq.bass != 0 || eq.wide != 0 || eq.gains.any { it != 0f },
        ) { Text(tx("Reset", "Sıfırla")) }
    }
}

/** Ten upright sliders, and behind them the shape the sound really gets. A double tap resets a band. */
@OptIn(UnstableApi::class)
@Composable
private fun Board(eq: Eq, set: (Int, Float) -> Unit) {
    val look = LocalLook.current
    val haptic = LocalHapticFeedback.current
    val color by animateColorAsState(if (eq.on) MaterialTheme.colorScheme.primary else look.dim, label = "renk")
    val ink = MaterialTheme.colorScheme.onSurface
    val tell by rememberUpdatedState(set)
    val count = Equalizer.BANDS.size
    var held by remember { mutableIntStateOf(-1) }
    // When a preset is chosen the sliders spring into place; the slider under a finger follows at once.
    val shown = List(count) { i ->
        animateFloatAsState(eq.gains.getOrElse(i) { 0f }, if (held == i) snap() else spring(dampingRatio = 0.62f, stiffness = 320f), label = "bant")
    }
    val bass by animateFloatAsState(eq.bass.toFloat(), label = "bas")
    val points = remember { List(97) { 31.25 * 2.0.pow(it / 96.0 * count - 0.5) } }

    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp).clip(MaterialTheme.shapes.medium).background(look.card).padding(horizontal = 6.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth()) {
            repeat(count) { i ->
                val v = eq.gains.getOrElse(i) { 0f }
                Text(db(v), Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = if (v != 0f) color else look.dim, maxLines = 1, softWrap = false)
            }
        }
        Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(190.dp)) {
            Canvas(Modifier.fillMaxSize()) {
                val knob = Size(20.dp.toPx(), 19.dp.toPx())
                val room = size.height / 2 - knob.height / 2
                fun y(v: Float) = size.height / 2 - (v / Equalizer.MAX * room)
                val step = size.width / count
                for (v in listOf(-Equalizer.MAX, 0f, Equalizer.MAX)) drawLine(look.line, Offset(0f, y(v)), Offset(size.width, y(v)), if (v == 0f) 1.5.dp.toPx() else 1f)
                repeat(count) { drawLine(look.line, Offset(step * (it + 0.5f), y(Equalizer.MAX)), Offset(step * (it + 0.5f), y(-Equalizer.MAX)), 4.dp.toPx(), StrokeCap.Round) }

                val curve = Equalizer.curve(Eq(true, shown.map { it.value }, (bass).roundToInt()), points)
                val line = Path()
                curve.forEachIndexed { i, v ->
                    val at = Offset(size.width * i / (curve.size - 1), y(v).coerceIn(0f, size.height))
                    if (i == 0) line.moveTo(at.x, at.y) else line.lineTo(at.x, at.y)
                }
                val area = Path().apply { addPath(line); lineTo(size.width, y(0f)); lineTo(0f, y(0f)); close() }
                drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.34f), color.copy(alpha = 0.06f), color.copy(alpha = 0.34f))))
                drawPath(line, color.copy(alpha = 0.22f), style = Stroke(8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(line, color, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))

                shown.forEachIndexed { i, s ->
                    val grow = if (held == i) 1.3f else 1f
                    val k = Size(knob.width * grow, knob.height * grow)
                    translate(step * (i + 0.5f) - k.width / 2, y(s.value) - k.height / 2) { drawPath(slimePath(k), if (held == i) ink else color) }
                }
            }
            Row(Modifier.fillMaxSize()) {
                repeat(count) { i ->
                    val v = eq.gains.getOrElse(i) { 0f }
                    val now by rememberUpdatedState(v)
                    Box(
                        Modifier.weight(1f).fillMaxHeight()
                            .semantics {
                                contentDescription = "${Equalizer.BANDS[i]} Hz"
                                progressBarRangeInfo = ProgressBarRangeInfo(v, -Equalizer.MAX..Equalizer.MAX, 47)
                                setProgress { tell(i, ((it * 2).roundToInt() / 2f).coerceIn(-Equalizer.MAX, Equalizer.MAX)); true }
                            }
                            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { tell(i, 0f); haptic.performHapticFeedback(HapticFeedbackType.SegmentTick) }) }
                            .pointerInput(Unit) {
                                var at = 0f
                                detectVerticalDragGestures({ at = now; held = i }, { held = -1 }, { held = -1 }) { change, by ->
                                    change.consume()
                                    at = (at - by / (size.height - 19.dp.toPx()) * 2 * Equalizer.MAX).coerceIn(-Equalizer.MAX, Equalizer.MAX)
                                    val next = (at * 2).roundToInt() / 2f
                                    if (next != now) {
                                        if (next == 0f || next == Equalizer.MAX || next == -Equalizer.MAX) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        tell(i, next)
                                    }
                                }
                            },
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Equalizer.BANDS.forEach { hz ->
                Text(if (hz >= 1000) "${hz / 1000}k" else "$hz", Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = look.dim, maxLines = 1, softWrap = false)
            }
        }
    }
}
