package com.example.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/**
 * Rename one chapter for the exported MP3 file name.
 *
 * Used by the chapter export wizard (S12 step 3). A blank title is not saved and the dialog
 * closes either way — keeping existing wizard behavior.
 *
 * [initialValue] keys the draft, so opening the dialog for a different chapter starts
 * from that chapter's title rather than the last thing typed.
 */
@Composable
fun ChapterTitleDialog(
    initialValue: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    modifier: Modifier = Modifier,
    dialogTitle: String = "Edit Chapter Export Title",
    fieldLabel: String = "Chapter title (MP3)"
) {
    var draft by remember(initialValue) { mutableStateOf(initialValue) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag("chapter_title_dialog"),
        title = { Text(dialogTitle) },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text(fieldLabel) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("chapter_title_field")
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = draft.trim()
                    // Save first, dismiss second: the caller's onSave still sees whatever
                    // index it opened the dialog for.
                    if (trimmed.isNotEmpty()) onSave(trimmed)
                    onDismiss()
                },
                modifier = Modifier.testTag("chapter_title_save")
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
