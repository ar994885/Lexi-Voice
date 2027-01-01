package com.example.ui.components

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.prefs.DropCapMode
import com.example.data.prefs.ReaderFooterSettings
import com.example.data.prefs.ReaderFooterSlot
import com.example.data.prefs.resolveReaderFooterSlots
import com.example.data.prefs.ReaderSettings
import com.example.data.prefs.ReaderTypographySettings
import com.example.data.prefs.ReaderLayoutOptions
import com.example.data.prefs.ReaderRoleFonts
import com.example.data.prefs.ReaderRoleFont
import com.example.data.prefs.ReaderFontFamily
import com.example.data.prefs.ReaderBookTypography
import com.example.data.prefs.TypographyOverrideField
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** A locally animated thumb; persistent preferences and re-layout are committed on release. */
@Composable
internal fun ReaderSettledSlider(value: Float, onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>, modifier: Modifier = Modifier) {
    var draft by remember(value) { mutableFloatStateOf(value.coerceIn(valueRange)) }
    Slider(value = draft, onValueChange = { draft = it }, onValueChangeFinished = {
        if (draft != value) onValueChange(draft)
    }, valueRange = valueRange, modifier = modifier)
}

/** Deterministic non-overlapping horizontal allocation for physical Left / Center / Right footer slots. */
internal data class FooterSlotAllocation(
    val leftMax: Int,
    val centerMax: Int,
    val rightMax: Int,
    val centerX: Int
)

