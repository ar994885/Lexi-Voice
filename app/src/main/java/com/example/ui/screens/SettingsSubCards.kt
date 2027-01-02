package com.example.ui.screens

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.prefs.FloatingAppearanceMode
import com.example.data.prefs.FloatingOverlaySettings
import com.example.export.EpubCheckRunner
import com.example.overlay.OverlayStyleHelper
import com.example.ui.theme.chromeSpace
import kotlin.math.roundToInt

private val OVERLAY_BG_SWATCHES = listOf(
    0xE61E1E24.toInt(),
    0xE61A237E.toInt(),
    0xE6004D40.toInt(),
    0xE64A148C.toInt(),
    0xEBFAF5E8.toInt(),
    0xF2FFFFFF.toInt()
)

private val OVERLAY_BORDER_SWATCHES = listOf(
    0x33FFFFFF,
    0xFF7C4DFF.toInt(),
    0xFF00BFA5.toInt(),
    0xFFFFB300.toInt(),
    0xFFFF5252.toInt(),
    0xFF1F2937.toInt()
)

@Composable
internal fun SettingsStepperRow(
    title: String,
    seconds: Int,
    testTag: String,
    onChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = "${seconds}s",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(
            onClick = { onChange((seconds - 5).coerceIn(5, 300)) },
            enabled = seconds > 5,
            modifier = Modifier.testTag("${testTag}_minus")
        ) {
            Icon(Icons.Default.Remove, contentDescription = "Less $title")
        }
        IconButton(
            onClick = { onChange((seconds + 5).coerceIn(5, 300)) },
            enabled = seconds < 300,
            modifier = Modifier.testTag("${testTag}_plus")
        ) {
            Icon(Icons.Default.Add, contentDescription = "More $title")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FloatingOverlayControlsCard(
    settings: FloatingOverlaySettings,
    highlighted: Boolean = false,
    onMasterEnabledChange: (Boolean) -> Unit,
    onUpdateSettings: ((FloatingOverlaySettings) -> FloatingOverlaySettings) -> Unit
) {
    val resolved = remember(settings) { OverlayStyleHelper.resolveColors(settings) }
    val bgColor = Color(resolved.backgroundArgb)
    val borderColor = Color(resolved.borderArgb)
    val primaryTextColor = Color(resolved.primaryTextArgb)
    val secondaryIconColor = Color(resolved.secondaryIconArgb)

    var bgHexInput by remember(settings.backgroundColorArgb) {
        mutableStateOf(formatArgbHex(settings.backgroundColorArgb))
    }
    var borderHexInput by remember(settings.borderColorArgb) {
        mutableStateOf(formatArgbHex(settings.borderColorArgb))
    }

    val currentAlpha = remember(settings.backgroundColorArgb) {
        (AndroidColor.alpha(settings.backgroundColorArgb) / 255f).coerceIn(0.15f, 1f)
    }

    SettingsOutlinedCard(highlighted = highlighted, testTag = "settings_floating_overlay_card") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(chromeSpace(12, 16)),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Show the floating player", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = if (settings.masterEnabled) {
                            "On: the bubble over other apps and the floating popup. The docked player inside LexiVoice always shows."
                        } else {
                            "Off: no bubble over other apps and no floating popup. The docked player inside LexiVoice still shows."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = settings.masterEnabled,
                    onCheckedChange = onMasterEnabledChange,
                    modifier = Modifier.testTag("settings_overlay_master_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val strokeMod = if (resolved.borderWidthDp > 0) {
                    Modifier.border(resolved.borderWidthDp.dp, borderColor, RoundedCornerShape(24.dp))
                } else Modifier
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = bgColor,
                    modifier = Modifier.weight(1f).then(strokeMod)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = primaryTextColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Preview • Floating Bar",
                            style = MaterialTheme.typography.bodySmall,
                            color = primaryTextColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text("—", color = secondaryIconColor, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(8.dp))
                        Text("✕", color = secondaryIconColor, fontWeight = FontWeight.Bold)
                    }
                }

                val bubbleBorderMod = if (resolved.borderWidthDp > 0) {
                    Modifier.border(resolved.borderWidthDp.dp, borderColor, CircleShape)
                } else Modifier
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(bgColor)
                        .then(bubbleBorderMod),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = "Minimized Bubble Preview",
                        tint = primaryTextColor,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            HorizontalDivider()

            Text("Appearance Mode", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = settings.appearanceMode == FloatingAppearanceMode.DEFAULT_THEME,
                    onClick = { onUpdateSettings { it.copy(appearanceMode = FloatingAppearanceMode.DEFAULT_THEME) } },
                    label = { Text("Default Theme Look") },
                    modifier = Modifier.testTag("overlay_mode_default_chip")
                )
                FilterChip(
                    selected = settings.appearanceMode == FloatingAppearanceMode.CUSTOM,
                    onClick = { onUpdateSettings { it.copy(appearanceMode = FloatingAppearanceMode.CUSTOM) } },
                    label = { Text("Custom Colors") },
                    modifier = Modifier.testTag("overlay_mode_custom_chip")
                )
            }

            if (settings.appearanceMode == FloatingAppearanceMode.CUSTOM) {
                Text("Background Color", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OVERLAY_BG_SWATCHES.forEach { swatchArgb ->
                        val isSelected = (settings.backgroundColorArgb and 0x00FFFFFF) == (swatchArgb and 0x00FFFFFF)
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color(swatchArgb))
                                .border(
                                    width = if (isSelected) 2.5.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    shape = CircleShape
                                )
                                .clickable {
                                    val alpha = AndroidColor.alpha(settings.backgroundColorArgb).coerceAtLeast(38)
                                    val combined = (alpha shl 24) or (swatchArgb and 0x00FFFFFF)
                                    onUpdateSettings {
                                        it.copy(
                                            appearanceMode = FloatingAppearanceMode.CUSTOM,
                                            backgroundColorArgb = combined
                                        )
                                    }
                                }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = bgHexInput,
                        onValueChange = { bgHexInput = it },
                        label = { Text("Background Hex (#AARRGGBB)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            parseHexColorOrNull(bgHexInput)?.let { parsed ->
                                onUpdateSettings {
                                    it.copy(
                                        appearanceMode = FloatingAppearanceMode.CUSTOM,
                                        backgroundColorArgb = parsed
                                    )
                                }
                            }
                        }
                    ) { Text("Apply") }
                }

                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Background Opacity", style = MaterialTheme.typography.labelMedium)
                        Text("${(currentAlpha * 100f).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
                    }
                    Slider(
                        value = currentAlpha,
                        onValueChange = { newAlpha ->
                            val alphaInt = (newAlpha.coerceIn(0.15f, 1f) * 255f).roundToInt() and 0xFF
                            val updatedArgb = (alphaInt shl 24) or (settings.backgroundColorArgb and 0x00FFFFFF)
                            onUpdateSettings {
                                it.copy(
                                    appearanceMode = FloatingAppearanceMode.CUSTOM,
                                    backgroundColorArgb = updatedArgb
                                )
                            }
                        },
                        valueRange = 0.15f..1.0f
                    )
                }

                HorizontalDivider()

                Text("Border Color", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OVERLAY_BORDER_SWATCHES.forEach { swatchArgb ->
                        val isSelected = settings.borderColorArgb == swatchArgb
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color(swatchArgb))
                                .border(
                                    width = if (isSelected) 2.5.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    shape = CircleShape
                                )
                                .clickable {
                                    onUpdateSettings {
                                        it.copy(
                                            appearanceMode = FloatingAppearanceMode.CUSTOM,
                                            borderColorArgb = swatchArgb
                                        )
                                    }
                                }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = borderHexInput,
                        onValueChange = { borderHexInput = it },
                        label = { Text("Border Hex (#AARRGGBB)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            parseHexColorOrNull(borderHexInput)?.let { parsed ->
                                onUpdateSettings {
                                    it.copy(
                                        appearanceMode = FloatingAppearanceMode.CUSTOM,
                                        borderColorArgb = parsed
                                    )
                                }
                            }
                        }
                    ) { Text("Apply") }
                }

                Text("Border Width", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("None (0dp)" to 0, "Thin (1dp)" to 1, "Medium (2dp)" to 2).forEach { (label, dpVal) ->
                        FilterChip(
                            selected = settings.borderWidthDp == dpVal,
                            onClick = {
                                onUpdateSettings {
                                    it.copy(
                                        appearanceMode = FloatingAppearanceMode.CUSTOM,
                                        borderWidthDp = dpVal
                                    )
                                }
                            },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }
    }
}

