package com.example.ui.components

import com.example.data.prefs.AppUiDensity
import com.example.ui.theme.LocalAppUiDensity
import com.example.ui.theme.chromeSpace
import com.example.ui.theme.chromeAppBarHeight

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * The design system, section 6.4 of the UX redesign plan.
 *
 * Phase 1 starts with the scaffold, the card and the two button styles; the rest of the
 * list (LexiSettingRow, LexiChip, LexiEmptyState, LexiProgressRow, LexiStepHeader,
 * LexiConfirmDialog, LexiBookRow, LexiBookCard) is added by the phase that first needs
 * it, and it is added here rather than locally in a screen.
 *
 * Colour rule (6.1): only theme tokens, never a literal colour. Cards use
 * surfaceContainer with a 1 dp outlineVariant border and no elevation (6.3).
 */

/**
 * One screen: an app bar with an optional back arrow and optional actions, and a content
 * slot that receives the padding the bar occupies.
 *
 * [contentWindowInsets] is zero on purpose: the app bar already applies the status-bar
 * inset, and the bottom inset belongs to whoever hosts the screen (MainActivity's
 * bottom bar, or the screen itself when the bar is hidden). That keeps a screen from
 * being padded twice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LexiScreenScaffold(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    backContentDescription: String = "Back",
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                expandedHeight = chromeAppBarHeight(),
                title = {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = backContentDescription
                            )
                        }
                    }
                },
                actions = actions,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )
        }
    ) { innerPadding ->
        content(innerPadding)
    }
}

/**
 * The one card in the app: flat, surfaceContainer, 16 dp radius, 16 dp inner padding,
 * a 1 dp outlineVariant border and no shadow (6.3).
 */
@Composable
fun LexiCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.clickable(onClick = onClick)
                } else {
                    Modifier
                }
            ),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(chromeSpace(10,16)), content = content)
    }
}

/** 48 dp high, 12 dp corners, primary fill, optional leading icon. */
@Composable
fun LexiPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true
) {
    Button(
        onClick = onClick,
        // min, not a fixed height: at fontScale 1.3 a two-line label must grow the
        // button rather than be clipped to 48 dp.
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 16.dp)
    ) {
        ButtonLabel(text = text, icon = icon)
    }
}

/** 48 dp high, 12 dp corners, outlined. Used where an action must not compete. */
@Composable
fun LexiSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true
) {
    OutlinedButton(
        onClick = onClick,
        // min, not a fixed height: at fontScale 1.3 a two-line label must grow the
        // button rather than be clipped to 48 dp.
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 16.dp)
    ) {
        ButtonLabel(text = text, icon = icon)
    }
}

@Composable
private fun ButtonLabel(text: String, icon: ImageVector?) {
    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            // Two lines before ellipsis: "Next: output & details" and "Check the exported
            // file" do not fit on one line at 1.3 on a 360 dp phone.
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Section title in the titleMedium role, with an optional trailing action. */
@Composable
fun LexiSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (trailing != null) {
            trailing()
        }
    }
}

/**
 * Filter and scope chip (6.4). One selected style, one accent, 8 dp corners; the
 * selected state is carried by the container as well as the border, so it does not
 * depend on colour alone (6.7).
 */
@Composable
fun LexiChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        leadingIcon = if (leadingIcon == null) {
            null
        } else {
            {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
        },
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
    )
}

