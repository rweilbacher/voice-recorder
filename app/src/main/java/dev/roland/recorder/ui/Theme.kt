@file:OptIn(ExperimentalTextApi::class)

package dev.roland.recorder.ui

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
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import dev.roland.recorder.R

@Immutable
data class Palette(
    val app: Color, val ink: Color, val soft: Color, val tint: Color, val accentText: Color,
    val dock: Color, val dockRaised: Color,
)

val Red = Color(0xFFD9341B)
val PausedGrey = Color(0xFF3A3C46)
val DockInk = Color(0xFF17181D)

private val light = Palette(Color.White, DockInk, Color(0xFF6A6C75), Color(0xFFF1F1F3), Red, DockInk, Color(0xFF2B2D35))
private val dark = Palette(
    Color(0xFF0F1013), Color(0xFFF2F2F4), Color(0xFFA0A2AD), Color(0xFF1D1E24), Color(0xFFFF7D67), Color(0xFF1E1F26), Color(0xFF32343E),
)

val LocalPalette = staticCompositionLocalOf { light }

val Figtree = FontFamily(
    listOf(400, 500, 600, 700).map {
        Font(R.font.figtree, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
    },
)

@Composable
fun RecorderTheme(content: @Composable () -> Unit) {
    val isDark = isSystemInDarkTheme()
    val p = if (isDark) dark else light
    val scheme = (if (isDark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.ink, onPrimary = p.app, background = p.app, onBackground = p.ink, surface = p.app, onSurface = p.ink,
        surfaceContainerLow = p.app, surfaceContainerHigh = p.app, onSurfaceVariant = p.soft,
        inverseSurface = p.ink, inverseOnSurface = p.app,
    )
    val base = Typography()
    fun TextStyle.fig() = copy(fontFamily = Figtree)
    val type = Typography(
        bodyLarge = base.bodyLarge.fig(), bodyMedium = base.bodyMedium.fig(), bodySmall = base.bodySmall.fig(),
        titleLarge = base.titleLarge.fig(), titleMedium = base.titleMedium.fig(), labelLarge = base.labelLarge.fig(),
        labelMedium = base.labelMedium.fig(), headlineSmall = base.headlineSmall.fig(),
    )
    CompositionLocalProvider(LocalPalette provides p) { MaterialTheme(scheme, typography = type, content = content) }
}
