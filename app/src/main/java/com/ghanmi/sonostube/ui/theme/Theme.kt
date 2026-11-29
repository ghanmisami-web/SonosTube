package com.ghanmi.sonostube.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Accent = Color(0xFFFF3D57)

private val Dark = darkColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF5A1320),
    onPrimaryContainer = Color(0xFFFFD9DD),
    secondary = Color(0xFFE6BDC2),
    background = Color(0xFF120F14),
    onBackground = Color(0xFFECE0E3),
    surface = Color(0xFF120F14),
    onSurface = Color(0xFFECE0E3),
    surfaceVariant = Color(0xFF2A2329),
    onSurfaceVariant = Color(0xFFB9ABB0),
    surfaceContainer = Color(0xFF1D181D),
    surfaceContainerHigh = Color(0xFF262027),
    surfaceContainerHighest = Color(0xFF312A31),
    outline = Color(0xFF6E6268),
)

private val AppTypography = Typography().let { t ->
    t.copy(
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
    )
}

@Composable
fun SonosTubeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Dark, typography = AppTypography, content = content)
}