/** Icon, one-line title, one-sentence body, one primary action, optional secondary. */
@Composable
fun LexiEmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    primaryLabel: String,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(48.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(20.dp))
        LexiPrimaryButton(
            text = primaryLabel,
            onClick = onPrimary,
            modifier = Modifier.fillMaxWidth()
        )
        if (secondaryLabel != null && onSecondary != null) {
            Spacer(Modifier.height(10.dp))
            LexiSecondaryButton(
                text = secondaryLabel,
                onClick = onSecondary,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * A labelled progress row, pinned under the app bar while a long operation runs.
 * A null [fraction] means the total is unknown, so the bar is indeterminate and the
 * caption must not imply a percentage.
 */
@Composable
fun LexiProgressRow(
    label: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    fraction: Float? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (caption != null) {
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(6.dp))
        if (fraction == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * The shared book card, used by the Library grid (8.1). Progress is shown as a bar and
 * a percentage, or replaced by a Finished badge, never both.
 *
 * [cover] is a slot so the component file does not need to know how covers are loaded.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LexiBookCard(
    title: String,
    author: String,
    progressPercent: Float,
    isFinished: Boolean,
    cover: @Composable (Modifier) -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Column {
            cover(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.72f)
            )
            Column(modifier = Modifier.padding(if (compact) chromeSpace(6,8) else chromeSpace(8,12))) {
                Text(
                    text = title,
                    style = if (compact) {
                        MaterialTheme.typography.labelMedium
                    } else {
                        if (LocalAppUiDensity.current == AppUiDensity.COMPACT) MaterialTheme.typography.bodyMedium
                        else MaterialTheme.typography.bodyLarge
                    },
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (compact) 1 else 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!compact) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = author,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(chromeSpace(4,8)))
                BookProgressLine(
                    progressPercent = progressPercent,
                    isFinished = isFinished,
                    compact = compact
                )
            }
        }
    }
}

/** The list form of the same card (8.1, 64/72 dp rows). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LexiBookRow(
    title: String,
    author: String,
    progressPercent: Float,
    isFinished: Boolean,
    cover: @Composable (Modifier) -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(chromeSpace(8,12)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            cover(
                Modifier
                    .width(chromeSpace(44,56))
                    .height(chromeSpace(62,80))
                    .clip(RoundedCornerShape(8.dp))
            )
            Spacer(Modifier.width(chromeSpace(8,12)))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = author,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(chromeSpace(4,8)))
                BookProgressLine(
                    progressPercent = progressPercent,
                    isFinished = isFinished,
                    compact = false
                )
            }
        }
    }
}

/** Bar plus percentage, or a Finished badge. Never both (8.1). */
@Composable
private fun BookProgressLine(
    progressPercent: Float,
    isFinished: Boolean,
    compact: Boolean
) {
    if (isFinished) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
        ) {
            Text(
                text = "Finished",
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        LinearProgressIndicator(
            progress = { progressPercent.coerceIn(0f, 1f) },
            modifier = Modifier
                .weight(1f)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "${(progressPercent * 100f).roundToInt()}%",
            style = if (compact) {
                MaterialTheme.typography.labelSmall
            } else {
                MaterialTheme.typography.labelMedium
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * A two-line row: name in bodyLarge, one-line explanation in bodySmall, optional
 * trailing control and chevron (6.2, 6.4). Every setting and section row uses it.
 */
@Composable
fun LexiSettingRow(
    title: String,
    explanation: String? = null,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    showChevron: Boolean = false,
    onClick: (() -> Unit)? = null,
    titleColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 48.dp)
            .padding(horizontal = chromeSpace(12,16), vertical = chromeSpace(6,12))
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(chromeSpace(8,12)))
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(chromeSpace(8,12)))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (explanation != null) {
                Text(
                    text = explanation,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (trailing != null) {
            trailing()
        }
        if (showChevron) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * "Step 3 of 5" with the step name and a back arrow, for the two Studio wizards (6.4).
 * The audiobook wizard still carries its own private copy; it should move here when
 * that file is next opened.
 */
@Composable
fun LexiStepHeader(
    step: Int,
    totalSteps: Int,
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String = "lexi_step_header"
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            // The header is the first thing under the app bar and, on the export wizard's
            // steps 2+, it is the top element outright. windowInsetsPadding rather than
            // statusBarsPadding: the scaffold's content consumes the padding it already
            // paid, so this resolves to zero there and to the status-bar height where
            // nothing has paid it yet (9.1, bug 1).
            .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack, modifier = Modifier.testTag("lexi_step_back")) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back to the previous step"
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Step $step of $totalSteps",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
