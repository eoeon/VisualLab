package com.example.visuallab.ui.common

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val paper = Color(0xFFFCFCFA)
private val ink = Color(0xFF191A1E)
private val night = Color(0xFF17181B)
private val white = Color(0xFFF8F8F5)

private val light = lightColorScheme(
    background = paper, onBackground = ink, surface = paper, onSurface = ink,
    primary = Color(0xFF284CE0), onPrimary = Color.White,
    onSurfaceVariant = Color(0xFF626468), surfaceVariant = Color(0xFFEFEFEB),
    outlineVariant = Color(0xFFDFDFDA), error = Color(0xFFA12720)
)
private val dark = darkColorScheme(
    background = night, onBackground = white, surface = night, onSurface = white,
    primary = Color(0xFFA2B7FF), onPrimary = Color(0xFF101B46),
    onSurfaceVariant = Color(0xFFB6B8BD), surfaceVariant = Color(0xFF292A2E),
    outlineVariant = Color(0xFF393A40), error = Color(0xFFFFB4AA)
)

private fun ColorScheme.workColors(dark: Boolean): ColorScheme {
    val wash = if (dark) Color(0xFF24335B) else Color(0xFFE8EEFF)
    val selected = if (dark) Color(0xFFDDE6FF) else Color(0xFF183CAF)
    return copy(secondary = primary, onSecondary = onPrimary,
        primaryContainer = wash, onPrimaryContainer = selected,
        secondaryContainer = wash, onSecondaryContainer = selected,
        tertiary = primary, tertiaryContainer = wash, onTertiaryContainer = selected,
        surfaceContainerLowest = surface, surfaceContainerLow = surface,
        surfaceContainer = surfaceVariant, surfaceContainerHigh = surface,
        surfaceContainerHighest = surfaceVariant, surfaceTint = surface,
        outline = if (dark) Color(0xFF969BA5) else Color(0xFF737981))
}

private fun style(size: Int, height: Int, weight: FontWeight, spacing: Float) =
    TextStyle(fontSize = size.sp, lineHeight = height.sp, fontWeight = weight,
        letterSpacing = spacing.sp, fontFeatureSettings = "tnum")

private val type = Typography(
    headlineLarge = style(37, 44, FontWeight.Bold, -1.6f),
    titleLarge = style(22, 28, FontWeight.Bold, -0.8f),
    titleMedium = style(17, 24, FontWeight.SemiBold, -0.45f),
    bodyLarge = style(15, 22, FontWeight.Normal, -0.25f),
    bodySmall = style(13, 19, FontWeight.Normal, -0.2f),
    labelMedium = style(12, 16, FontWeight.Medium, 0f)
)

@Composable
fun LabTheme(content: @Composable () -> Unit) {
    val nightMode = isSystemInDarkTheme()
    MaterialTheme(colorScheme = (if (nightMode) dark else light).workColors(nightMode),
        shapes = Shapes(extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(8.dp),
            medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp), extraLarge = RoundedCornerShape(20.dp)),
        typography = type, content = content)
}
