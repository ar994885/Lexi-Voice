package com.example.ui.theme

import androidx.compose.runtime.CompositionLocalProvider
import com.example.data.prefs.AppUiDensity

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = AccentPrimaryDark,
    onPrimary = AccentOnPrimaryDark,
    primaryContainer = AccentContainerDark,
    onPrimaryContainer = AccentOnContainerDark,
    secondary = NeutralSecondaryDark,
    onSecondary = NeutralOnSecondaryDark,
    secondaryContainer = NeutralContainerDark,
    onSecondaryContainer = NeutralOnContainerDark,
    tertiary = WarmTertiaryDark,
    onTertiary = Color(0xFF39301F),
    tertiaryContainer = WarmContainerDark,
    onTertiaryContainer = Color(0xFFF0E4CB),
    tertiaryContainer = WarmContainerDark,
    background = BackgroundDark,
    onBackground = OnBackgroundDark,
    surface = SurfaceDark,
    onSurface = OnBackgroundDark,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = OnSurfaceVariantDark,
    outline = OutlineDark,
    outlineVariant = Color(0xFF3D3832),
    surfaceTint = SurfaceDark,
    surfaceDim = Color(0xFF141310),
    surfaceBright = Color(0xFF39352F),
    surfaceContainerLowest = Color(0xFF12110F),
    surfaceContainerLow = Color(0xFF201E1B),
    surfaceContainer = Color(0xFF25221F),
    surfaceContainerHigh = Color(0xFF2C2925),
    surfaceContainerHighest = Color(0xFF34302B),
    inverseSurface = Color(0xFFF1EDE5),
    inverseOnSurface = Color(0xFF2A2722),
    inversePrimary = AccentPrimaryLight
)

private val LightColorScheme = lightColorScheme(
    primary = AccentPrimaryLight,
    onPrimary = AccentOnPrimaryLight,
    primaryContainer = AccentContainerLight,
    onPrimaryContainer = AccentOnContainerLight,
    secondary = NeutralSecondaryLight,
    onSecondary = NeutralOnSecondaryLight,
    secondaryContainer = NeutralContainerLight,
    onSecondaryContainer = NeutralOnContainerLight,
    tertiary = WarmTertiaryLight,
    onTertiary = Color.White,
    tertiaryContainer = WarmContainerLight,
    onTertiaryContainer = Color(0xFF423721),
    tertiaryContainer = WarmContainerLight,
    background = BackgroundLight,
    onBackground = OnBackgroundLight,
    surface = SurfaceLight,
    onSurface = OnBackgroundLight,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = OnSurfaceVariantLight,
    outline = OutlineLight,
    outlineVariant = Color(0xFFD8D2C8),
    surfaceTint = SurfaceLight,
    surfaceDim = Color(0xFFE4DFD5),
    surfaceBright = Color(0xFFFFFCF7),
    surfaceContainerLowest = Color(0xFFFFFDF9),
    surfaceContainerLow = Color(0xFFF4F1EA),
    surfaceContainer = Color(0xFFEFECE4),
    surfaceContainerHigh = Color(0xFFE9E5DD),
    surfaceContainerHighest = Color(0xFFE1DCD3),
    inverseSurface = Color(0xFF302D28),
    inverseOnSurface = Color(0xFFF4EFE6),
    inversePrimary = AccentPrimaryDark
)

val LexiShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(16.dp)
)

@Composable
fun LexiVoiceTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    uiDensity: AppUiDensity = AppUiDensity.COMPACT,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    CompositionLocalProvider(LocalAppUiDensity provides uiDensity) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = if (uiDensity == AppUiDensity.COMPACT) CompactAppTypography else AppTypography,
            shapes = LexiShapes,
            content = content
        )
    }
}
