package com.example.musicplayercompose.core.designsystem

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.musicplayercompose.domain.model.ThemeMode

private val LightColors = lightColorScheme(
    primary = Color(0xFF065F50),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB8F2DB),
    onPrimaryContainer = Color(0xFF00382C),
    secondary = Color(0xFF46645D),
    secondaryContainer = Color(0xFFD5EBE3),
    onSecondaryContainer = Color(0xFF16352D),
    tertiary = Color(0xFF735193),
    tertiaryContainer = Color(0xFFF1E0FF),
    onTertiaryContainer = Color(0xFF43245F),
    background = Color(0xFFF6FAF8),
    onBackground = Color(0xFF10201C),
    surface = Color(0xFFF6FAF8),
    onSurface = Color(0xFF10201C),
    onSurfaceVariant = Color(0xFF435952),
    outline = Color(0xFF718880),
    outlineVariant = Color(0xFFC3D4CD),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFEFF5F1),
    surfaceContainer = Color(0xFFE8F0EB),
    surfaceContainerHigh = Color(0xFFE1EBE5),
    surfaceContainerHighest = Color(0xFFD9E7DF)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF95E8C8),
    onPrimary = Color(0xFF00382B),
    primaryContainer = Color(0xFF174B3E),
    onPrimaryContainer = Color(0xFFBAF4DF),
    secondary = Color(0xFFAACBBE),
    secondaryContainer = Color(0xFF233E35),
    onSecondaryContainer = Color(0xFFC8E8DB),
    tertiary = Color(0xFFDAB7FF),
    tertiaryContainer = Color(0xFF4B3462),
    onTertiaryContainer = Color(0xFFF0DEFF),
    background = Color(0xFF0E1716),
    onBackground = Color(0xFFE8F3EE),
    surface = Color(0xFF0E1716),
    onSurface = Color(0xFFE8F3EE),
    onSurfaceVariant = Color(0xFFABC0B7),
    outline = Color(0xFF80988E),
    outlineVariant = Color(0xFF344A41),
    surfaceContainerLowest = Color(0xFF0A1110),
    surfaceContainerLow = Color(0xFF14201D),
    surfaceContainer = Color(0xFF192823),
    surfaceContainerHigh = Color(0xFF20332C),
    surfaceContainerHighest = Color(0xFF2A4036)
)

private val AppTypography = Typography().let { base ->
    base.copy(
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-1.15).sp),
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.7).sp),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, letterSpacing = 0.1.sp)
    )
}

private val AppShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(32.dp)
)

@Composable
fun MusicPlayerTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val scheme: ColorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        dark -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = scheme, typography = AppTypography, shapes = AppShapes, content = content)
}