internal fun allocateFooterSlots(
    totalWidth: Int,
    gap: Int,
    leftNatural: Int,
    centerNatural: Int,
    rightNatural: Int,
    hasLeft: Boolean,
    hasCenter: Boolean,
    hasRight: Boolean
): FooterSlotAllocation {
    val width = totalWidth.coerceAtLeast(0)
    val requestedGap = gap.coerceAtLeast(0)
    val lNat = if (hasLeft) leftNatural.coerceAtLeast(0) else 0
    val cNat = if (hasCenter) centerNatural.coerceAtLeast(0) else 0
    val rNat = if (hasRight) rightNatural.coerceAtLeast(0) else 0

    val activeCount = (if (hasLeft) 1 else 0) + (if (hasCenter) 1 else 0) + (if (hasRight) 1 else 0)
    if (activeCount == 0 || width == 0) return FooterSlotAllocation(0, 0, 0, 0)
    val safeGap = minOf(requestedGap, width / (activeCount.coerceAtLeast(2) * 2))
    if (activeCount == 1) {
        return FooterSlotAllocation(
            leftMax = if (hasLeft) width else 0,
            centerMax = if (hasCenter) width else 0,
            rightMax = if (hasRight) width else 0,
            centerX = if (hasCenter) ((width - minOf(cNat, width)) / 2).coerceAtLeast(0) else 0
        )
    }

    if (!hasCenter) {
        val avail = (width - safeGap).coerceAtLeast(0)
        if (lNat + rNat <= avail) {
            return FooterSlotAllocation(lNat, 0, rNat, 0)
        }
        val half = avail / 2
        val lAlloc: Int
        val rAlloc: Int
        if (lNat <= half) {
            lAlloc = lNat
            rAlloc = (avail - lAlloc).coerceAtLeast(0)
        } else if (rNat <= half) {
            rAlloc = rNat
            lAlloc = (avail - rAlloc).coerceAtLeast(0)
        } else {
            lAlloc = half
            rAlloc = (avail - half).coerceAtLeast(0)
        }
        return FooterSlotAllocation(lAlloc, 0, rAlloc, 0)
    }

    if (!hasLeft) {
        val avail = (width - safeGap).coerceAtLeast(0)
        val cCap = minOf(cNat, width)
        val centeredStart = (width - cCap) / 2
        if (cNat <= width && centeredStart + cCap + safeGap + rNat <= width) {
            return FooterSlotAllocation(0, cCap, rNat, centeredStart)
        }
        val half = avail / 2
        val cAlloc = if (cNat <= half) cNat else if (rNat <= half) (avail - rNat).coerceAtLeast(0) else half
        val rAlloc = (avail - cAlloc).coerceAtLeast(0)
        val preferredCenterX = (width - cAlloc) / 2
        val maxCenterX = (width - rAlloc - safeGap - cAlloc).coerceAtLeast(0)
        return FooterSlotAllocation(0, cAlloc, rAlloc, preferredCenterX.coerceIn(0, maxCenterX))
    }

    if (!hasRight) {
        val avail = (width - safeGap).coerceAtLeast(0)
        val cCap = minOf(cNat, width)
        val centeredStart = (width - cCap) / 2
        if (cNat <= width && lNat + safeGap <= centeredStart) {
            return FooterSlotAllocation(lNat, cCap, 0, centeredStart)
        }
        val half = avail / 2
        val cAlloc = if (cNat <= half) cNat else if (lNat <= half) (avail - lNat).coerceAtLeast(0) else half
        val lAlloc = (avail - cAlloc).coerceAtLeast(0)
        val preferredCenterX = (width - cAlloc) / 2
        val minCenterX = (lAlloc + safeGap).coerceAtMost((width - cAlloc).coerceAtLeast(0))
        return FooterSlotAllocation(lAlloc, cAlloc, 0, preferredCenterX.coerceIn(minCenterX, (width - cAlloc).coerceAtLeast(0)))
    }

    // All three slots occupied.
    val avail = (width - safeGap * 2).coerceAtLeast(0)
    val trueCenterStart = (width - cNat) / 2
    val maxSideForTrueCenter = trueCenterStart - safeGap
    if (cNat <= width && maxSideForTrueCenter >= lNat && maxSideForTrueCenter >= rNat) {
        return FooterSlotAllocation(lNat, cNat, rNat, trueCenterStart)
    }

    // Keep center natural when both outer slots still fit with a fair share.
    val sideBudget = (avail - cNat).coerceAtLeast(0)
    val minUsefulSide = minOf(48, avail / 4)
    if (cNat <= avail && sideBudget >= minUsefulSide * 2) {
        val halfSide = sideBudget / 2
        val lAlloc = if (lNat <= halfSide) lNat else if (rNat <= halfSide) (sideBudget - rNat).coerceAtLeast(0) else halfSide
        val rAlloc = (sideBudget - lAlloc).coerceAtLeast(0)
        val minCenterX = lAlloc + safeGap
        val maxCenterX = (width - rAlloc - safeGap - cNat).coerceAtLeast(minCenterX)
        return FooterSlotAllocation(lAlloc, cNat, rAlloc, trueCenterStart.coerceIn(minCenterX, maxCenterX))
    }

    // Narrow extreme width: allocate fairly across all 3 slots without overlap or silent migration.
    val sum = (lNat + cNat + rNat).coerceAtLeast(1)
    val minShare = avail / 4
    var lAlloc = ((avail.toLong() * lNat) / sum).toInt().coerceAtLeast(minOf(lNat, minShare))
    var cAlloc = ((avail.toLong() * cNat) / sum).toInt().coerceAtLeast(minOf(cNat, minShare))
    var rAlloc = ((avail.toLong() * rNat) / sum).toInt().coerceAtLeast(minOf(rNat, minShare))
    var overflow = lAlloc + cAlloc + rAlloc - avail
    while (overflow > 0) {
        when {
            lAlloc >= cAlloc && lAlloc >= rAlloc && lAlloc > 0 -> lAlloc--
            cAlloc >= rAlloc && cAlloc > 0 -> cAlloc--
            rAlloc > 0 -> rAlloc--
            else -> break
        }
        overflow--
    }
    val remaining = (avail - (lAlloc + cAlloc + rAlloc)).coerceAtLeast(0)
    if (remaining > 0) {
        val giveCenter = minOf(remaining, (cNat - cAlloc).coerceAtLeast(0))
        cAlloc += giveCenter
        val rem2 = remaining - giveCenter
        if (rem2 > 0) {
            val giveLeft = minOf(rem2, (lNat - lAlloc).coerceAtLeast(0))
            lAlloc += giveLeft
            rAlloc += (rem2 - giveLeft).coerceAtLeast(0)
        }
    }
    val minCenterX = lAlloc + safeGap
    val maxCenterX = (width - rAlloc - safeGap - cAlloc).coerceAtLeast(minCenterX)
    return FooterSlotAllocation(
        leftMax = lAlloc,
        centerMax = cAlloc,
        rightMax = rAlloc,
        centerX = ((width - cAlloc) / 2).coerceIn(minCenterX, maxCenterX)
    )
}

