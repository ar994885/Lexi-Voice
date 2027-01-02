package com.example.ui.theme

import androidx.compose.runtime.CompositionLocalProvider
import com.example.data.prefs.AppUiDensity
import com.example.data.prefs.AppColorTheme
import com.example.data.prefs.AppMotionMode
import com.example.data.prefs.LocalAppMotionMode
import com.example.data.prefs.LocalTouchVibrationEnabled

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ColorScheme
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
    onTertiary = Color(0xFF482900),
    tertiaryContainer = WarmContainerDark,
    onTertiaryContainer = Color(0xFFFFDFAA),
    background = BackgroundDark,
    onBackground = OnBackgroundDark,
    surface = SurfaceDark,
    onSurface = OnBackgroundDark,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = OnSurfaceVariantDark,
    outline = OutlineDark,
    outlineVariant = Color(0xFF313A4A),
    surfaceTint = SurfaceDark,
    surfaceDim = Color(0xFF10141B),
    surfaceBright = Color(0xFF373F4F),
    surfaceContainerLowest = Color(0xFF0D1118),
    surfaceContainerLow = Color(0xFF141922),
    surfaceContainer = Color(0xFF191F29),
    surfaceContainerHigh = Color(0xFF202632),
    surfaceContainerHighest = Color(0xFF2B3340),
    inverseSurface = Color(0xFFFAF6F0),
    inverseOnSurface = Color(0xFF2A303C),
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
    onTertiaryContainer = Color(0xFF2B1900),
    background = BackgroundLight,
    onBackground = OnBackgroundLight,
    surface = SurfaceLight,
    onSurface = OnBackgroundLight,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = OnSurfaceVariantLight,
    outline = OutlineLight,
    outlineVariant = Color(0xFFD6CEC2),
    surfaceTint = SurfaceLight,
    surfaceDim = Color(0xFFE2DACE),
    surfaceBright = Color(0xFFFFFDF9),
    surfaceContainerLowest = Color(0xFFFFFDF9),
    surfaceContainerLow = Color(0xFFFAF6F0),
    surfaceContainer = Color(0xFFF5EFE6),
    surfaceContainerHigh = Color(0xFFEDE6DA),
    surfaceContainerHighest = Color(0xFFE5DED2),
    inverseSurface = Color(0xFF303641),
    inverseOnSurface = Color(0xFFF0ECE3),
    inversePrimary = AccentPrimaryDark
)

val LexiShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(16.dp)
)

/** Shared resolver for the app root, export wizard and palette previews. */
@Composable
internal fun resolveAppColorScheme(theme: AppColorTheme, darkTheme: Boolean): ColorScheme =
    when (theme.effectiveTheme(Build.VERSION.SDK_INT)) {
        AppColorTheme.CLASSIC_ORANGE -> if (darkTheme) DarkColorScheme else LightColorScheme
        AppColorTheme.MATERIAL_YOU -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else {
            // Keep an explicit API guard for Android lint as well as the pure policy.
            if (darkTheme) DarkColorScheme else LightColorScheme
        }
    }

@Composable
fun LexiVoiceTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    appColorTheme: AppColorTheme = AppColorTheme.CLASSIC_ORANGE,
    uiDensity: AppUiDensity = AppUiDensity.COMPACT,
    appMotionMode: AppMotionMode = AppMotionMode.FULL,
    touchVibrationEnabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = resolveAppColorScheme(appColorTheme, darkTheme)

    CompositionLocalProvider(
        LocalAppUiDensity provides uiDensity,
        LocalAppMotionMode provides appMotionMode,
        LocalTouchVibrationEnabled provides touchVibrationEnabled
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = if (uiDensity == AppUiDensity.COMPACT) CompactAppTypography else AppTypography,
            shapes = LexiShapes,
            content = content
        )
    }
}
