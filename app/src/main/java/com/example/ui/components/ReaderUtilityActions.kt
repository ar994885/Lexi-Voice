package com.example.ui.components

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.example.audiobook.M4bPlayerStateHolder
import com.example.data.repo.BackupSyncRepository
import com.example.tts.TtsStateHolder
import kotlinx.coroutines.launch

/** Reader utility flows, separate from its large rendering/lifecycle composable. */
@Stable
internal class ReaderUtilityState {
    var backupBusy by mutableStateOf(false)
        internal set
    var restoreConfirm by mutableStateOf(false)
        internal set
    var restoreDisplayOptions by mutableStateOf(false)
        internal set
    var restoreCompletedMessage by mutableStateOf<String?>(null)
        internal set
    var diagnosticsReport by mutableStateOf<String?>(null)
        internal set
    val resumeBlocked get()=backupBusy||restoreCompletedMessage!=null
    val blocksReading get()=resumeBlocked||restoreConfirm||diagnosticsReport!=null
}

@Stable
internal data class ReaderUtilityActions(
    val exportBackup:()->Unit,
    val restoreBackup:()->Unit,
    val diagnostics:(ReaderDiagnosticSnapshot)->Unit,
    val copyBenchmark:(Pair<String,ReaderFrameSummary>?)->Unit
)

private fun playbackOwnsProgress() =
    TtsStateHolder.state.value.isActive || M4bPlayerStateHolder.state.value.isActive

@Composable
internal fun rememberReaderUtilityActions(
    state:ReaderUtilityState,
    repository:BackupSyncRepository,
    flushViewport:()->Unit,
    freezeViewport:()->Unit,
    awaitViewportSaves:suspend ()->Unit,
    closeAppearance:()->Unit,
    exitReader:()->Unit
):ReaderUtilityActions {
    val context=LocalContext.current
    val clipboard=LocalClipboardManager.current
    val scope=rememberCoroutineScope()
    val flush by rememberUpdatedState(flushViewport)
    val freeze by rememberUpdatedState(freezeViewport)
    val awaitSaves by rememberUpdatedState(awaitViewportSaves)
    val closeSheet by rememberUpdatedState(closeAppearance)
    val exit by rememberUpdatedState(exitReader)

    fun playbackWarning()=Toast.makeText(context,"Close the TTS and audiobook players before restoring progress.",Toast.LENGTH_LONG).show()

    val backupExportLauncher=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        if(uri!=null&&!state.backupBusy){
            flush()
            state.backupBusy=true
            scope.launch{
                try{
                    awaitSaves()
                    repository.exportToUriChecked(uri,includeReaderOptions=true).fold(
                        onSuccess={Toast.makeText(context,"Reading backup exported",Toast.LENGTH_LONG).show()},
                        onFailure={err->Toast.makeText(context,err.message?:"Could not export backup",Toast.LENGTH_LONG).show()}
                    )
                }finally{state.backupBusy=false}
            }
        }
    }
    val backupRestoreLauncher=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null&&!state.backupBusy){
            if(playbackOwnsProgress())playbackWarning()
            else{
                freeze()
                state.backupBusy=true
                val includeDisplay=state.restoreDisplayOptions
                scope.launch{
                    try{
                        awaitSaves()
                        // A physical media key could restart playback while the last viewport
                        // write is finishing. Recheck at the actual import boundary.
                        if(playbackOwnsProgress()){
                            state.restoreCompletedMessage="Playback started before the restore. No backup was imported. Close the player and reopen the book to retry."
                        }else repository.importFromUri(uri,restoreReaderOptions=includeDisplay,strictBookIdentity=true).fold(
                            onSuccess={result->
                                state.restoreCompletedMessage="Merged ${result.addedBookmarks} marks, ${result.addedRules} rules and " +
                                    "${result.restoredReadingPositions} reading / ${result.restoredAudiobookPositions} audio positions. " +
                                    (if(includeDisplay)
                                        "${result.restoredReaderDetails} book details restored. Display options: ${if(result.readerOptions.globalApplied)"restored" else "not present"}; " +
                                            "${result.readerOptions.profilesApplied} book profiles restored, ${result.readerOptions.profilesSkipped} skipped. " else "")+
                                    (if(result.skippedReadingPositions>0 || result.skippedBookRules>0)
                                        "${result.skippedReadingPositions} reading positions and ${result.skippedBookRules} book rules could not be safely matched. " else "")+
                                    "Reopen the book to use the restored position."
                            },
                            onFailure={error->
                                // Existing restore merges items; reload even after a partial failure.
                                state.restoreCompletedMessage="Restore did not finish: ${error.message ?: "invalid backup"}. Reopen the book to reload saved data."
                            }
                        )
                    }finally{state.backupBusy=false}
                }
            }
        }
    }

    if(state.restoreConfirm)AlertDialog(
        onDismissRequest={state.restoreConfirm=false},
        title={Text("Restore reading backup?")},
        text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Merge bookmarks, notes, rules and later reading positions. Existing books and audio remain untouched. The reader will close to reload saved progress.")
            Row(verticalAlignment=Alignment.CenterVertically){
                Checkbox(checked=state.restoreDisplayOptions,onCheckedChange={state.restoreDisplayOptions=it})
                Text("Also apply saved display options and book details")
            }
            Text("Custom CSS, font files and background images are not restored.",style=MaterialTheme.typography.bodySmall,
                color=MaterialTheme.colorScheme.onSurfaceVariant)
        }},
        confirmButton={TextButton(onClick={state.restoreConfirm=false;backupRestoreLauncher.launch(arrayOf("application/json","*/*"))}){Text("Select backup")}},
        dismissButton={TextButton(onClick={state.restoreConfirm=false}){Text("Cancel")}}
    )
    if(state.backupBusy)AlertDialog(
        onDismissRequest={},title={Text("Reading backup")},
        text={Row(verticalAlignment=Alignment.CenterVertically){CircularProgressIndicator(Modifier.size(24.dp));Spacer(Modifier.width(12.dp));Text("Please wait…")}},
        confirmButton={},properties=DialogProperties(dismissOnBackPress=false,dismissOnClickOutside=false)
    )
    state.restoreCompletedMessage?.let{message->
        AlertDialog(onDismissRequest={freeze();exit()},title={Text("Reading backup")},text={Text(message)},
            confirmButton={TextButton(onClick={freeze();exit()}){Text("Back to library")}})
    }
    state.diagnosticsReport?.let{report->
        ReaderDiagnosticsDialog(report,onCopy={clipboard.setText(AnnotatedString(report))
            Toast.makeText(context,"Diagnostics copied",Toast.LENGTH_SHORT).show()},
            onDismiss={state.diagnosticsReport=null})
    }
    return remember(state,repository,scope,context,clipboard,backupExportLauncher,backupRestoreLauncher) {
        ReaderUtilityActions(
        exportBackup={closeSheet();flush();backupExportLauncher.launch("lexivoice-reading-backup.json")},
        restoreBackup={
            if(playbackOwnsProgress())playbackWarning()
            else{closeSheet();state.restoreDisplayOptions=false;state.restoreConfirm=true}
        },
        diagnostics={snapshot->closeSheet();scope.launch{state.diagnosticsReport=collectReaderDiagnostics(context,snapshot)}},
        copyBenchmark={sample->
            if(sample==null)Toast.makeText(context,"Enable Performance HUD and read or turn pages first.",Toast.LENGTH_LONG).show()
            else{clipboard.setText(AnnotatedString(sample.second.toJson(sample.first)));Toast.makeText(context,"Frame report copied",Toast.LENGTH_SHORT).show()}
        }
        )
    }
}
