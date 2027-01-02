package com.example.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.example.BuildConfig
import com.example.LexiVoiceApplication
import com.example.data.db.BookEntity
import com.example.export.EditedBookExportUiState
import com.example.export.EditedEpubCheckMode
import com.example.export.EditedEpubCoverMode
import com.example.export.EditedEpubDraftViewModel
import com.example.export.EpubCheckRunner
import com.example.export.EpubExporter
import com.example.export.EpubValidator
import com.example.export.buildEditedMetadataDiff
import com.example.export.isSameDocumentDestination
import com.example.ui.LibraryViewModel
import com.example.ui.components.LexiCard
import com.example.ui.components.LexiPrimaryButton
import com.example.ui.components.LexiScreenScaffold
import com.example.ui.components.LexiSecondaryButton
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableIntStateOf
import com.example.data.prefs.ExportEpubTourDriver
import com.example.data.prefs.ExportEpubTourPhase
import com.example.data.prefs.ExportEpubTourSnapshot
import com.example.data.prefs.ExportOptionsResolver
import com.example.data.prefs.FeatureTourId
import com.example.ui.components.FeatureTourReplayButton
import com.example.ui.components.FeatureTourSpotlightOverlay
import com.example.ui.components.LexiStepHeader
import com.example.ui.components.rememberSpotlightTargetRegistry
import com.example.ui.components.rememberTourActivation
import com.example.ui.components.tourTarget
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * S13 — Export edited book, section 8.13.
 *
 * Five steps: Book, Text changes, Details & cover, Choose a check, Export.
 * Draft state lives in a book-keyed [EditedEpubDraftViewModel] (with cover bytes kept in
 * an app-private cache file rather than a Bundle). Export and post-write validation run on
 * [LexiVoiceApplication.editedBookExportCoordinator] so leaving the screen or rotating
 * preserves progress, elapsed validation time, cancel-validation safety, and results.
 */
