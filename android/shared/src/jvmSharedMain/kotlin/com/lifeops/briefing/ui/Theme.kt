package com.lifeops.briefing.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Shared Signboard tokens. Keep phone, desktop and widget configuration in one theme. */
object Signboard {
    val Yellow = Color(0xFFFFCC00)
    val Charcoal = Color(0xFF111417)
    val BoardInk = Color(0xFFF1F2EE)
    val BoardMuted = Color(0xFFB9C0C8)
    val BoardLine = Color(0xFF3A3F45)
    val Blue = Color(0xFF0A3D91)
}

private val Dark = darkColorScheme(
    primary = Signboard.Yellow, onPrimary = Signboard.Charcoal,
    primaryContainer = Color(0xFF26292E), onPrimaryContainer = Signboard.Yellow,
    inversePrimary = Signboard.Blue,
    secondary = Color(0xFFAAC7FF), onSecondary = Signboard.Charcoal,
    // Material's own, which the time picker's AM/PM takes, is maroon.
    tertiary = Signboard.Yellow, onTertiary = Signboard.Charcoal,
    tertiaryContainer = Signboard.Yellow, onTertiaryContainer = Signboard.Charcoal,
    secondaryContainer = Signboard.Yellow, onSecondaryContainer = Signboard.Charcoal,
    background = Color(0xFF121417), onBackground = Signboard.BoardInk,
    surface = Color(0xFF121417), onSurface = Signboard.BoardInk,
    surfaceVariant = Color(0xFF262A30), onSurfaceVariant = Color(0xFFAAB1B9),
    surfaceContainerLowest = Color(0xFF0D0F12), surfaceContainerLow = Color(0xFF171A1E),
    surfaceContainer = Color(0xFF1C2025), surfaceContainerHigh = Color(0xFF252A30),
    surfaceContainerHighest = Color(0xFF30353B),
    outline = Color(0xFF7D858E), outlineVariant = Color(0xFF30353B),
    error = Color(0xFFFFB4AB), errorContainer = Color(0xFF5C1A1A),
)
private val Light = lightColorScheme(
    primary = Signboard.Charcoal, onPrimary = Signboard.Yellow,
    primaryContainer = Signboard.Yellow, onPrimaryContainer = Signboard.Charcoal,
    inversePrimary = Signboard.Yellow,
    secondary = Signboard.Blue, onSecondary = Color.White,
    tertiary = Signboard.Blue, onTertiary = Color.White,
    tertiaryContainer = Signboard.Yellow, onTertiaryContainer = Signboard.Charcoal,
    secondaryContainer = Signboard.Yellow, onSecondaryContainer = Signboard.Charcoal,
    background = Color(0xFFECEEEA), onBackground = Signboard.Charcoal,
    surface = Color(0xFFECEEEA), onSurface = Signboard.Charcoal,
    surfaceVariant = Color(0xFFDDE0DA), onSurfaceVariant = Color(0xFF4C535B),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF3F5F0),
    surfaceContainer = Color(0xFFFAFBF8), surfaceContainerHigh = Color(0xFFE3E6DF),
    surfaceContainerHighest = Color(0xFFD3D6D0),
    outline = Color(0xFF697169), outlineVariant = Color(0xFFD3D6D0),
    error = Color(0xFFAE281C), errorContainer = Color(0xFFFFDAD5),
)
/** Overpass, after highway signage (SIL Open Font License, see OFL-Overpass.txt). */
internal expect val Overpass: FontFamily

private fun type(size: Int, weight: FontWeight = FontWeight.Normal, line: Int = size + 6) =
    TextStyle(fontFamily = Overpass, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)
private val SignboardType = Typography(
    headlineLarge = type(34, FontWeight.Black, 36), headlineMedium = type(30, FontWeight.Black, 34),
    headlineSmall = type(28, FontWeight.Black, 32), titleLarge = type(24, FontWeight.ExtraBold, 28),
    titleMedium = type(19, FontWeight.Bold, 24), titleSmall = type(18, FontWeight.ExtraBold, 23),
    bodyLarge = type(16, FontWeight.Medium, 23), bodyMedium = type(14, line = 20), bodySmall = type(13, line = 18),
    labelLarge = type(14, FontWeight.Bold, 19), labelMedium = type(13, FontWeight.Bold, 18), labelSmall = type(12, FontWeight.SemiBold, 16),
)

@Composable
fun LifeOpsTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) Dark else Light,
        typography = SignboardType,
        shapes = Shapes(extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(4.dp),
            medium = RoundedCornerShape(6.dp), large = RoundedCornerShape(6.dp), extraLarge = RoundedCornerShape(8.dp)),
        content = content,
    )
}