private fun formatArgbHex(argb: Int): String = String.format("#%08X", argb)

private fun parseHexColorOrNull(raw: String): Int? {
    val clean = raw.trim().removePrefix("#")
    return when (clean.length) {
        6 -> clean.toLongOrNull(16)?.let { (0xFF000000L or it).toInt() }
        8 -> clean.toLongOrNull(16)?.toInt()
        else -> null
    }
}

@Composable
internal fun SettingsValidatorRow(
    installed: Boolean,
    downloading: Boolean = false,
    progress: Float = 0f,
    errorMessage: String? = null,
    highlighted: Boolean = false,
    onDownload: () -> Unit = {},
    onRemove: () -> Unit
) {
    SettingsOutlinedCard(highlighted = highlighted, testTag = "settings_epubcheck_row") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(chromeSpace(12, 16)),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    imageVector = when {
                        installed -> Icons.Default.CheckCircle
                        errorMessage != null -> Icons.Default.ErrorOutline
                        else -> Icons.Default.Download
                    },
                    contentDescription = null,
                    tint = when {
                        installed -> MaterialTheme.colorScheme.secondary
                        errorMessage != null -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.padding(top = 2.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(text = "EPUBCheck", style = MaterialTheme.typography.titleSmall)
                        if (installed && !downloading) {
                            Text(
                                text = "Installed",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.testTag("settings_epubcheck_installed_badge")
                            )
                        }
                    }
                    Text(
                        text = "Checks exported EPUBs for formatting and compatibility errors. Optional download (~21 MB).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (downloading) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val clamped = progress.coerceIn(0f, 1f)
                    if (clamped > 0f) {
                        LinearProgressIndicator(
                            progress = { clamped },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_epubcheck_progress")
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_epubcheck_progress")
                        )
                    }
                    Text(
                        text = "Downloading EPUBCheck… ${(clamped * 100f).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("settings_epubcheck_error")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                when {
                    downloading -> {
                        Text(
                            text = "Installing…",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    installed -> {
                        TextButton(
                            onClick = onRemove,
                            modifier = Modifier.testTag("settings_epubcheck_remove_button")
                        ) {
                            Text("Remove")
                        }
                    }
                    errorMessage != null -> {
                        Button(
                            onClick = onDownload,
                            modifier = Modifier.testTag("settings_epubcheck_retry_button")
                        ) {
                            Text("Retry")
                        }
                    }
                    else -> {
                        OutlinedButton(
                            onClick = onDownload,
                            modifier = Modifier.testTag("settings_epubcheck_download_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Download (~21 MB)")
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsPermissionCard(
    title: String,
    subtitle: String,
    isGranted: Boolean,
    highlighted: Boolean = false,
    icon: @Composable () -> Unit,
    actionLabel: String = "Grant",
    onGrant: () -> Unit
) {
    SettingsOutlinedCard(highlighted = highlighted) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(chromeSpace(12, 16)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            icon()
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            if (isGranted) {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = "Granted",
                    tint = MaterialTheme.colorScheme.secondary
                )
            } else {
                Button(onClick = onGrant) {
                    Text(actionLabel)
                }
            }
        }
    }
}
