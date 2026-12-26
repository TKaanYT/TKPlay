package com.tkplay.mobile.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.tkplay.mobile.data.Background
import com.tkplay.mobile.data.Settings

/** The app's background: the theme's glow, the Tensura night, a plain color or the user's picture. */
@Composable
fun Backdrop(s: Settings) {
    if (s.amoled) return
    val look = LocalLook.current
    val soft = if (s.blur > 0) Modifier.blur(s.blur.dp) else Modifier
    val shade = Modifier.fillMaxSize().background(Color(0xFF030710).copy(alpha = s.dim / 100f))
    Box(Modifier.fillMaxSize()) {
        when (s.background) {
            Background.GLOW -> Canvas(Modifier.fillMaxSize()) {
                drawRect(
                    Brush.radialGradient(listOf(look.glowA.copy(alpha = 0.13f), Color.Transparent), Offset(size.width * 0.1f, -size.width * 0.15f), size.width * 1.1f),
                    size = Size(size.width, size.width * 1.2f),
                )
            }
            Background.SOLID -> Box(Modifier.fillMaxSize().background(Color(s.solidColor)))
            Background.ART -> { Canvas(Modifier.fillMaxSize().then(soft)) { tempest() }; Box(shade) }
            Background.IMAGE -> { AsyncImage(s.backgroundImage, null, Modifier.fillMaxSize().then(soft), contentScale = ContentScale.Crop); Box(shade) }
        }
    }
}

private fun path(d: String): Path = PathParser().parsePathString(d).toPath()
private val hills by lazy { path("M0 1560 L190 1390 L360 1500 L600 1290 L820 1450 L1080 1330 L1080 2340 L0 2340 Z") }
private val lake by lazy { path("M0 1690 C200 1620 380 1750 600 1680 C800 1615 940 1730 1080 1665 L1080 2340 L0 2340 Z") }
private val slime by lazy { path("M0 -92 C92 -92 162 -15 166 56 C168 104 108 118 0 118 C-108 118 -168 104 -166 56 C-162 -15 -92 -92 0 -92 Z") }
private val gloss by lazy { path("M-28 -68 C-80 -62 -120 -18 -130 30 C-132 42 -112 48 -104 34 C-88 8 -56 -32 -14 -44 C-2 -48 -10 -70 -28 -68 Z") }
private val eyes by lazy { path("M-66 28 Q-42 12 -18 28 M18 28 Q42 12 66 28") }
private val up by lazy { path("M0 -265 L230 132 L-230 132 Z") }
private val STARS = listOf(
    130f to 260f, 410f to 170f, 690f to 330f, 930f to 210f, 250f to 620f, 70f to 900f, 540f to 520f, 1010f to 980f, 330f to 1120f, 760f to 1130f, 180f to 1260f, 890f to 120f,
)

/** Night over the Jura Forest: the desktop's drawing (TempestCrest.tsx) arranged for an upright screen. */
private fun DrawScope.tempest() {
    val k = maxOf(size.width / 1080f, size.height / 2340f)
    drawRect(Color(0xFF040914))
    translate((size.width - 1080 * k) / 2, (size.height - 2340 * k) / 2) {
        scale(k, k, Offset.Zero) {
            val all = Size(1080f, 2340f)
            drawRect(Brush.radialGradient(0f to Color(0xFF0F3460), 0.42f to Color(0xFF071A34), 1f to Color(0xFF030712), center = Offset(730f, 650f), radius = 1700f), size = all)
            drawRect(Brush.radialGradient(0f to Color(0x7300D4FF), 0.45f to Color(0x2E0284C7), 1f to Color.Transparent, center = Offset(760f, 1560f), radius = 900f), size = all)
            drawRect(Brush.radialGradient(0f to Color(0x38FBBF24), 0.55f to Color(0x1F7C3AED), 1f to Color.Transparent, center = Offset(260f, 480f), radius = 820f), size = all)
            drawPath(hills, Color(0xB8050D1C))
            drawPath(lake, Brush.horizontalGradient(listOf(Color(0x2E0284C7), Color(0x4722D3EE), Color(0x248B5CF6)), 0f, 1080f))
            translate(700f, 700f) {
                val gold = Color(0x47FBBF24); val cyan = Color(0x4722D3EE)
                drawCircle(gold, 310f, Offset.Zero, style = Stroke(2.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))))
                drawCircle(cyan, 275f, Offset.Zero, style = Stroke(3f))
                drawCircle(gold, 215f, Offset.Zero, style = Stroke(2f))
                for (turn in listOf(0f to Color(0x4738BDF8), 45f to gold)) rotate(turn.first, Offset.Zero) { drawRect(turn.second, Offset(-195f, -195f), Size(390f, 390f), style = Stroke(2.2f)) }
                drawPath(up, Color(0x4767E8F9), style = Stroke(1.8f))
                rotate(180f, Offset.Zero) { drawPath(up, Color(0x47FDE68A), style = Stroke(1.8f)) }
            }
            translate(740f, 1590f) {
                scale(1.25f, 1.25f, Offset.Zero) {
                    drawOval(Color(0x2100D4FF), Offset(-185f, 82f), Size(370f, 52f))
                    drawPath(slime, Brush.radialGradient(0f to Color(0x99CFFAFE), 0.38f to Color(0x6622D3EE), 0.82f to Color(0x400284C7), 1f to Color(0x261E3A8A), center = Offset(-26f, -18f), radius = 215f))
                    drawPath(slime, Color(0x997DD3FC), style = Stroke(3f))
                    drawPath(eyes, Color(0xB3061428), style = Stroke(5f, cap = StrokeCap.Round))
                    drawPath(gloss, Color(0x4DFFFFFF))
                }
            }
            STARS.forEachIndexed { i, (x, y) -> drawCircle((if (i % 3 == 2) Color(0xFFFDE047) else Color(0xFF67E8F9)).copy(alpha = 0.5f + i % 4 * 0.08f), 3f + i % 3, Offset(x, y)) }
        }
    }
}
