package com.tkplay.mobile.ui

import com.tkplay.mobile.data.tx
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tkplay.mobile.data.Settings

class Look(
    val glowA: Color, val glowB: Color, val gold: Color, val card: Color, val line: Color, val dim: Color,
    val corner: Dp = 16.dp, val rowGap: Dp = 7.dp, val covers: Boolean = true,
)

val LocalLook = staticCompositionLocalOf<Look> { error(tx("No theme", "Tema yok")) }

@Composable
fun TKPlayTheme(settings: Settings, content: @Composable () -> Unit) {
    val t = THEMES.firstOrNull { it.id == settings.theme } ?: THEMES.first()
    val bg = if (settings.amoled) Color.Black else Color(t.bg)
    val bg2 = if (settings.amoled) Color(t.bg).compositeOver(Color.Black) else Color(t.bg2)
    val primary = Color(t.primary)
    val ink = Color(0xFFEAF2FB)
    val card = ink.copy(alpha = 0.055f).compositeOver(bg2)
    val dim = ink.copy(alpha = 0.64f).compositeOver(bg)
    val on = if (primary.luminance() > 0.35f) Color(0xFF04101C) else Color.White
    val scheme = darkColorScheme(
        primary = primary, onPrimary = on,
        primaryContainer = primary.copy(alpha = 0.18f).compositeOver(bg2), onPrimaryContainer = ink,
        secondary = Color(t.secondary), onSecondary = Color(0xFF1A1204),
        secondaryContainer = primary.copy(alpha = 0.16f).compositeOver(bg2), onSecondaryContainer = ink,
        tertiary = Color(t.glowB),
        background = bg, onBackground = ink, surface = bg, onSurface = ink,
        surfaceVariant = card, onSurfaceVariant = dim,
        surfaceContainerLowest = bg, surfaceContainerLow = bg2, surfaceContainer = bg2,
        surfaceContainerHigh = card, surfaceContainerHighest = ink.copy(alpha = 0.1f).compositeOver(bg2),
        outline = ink.copy(alpha = 0.28f), outlineVariant = ink.copy(alpha = 0.12f),
        error = Color(0xFFFF8A8A), onError = Color(0xFF2B0508),
    )
    val base = Typography()
    fun TextStyle.w(weight: FontWeight, size: Int, line: Int, spacing: Double = 0.0) =
        copy(fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = spacing.sp)
    val type = base.copy(
        headlineLarge = base.headlineLarge.w(FontWeight.ExtraBold, 32, 38, -0.6),
        headlineSmall = base.headlineSmall.w(FontWeight.ExtraBold, 24, 30, -0.3),
        titleLarge = base.titleLarge.w(FontWeight.Bold, 20, 26, -0.2),
        titleMedium = base.titleMedium.w(FontWeight.SemiBold, 16, 21),
        bodyLarge = base.bodyLarge.w(FontWeight.Medium, 15, 20),
        bodyMedium = base.bodyMedium.w(FontWeight.Normal, 13, 18),
        labelLarge = base.labelLarge.w(FontWeight.SemiBold, 14, 18),
        labelMedium = base.labelMedium.w(FontWeight.SemiBold, 12, 16),
    )
    val corner = listOf(5.dp, 16.dp, 24.dp)[settings.corners.coerceIn(0, 2)]
    CompositionLocalProvider(
        LocalLook provides Look(
            Color(t.glowA), Color(t.glowB), Color(t.secondary), card.copy(alpha = settings.cardOpacity / 100f), ink.copy(alpha = 0.1f), dim,
            corner, listOf(3.dp, 7.dp, 12.dp)[settings.density.coerceIn(0, 2)], settings.showCovers,
        ),
    ) {
        MaterialTheme(
            scheme, typography = type,
            shapes = Shapes(small = RoundedCornerShape(corner * 0.625f), medium = RoundedCornerShape(corner), large = RoundedCornerShape(corner * 1.5f)),
            content = content,
        )
    }
}