@Composable
internal fun ReaderStatusFooter(settings: ReaderFooterSettings, title: String, chapterIndex: Int,
    chapterCount: Int, chapterRatio: Float, currentPage: Int, totalPages: Int, pagesKnown: Boolean,
    background: Color, foreground: Color, preview: Boolean = false, approximatePages: Boolean = false,
    compatibilityLabel: String? = null,
    onLeftCorner: (() -> Unit)? = null, onRightCorner: (() -> Unit)? = null,
    leftLabel:String = "", rightLabel:String = "") {
    // Keep this strip the same height when hidden: toggling it must not repaginate the book.
    Box(Modifier.fillMaxWidth().height(24.dp).background(background).testTag("reader_running_footer")) {
        if (!settings.enabled) return@Box
        val context = LocalContext.current
        val deviceStatus by produceState("" to "", settings.battery, settings.clock, settings.twelveHour, preview) {
            if (!settings.battery && !settings.clock) {
                value = "" to ""
                return@produceState
            }
            do {
                val battery = if (settings.battery) {
                    if (preview) "75%"
                    else {
                        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                        if (level >= 0 && scale > 0) "${level * 100 / scale}%" else ""
                    }
                } else ""
                val clock = if (settings.clock) SimpleDateFormat(
                    if (settings.twelveHour) "h:mm a" else "HH:mm", Locale.getDefault()
                ).format(Date()) else ""
                value = battery to clock
                if (preview) break
                delay(60_000L - System.currentTimeMillis() % 60_000L)
            } while (true)
        }
        val resolved = resolveReaderFooterSlots(
            settings = settings,
            title = title,
            chapterIndex = chapterIndex,
            chapterCount = chapterCount,
            chapterRatio = chapterRatio,
            currentPage = currentPage,
            totalPages = totalPages,
            pagesKnown = pagesKnown,
            approximatePages = approximatePages,
            compatibilityLabel = compatibilityLabel,
            batteryText = deviceStatus.first,
            clockText = deviceStatus.second
        )
        // Left/Center/Right are strictly physical viewport edges regardless of RTL locale or book direction.
        val gapPx = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.roundToPx() }
        Layout(
            content = {
                if (resolved.left.isNotEmpty()) {
                    Text(
                        text = resolved.left,
                        fontSize = settings.fontSize.sp,
                        color = foreground.copy(alpha = .75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Left,
                        modifier = Modifier
                            .layoutId("left")
                            .semantics { contentDescription = resolved.left }
                            .testTag("reader_footer_slot_left")
                    )
                }
                if (resolved.center.isNotEmpty()) {
                    Text(
                        text = resolved.center,
                        fontSize = settings.fontSize.sp,
                        color = foreground.copy(alpha = .75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .layoutId("center")
                            .semantics { contentDescription = resolved.center }
                            .testTag("reader_footer_slot_center")
                    )
                }
                if (resolved.right.isNotEmpty()) {
                    Text(
                        text = resolved.right,
                        fontSize = settings.fontSize.sp,
                        color = foreground.copy(alpha = .75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Right,
                        modifier = Modifier
                            .layoutId("right")
                            .semantics { contentDescription = resolved.right }
                            .testTag("reader_footer_slot_right")
                    )
                }
            },
            modifier = Modifier
                .matchParentSize()
                .padding(horizontal = settings.margin.dp)
        ) { measurables, constraints ->
            val maxW = constraints.maxWidth
            val maxH = constraints.maxHeight
            val leftM = measurables.firstOrNull { it.layoutId == "left" }
            val centerM = measurables.firstOrNull { it.layoutId == "center" }
            val rightM = measurables.firstOrNull { it.layoutId == "right" }
            val alloc = allocateFooterSlots(
                totalWidth = maxW,
                gap = gapPx,
                leftNatural = leftM?.maxIntrinsicWidth(maxH) ?: 0,
                centerNatural = centerM?.maxIntrinsicWidth(maxH) ?: 0,
                rightNatural = rightM?.maxIntrinsicWidth(maxH) ?: 0,
                hasLeft = leftM != null,
                hasCenter = centerM != null,
                hasRight = rightM != null
            )
            val looseH = Constraints(minWidth = 0, maxWidth = 0, minHeight = 0, maxHeight = maxH)
            val leftP = leftM?.measure(looseH.copy(maxWidth = alloc.leftMax))
            val centerP = centerM?.measure(looseH.copy(maxWidth = alloc.centerMax))
            val rightP = rightM?.measure(looseH.copy(maxWidth = alloc.rightMax))
            layout(maxW, maxH) {
                leftP?.place(0, ((maxH - leftP.height) / 2).coerceAtLeast(0))
                centerP?.let {
                    val activeCount = listOfNotNull(leftP, centerP, rightP).size
                    val gap = minOf(gapPx, maxW / (activeCount.coerceAtLeast(2) * 2))
                    val low = (leftP?.width?.plus(gap) ?: 0).coerceAtMost(maxW - it.width)
                    val high = (maxW - (rightP?.width?.plus(gap) ?: 0) - it.width).coerceAtLeast(low)
                    val x = ((maxW - it.width) / 2).coerceIn(low, high)
                    it.place(x, ((maxH - it.height) / 2).coerceAtLeast(0))
                }
                rightP?.place((maxW - rightP.width).coerceAtLeast(0), ((maxH - rightP.height) / 2).coerceAtLeast(0))
            }
        }
        // The two hit regions are within the already reserved 24dp footer only.
        // No touch-target expansion into the reading text, and no added layout space.
        if (!preview && onLeftCorner != null) FooterCorner(Modifier.align(androidx.compose.ui.AbsoluteAlignment.CenterLeft), leftLabel, onLeftCorner)
        if (!preview && onRightCorner != null) FooterCorner(Modifier.align(androidx.compose.ui.AbsoluteAlignment.CenterRight), rightLabel, onRightCorner)
    }
}

@Composable
private fun FooterCorner(modifier:Modifier,label:String,action:()->Unit) {
    val latest by rememberUpdatedState(action)
    Box(modifier.width(48.dp).fillMaxHeight().semantics{
        contentDescription=label
        onClick { latest();true }
    }.pointerInput(Unit){detectTapGestures(onTap={latest()})})
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FooterSlotPicker(
    itemLabel: String,
    selected: ReaderFooterSlot,
    testTagPrefix: String,
    onSelect: (ReaderFooterSlot) -> Unit
) {
    val slots = ReaderFooterSlot.entries
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .testTag(testTagPrefix)
    ) {
        slots.forEachIndexed { index, slot ->
            val slotLabel = stringResource(
                when (slot) {
                    ReaderFooterSlot.LEFT -> R.string.footer_slot_left
                    ReaderFooterSlot.CENTER -> R.string.footer_slot_center
                    ReaderFooterSlot.RIGHT -> R.string.footer_slot_right
                }
            )
            SegmentedButton(
                selected = selected == slot,
                onClick = { onSelect(slot) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = slots.size),
                label = { Text(slotLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier
                    .semantics { contentDescription = "$itemLabel placement: $slotLabel" }
                    .testTag("${testTagPrefix}_${slot.name.lowercase(Locale.ROOT)}")
            )
        }
    }
}

@Composable
internal fun ReaderFooterControls(settings: ReaderFooterSettings, update: (ReaderFooterSettings.() -> ReaderFooterSettings) -> Unit) {
    Text("Status preview", style = MaterialTheme.typography.titleMedium)
    ReaderStatusFooter(settings, "Current chapter", 4, 10, .5f, 2, 9, true,
        MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant, preview = true)
    ReaderSwitchRow("Show reader footer", "Keeps the viewport stable", settings.enabled, "footer_enabled") { checked -> update { copy(enabled=checked) } }
    ReaderSwitchRow("Chapter title", "Current chapter", settings.title, "footer_title") { checked -> update { copy(title=checked) } }
    FooterSlotPicker("Chapter title", settings.titleSlot, "footer_slot_title") { slot -> update { copy(titleSlot = slot) } }
    ReaderSwitchRow("Chapter page count", "Exact in Paged; approximate screenfuls in Continuous Flow", settings.chapterPages, "footer_pages") { checked -> update { copy(chapterPages=checked) } }
    FooterSlotPicker("Chapter page count", settings.chapterPagesSlot, "footer_slot_chapter_pages") { slot -> update { copy(chapterPagesSlot = slot) } }
    ReaderSwitchRow("Estimated book pages", "Rough estimate from the current chapter length", settings.bookPages, "footer_book_pages") { checked -> update { copy(bookPages=checked) } }
    FooterSlotPicker("Estimated book pages", settings.bookPagesSlot, "footer_slot_book_pages") { slot -> update { copy(bookPagesSlot = slot) } }
    ReaderSwitchRow("Book progress", "Estimated from chapters and current position", settings.bookProgress, "footer_progress") { checked -> update { copy(bookProgress=checked) } }
    FooterSlotPicker("Book progress", settings.bookProgressSlot, "footer_slot_book_progress") { slot -> update { copy(bookProgressSlot = slot) } }
    ReaderSwitchRow("Battery", "Current phone battery", settings.battery, "footer_battery") { checked -> update { copy(battery=checked) } }
    FooterSlotPicker("Battery", settings.batterySlot, "footer_slot_battery") { slot -> update { copy(batterySlot = slot) } }
    ReaderSwitchRow("Clock", "Local time", settings.clock, "footer_clock") { checked -> update { copy(clock=checked) } }
    FooterSlotPicker("Clock", settings.clockSlot, "footer_slot_clock") { slot -> update { copy(clockSlot = slot) } }
    ReaderSwitchRow("12-hour clock", "Use AM / PM", settings.twelveHour, "footer_12h") { checked -> update { copy(twelveHour=checked) } }
    Text("Text size: ${settings.fontSize} sp")
    ReaderSettledSlider(settings.fontSize.toFloat(), { value -> update { copy(fontSize=value.roundToInt()) } }, 8f..16f)
    Text("Side margin: ${settings.margin} dp")
    ReaderSettledSlider(settings.margin.toFloat(), { value -> update { copy(margin=value.roundToInt()) } }, 4f..24f)
    OutlinedButton(onClick={update{ReaderFooterSettings()}},modifier=Modifier.fillMaxWidth().testTag("footer_reset_button")){Text("Reset status footer")}
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReaderAdvancedTypographyControls(settings: ReaderSettings, update: ((ReaderSettings)->ReaderSettings)->Unit) {
    val type = settings.typography
    fun modify(transform: (ReaderTypographySettings)->ReaderTypographySettings) =
        update { it.copy(typography = transform(it.typography)) }
    fun modifyField(
        field: TypographyOverrideField,
        active: Boolean = true,
        transform: (ReaderTypographySettings)->ReaderTypographySettings
    ) = modify { transform(it).withOverrideState(field, active) }

    Text("Advanced typography", style = MaterialTheme.typography.titleMedium)
    ReaderSwitchRow("Text shadow", "Allow original book text shadows", type.shadow, "type_shadow") { v -> modify { it.copy(shadow=v) } }
    if (type.publisherTypography) {
        val overrideCount = type.originalOverrides.size
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().testTag("type_original_status_banner")
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = if (overrideCount == 0) "EPUB defaults active" else "EPUB defaults · $overrideCount custom ${if (overrideCount == 1) "override" else "overrides"}",
                    style = MaterialTheme.typography.labelLarge
                )
                Text(
                    text = if (settings.usePublisherStyling) {
                        "Original book layout and typography stay intact; adjusting any control below overrides only that property."
                    } else {
                        "Book formatting is off in Display; EPUB default base is saved."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (overrideCount > 0) {
                    TextButton(
                        onClick = { modify { it.clearOriginalOverrides() } },
                        modifier = Modifier.testTag("type_use_all_original")
                    ) {
                        Text("Use all original typography")
                    }
                }
            }
        }
    }
    val effectiveTextSizeOverride = if (type.publisherTypography) type.effectiveOverride(TypographyOverrideField.TEXT_SIZE) else type.overrideTextSize
    ReaderSwitchRow("Override publisher text size", "Apply the font-size control to running text even with publisher styles",
        effectiveTextSizeOverride, "type_override_size") { v ->
        modifyField(TypographyOverrideField.TEXT_SIZE, v) { it.copy(overrideTextSize=v) }
    }
    val effectiveParaSpacingOverride = if (type.publisherTypography) type.effectiveOverride(TypographyOverrideField.PARAGRAPH_SPACING) else type.overrideParagraphSpacing
    ReaderSwitchRow("Override publisher paragraph spacing", "Apply the spacing control even with publisher styles",
        effectiveParaSpacingOverride, "type_override_paragraph_spacing") { v ->
        modifyField(TypographyOverrideField.PARAGRAPH_SPACING, v) { it.copy(overrideParagraphSpacing=v) }
    }
    Text("Letter spacing: ${(type.letterSpacing*100).roundToInt()}% em")
    ReaderSettledSlider(type.letterSpacing, { v -> modifyField(TypographyOverrideField.LETTER_SPACING, v != 0f) { it.copy(letterSpacing=v) } }, -.05f..0.15f)
    Text("Word spacing: ${(type.wordSpacing*100).roundToInt()}% em")
    ReaderSettledSlider(type.wordSpacing, { v -> modifyField(TypographyOverrideField.WORD_SPACING, v != 0f) { it.copy(wordSpacing=v) } }, -.05f..0.30f)
    val condensePct = type.layout.condense.coerceIn(
        ReaderLayoutOptions.CONDENSE_MIN,
        ReaderLayoutOptions.CONDENSE_MAX
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Condense width: $condensePct%",
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        if (condensePct != ReaderLayoutOptions.CONDENSE_NEUTRAL || (type.publisherTypography && type.effectiveOverride(TypographyOverrideField.CONDENSE))) {
            TextButton(
                onClick = { modifyField(TypographyOverrideField.CONDENSE, false) { it.copy(layout = it.layout.copy(condense = ReaderLayoutOptions.CONDENSE_NEUTRAL)) } }
            ) {
                Text("100%")
            }
        }
    }
    Text(
        text = "Horizontal glyph width (75%–125%, neutral 100%). Works across all fonts in Flow and Paged modes without changing letter spacing.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    var condenseDraft by remember(condensePct) { mutableFloatStateOf(condensePct.toFloat()) }
    Slider(
        value = condenseDraft,
        onValueChange = { condenseDraft = it },
        onValueChangeFinished = {
            val rounded = condenseDraft.roundToInt().coerceIn(
                ReaderLayoutOptions.CONDENSE_MIN,
                ReaderLayoutOptions.CONDENSE_MAX
            )
            if (rounded != condensePct || (type.publisherTypography && rounded != ReaderLayoutOptions.CONDENSE_NEUTRAL)) {
                modifyField(TypographyOverrideField.CONDENSE, rounded != ReaderLayoutOptions.CONDENSE_NEUTRAL) {
                    it.copy(layout = it.layout.copy(condense = rounded))
                }
            }
        },
        valueRange = ReaderLayoutOptions.CONDENSE_MIN.toFloat()..ReaderLayoutOptions.CONDENSE_MAX.toFloat(),
        modifier = Modifier.testTag("type_condense_width")
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "First-line indent: ${String.format(Locale.US,"%.1f",type.indent)} em",
            modifier = Modifier.weight(1f)
        )
        if (type.publisherTypography && type.effectiveOverride(TypographyOverrideField.FIRST_LINE_INDENT)) {
            TextButton(onClick = { modify { it.withoutExplicitOverride(TypographyOverrideField.FIRST_LINE_INDENT) } }) {
                Text("Original")
            }
        }
    }
    ReaderSettledSlider(type.indent, { v -> modifyField(TypographyOverrideField.FIRST_LINE_INDENT, true) { it.copy(indent=v) } }, 0f..3f)
    Text(if (type.weight==0) "Weight: publisher" else "Weight: ${type.weight}")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(0,400,500,700).forEach { w ->
            FilterChip(selected = type.weight==w, onClick = { modifyField(TypographyOverrideField.WEIGHT, w != 0) { it.copy(weight=w) } },
                label = { Text(if (w==0) "Original" else "$w") })
        }
    }
    ReaderSwitchRow("Hyphenation", "Uses the EPUB language and WebView support", type.hyphenation, "type_hyphens") { v -> modifyField(TypographyOverrideField.HYPHENATION, v) { it.copy(hyphenation=v) } }
    ReaderSwitchRow("Optimize text rendering", "Request legibility optimization where the WebView supports it",type.layout.optimizeText,"type_text_rendering") { v ->
        modifyField(TypographyOverrideField.OPTIMIZE_TEXT, v) { it.copy(layout=it.layout.copy(optimizeText=v)) }
    }
    ReaderSwitchRow("Font ligatures", "Keep combined glyphs where the font supports them", !type.disableLigatures, "type_ligatures") { v -> modifyField(TypographyOverrideField.DISABLE_LIGATURES, !v) { it.copy(disableLigatures=!v) } }
    ReaderSwitchRow("Italic", "Apply italic to running text", type.italic, "type_italic") { v -> modifyField(TypographyOverrideField.ITALIC, v) { it.copy(italic=v) } }
    ReaderSwitchRow("Underline", "Underline running text", type.underline, "type_underline") { v -> modifyField(TypographyOverrideField.UNDERLINE, v) { it.copy(underline=v) } }
    ReaderSwitchRow("Hanging punctuation", "Hang opening quotation marks in running prose", type.hangingPunctuation, "type_hanging") { v -> modifyField(TypographyOverrideField.HANGING_PUNCTUATION, v) { it.copy(hangingPunctuation=v) } }
    Text("Drop cap", style = MaterialTheme.typography.titleSmall)
    Text(
        "Original keeps publisher drop caps, Clamp caps oversized caps (~2 lines), Off normalizes them, Add chapter styles the first paragraph if none exists.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        DropCapMode.entries.forEach { mode ->
            val selected = if (type.publisherTypography && !type.effectiveOverride(TypographyOverrideField.DROP_CAP)) {
                mode == DropCapMode.ORIGINAL
            } else {
                type.dropCapMode == mode
            }
            FilterChip(
                selected = selected,
                onClick = {
                    modifyField(TypographyOverrideField.DROP_CAP, mode != DropCapMode.ORIGINAL) {
                        it.copy(dropCapMode = mode)
                    }
                },
                label = { Text(mode.label) },
                modifier = Modifier.testTag("type_dropcap_${mode.name.lowercase()}")
            )
        }
    }
    ReaderSwitchRow("Hide empty paragraphs", "Only paragraphs with no text or children", type.hideEmptyParagraphs, "type_empty") { v -> modifyField(TypographyOverrideField.HIDE_EMPTY_PARAGRAPHS, v) { it.copy(hideEmptyParagraphs=v) } }
    var resetConfirm by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { resetConfirm = true }) { Text("Reset typography & spacing") }
    if (resetConfirm) AlertDialog(onDismissRequest={resetConfirm=false},title={Text("Reset visual typography?")},
        text={Text("Reset this typography scope to LexiVoice defaults. Custom CSS, theme, reading mode, reading position and audio settings are retained.")},
        confirmButton={TextButton(onClick={
            update { current -> ReaderBookTypography.copyStyle(ReaderSettings(),current).copy(customCss=current.customCss) }
            resetConfirm=false
        }){Text("Reset")}},
        dismissButton={TextButton(onClick={resetConfirm=false}){Text("Cancel")}})
}


@Composable
internal fun ReaderLayoutOptionControls(settings:ReaderSettings,update:((ReaderSettings)->ReaderSettings)->Unit) {
    val layout=settings.typography.layout
    fun modify(transform:(ReaderLayoutOptions)->ReaderLayoutOptions, overrideSize:Boolean=false) {
        update { s ->
            val nextType = s.typography.copy(
                overrideTextSize = if (overrideSize) true else s.typography.overrideTextSize,
                layout = transform(s.typography.layout)
            )
            s.copy(typography = if (overrideSize) nextType.withExplicitOverride(TypographyOverrideField.TEXT_SIZE) else nextType)
        }
    }
    Text("Font scale: ${(layout.scale()*100).roundToInt()}% (${layout.effectiveFont(settings.fontSizeSp,false)} px)",
        style=MaterialTheme.typography.titleSmall)
    ReaderSettledSlider(layout.scale(),{v->modify({it.copy(fontScale=(v*20).roundToInt()/20f)},true)},.7f..1.8f,
        Modifier.testTag("reader_font_scale"))
    ReaderSwitchRow("Scale margins with font", "Keep space proportional when using font scale",layout.scaleMargins,"reader_scale_margins") {
        v -> modify({it.copy(scaleMargins=v)})
    }
    ReaderSwitchRow("Independent margins", "Adjust all four edges separately in both reading modes",layout.independentMargins,"reader_split_margins") {
        v -> modify({it.copy(independentMargins=v)})
    }
    if(layout.independentMargins) {
        fun label(value:Int)="$value px"
        Text("Left: ${label(layout.left)}")
        ReaderSettledSlider(layout.left.toFloat(),{v->modify({it.copy(left=v.roundToInt())})},0f..64f,Modifier.testTag("reader_left_margin"))
        Text("Right: ${label(layout.right)}")
        ReaderSettledSlider(layout.right.toFloat(),{v->modify({it.copy(right=v.roundToInt())})},0f..64f,Modifier.testTag("reader_right_margin"))
        Text("Top: ${label(layout.top)}")
        ReaderSettledSlider(layout.top.toFloat(),{v->modify({it.copy(top=v.roundToInt())})},0f..80f,Modifier.testTag("reader_top_margin"))
        Text("Bottom: ${label(layout.bottom)}")
        ReaderSettledSlider(layout.bottom.toFloat(),{v->modify({it.copy(bottom=v.roundToInt())})},0f..80f,Modifier.testTag("reader_bottom_margin"))
    }
    ReaderSwitchRow("Two-column spread on wide screens", "Paged mode only, at 660 CSS pixels or wider. Phones and Continuous Flow stay single-column.",
        layout.wideSpread,"reader_wide_spread"){v->modify({it.copy(wideSpread=v)})}
}

@Composable
internal fun ReaderRoleFontControls(settings:ReaderSettings, importedFonts:List<String>, update:((ReaderSettings)->ReaderSettings)->Unit) {
    val roles=settings.typography.roleFonts
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        TextButton(onClick={expanded=!expanded}, modifier=Modifier.testTag("reader_font_roles")) {
            val count=roles.entries().count{it.second.family!=ReaderFontFamily.ORIGINAL}
            Text(if(expanded)"Hide font roles" else "Font roles · ${if(count==0)"default" else "$count changed"}")
        }
        if(expanded) {
            Text("Override headings, block quotes and code independently of the story font. Default leaves existing publisher / story typography.",
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            fun apply(field: TypographyOverrideField? = null, resetAll: Boolean = false, transform:(ReaderRoleFonts)->ReaderRoleFonts) {
                update { current ->
                    val nextRoles = transform(current.typography.roleFonts)
                    var nextType = current.typography.copy(roleFonts = nextRoles)
                    if (resetAll) {
                        nextType = nextType
                            .withoutExplicitOverride(TypographyOverrideField.ROLE_HEADING)
                            .withoutExplicitOverride(TypographyOverrideField.ROLE_QUOTE)
                            .withoutExplicitOverride(TypographyOverrideField.ROLE_CODE)
                    } else if (field != null) {
                        val active = when (field) {
                            TypographyOverrideField.ROLE_HEADING -> nextRoles.heading.family != ReaderFontFamily.ORIGINAL
                            TypographyOverrideField.ROLE_QUOTE -> nextRoles.quote.family != ReaderFontFamily.ORIGINAL
                            TypographyOverrideField.ROLE_CODE -> nextRoles.code.family != ReaderFontFamily.ORIGINAL
                            else -> false
                        }
                        nextType = nextType.withOverrideState(field, active)
                    }
                    current.copy(typography = nextType)
                }
            }
            ReaderRoleFontPicker("Headings",roles.heading,importedFonts){font->apply(TypographyOverrideField.ROLE_HEADING){it.copy(heading=font)}}
            ReaderRoleFontPicker("Block quotes",roles.quote,importedFonts){font->apply(TypographyOverrideField.ROLE_QUOTE){it.copy(quote=font)}}
            ReaderRoleFontPicker("Code",roles.code,importedFonts){font->apply(TypographyOverrideField.ROLE_CODE){it.copy(code=font)}}
            if(roles != ReaderRoleFonts()) TextButton(onClick={apply(resetAll = true){ReaderRoleFonts()}}){Text("Reset font roles")}
        }
    }
}

@Composable
private fun ReaderRoleFontPicker(label:String, font:ReaderRoleFont, imported:List<String>,enabled:Boolean=true, onPick:(ReaderRoleFont)->Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical=2.dp),verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
        Box {
            OutlinedButton(onClick={open=true},enabled=enabled) { Text(when(font.family){
                ReaderFontFamily.ORIGINAL -> "Default"
                ReaderFontFamily.CUSTOM -> font.customName
                else -> font.family.label
            },maxLines=1,overflow=TextOverflow.Ellipsis)}
            DropdownMenu(expanded=open,onDismissRequest={open=false},modifier=Modifier.heightIn(max=320.dp)) {
                ReaderFontFamily.entries.filter{it!=ReaderFontFamily.CUSTOM}.forEach{family->
                    DropdownMenuItem(text={Text(if(family==ReaderFontFamily.ORIGINAL)"Default" else family.label)},
                        onClick={onPick(ReaderRoleFont(family));open=false})
                }
                imported.forEach{name->DropdownMenuItem(text={Text(name)},onClick={onPick(ReaderRoleFont(ReaderFontFamily.CUSTOM,name));open=false})}
            }
        }
    }
}

