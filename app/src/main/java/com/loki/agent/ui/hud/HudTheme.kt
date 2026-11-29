package com.loki.agent.ui.hud

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.loki.agent.R

/**
 * Colours for the HUD look. Everything is black, off-white and one red.
 * Text pairs are checked against WCAG AA in HudContrastTest.
 */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
object Hud {
    val Black = Color(0xFF000000)
    val Panel = Color(0xFF0E0E0E)
    val Panel2 = Color(0xFF161616)
    val Fg = Color(0xFFEDEDED)
    val White = Color(0xFFFFFFFF)
    val Muted = Color(0xFF9C9C9C)
    val Soft = Color(0xFFBDBDBD)
    val Line = Color(0xFF2B2B2B)
    val Track = Color(0xFF1E1E1E)
    val Red = Color(0xFFD71921)       // fills: buttons, gauges, dots
    val RedText = Color(0xFFFF4D55)   // red text on black (D71921 is too dark for small text)

    // fonts are in res/font, all SIL Open Font License (texts in assets/licenses)
    val Mono = FontFamily(Font(R.font.share_tech_mono))
    val Body = FontFamily(
        Font(R.font.space_grotesk, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
        Font(R.font.space_grotesk, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
        Font(R.font.space_grotesk, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
        Font(R.font.space_grotesk, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700))),
    )
    val Dot = FontFamily(
        Font(R.font.doto, FontWeight.ExtraBold, variationSettings = FontVariation.Settings(FontVariation.weight(800), FontVariation.Setting("ROND", 100f))),
    )

    val label = TextStyle(fontFamily = Mono, fontSize = 11.sp, letterSpacing = 1.5.sp, color = Muted)
    val mono = TextStyle(fontFamily = Mono, fontSize = 13.sp, letterSpacing = 0.8.sp)
    val body = TextStyle(fontFamily = Body, fontSize = 15.sp, lineHeight = 21.sp)
    val dot = TextStyle(fontFamily = Dot, fontWeight = FontWeight.ExtraBold)
}

private val scheme = darkColorScheme(
    primary = Hud.Red, onPrimary = Hud.White,
    primaryContainer = Hud.Panel2, onPrimaryContainer = Hud.Fg,
    secondary = Hud.Fg, onSecondary = Hud.Black,
    secondaryContainer = Hud.Fg, onSecondaryContainer = Hud.Black,
    tertiary = Hud.RedText, onTertiary = Hud.Black,
    background = Hud.Black, onBackground = Hud.Fg,
    surface = Hud.Black, onSurface = Hud.Fg,
    surfaceVariant = Hud.Panel, onSurfaceVariant = Hud.Soft,
    surfaceContainer = Hud.Panel, surfaceContainerHigh = Hud.Panel2, surfaceContainerHighest = Hud.Panel2,
    surfaceContainerLow = Hud.Panel, surfaceContainerLowest = Hud.Black,
    outline = Hud.Line, outlineVariant = Hud.Line,
    error = Hud.RedText, onError = Hud.Black, errorContainer = Hud.Panel2, onErrorContainer = Hud.RedText,
    inverseSurface = Hud.Fg, inverseOnSurface = Hud.Black,
)

private val type = Typography(
    displayLarge = Hud.dot.copy(fontSize = 56.sp), displayMedium = Hud.dot.copy(fontSize = 44.sp), displaySmall = Hud.dot.copy(fontSize = 36.sp),
    headlineLarge = Hud.dot.copy(fontSize = 40.sp), headlineMedium = Hud.dot.copy(fontSize = 34.sp), headlineSmall = Hud.dot.copy(fontSize = 30.sp),
    titleLarge = Hud.mono.copy(fontSize = 18.sp, letterSpacing = 1.4.sp), titleMedium = Hud.mono.copy(fontSize = 15.sp, letterSpacing = 1.2.sp),
    titleSmall = Hud.mono.copy(fontSize = 13.sp, letterSpacing = 1.2.sp),
    bodyLarge = Hud.body, bodyMedium = Hud.body.copy(fontSize = 14.sp, lineHeight = 20.sp), bodySmall = Hud.body.copy(fontSize = 12.5.sp, lineHeight = 17.sp, color = Hud.Soft),
    labelLarge = Hud.mono.copy(fontSize = 13.sp, letterSpacing = 1.4.sp), labelMedium = Hud.label.copy(fontSize = 11.5.sp), labelSmall = Hud.label,
)

private val sharp = RoundedCornerShape(2.dp)
private val shapes = Shapes(extraSmall = sharp, small = sharp, medium = sharp, large = sharp, extraLarge = sharp)

/** Dark only: the HUD look is built around a black screen. */
@Composable
fun HudTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = scheme, typography = type, shapes = shapes) {
        // plain Text() picks this up, so nothing ends up black on black
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Hud.Fg, content = content)
    }
