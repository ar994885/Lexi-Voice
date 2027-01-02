package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.prefs.AppMotionMode
import com.example.data.prefs.performChromeHaptic
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/**
 * Compact App Motion controls for Settings -> Appearance & motion.
 * Controls strictly apply to app chrome (never EPUB page turns, reader haptics, or TTS).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppMotionSection(
    motionMode: AppMotionMode,
    touchVibrationEnabled: Boolean,
    onMotionModeChange: (AppMotionMode) -> Unit,
    onTouchVibrationChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val effectiveMode = rememberEffectiveAppMotionMode()
    var previewCount by remember { mutableIntStateOf(0) }
    val previewCycle = rememberOneShotParticleProgress(
        triggerCount = previewCount,
        motionMode = effectiveMode
    )
    val systemOverrodeMotion = motionMode != AppMotionMode.OFF && effectiveMode != motionMode

    fun triggerPreview() {
        previewCount++
        performChromeHaptic(view, touchVibrationEnabled)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Animation,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Column(modifier = Modifier.weight(1f)) {
                Text("App motion", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "Menus, cards, loaders, and pull-to-refresh only. Book page turns and speech stay unchanged.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppMotionMode.entries.forEach { mode ->
                FilterChip(
                    selected = motionMode == mode,
                    onClick = {
                        performChromeHaptic(view, touchVibrationEnabled)
                        onMotionModeChange(mode)
                    },
                    label = { Text(mode.label) },
                    modifier = Modifier.testTag("settings_app_motion_${mode.name.lowercase()}")
                )
            }
        }
        Text(
            text = if (systemOverrodeMotion) {
                "${motionMode.shortDescription} (currently limited to ${effectiveMode.label} by system animation settings)"
            } else {
                motionMode.shortDescription
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Interactive on-demand preview card
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_app_motion_preview_card")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 76.dp, height = 48.dp)
                        .background(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(10.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    BookWaveformParticleMark(
                        size = 44.dp,
                        active = false,
                        manualCycleFraction = previewCycle,
                        overrideMotionMode = effectiveMode
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Preview",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = when (effectiveMode) {
                            AppMotionMode.FULL -> "Tap to see particles gather & disperse"
                            AppMotionMode.REDUCED -> "Tap for gentle transition"
                            AppMotionMode.OFF -> "Static preview (animations off)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = { triggerPreview() },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("settings_app_motion_preview_button")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Test")
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("settings_touch_vibration_row"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text("Vibration on touch", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "Subtle haptic pulse for app controls, pull-to-refresh, and previews",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = touchVibrationEnabled,
                onCheckedChange = { checked ->
                    onTouchVibrationChange(checked)
                    if (checked) performChromeHaptic(view, true)
                },
                modifier = Modifier.testTag("settings_touch_vibration_switch")
            )
        }
    }
}
