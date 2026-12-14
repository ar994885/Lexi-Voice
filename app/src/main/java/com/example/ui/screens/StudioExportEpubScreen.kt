package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.LexiVoiceApplication
import com.example.data.db.BookEntity
import com.example.export.EpubCheckRunner
import com.example.export.EpubExporter
import com.example.export.EpubMetadataOverride
import com.example.export.EpubValidationReport
import com.example.export.EpubValidator
import com.example.export.ExportKind
import com.example.export.ExportOutcome
import com.example.export.SessionExportHistory
import com.example.ui.LibraryViewModel
import com.example.ui.components.LexiCard
import com.example.ui.components.LexiPrimaryButton
import com.example.ui.components.LexiScreenScaffold
import com.example.ui.components.LexiSecondaryButton
import com.example.ui.components.LexiStepHeader
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * S13 — Export edited book, section 8.13.
 *
 * Five steps, in the same shape as the audiobook wizard: Book, Text changes, Details &
 * cover, Choose a check, Export. The exporter, the metadata override and the built-in
 * validator are the ones that already exist — this screen is the flow around them.
 *
 * Step 4 offers all three checkers: the built-in structural check, the official
 * EPUBCheck (downloaded once on demand, reusable, removable) and Skip.
 */
@Composable
fun StudioExportEpubScreen(
    book: BookEntity,
    viewModel: LibraryViewModel,
    onBack: () -> Unit,
    onOpenRules: (Long) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val app = context.applicationContext as LexiVoiceApplication
    val scope = rememberCoroutineScope()

    // rememberSaveable: this decides which step renders, so restoring the fields
    // without it hides them behind step 1 (8J, bug 3).
    var step by rememberSaveable { mutableIntStateOf(1) }

    // Step 2
    var applyRules by rememberSaveable { mutableStateOf(true) }
    val ruleCounts by remember(book.id) { viewModel.observeRuleCounts(book.id) }
        .collectAsStateWithLifecycle(initialValue = 0 to 0)

    // Step 3 — every blank field stays null, which is what "keep the original" means.
    var title by rememberSaveable { mutableStateOf(book.title) }
    var subtitle by rememberSaveable { mutableStateOf("") }
    var author by rememberSaveable { mutableStateOf(book.author) }
    var language by rememberSaveable { mutableStateOf(book.language) }
    var series by rememberSaveable { mutableStateOf("") }
    var seriesIndex by rememberSaveable { mutableStateOf("") }
    var publisher by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf("") }
    var identifier by rememberSaveable { mutableStateOf("") }
    var rights by rememberSaveable { mutableStateOf("") }
    var synopsis by rememberSaveable { mutableStateOf("") }
    var subjects by rememberSaveable { mutableStateOf(listOf<String>()) }
    var subjectDraft by rememberSaveable { mutableStateOf("") }
    var showMoreDetails by rememberSaveable { mutableStateOf(false) }
    var coverBytes by remember { mutableStateOf<ByteArray?>(null) }
    var coverMime by remember { mutableStateOf<String?>(null) }
    var coverName by remember { mutableStateOf<String?>(null) }

    // Step 4
    var checkMode by rememberSaveable { mutableStateOf("builtin") }
    var epubCheckReady by rememberSaveable { mutableStateOf(EpubCheckRunner.isAvailable(context)) }
    var downloading by rememberSaveable { mutableStateOf(false) }
    var downloadProgress by rememberSaveable { mutableStateOf(0f) }
    var downloadFailed by rememberSaveable { mutableStateOf(false) }
    var checking by rememberSaveable { mutableStateOf(false) }
    var checkElapsed by remember { mutableIntStateOf(0) }
    var checkJob by remember { mutableStateOf<Job?>(null) }
    var checkTimedOut by rememberSaveable { mutableStateOf(false) }
    var checkCancelled by rememberSaveable { mutableStateOf(false) }
    var destinationUri by remember { mutableStateOf<Uri?>(null) }
    var destinationName by rememberSaveable { mutableStateOf("") }

    // Export state
    var exporting by rememberSaveable { mutableStateOf(app.editedBookExportJob?.isActive == true) }
    // Not saveable on purpose: a Pair is not Bundle-friendly and progress is transient.
    var progress by remember { mutableStateOf(0 to 0) }
    var result by remember { mutableStateOf<com.example.export.EpubExportResult?>(null) }
    var report by remember { mutableStateOf<EpubValidationReport?>(null) }

    val coverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()?.let { bytes ->
                coverBytes = bytes
                coverMime = context.contentResolver.getType(uri)
                coverName = "cover-image"
            }
        }
    }

    fun startExport(destination: Uri) {
        exporting = true
        result = null
        report = null
        // Application scope, not the screen's: leaving this screen mid-export used to
        // cancel the write and leave a partial file with nothing recorded (8.13). The
        // application context is held instead of the activity so the job cannot pin it.
        val jobContext = context.applicationContext
        if (app.editedBookExportJob?.isActive == true) {
            // An export started before this screen was reopened is still writing.
            exporting = true
            return
        }
        val job = app.appScope.launch {
            // getRulesForExport, not the reader-display variant: the reader applies
            // WORD-scoped ("this word") terms itself by range, so that accessor strips
            // them. The exporter applies them by range and needs them present.
            val rules = if (applyRules) {
                app.pronunciationRepository.getRulesForExport(book.id)
            } else {
                emptyList()
            }
            // Only fields that differ from the book are sent, so an untouched details
            // step leaves EpubMetadataOverride.isEmpty() true and the OPF rewrite does
            // not run — the v1.1 "byte-identical metadata" guarantee holds.
            val metadata = EpubMetadataOverride(
                title = title.takeIf { it.isNotBlank() && it != book.title },
                subtitle = subtitle.ifBlank { null },
                author = author.takeIf { it.isNotBlank() && it != book.author },
                publisher = publisher.ifBlank { null },
                language = language.takeIf { it.isNotBlank() && it != book.language },
                date = date.ifBlank { null },
                identifier = identifier.ifBlank { null },
                rights = rights.ifBlank { null },
                series = series.ifBlank { null },
                seriesIndex = seriesIndex.ifBlank { null },
                subjects = subjects,
                synopsis = synopsis.ifBlank { null },
                coverBytes = coverBytes,
                coverFileName = coverName,
                coverMimeType = coverMime
            )
            val exportResult = EpubExporter.exportEditedEpubToUri(
                context = jobContext,
                sourceFileKey = book.fileKey,
                isDirectPath = book.isDirectPath,
                bookId = book.id,
                visualRules = rules,
                destinationUri = destination,
                metadata = metadata,
                onProgress = { done, total -> progress = done to total }
            )
            result = exportResult
            if (exportResult.success) {
                // S19. Recorded here because the edited book is the one export with no
                // service behind it — nothing else would ever see it finish.
                SessionExportHistory.record(
                    kind = ExportKind.EDITED_BOOK,
                    name = destinationName.ifBlank { "${book.title} (edited)" },
                    detail = "${exportResult.processedChapters} chapters",
                    destinationLabel = destinationName,
                    destinationUri = destination.toString(),
                    audiobookId = null,
                    outcome = ExportOutcome.DONE,
                    errorMessage = null,
                    onRetry = null,
                    fileName = destinationName.takeIf { it.isNotBlank() }
                )
                // EPUBCheck on a big book runs for seconds after the bar reads 100%,
                // so the screen says what it is doing instead of freezing.
                checking = checkMode != "skip"
                checkTimedOut = false
                checkCancelled = false
                report = when {
                    checkMode == "builtin" -> EpubValidator.validate(jobContext, destination)
                    checkMode == "official" && EpubCheckRunner.isAvailable(jobContext) -> {
                        // null means the 4-minute guard in EpubCheckRunner fired.
                        val official = EpubCheckRunner.validate(jobContext, destination)
                        if (official == null) checkTimedOut = true
                        official?.asReport()
                    }
                    else -> null
                }
                checking = false
            }
            exporting = false
        }
        app.editedBookExportJob = job
        checkJob = job
    }

    LaunchedEffect(checking) {
        if (checking) {
            checkElapsed = 0
            while (checking) {
                delay(1000)
                checkElapsed++
            }
        }
    }

    val createDocument = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/epub+zip")
    ) { uri: Uri? ->
        if (uri != null) {
            destinationUri = uri
            startExport(uri)
        }
    }

    LexiScreenScaffold(
        title = "Export edited book",
        // The step header's arrow is the only one: it walks back a step and, from step 1,
        // leaves the flow. Two arrows a line apart did the same job twice (8J, bug 7).
        onBack = null,
        modifier = modifier.testTag("epub_export_screen")
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                // What the scaffold paid is consumed here, so the step header's own inset
                // resolves to zero beneath the app bar instead of stacking a second gap
                // (9.1, bug 1).
                .consumeWindowInsets(innerPadding)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            LexiStepHeader(
                step = step,
                totalSteps = 5,
                testTag = "epub_step_header",
                title = when (step) {
                    1 -> "Book"
                    2 -> "Text changes"
                    3 -> "Details & cover"
                    4 -> "Choose a check"
                    else -> "Export"
                },
                onBack = { if (step > 1) step-- else onBack() }
            )

            Spacer(Modifier.height(8.dp))

            when (step) {
                1 -> {
                    LexiCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BookCoverImage(
                                coverPath = book.coverPath,
                                title = book.title,
                                modifier = Modifier
                                    .width(64.dp)
                                    .height(96.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                                Text(
                                    book.author,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "The original file is not changed. LexiVoice writes a separate copy.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    LexiPrimaryButton(
                        text = "Next: Text changes",
                        onClick = { step = 2 },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("epub_next_step")
                    )
                }

                2 -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Apply my text replacements", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = if (ruleCounts.first == 0) {
                                    "No text replacements apply to this book yet."
                                } else {
                                    "${ruleCounts.first} replacement(s) apply to this book"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = applyRules && ruleCounts.first > 0,
                            onCheckedChange = { applyRules = it },
                            enabled = ruleCounts.first > 0,
                            modifier = Modifier.testTag("epub_apply_rules")
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = { onOpenRules(book.id) },
                        modifier = Modifier.testTag("epub_review_rules")
                    ) {
                        Text("Review rules")
                    }
                    Spacer(Modifier.height(16.dp))
                    LexiPrimaryButton(
                        text = "Next: Details & cover",
                        onClick = { step = 3 },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                3 -> {
                    Text(
                        "Leave blank to keep the original.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    MetaField("Title", title) { title = it }
                    MetaField("Subtitle", subtitle) { subtitle = it }
                    MetaField("Author", author) { author = it }
                    MetaField("Language", language) { language = it }
                    MetaField("Series", series) { series = it }
                    MetaField("Series index", seriesIndex) { seriesIndex = it }

                    TextButton(
                        onClick = { showMoreDetails = !showMoreDetails },
                        modifier = Modifier.testTag("epub_more_details_toggle")
                    ) {
                        Text(if (showMoreDetails) "Hide more details" else "More details")
                    }
                    if (showMoreDetails) {
                        MetaField("Publisher", publisher) { publisher = it }
                        MetaField("Date", date) { date = it }
                        MetaField("Identifier", identifier) { identifier = it }
                        MetaField("Rights", rights) { rights = it }
                        MetaField("Synopsis", synopsis) { synopsis = it }
                        Spacer(Modifier.height(4.dp))
                        OutlinedTextField(
                            value = subjectDraft,
                            onValueChange = { subjectDraft = it },
                            label = { Text("Add a subject") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        TextButton(
                            onClick = {
                                val value = subjectDraft.trim()
                                if (value.isNotEmpty() && value !in subjects) {
                                    subjects = subjects + value
                                }
                                subjectDraft = ""
                            },
                            enabled = subjectDraft.isNotBlank()
                        ) {
                            Text("Add subject")
                        }
                        subjects.forEach { subject ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(subject, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                TextButton(onClick = { subjects = subjects - subject }) {
                                    Text("Remove")
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(12.dp))
                    Text("Cover", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val model: Any? = coverBytes?.let { it } ?: book.coverPath?.let { File(it).takeIf { f -> f.exists() } }
                        if (model != null) {
                            AsyncImage(
                                model = model,
                                contentDescription = "Cover preview",
                                modifier = Modifier
                                    .size(width = 56.dp, height = 80.dp)
                                    .clip(RoundedCornerShape(6.dp))
                            )
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            OutlinedButton(
                                onClick = {
                                    coverPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                modifier = Modifier.testTag("epub_cover_pick")
                            ) {
                                Text(if (coverBytes != null) "Change image" else "Choose image")
                            }
                            if (coverBytes != null) {
                                TextButton(onClick = {
                                    coverBytes = null
                                    coverMime = null
                                    coverName = null
                                }) {
                                    Text("Keep the original cover")
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    LexiPrimaryButton(
                        text = "Next: Choose a check",
                        onClick = { step = 4 },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                4 -> {
                    Text(
                        "Checks run on the exported copy, never on your original.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    CheckOption(
                        selected = checkMode == "builtin",
                        title = "Built-in check",
                        body = "Checks the file's structure. Runs on your device, no download.",
                        onClick = { checkMode = "builtin" },
                        testTag = "epub_check_builtin"
                    )
                    // Not offered in a build without the validator: the option would only lead to
                    // a 21 MB download the build cannot use.
                    if (com.example.BuildConfig.EPUBCHECK) {
                    CheckOption(
                        selected = checkMode == "official",
                        title = "Official EPUBCheck",
                        body = if (epubCheckReady) {
                            "Downloaded. The most thorough check; runs on your device."
                        } else {
                            "Downloads the official validator (${EpubCheckRunner.downloadSizeLabel()}) once, then reuses it."
                        },
                        onClick = { checkMode = "official" },
                        testTag = "epub_check_official"
                    )
                    }
                    if (com.example.BuildConfig.EPUBCHECK && checkMode == "official") {
                        if (epubCheckReady) {
                            TextButton(
                                onClick = {
                                    EpubCheckRunner.remove(context)
                                    epubCheckReady = false
                                },
                                modifier = Modifier.testTag("epub_check_remove")
                            ) {
                                Text("Remove the downloaded validator")
                            }
                        } else {
                            if (downloading) {
                                LinearProgressIndicator(
                                    progress = { downloadProgress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        downloading = true
                                        downloadFailed = false
                                        scope.launch {
                                            val ok = EpubCheckRunner.download(context) { p ->
                                                downloadProgress = p
                                            }
                                            epubCheckReady = ok
                                            downloadFailed = !ok
                                            downloading = false
                                        }
                                    },
                                    modifier = Modifier.testTag("epub_check_download")
                                ) {
                                    Text("Download (${EpubCheckRunner.downloadSizeLabel()})")
                                }
                            }
                            if (downloadFailed) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Download failed. Check your connection.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("epub_check_download_failed")
                                )
                                TextButton(
                                    onClick = { checkMode = "builtin" },
                                    modifier = Modifier.testTag("epub_check_fallback")
                                ) {
                                    Text("Use the built-in check instead")
                                }
                            }
                        }
                    }
                    if (book.chapterCount >= 100) {
                        Text(
                            text = "${book.chapterCount} chapters — the official check can take a few minutes; the built-in check is instant.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("epub_check_big_book_warning")
                        )
                        Text(
                            text = "The official check gives up after 4 minutes.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    CheckOption(
                        selected = checkMode == "skip",
                        title = "Skip the check",
                        body = "Export without checking. You can run a check next time.",
                        onClick = { checkMode = "skip" },
                        testTag = "epub_check_skip"
                    )
                    Spacer(Modifier.height(16.dp))
                    LexiPrimaryButton(
                        text = "Next: Export",
                        onClick = { step = 5 },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                else -> {
                    // Step 5 — summary, export, then the result in place.
                    SummaryRow("Source book", book.title)
                    SummaryRow(
                        "Text replacements",
                        if (applyRules && ruleCounts.first > 0) "${ruleCounts.first} applied" else "None"
                    )
                    SummaryRow(
                        "Changed fields",
                        changedFields(
                            book,
                            mapOf(
                                "Title" to title,
                                "Subtitle" to subtitle,
                                "Author" to author,
                                "Language" to language,
                                "Series" to series,
                                "Publisher" to publisher,
                                "Date" to date,
                                "Identifier" to identifier,
                                "Rights" to rights
                            )
                        )
                    )
                    SummaryRow(
                        "Cover",
                        if (coverBytes != null) "New image" else "The book's cover"
                    )
                    SummaryRow(
                        "Check",
                        when {
                            checkMode == "builtin" -> "Built-in structural check"
                            checkMode == "official" -> if (epubCheckReady) {
                                "Official EPUBCheck"
                            } else {
                                "Official EPUBCheck (not downloaded yet — skipped)"
                            }
                            else -> "Skipped"
                        }
                    )
                    SummaryRow("Output", "${book.title} (edited).epub")

                    Spacer(Modifier.height(16.dp))

                    if (exporting && checking) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Checking… " + String.format(
                                    Locale.US,
                                    "%d:%02d",
                                    checkElapsed / 60,
                                    checkElapsed % 60
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("epub_checking")
                            )
                            TextButton(
                                onClick = {
                                    checkJob?.cancel()
                                    checkCancelled = true
                                    checking = false
                                },
                                modifier = Modifier.testTag("epub_check_cancel")
                            ) {
                                Text("Cancel")
                            }
                        }
                    } else if (exporting) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (progress.second > 0) {
                                "Exporting ${progress.first} of ${progress.second} entries…"
                            } else {
                                "Exporting…"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else if (result == null) {
                        LexiPrimaryButton(
                            text = "Export edited book",
                            onClick = {
                                destinationName = "${book.title} (edited).epub"
                                createDocument.launch(destinationName)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("epub_export_button")
                        )
                        Spacer(Modifier.height(8.dp))
                        LexiSecondaryButton(
                            text = "Back to details",
                            onClick = { step = 3 },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        if (result?.success == true && (checkTimedOut || checkCancelled)) {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("epub_check_outcome")
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        text = if (checkTimedOut) {
                                            "The official check timed out after 4 minutes."
                                        } else {
                                            "Check cancelled."
                                        },
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        text = "The exported file is saved either way.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(
                                            onClick = {
                                                val target = destinationUri
                                                if (target != null) {
                                                    scope.launch {
                                                        report = EpubValidator.validate(context, target)
                                                        checkTimedOut = false
                                                        checkCancelled = false
                                                    }
                                                }
                                            },
                                            modifier = Modifier.testTag("epub_check_run_builtin")
                                        ) {
                                            Text("Run the built-in check")
                                        }
                                        TextButton(
                                            onClick = {
                                                checkTimedOut = false
                                                checkCancelled = false
                                            },
                                            modifier = Modifier.testTag("epub_check_keep_unchecked")
                                        ) {
                                            Text("Keep it unchecked")
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                        ExportResult(
                            result = result!!,
                            report = report,
                            fileName = destinationName,
                            destination = destinationUri,
                            checkSkipped = checkMode != "builtin" && checkMode != "official",
                            onExportAgain = { result = null; report = null },
                            onDone = onBack
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetaField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("epub_field_" + label.lowercase().replace(" ", "_"))
    )
}

@Composable
private fun CheckOption(
    selected: Boolean,
    title: String,
    body: String,
    onClick: () -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(modifier = Modifier
        .fillMaxWidth()
        .padding(vertical = 6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(120.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

/** "Title: old → new" for each field the user actually changed. */
private fun changedFields(book: BookEntity, fields: Map<String, String>): String {
    val originals = mapOf(
        "Title" to book.title,
        "Author" to book.author,
        "Language" to book.language
    )
    val changed = fields.filter { (name, value) ->
        value.isNotBlank() && value != originals[name].orEmpty()
    }
    return if (changed.isEmpty()) {
        "None — metadata stays as it is"
    } else {
        changed.entries.joinToString("; ") { "${it.key}: ${it.value}" }
    }
}

@Composable
private fun ExportResult(
    result: com.example.export.EpubExportResult,
    report: EpubValidationReport?,
    fileName: String,
    destination: Uri?,
    checkSkipped: Boolean,
    onExportAgain: () -> Unit,
    onDone: () -> Unit
) {
    val context = LocalContext.current
    if (result.success) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("epub_result")
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Saved",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (fileName.isBlank()) "Saved" else "Saved as \"$fileName\"",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "${result.processedChapters} chapter(s) updated. The original file is untouched.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (report == null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = if (checkSkipped) {
                            "Not checked — you skipped the check."
                        } else {
                            "Not checked — the validator was not downloaded."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("epub_result_not_checked")
                    )
                }
                if (destination != null) {
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val intent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(destination, "application/epub+zip")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching { context.startActivity(intent) }
                            },
                            modifier = Modifier.testTag("epub_result_open")
                        ) {
                            Text("Open")
                        }
                        OutlinedButton(
                            onClick = {
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "application/epub+zip"
                                    putExtra(Intent.EXTRA_STREAM, destination)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching {
                                    context.startActivity(Intent.createChooser(share, "Share the edited book"))
                                }
                            },
                            modifier = Modifier.testTag("epub_result_share")
                        ) {
                            Text("Share")
                        }
                    }
                }
                if (report != null) {
                    Spacer(Modifier.height(10.dp))
                    val tint = if (report.isClean) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                    Text(
                        text = report.summary(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tint
                    )
                    report.errors.take(5).forEach { issue ->
                        Text(
                            text = "• ${issue.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    report.warnings.take(3).forEach { issue ->
                        Text(
                            text = "• ${issue.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        LexiPrimaryButton(text = "Done", onClick = onDone, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        LexiSecondaryButton(
            text = "Export again",
            onClick = onExportAgain,
            modifier = Modifier.fillMaxWidth()
        )
    } else {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("epub_result_failed")
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.WarningAmber,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Export failed", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = result.errorMessage ?: "The copy could not be written.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        LexiPrimaryButton(
            text = "Try again without the check",
            onClick = onExportAgain,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        LexiSecondaryButton(text = "Done", onClick = onDone, modifier = Modifier.fillMaxWidth())
    }
}
