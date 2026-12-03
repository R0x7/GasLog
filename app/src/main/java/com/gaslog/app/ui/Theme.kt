package com.gaslog.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

// Green (secondary) = "looks good" checks, amber (tertiary) = warnings. Every surface role is set so
// nothing falls back to Material's stock purple (dialogs, menus, switches).
private val LightColors = lightColorScheme(
    primary = Color(0xFFD9480F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE3D5),
    onPrimaryContainer = Color(0xFF4A1500),
    secondary = Color(0xFF2B8A3E),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6F4EA),
    onSecondaryContainer = Color(0xFF1E6B34),
    tertiary = Color(0xFF8A4600),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFF1DC),
    onTertiaryContainer = Color(0xFF8A4600),
    background = Color(0xFFF4F2EE),
    onBackground = Color(0xFF1B1A18),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1B1A18),
    surfaceVariant = Color(0xFFF0ECE6),
    onSurfaceVariant = Color(0xFF6B665F),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAF8F5),
    surfaceContainer = Color(0xFFF7F5F1),
    surfaceContainerHigh = Color(0xFFF4F2EE),
    surfaceContainerHighest = Color(0xFFF0ECE6),
    outline = Color(0xFF8C867D),
    outlineVariant = Color(0xFFE2DDD5),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFF7A3D),
    onPrimary = Color(0xFF2A1004),
    primaryContainer = Color(0xFF5C2408),
    onPrimaryContainer = Color(0xFFFFDBCB),
    secondary = Color(0xFF8CE0A0),
    onSecondary = Color(0xFF0B3A19),
    secondaryContainer = Color(0xFF16301D),
    onSecondaryContainer = Color(0xFF8CE0A0),
    tertiary = Color(0xFFFFC27A),
    onTertiary = Color(0xFF472A00),
    tertiaryContainer = Color(0xFF3A2A12),
    onTertiaryContainer = Color(0xFFFFC27A),
    background = Color(0xFF141312),
    onBackground = Color(0xFFECE7E1),
    surface = Color(0xFF1F1D1B),
    onSurface = Color(0xFFECE7E1),
    surfaceVariant = Color(0xFF2A2724),
    onSurfaceVariant = Color(0xFFA8A199),
    surfaceContainerLowest = Color(0xFF0F0E0D),
    surfaceContainerLow = Color(0xFF1B1918),
    surfaceContainer = Color(0xFF22201E),
    surfaceContainerHigh = Color(0xFF2A2724),
    surfaceContainerHighest = Color(0xFF34312E),
    outline = Color(0xFF8A837A),
    outlineVariant = Color(0xFF3A3632),
)

private val Type = Typography().run {
    copy(
        displaySmall = displaySmall.copy(fontWeight = FontWeight.ExtraBold, fontFeatureSettings = "tnum"),
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

// extraSmall rounds the text fields and menus; large is the section card.
private val Rounded = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun GasTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        typography = Type,
        shapes = Rounded,
        content = content,
    )
}

/** Border/label color for values read from a photo. */
@Composable
fun photoColor(): Color = if (isSystemInDarkTheme()) Color(0xFF74C0FC) else Color(0xFF1864AB)

/** Border/label color for values the app calculated. */
@Composable
fun calcColor(): Color = if (isSystemInDarkTheme()) Color(0xFFB197FC) else Color(0xFF7048E8)

/** Border/label color for values two reads agreed on. */
@Composable
fun checkedColor(): Color = if (isSystemInDarkTheme()) Color(0xFF69DB7C) else Color(0xFF2B8A3E)
