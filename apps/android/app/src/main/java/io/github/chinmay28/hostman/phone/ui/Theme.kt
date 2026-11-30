package io.github.chinmay28.hostman.phone.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chinmay28.hostman.core.phone.Tone

/**
 * The web client's design tokens (apps/web/src/styles.css, :root and its
 * prefers-color-scheme: dark twin), value for value, so the native screens
 * are the same app in a different toolkit.
 */
@Immutable
data class HmColors(
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val border: Color,
    val text: Color,
    val textDim: Color,
    val accent: Color,
    val accentSoft: Color,
    val good: Color,
    val goodSoft: Color,
    val warn: Color,
    val warnSoft: Color,
    val bad: Color,
    val badSoft: Color,
) {
    fun fg(t: Tone) = when (t) {
        Tone.GOOD -> good
        Tone.WARN -> warn
        Tone.BAD -> bad
        Tone.NEUTRAL -> textDim
        Tone.ACCENT -> accent
    }

    fun soft(t: Tone) = when (t) {
        Tone.GOOD -> goodSoft
        Tone.WARN -> warnSoft
        Tone.BAD -> badSoft
        Tone.NEUTRAL -> surface2
        Tone.ACCENT -> accentSoft
    }
}

val Light = HmColors(
    bg = Color(0xFFF2F2F7), surface = Color(0xFFFFFFFF), surface2 = Color(0xFFF7F7FA), border = Color(0xFFE2E2EA),
    text = Color(0xFF16161A), textDim = Color(0xFF6B6B76), accent = Color(0xFF5B5BD6), accentSoft = Color(0xFFEEEEFC),
    good = Color(0xFF17864B), goodSoft = Color(0xFFE4F6EC), warn = Color(0xFF9A6100), warnSoft = Color(0xFFFDF1DD),
    bad = Color(0xFFC0362C), badSoft = Color(0xFFFCECEB),
)

val Dark = HmColors(
    bg = Color(0xFF0B0B0F), surface = Color(0xFF17171D), surface2 = Color(0xFF1F1F27), border = Color(0xFF2A2A34),
    text = Color(0xFFF2F2F5), textDim = Color(0xFF9A9AA8), accent = Color(0xFF8B8BF5), accentSoft = Color(0xFF22223A),
    good = Color(0xFF4ADE80), goodSoft = Color(0xFF14301F), warn = Color(0xFFFBBF24), warnSoft = Color(0xFF33260A),
    bad = Color(0xFFF87171), badSoft = Color(0xFF3A1A19),
)

/** The deployment log's own colours: dark in both themes, as .log is. */
object LogColors {
    val bg = Color(0xFF0C0C11)
    val text = Color(0xFFE6E6EF)
    val ok = Color(0xFF6EE7A8)
    val err = Color(0xFFFCA5A5)
    val cmd = Color(0xFFA5B4FC)
}

val LocalHm = staticCompositionLocalOf { Light }

/** Every word and number the web sets in ui-monospace. */
val Mono = FontFamily.Monospace

@Composable
fun HostManTheme(content: @Composable () -> Unit) {
    val c = if (isSystemInDarkTheme()) Dark else Light
    val scheme = (if (c === Dark) darkColorScheme() else lightColorScheme()).copy(
        primary = c.accent,
        onPrimary = Color.White,
        primaryContainer = c.accentSoft,
        onPrimaryContainer = c.accent,
        secondaryContainer = c.accentSoft,
        onSecondaryContainer = c.accent,
        background = c.bg,
        onBackground = c.text,
        surface = c.bg,
        onSurface = c.text,
        surfaceVariant = c.surface2,
        onSurfaceVariant = c.textDim,
        surfaceContainer = c.surface,
        surfaceContainerHigh = c.surface,
        surfaceContainerHighest = c.surface2,
        surfaceContainerLow = c.surface,
        outline = c.border,
        outlineVariant = c.border,
        error = c.bad,
        errorContainer = c.badSoft,
    )
    val base = Typography()
    val type = base.copy(
        titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
        titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
        bodyLarge = base.bodyLarge.copy(fontSize = 16.sp),
        bodyMedium = base.bodyMedium.copy(fontSize = 14.sp),
        bodySmall = base.bodySmall.copy(fontSize = 13.sp),
    )
    CompositionLocalProvider(LocalHm provides c) {
        MaterialTheme(colorScheme = scheme, typography = type, shapes = MaterialTheme.shapes.copy(), content = content)
    }
}

val Radius = 16.dp