/** Named CSS families from this EPUB (not generic semantic heading/body roles). */
@Composable
internal fun ReaderPublisherFontControls(settings:ReaderSettings, importedFonts:List<String>,
    inventory:com.example.epub.EpubPublisherFontInventory?,loading:Boolean,onScan:()->Unit,
    update:((ReaderSettings)->ReaderSettings)->Unit) {
    var expanded by remember{mutableStateOf(false)}
    val mappings=settings.publisherFonts
    val count=mappings.entries().size
    TextButton(onClick={
        expanded=!expanded
        if(expanded&&inventory==null&&!loading)onScan()
    },modifier=Modifier.testTag("reader_publisher_fonts")){
        Text(if(expanded)"Hide declared EPUB fonts" else "Declared EPUB fonts · ${if(count==0)"original" else "$count mapped"}")
    }
    if(expanded){
        Text("Choose a replacement only for a named publisher font. Saved for this EPUB, independently of its typography profile.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(!settings.usePublisherStyling||settings.fontFamily!=ReaderFontFamily.ORIGINAL||settings.typography.publisherTypography)
            Text("Mappings are saved but inactive until book styles and the original story font are selected, with EPUB default typography off.",
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            if(loading){CircularProgressIndicator(Modifier.size(18.dp));Spacer(Modifier.width(8.dp))}
            Text(if(loading)"Scanning stylesheets…" else if(inventory?.unavailable==true)"Unable to read this EPUB" else "Stylesheets + current chapter",
                style=MaterialTheme.typography.labelSmall,modifier=Modifier.weight(1f))
            TextButton(enabled=!loading,onClick=onScan){Text("Refresh")}
        }
        val families=remember(inventory,mappings){
            (inventory?.families.orEmpty()+mappings.entries().map{it.family})
                .distinctBy{com.example.data.prefs.publisherFamilyKey(it)}
        }
        if(inventory?.limited==true)Text("Large stylesheet or chapter skipped to keep scanning bounded.",style=MaterialTheme.typography.labelSmall)
        if(!loading&&families.isEmpty())Text("No explicit font-family declarations found in the scanned files.",
            style=MaterialTheme.typography.bodySmall)
        if(count>=24)Text("24 mappings saved. Reset a mapped font before adding another.",style=MaterialTheme.typography.labelSmall)
        families.forEach{family->
            key(family){ReaderRoleFontPicker(family,mappings.chosen(family),importedFonts,enabled=count<24||mappings.chosen(family).family!=ReaderFontFamily.ORIGINAL){font->
                update{it.copy(publisherFonts=it.publisherFonts.withMapping(family,font))}
            }}
        }
        if(count>0)TextButton(onClick={update{it.copy(publisherFonts=com.example.data.prefs.ReaderPublisherFonts())}}){
            Text("Use all original publisher fonts")
        }
        Text("CSS shorthand, inaccessible stylesheets and unscanned inline chapter styles are left alone. Font mappings change only display, not the EPUB or audio.",
            style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
