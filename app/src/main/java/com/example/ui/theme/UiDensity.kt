package com.example.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.data.prefs.AppUiDensity

val LocalAppUiDensity = staticCompositionLocalOf { AppUiDensity.COMPACT }

/** Explicit component spacing, not a global LocalDensity override. */
@Composable
fun chromeSpace(compact: Int, comfortable: Int): Dp =
    (if (LocalAppUiDensity.current == AppUiDensity.COMPACT) compact else comfortable).dp

/** Leave larger titles and two-line reader titles room when Android text size is raised. */
@Composable
fun chromeAppBarHeight(): Dp {
    val scale = LocalDensity.current.fontScale
    return if (scale > 1.15f) (64f * (scale / 1.15f).coerceIn(1f, 2f)).dp else chromeSpace(56, 64)
}


// The bottom capsule scrolls instead of compressing a label or overlapping hit areas.
fun shortcutSlotWidth(fontScale: Float): Int =
    if (fontScale > 1.15f) (68f * fontScale.coerceIn(1f, 2f)).toInt() else 48

fun shortcutsNeedScroll(count: Int, availableWidthDp: Float, fontScale: Float): Boolean =
    availableWidthDp < count * shortcutSlotWidth(fontScale)

/** No arbitrary shortcut count cap: use actual space and the 48 dp touch target. */
fun topShortcutStripWidth(screenWidthDp: Float): Float = (screenWidthDp * .47f).coerceAtLeast(48f)

data class BottomToolbarPadding(val outer: Int, val inner: Int) {
    fun contentWidth(screenWidthDp: Float): Float =
        (screenWidthDp - 2 * (outer + inner)).coerceAtLeast(0f)
}

fun bottomToolbarPadding(
    screenWidthDp: Float, middleCount: Int, edgeCount: Int, fontScale: Float, compact: Boolean
): BottomToolbarPadding {
    val desired = if (compact) 4 else 8
    val required = middleCount * shortcutSlotWidth(fontScale) + edgeCount * 48
    // Reduce inner padding first, then outer margin down to 4 dp on each side.
    // Only once there is not enough space at that safe minimum do shortcuts scroll.
    val sideBudget = ((screenWidthDp - required) / 2f).toInt().coerceAtLeast(4)
    val outer = minOf(desired, sideBudget)
    val inner = minOf(desired, (sideBudget - outer).coerceAtLeast(0))
    return BottomToolbarPadding(outer, inner)
}

fun bottomMiddleCapacity(screenWidthDp: Float, edgeCount: Int, fontScale: Float): Int =
    ((screenWidthDp - 8f - edgeCount * 48f).coerceAtLeast(0f) / shortcutSlotWidth(fontScale)).toInt()

fun topShortcutCapacity(screenWidthDp: Float): Int = (topShortcutStripWidth(screenWidthDp) / 48f).toInt()