@OptIn(ExperimentalLayoutApi::class)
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
    val coordinator = app.editedBookExportCoordinator
    val scope = rememberCoroutineScope()

    val draftVm: EditedEpubDraftViewModel = viewModel(key = "edited_epub_${book.id}")
    draftVm.ensureInitialized(
        bookId = book.id,
        fileKey = book.fileKey,
        bookTitle = book.title,
        bookAuthor = book.author,
        bookLanguage = book.language,
        cacheDir = context.cacheDir
    )

    val draft by draftVm.state.collectAsStateWithLifecycle()
    val exportState by coordinator.state.collectAsStateWithLifecycle()
    val eligibleDisplayRuleCount by remember(book.id) { viewModel.observeEligibleExportDisplayRuleCount(book.id) }
        .collectAsStateWithLifecycle(initialValue = 0)
    val bookEditedTerms by remember(book.id) { app.pronunciationRepository.observeTermRulesForBook(book.id) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var showEditedTermsSheet by rememberSaveable { mutableStateOf(false) }

    var epubCheckReady by rememberSaveable { mutableStateOf(EpubCheckRunner.isAvailable(context)) }
    LaunchedEffect(Unit) {
        epubCheckReady = EpubCheckRunner.isAvailable(context)
    }

    LaunchedEffect(book.id, book.fileKey) {
        val remembered = withContext(Dispatchers.IO) {
            app.preferencesRepository.getRememberedExportOptionsOnce()
        }
        val resolved = ExportOptionsResolver.resolveEpubDefaults(
            remembered = remembered,
            epubCheckSupportedInEdition = BuildConfig.EPUBCHECK
        )
        draftVm.applyRememberedDefaultsIfFresh(
            bookId = book.id,
            fileKey = book.fileKey,
            defaults = resolved
        )
    }

    val isOtherBookActive = exportState.isActive && exportState.activeBookId != book.id
    val isThisBookState = exportState !is EditedBookExportUiState.Idle && exportState.activeBookId == book.id

    var isPreparingExport by remember { mutableStateOf(false) }
    var epubTourReplay by remember { mutableIntStateOf(0) }

    val tourActivation = rememberTourActivation(
        tourId = FeatureTourId.EXPORT_EPUB,
        replayRequest = epubTourReplay
    )
    val tourRegistry = rememberSpotlightTargetRegistry()
    val currentTourSnapshot = remember(
        draft.step,
        eligibleDisplayRuleCount,
        BuildConfig.EPUBCHECK,
        draft.checkMode
    ) {
        ExportEpubTourSnapshot(
            wizardStep = draft.step,
            eligibleRuleCount = eligibleDisplayRuleCount,
            epubCheckAvailable = BuildConfig.EPUBCHECK,
            checkMode = draft.checkMode
        )
    }
    var tourPhase by remember {
        mutableStateOf(ExportEpubTourDriver.initialPhase(currentTourSnapshot))
    }
    var prevTourSnapshot by remember { mutableStateOf(currentTourSnapshot) }

    LaunchedEffect(tourActivation.startGeneration) {
        if (tourActivation.startGeneration > 0) {
            tourPhase = ExportEpubTourDriver.initialPhase(currentTourSnapshot)
            prevTourSnapshot = currentTourSnapshot
        }
    }

    LaunchedEffect(currentTourSnapshot, tourActivation.isActive) {
        if (tourActivation.isActive) {
            tourPhase = ExportEpubTourDriver.reconcile(tourPhase, prevTourSnapshot, currentTourSnapshot)
        }
        prevTourSnapshot = currentTourSnapshot
    }

    val coverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            val name = queryDisplayName(context, uri)
            draftVm.importCustomCover(context, uri, name)
        }
    }

    fun startExport(destinationUri: Uri, suggestedName: String) {
        if (isPreparingExport) return
        val resolvedName = queryDisplayName(context, destinationUri)?.takeIf { it.isNotBlank() }
            ?: suggestedName
        val uriString = destinationUri.toString()

        // Guard against overwriting the source EPUB.
        val sourceUri = runCatching { Uri.parse(book.fileKey) }.getOrNull()
        val sourceDocId = if (!book.isDirectPath && sourceUri != null) {
            runCatching { DocumentsContract.getDocumentId(sourceUri) }.getOrNull()
        } else {
            null
        }
        val destDocId = runCatching { DocumentsContract.getDocumentId(destinationUri) }.getOrNull()
        val sameDoc = isSameDocumentDestination(
            sourceFileKey = book.fileKey,
            isDirectPath = book.isDirectPath,
            destinationUriString = uriString,
            sourceAuthority = sourceUri?.authority,
            sourceDocId = sourceDocId,
            destAuthority = destinationUri.authority,
            destDocId = destDocId
        )
        if (sameDoc) {
            draftVm.setDestinationError(
                "Please choose a different file location. LexiVoice will not overwrite your original EPUB."
            )
            return
        }

        // Best-effort persistable grant when the provider supports it.
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                destinationUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }

        draftVm.setDestination(uriString = uriString, displayName = resolvedName, error = null)

        val submittedCoverPath = draft.customCoverTempPath
        val hadEligibleRules = eligibleDisplayRuleCount > 0
        val applyRulesSnapshot = draft.applyRules && hadEligibleRules
        val showMoreSnapshot = draft.showMoreDetails
        val checkModeSnapshot = draft.checkMode

        isPreparingExport = true
        scope.launch {
            val metadataResult = draftVm.buildMetadataOverride(
                bookTitle = book.title,
                bookAuthor = book.author,
                bookLanguage = book.language
            )
            val metadata = metadataResult.getOrElse { err ->
                isPreparingExport = false
                draftVm.setDestinationError(
                    err.message ?: "Selected cover image could not be read."
                )
                return@launch
            }

            draftVm.markTempPathSubmitted(submittedCoverPath)
            val jobContext = context.applicationContext
            val startedId = coordinator.tryStartExport(
                bookId = book.id,
                bookTitle = book.title,
                sourceFileKey = book.fileKey,
                isDirectPath = book.isDirectPath,
                applyRules = applyRulesSnapshot,
                metadata = metadata,
                destinationUriString = uriString,
                destinationName = resolvedName,
                checkMode = checkModeSnapshot,
                exportFn = { request, onProgress ->
                    val rules = if (request.applyRules) {
                        app.pronunciationRepository.getRulesForExport(request.bookId)
                    } else {
                        emptyList()
                    }
                    EpubExporter.exportEditedEpubToUri(
                        context = jobContext,
                        sourceFileKey = request.sourceFileKey,
                        isDirectPath = request.isDirectPath,
                        bookId = request.bookId,
                        visualRules = rules,
                        destinationUri = Uri.parse(request.destinationUriString),
                        metadata = request.metadata,
                        onProgress = onProgress
                    )
                },
                validateBuiltInFn = { target ->
                    EpubValidator.validate(jobContext, Uri.parse(target))
                },
                validateOfficialFn = { target ->
                    EpubCheckRunner.validate(jobContext, Uri.parse(target))
                },
                isOfficialAvailableFn = { EpubCheckRunner.isAvailable(jobContext) },
                onExportJobChanged = { job -> app.editedBookExportJob = job },
                onFinished = { draftVm.releaseTempPath(submittedCoverPath) }
            )
            isPreparingExport = false
            if (startedId != null) {
                app.preferencesRepository.updateRememberedExportOptions { cur ->
                    cur.copy(
                        epubApplyRules = if (hadEligibleRules) applyRulesSnapshot else cur.epubApplyRules,
                        epubCheckMode = checkModeSnapshot,
                        epubShowMoreDetails = showMoreSnapshot
                    )
                }
            } else {
                draftVm.releaseTempPath(submittedCoverPath)
                draftVm.setDestinationError(
                    "Another edited book export is already running. Wait for it to finish before starting a new one."
                )
            }
        }
    }

    val defaultSuggestedName = "${book.title} (edited).epub"
    val createDocument = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/epub+zip")
    ) { uri: Uri? ->
        if (uri != null) {
            startExport(uri, defaultSuggestedName)
        }
    }

    val metadataDiffs = remember(
        book.title,
        book.author,
        book.language,
        draft.title,
        draft.subtitle,
        draft.author,
        draft.language,
        draft.series,
        draft.seriesIndex,
        draft.publisher,
        draft.date,
        draft.identifier,
        draft.rights,
        draft.subjects,
        draft.synopsis
    ) {
        buildEditedMetadataDiff(
            bookTitle = book.title,
            bookAuthor = book.author,
            bookLanguage = book.language,
            title = draft.title,
            subtitle = draft.subtitle,
            author = draft.author,
            language = draft.language,
            series = draft.series,
            seriesIndex = draft.seriesIndex,
            publisher = draft.publisher,
            date = draft.date,
            identifier = draft.identifier,
            rights = draft.rights,
            subjects = draft.subjects,
            synopsis = draft.synopsis
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
    LexiScreenScaffold(
        title = "Export edited book",
        onBack = null,
        actions = {
            FeatureTourReplayButton(
                tourId = FeatureTourId.EXPORT_EPUB,
                onClick = { epubTourReplay++ }
            )
        },
        modifier = Modifier.testTag("epub_export_screen")
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            LexiStepHeader(
                step = draft.step,
                totalSteps = 5,
                testTag = "epub_step_header",
                title = when (draft.step) {
                    1 -> "Book"
                    2 -> "Text changes"
                    3 -> "Details & cover"
                    4 -> "Choose a check"
                    else -> "Export"
                },
                onBack = { if (draft.step > 1) draftVm.setStep(draft.step - 1) else onBack() }
            )

            Spacer(Modifier.height(8.dp))

            if (isOtherBookActive) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("epub_other_book_active_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Export in progress for \"${exportState.activeBookTitle ?: "another book"}\"",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = "Only one edited EPUB export runs at a time. You can keep editing this draft, then export once the other book finishes.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            } else if (isThisBookState && draft.step < 5) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("epub_reattach_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = when (exportState) {
                                is EditedBookExportUiState.Writing -> "Export is running for this book."
                                is EditedBookExportUiState.Validating -> "Validation is running for this book."
                                is EditedBookExportUiState.CancelledValidation -> "Validation cancelled — saved copy available."
                                is EditedBookExportUiState.Completed -> "Export finished for this book."
                                is EditedBookExportUiState.Failed -> "Previous export failed."
                                EditedBookExportUiState.Idle -> ""
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { draftVm.setStep(5) }) {
                            Text(if (exportState.isActive) "View progress" else "View result")
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            when (draft.step) {
                1 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .tourTarget(tourRegistry, "epub_source_book_card")
                    ) {
                        LexiCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                BookCoverImage(
                                    coverPath = book.coverPath,
                                    title = book.title,
                                    modifier = Modifier
                                        .width(64.dp)
                                        .height(96.dp)
                                        .clip(MaterialTheme.shapes.extraSmall)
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
                    }
                    Spacer(Modifier.height(16.dp))
                    LexiPrimaryButton(
                        text = "Next: Text changes",
                        onClick = { draftVm.setStep(2) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .tourTarget(tourRegistry, "epub_next_step")
                            .testTag("epub_next_step")
                    )
                }

                2 -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .tourTarget(tourRegistry, "epub_apply_rules"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Apply my text replacements", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = if (eligibleDisplayRuleCount == 0) {
                                    "No eligible display rules apply to this book yet."
                                } else {
                                    "$eligibleDisplayRuleCount eligible display rules for this book (speech-only and disabled rules stay out of the EPUB)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = draft.applyRules && eligibleDisplayRuleCount > 0,
                            onCheckedChange = { draftVm.setApplyRules(it) },
                            enabled = eligibleDisplayRuleCount > 0,
                            modifier = Modifier.testTag("epub_apply_rules")
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = { showEditedTermsSheet = true },
                        modifier = Modifier
                            .tourTarget(tourRegistry, "epub_review_rules")
                            .testTag("epub_review_rules")
                    ) {
                        Text("Review rules")
                    }
                    Spacer(Modifier.height(16.dp))
                    LexiPrimaryButton(
                        text = "Next: Details & cover",
                        onClick = { draftVm.setStep(3) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .tourTarget(tourRegistry, "epub_step2_next")
                            .testTag("epub_step2_next")
                    )
                }

                3 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .tourTarget(tourRegistry, "epub_details_section")
                    ) {
                        Text(
                            "Leave blank to keep the original.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        EpubMetaField("Title", draft.title, draftVm::updateTitle)
                        EpubMetaField("Subtitle", draft.subtitle, draftVm::updateSubtitle)
                        EpubMetaField("Author", draft.author, draftVm::updateAuthor)
                        EpubMetaField("Language", draft.language, draftVm::updateLanguage)
                        EpubMetaField("Series", draft.series, draftVm::updateSeries)
                        EpubMetaField("Series index", draft.seriesIndex, draftVm::updateSeriesIndex)
                    }

                    TextButton(
                        onClick = draftVm::toggleMoreDetails,
                        modifier = Modifier.testTag("epub_more_details_toggle")
                    ) {
                        Text(if (draft.showMoreDetails) "Hide more details" else "More details")
                    }
                    if (draft.showMoreDetails) {
                        EpubMetaField("Publisher", draft.publisher, draftVm::updatePublisher)
                        EpubMetaField("Date", draft.date, draftVm::updateDate)
                        EpubMetaField("Identifier", draft.identifier, draftVm::updateIdentifier)
                        EpubMetaField("Rights", draft.rights, draftVm::updateRights)
                        EpubMetaField("Synopsis", draft.synopsis, draftVm::updateSynopsis)
                        Spacer(Modifier.height(4.dp))
                        OutlinedTextField(
                            value = draft.subjectDraft,
                            onValueChange = draftVm::updateSubjectDraft,
                            label = { Text("Add a subject") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("epub_field_subject_draft")
                        )
                        TextButton(
                            onClick = draftVm::addSubject,
                            enabled = draft.subjectDraft.isNotBlank(),
                            modifier = Modifier.testTag("epub_add_subject")
                        ) {
                            Text("Add subject")
                        }
                        draft.subjects.forEach { subject ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    subject,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { draftVm.removeSubject(subject) }) {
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
                        val customCoverFile = draft.customCoverTempPath
                            ?.let { File(it) }
                            ?.takeIf { draft.coverMode == EditedEpubCoverMode.CUSTOM && it.isFile }
                        val model: Any? = customCoverFile
                            ?: book.coverPath?.let { File(it).takeIf { f -> f.isFile } }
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
                                enabled = !draft.isCopyingCover,
                                modifier = Modifier
                                    .tourTarget(tourRegistry, "epub_cover_pick")
                                    .testTag("epub_cover_pick")
                            ) {
                                Text(
                                    when {
                                        draft.isCopyingCover -> "Loading image…"
                                        draft.coverMode == EditedEpubCoverMode.CUSTOM -> "Change image"
                                        else -> "Choose image"
                                    }
                                )
                            }
                            if (draft.coverMode == EditedEpubCoverMode.CUSTOM) {
                                Text(
                                    text = draft.customCoverName ?: "Custom image selected",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(onClick = draftVm::clearCustomCover) {
                                    Text("Keep the original cover")
                                }
                            }
                            if (draft.customCoverError != null) {
                                Text(
                                    text = draft.customCoverError.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("epub_cover_error")
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    LexiPrimaryButton(
                        text = "Next: Choose a check",
                        onClick = { draftVm.setStep(4) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .tourTarget(tourRegistry, "epub_step3_next")
                            .testTag("epub_step3_next")
                    )
                }

                4 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .tourTarget(tourRegistry, "epub_check_options")
                    ) {
                        Text(
                            "Checks run on the exported copy, never on your original.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        EpubCheckOption(
                            selected = draft.checkMode == EditedEpubCheckMode.BUILTIN,
                            title = "Built-in check",
                            body = "Checks the file's structure. Runs on your device, no download.",
                            onClick = { draftVm.setCheckMode(EditedEpubCheckMode.BUILTIN) },
                            testTag = "epub_check_builtin"
                        )
                        if (BuildConfig.EPUBCHECK) {
                            EpubCheckOption(
                                selected = draft.checkMode == EditedEpubCheckMode.OFFICIAL,
                                title = "Official EPUBCheck",
                                body = if (epubCheckReady) {
                                    "Downloaded and ready. The exact version is shown after a check runs."
                                } else {
                                    "Downloads the official validator (${EpubCheckRunner.downloadSizeLabel()}) once, then reuses it."
                                },
                                onClick = { draftVm.setCheckMode(EditedEpubCheckMode.OFFICIAL) },
                                testTag = "epub_check_official"
                            )
                        }
                    if (BuildConfig.EPUBCHECK && draft.checkMode == EditedEpubCheckMode.OFFICIAL) {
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
                            if (draft.epubCheckDownloading) {
                                LinearProgressIndicator(
                                    progress = { draft.downloadProgress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    text = "Downloading… ${(draft.downloadProgress * 100).toInt()}%",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        draftVm.startOfficialDownload(context) { ok ->
                                            epubCheckReady = ok
                                        }
                                    },
                                    modifier = Modifier.testTag("epub_check_download")
                                ) {
                                    Text("Download (${EpubCheckRunner.downloadSizeLabel()})")
                                }
                            }
                            if (draft.downloadFailed) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = draft.downloadErrorMessage ?: "Download failed. Check your connection.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("epub_check_download_failed")
                                )
                                TextButton(
                                    onClick = { draftVm.setCheckMode(EditedEpubCheckMode.BUILTIN) },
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
                    EpubCheckOption(
                        selected = draft.checkMode == EditedEpubCheckMode.SKIP,
                        title = "Skip the check",
                        body = "Export without checking. You can run a check next time.",
                        onClick = { draftVm.setCheckMode(EditedEpubCheckMode.SKIP) },
                        testTag = "epub_check_skip"
                    )
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = {
                            draftVm.resetReusableOptionsToDefaults()
                            scope.launch { app.preferencesRepository.resetEpubExportOptions() }
                        },
                        modifier = Modifier.testTag("epub_reset_defaults_button")
                    ) {
                        Text("Reset export options to defaults")
                    }
                    Spacer(Modifier.height(10.dp))
                    LexiPrimaryButton(
                        text = "Next: Export",
                        onClick = { draftVm.setStep(5) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .tourTarget(tourRegistry, "epub_step4_next")
                            .testTag("epub_step4_next")
                    )
                }

                else -> {
                    // Step 5 — complete review, export, validation, and result.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .tourTarget(tourRegistry, "epub_review_summary")
                    ) {
                    EpubSummaryRow("Source book", book.title)
                    EpubSummaryRow(
                        "Text replacements",
                        if (draft.applyRules && eligibleDisplayRuleCount > 0) {
                            "$eligibleDisplayRuleCount eligible display rules"
                        } else {
                            "None"
                        }
                    )
                    EpubMetadataDiffReview(diffs = metadataDiffs)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Cover",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(124.dp)
                        )
                        val customCoverFile = draft.customCoverTempPath
                            ?.let { File(it) }
                            ?.takeIf { draft.coverMode == EditedEpubCoverMode.CUSTOM && it.isFile }
                        val thumbModel: Any? = customCoverFile
                            ?: book.coverPath?.let { File(it).takeIf { f -> f.isFile } }
                        if (thumbModel != null) {
                            AsyncImage(
                                model = thumbModel,
                                contentDescription = "Selected cover preview",
                                modifier = Modifier
                                    .size(width = 28.dp, height = 40.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            text = if (draft.coverMode == EditedEpubCoverMode.CUSTOM) {
                                draft.customCoverName ?: "New custom image"
                            } else {
                                "The book's original cover"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    EpubSummaryRow(
                        "Check",
                        when (draft.checkMode) {
                            EditedEpubCheckMode.BUILTIN -> "Built-in structural check"
                            EditedEpubCheckMode.OFFICIAL -> if (epubCheckReady) {
                                "Official EPUBCheck"
                            } else {
                                "Official EPUBCheck (not downloaded — will be skipped)"
                            }
                            else -> "Skipped"
                        }
                    )
                    EpubSummaryRow(
                        "Output",
                        if (draft.destinationUriString != null) {
                            draft.destinationName.ifBlank { defaultSuggestedName }
                        } else {
                            "Choose save location (suggested: $defaultSuggestedName)"
                        }
                    )
                    }

                    if (draft.checkMode == EditedEpubCheckMode.OFFICIAL && !epubCheckReady && BuildConfig.EPUBCHECK) {
                        TextButton(
                            onClick = { draftVm.setStep(4) },
                            modifier = Modifier.testTag("epub_review_fix_check")
                        ) {
                            Text("Download official checker or choose built-in")
                        }
                    }

                    if (draft.destinationError != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = draft.destinationError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("epub_destination_error")
                        )
                    }

                    Spacer(Modifier.height(16.dp))

                    val bookState = if (isThisBookState) exportState else EditedBookExportUiState.Idle
                    when (bookState) {
                        is EditedBookExportUiState.Validating -> {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Checking… " + String.format(
                                    Locale.US,
                                    "%d:%02d",
                                    bookState.elapsedSeconds / 60,
                                    bookState.elapsedSeconds % 60
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("epub_checking")
                            )
                            Text(
                                text = "The copy has already been written. Cancelling stops the check only.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(8.dp))
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                OutlinedButton(
                                    onClick = onBack,
                                    modifier = Modifier.testTag("epub_validation_leave_running_button")
                                ) {
                                    Text("Leave export running")
                                }
                                TextButton(
                                    onClick = { coordinator.cancelValidation(bookState.taskId) },
                                    modifier = Modifier.testTag("epub_check_cancel")
                                ) {
                                    Text("Cancel")
                                }
                            }
                        }

                        is EditedBookExportUiState.Writing -> {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = if (bookState.total > 0) {
                                    "Exporting ${bookState.processed} of ${bookState.total} entries…"
                                } else {
                                    "Exporting…"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("epub_exporting")
                            )
                            Text(
                                text = "You can leave this screen while the copy writes; LexiVoice keeps going in the background.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = onBack,
                                modifier = Modifier.testTag("epub_leave_running_button")
                            ) {
                                Text("Leave export running")
                            }
                        }

                        is EditedBookExportUiState.Completed -> {
                            EpubCompletedCard(
                                state = bookState,
                                onRunBuiltInCheck = {
                                    val appContext = context.applicationContext
                                    coordinator.runBuiltInCheckOnSavedCopy(bookState.taskId) { target ->
                                        EpubValidator.validate(appContext, Uri.parse(target))
                                    }
                                },
                                onKeepUnchecked = { coordinator.keepUnchecked(bookState.taskId) },
                                onExportAgain = {
                                    coordinator.acknowledgeResult(bookState.taskId)
                                    draftVm.setDestinationError(null)
                                },
                                onDone = {
                                    coordinator.acknowledgeResult(bookState.taskId)
                                    onBack()
                                },
                                onBackToDetails = {
                                    coordinator.acknowledgeResult(bookState.taskId)
                                    draftVm.setStep(3)
                                }
                            )
                        }

                        is EditedBookExportUiState.CancelledValidation -> {
                            EpubCancelledValidationCard(
                                state = bookState,
                                onRunBuiltInCheck = {
                                    val appContext = context.applicationContext
                                    coordinator.runBuiltInCheckOnSavedCopy(bookState.taskId) { target ->
                                        EpubValidator.validate(appContext, Uri.parse(target))
                                    }
                                },
                                onKeepUnchecked = { coordinator.keepUnchecked(bookState.taskId) },
                                onExportAgain = {
                                    coordinator.acknowledgeResult(bookState.taskId)
                                    draftVm.setDestinationError(null)
                                },
                                onDone = {
                                    coordinator.acknowledgeResult(bookState.taskId)
                                    onBack()
                                },
                                onBackToDetails = {
                                    coordinator.acknowledgeResult(bookState.taskId)
                                    draftVm.setStep(3)
                                }
                            )
                        }

                        is EditedBookExportUiState.Failed -> {
                            EpubFailedCard(
                                state = bookState,
                                onRetryWithoutCheck = {
                                    draftVm.setCheckMode(EditedEpubCheckMode.SKIP)
                                    draftVm.setDestinationError(null)
                                    coordinator.acknowledgeResult(bookState.taskId)
                                    createDocument.launch(defaultSuggestedName)
                                },
                                onReviewAndRetry = {
                                    draftVm.setDestinationError(null)
                                    coordinator.acknowledgeResult(bookState.taskId)
                                    createDocument.launch(defaultSuggestedName)
                                },
                                onDone = {
                                    coordinator.acknowledgeResult(bookState.taskId)
                                    onBack()
                                },
                                onBackToDetails = {
                                    coordinator.acknowledgeResult(bookState.taskId)
                                    draftVm.setStep(3)
                                }
                            )
                        }

                        EditedBookExportUiState.Idle -> {
                            LexiPrimaryButton(
                                text = if (isPreparingExport) "Preparing export…" else "Export edited book",
                                enabled = !isOtherBookActive && !isPreparingExport,
                                onClick = {
                                    draftVm.setDestinationError(null)
                                    createDocument.launch(defaultSuggestedName)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .tourTarget(tourRegistry, "epub_export_button")
                                    .testTag("epub_export_button")
                            )
                            Spacer(Modifier.height(8.dp))
                            LexiSecondaryButton(
                                text = "Back to details",
                                onClick = { draftVm.setStep(3) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
    }

    val tourStep = ExportEpubTourDriver.stepModel(tourPhase, currentTourSnapshot)
    FeatureTourSpotlightOverlay(
        tourId = FeatureTourId.EXPORT_EPUB,
        visible = tourActivation.isActive,
        step = tourStep,
        registry = tourRegistry,
        onNextStep = {
            tourPhase = ExportEpubTourDriver.nextPhase(tourPhase)
        },
        onBackStep = {
            val (prevPhase, targetStep) = ExportEpubTourDriver.backPhase(tourPhase)
            tourPhase = prevPhase
            if (targetStep != null) {
                draftVm.setStep(targetStep)
            }
        },
        onSkip = { tourActivation.completeAndDismiss() },
        onContinueWithSettings = { tourActivation.completeAndDismiss() },
        onStartOver = {
            draftVm.resetDraftForTourStartOver(
                bookTitle = book.title,
                bookAuthor = book.author,
                bookLanguage = book.language
            )
            tourPhase = ExportEpubTourPhase.SOURCE_BOOK
        }
    )

    if (showEditedTermsSheet) {
        com.example.ui.components.ReaderEditedTermsSheet(
            terms = bookEditedTerms,
            onSave = { edit ->
                scope.launch {
                    app.pronunciationRepository.saveEditedTermForBook(
                        bookId = book.id,
                        id = edit.id,
                        original = edit.original,
                        replacement = edit.replacement,
                        termScope = edit.scope,
                        matchCase = edit.matchCase,
                        sentenceIndex = edit.anchor?.sentenceIndex ?: 0,
                        startOffset = edit.anchor?.startOffset ?: 0,
                        endOffset = edit.anchor?.endOffset ?: 0,
                        chapterKey = edit.anchor?.chapterKey.orEmpty(),
                        occurrenceIndex = edit.anchor?.occurrenceIndex ?: 0,
                        enabled = edit.enabled,
                        wholeWordOnly = edit.wholeWordOnly
                    )
                }
            },
            onDelete = { id ->
                scope.launch { app.pronunciationRepository.deleteEditedTermForBook(book.id, id) }
            },
            onEnabled = { id, enabled ->
                scope.launch { app.pronunciationRepository.setEditedTermEnabledForBook(book.id, id, enabled) }
            },
            onExportCopy = { showEditedTermsSheet = false },
            onDismiss = { showEditedTermsSheet = false },
            showExportCopyAction = false,
            initialTab = 1
        )
    }
    }
}

private fun queryDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else {
                null
            }
        }
    }.getOrNull()
}
