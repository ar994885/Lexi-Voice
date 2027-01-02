package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.ImportExport
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.db.BookEntity
import com.example.data.prefs.FeatureTourId
import com.example.data.prefs.FeatureTourState
import com.example.ui.theme.chromeSpace

/** Target action requested from Settings -> Help & tours when a book is required. */
enum class HelpTourBookAction(val dialogTitle: String, val helperText: String) {
    EXPORT_AUDIO(
        dialogTitle = "Choose a book for Export Audio",
        helperText = "The interactive Export Audio walkthrough will open with the book you pick."
    ),
    EXPORT_EPUB(
        dialogTitle = "Choose a book for Export EPUB",
        helperText = "The interactive Export Edited EPUB walkthrough will open with the book you pick."
    ),
    EDIT_TERMS(
        dialogTitle = "Choose a book for Edit Terms",
        helperText = "The reader will open so you can select text, open the three-dot menu, and launch Edit Terms."
    ),
    PRONUNCIATION_RULES(
        dialogTitle = "Choose a book for Pronunciation Rules",
        helperText = "The reader will open so you can select text, open the three-dot menu, and add a pronunciation rule."
    )
}

@Composable
fun HelpAndToursContent(
    featureTourState: FeatureTourState,
    highlightedRow: SettingsRowId?,
    onOpenPermissionsWalkthrough: () -> Unit,
    onRequestBookTour: (HelpTourBookAction) -> Unit,
    onResetAllTours: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(chromeSpace(8, 12))
    ) {
        Text(
            text = "Interactive walkthroughs highlight the real controls inside each feature. Nothing is saved or exported automatically.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_feature_walkthroughs_card")
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HelpTourRow(
                    icon = Icons.Default.Security,
                    title = "Permissions walkthrough",
                    summary = "Review permissions and backup setup without resetting them",
                    statusText = "Review",
                    highlighted = highlightedRow == SettingsRowId.HELP_PERMISSIONS_TOUR,
                    testTag = "settings_replay_tour_permissions",
                    onClick = onOpenPermissionsWalkthrough
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                HelpTourRow(
                    icon = Icons.Default.Headphones,
                    title = "Export Audio walkthrough",
                    summary = "Choose a book and walk through every audio export step",
                    statusText = if (featureTourState.shouldShowOnOpen(FeatureTourId.EXPORT_AUDIO)) "Ready" else "Done",
                    highlighted = highlightedRow == SettingsRowId.HELP_EXPORT_AUDIO_TOUR,
                    testTag = "settings_replay_tour_${FeatureTourId.EXPORT_AUDIO.key}",
                    onClick = { onRequestBookTour(HelpTourBookAction.EXPORT_AUDIO) }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                HelpTourRow(
                    icon = Icons.Default.ImportExport,
                    title = "Export EPUB walkthrough",
                    summary = "Choose a book and walk through edited EPUB export",
                    statusText = if (featureTourState.shouldShowOnOpen(FeatureTourId.EXPORT_EPUB)) "Ready" else "Done",
                    highlighted = highlightedRow == SettingsRowId.HELP_EXPORT_EPUB_TOUR,
                    testTag = "settings_replay_tour_${FeatureTourId.EXPORT_EPUB.key}",
                    onClick = { onRequestBookTour(HelpTourBookAction.EXPORT_EPUB) }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                HelpTourRow(
                    icon = Icons.Default.Edit,
                    title = "Edit Terms walkthrough",
                    summary = "Start in the reader, select text, then open Edit",
                    statusText = if (featureTourState.shouldShowOnOpen(FeatureTourId.EDIT_TERMS)) "Ready" else "Done",
                    highlighted = highlightedRow == SettingsRowId.HELP_EDIT_TERMS_TOUR,
                    testTag = "settings_replay_tour_${FeatureTourId.EDIT_TERMS.key}",
                    onClick = { onRequestBookTour(HelpTourBookAction.EDIT_TERMS) }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                HelpTourRow(
                    icon = Icons.Default.RecordVoiceOver,
                    title = "Pronunciation Rules walkthrough",
                    summary = "Start in the reader, select text, then add a rule",
                    statusText = if (featureTourState.shouldShowOnOpen(FeatureTourId.PRONUNCIATION_RULES)) "Ready" else "Done",
                    highlighted = highlightedRow == SettingsRowId.HELP_PRONUNCIATION_TOUR,
                    testTag = "settings_replay_tour_${FeatureTourId.PRONUNCIATION_RULES.key}",
                    onClick = { onRequestBookTour(HelpTourBookAction.PRONUNCIATION_RULES) }
                )
            }
        }

        TextButton(
            onClick = onResetAllTours,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("settings_reset_all_tours_button")
        ) {
            Text("Show guides again on next open")
        }
    }
}

@Composable
private fun HelpTourRow(
    icon: ImageVector,
    title: String,
    summary: String,
    statusText: String,
    highlighted: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val bgModifier = if (highlighted) {
        Modifier.padding(2.dp)
    } else Modifier
    Surface(
        color = if (highlighted) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        else MaterialTheme.colorScheme.surfaceContainerLow,
        shape = if (highlighted) RoundedCornerShape(12.dp) else RoundedCornerShape(0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .then(bgModifier)
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = chromeSpace(12, 16), vertical = chromeSpace(10, 12)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun TourBookPickerDialog(
    action: HelpTourBookAction,
    books: List<BookEntity>,
    onDismiss: () -> Unit,
    onSelectBook: (BookEntity) -> Unit,
    onOpenLibrary: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(action.dialogTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = action.helperText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (books.isEmpty()) {
                    Text(
                        text = "No books in your library yet. Add an EPUB first, then replay this walkthrough.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(books, key = { it.id }) { book ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectBook(book) }
                                    .testTag("help_tour_pick_book_${book.id}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.Book,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = book.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (book.author.isNotBlank()) {
                                            Text(
                                                text = book.author,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Icon(
                                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (books.isEmpty()) {
                TextButton(
                    onClick = {
                        onDismiss()
                        onOpenLibrary()
                    },
                    modifier = Modifier.testTag("help_tour_go_library_button")
                ) {
                    Text("Go to Library")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
