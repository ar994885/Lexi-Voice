package com.example.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.prefs.AppColorTheme
import com.example.data.prefs.AppThemeMode
import com.example.ui.theme.resolveAppColorScheme

/** Independent app identity picker. Book colours are never edited here. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun AppColorThemeSelector(
    selected: AppColorTheme,
    appearanceMode: AppThemeMode,
    onSelect: (AppColorTheme) -> Unit,
) {
    val sdkInt = Build.VERSION.SDK_INT
    val darkTheme = appearanceMode.isDark(isSystemInDarkTheme())
    val dynamicAvailable = AppColorTheme.MATERIAL_YOU.isAvailable(sdkInt)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("App theme", style = MaterialTheme.typography.titleSmall)
        Text(
            "Choose LexiVoice’s colours. Each theme follows your selected appearance mode. Book themes stay separate.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppColorTheme.entries.forEach { theme ->
                val preview = resolveAppColorScheme(theme, darkTheme)
                FilterChip(
                    selected = selected == theme,
                    enabled = theme.isAvailable(sdkInt),
                    onClick = { onSelect(theme) },
                    label = { Text(theme.label) },
                    leadingIcon = {
                        Box(Modifier.size(14.dp).clip(CircleShape).background(preview.primary))
                    },
                    modifier = Modifier.testTag("settings_app_color_theme_${theme.name.lowercase()}")
                )
            }
        }
        Text(
            if (!dynamicAvailable && selected == AppColorTheme.MATERIAL_YOU)
                "Material You requires Android 12 or newer. Classic Orange is active on this device."
            else selected.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!dynamicAvailable && selected != AppColorTheme.MATERIAL_YOU) {
            Text(
                "Material You is available on Android 12 and newer.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
