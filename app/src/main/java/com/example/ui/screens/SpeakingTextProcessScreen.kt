package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.LexiVoiceApplication
import com.example.data.db.BookEntity
import com.example.data.db.LibrarySortOption
import com.example.data.db.PronunciationRuleEntity
import com.example.data.db.PronunciationScope
import com.example.data.repo.BackupSyncRepository
import com.example.tts.TtsPlaybackService
import kotlinx.coroutines.launch
import java.util.Locale

private enum class RuleFilterTab(val label: String) {
    ALL("All"),
    GLOBAL("Global"),
    BOOK("Book")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeakingTextProcessScreen(
    initialBookId: Long = -1L,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val app = context.applicationContext as LexiVoiceApplication
    val repo = app.pronunciationRepository
    val backupRepo = app.backupSyncRepository
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                backupRepo.exportToUriChecked(uri).fold(
                    onSuccess = {
                        snackbarHostState.showSnackbar("Exported rules & highlights backup (.json)")
                    },
                    onFailure = { err ->
                        snackbarHostState.showSnackbar(err.message ?: "Failed to export backup file")
                    }
                )
            }
        }
    }
    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                backupRepo.importFromUri(uri).fold(
                    onSuccess = { summary ->
                        snackbarHostState.showSnackbar(
                            "Imported ${summary.addedRules} rule(s), ${summary.addedBookmarks} bookmark/highlight(s)"
                        )
                    },
                    onFailure = { err ->
                        snackbarHostState.showSnackbar("Import failed: ${err.message ?: "Invalid backup"}")
                    }
                )
            }
        }
    }

    val allRules by repo.observeAllRules().collectAsStateWithLifecycle(emptyList())
    val allBooks by app.libraryRepository.observeLibraryBooks("", null, LibrarySortOption.TITLE)
        .collectAsStateWithLifecycle(emptyList())

    var selectedBookId by remember(initialBookId) {
        mutableStateOf(initialBookId.takeIf { it > 0L })
    }
    var activeTabIdx by remember(initialBookId) {
        mutableIntStateOf(if (initialBookId > 0L) RuleFilterTab.ALL.ordinal else RuleFilterTab.ALL.ordinal)
    }
    var bookDropdownExpanded by remember { mutableStateOf(false) }

    var editingRule by remember { mutableStateOf<PronunciationRuleEntity?>(null) }
    var showEditorDialog by remember { mutableStateOf(false) }
    var legacyDisplayMode by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val separateRules=remember(allRules,legacyDisplayMode){
        allRules.filter{it.kind!="TERM" && it.applyToReaderText==legacyDisplayMode}
    }
    val legacyCount=remember(allRules){allRules.count{it.kind!="TERM"&&it.applyToReaderText}}

    val selectedBook = remember(allBooks, selectedBookId) {
        allBooks.firstOrNull { it.id == selectedBookId }
    }
    val bookTitleMap = remember(allBooks) {
        allBooks.associate { it.id to it.title }
    }

    val activeTab = RuleFilterTab.entries[activeTabIdx]
    val filteredRules = remember(separateRules, activeTab, selectedBookId,query) {
        val visibleRules=separateRules.filter{query.isBlank()||it.findText.contains(query,true)||it.replaceWith.contains(query,true)}
        when (activeTab) {
            RuleFilterTab.ALL -> {
                if (selectedBookId != null) {
                    visibleRules.filter { it.scope == PronunciationScope.GLOBAL || it.bookId == selectedBookId }
                } else {
                    visibleRules
                }
            }
            RuleFilterTab.GLOBAL -> visibleRules.filter { it.scope == PronunciationScope.GLOBAL }
            RuleFilterTab.BOOK -> {
                if (selectedBookId != null) {
                    visibleRules.filter { it.scope == PronunciationScope.BOOK && it.bookId == selectedBookId }
                } else {
                    visibleRules.filter { it.scope == PronunciationScope.BOOK }
                }
            }
        }
    }

    // 8.15 duplicate detection.
    //
    // Two enabled rules duplicate each other when they share the text, their scopes
    // overlap (two globals, or a global and a book rule for the same book) and they act
    // the same way — both spoken, or both shown. A spoken-only and a shown-only rule for
    // one word are complementary, not redundant.
    //
    // Computed over *all* rules, not the filtered list: a global and a book rule with the
    // same word must not stop being duplicates just because the view is narrowed. The
    // value says whether the twin is on screen, so the note can word it honestly.
    // Display only: nothing is merged or deleted automatically.
    val duplicateTwinVisible: Map<Long, Boolean> = remember(separateRules, filteredRules) {
        val enabled = separateRules.filter { it.isEnabled }
        val visibleIds = filteredRules.map { it.id }.toSet()
        val result = mutableMapOf<Long, Boolean>()
        for (rule in enabled) {
            val key = rule.findText.trim().lowercase(Locale.ROOT)
            if (key.isBlank()) continue
            val twins = enabled.filter { other ->
                other.id != rule.id &&
                    other.findText.trim().lowercase(Locale.ROOT) == key &&
                    (
                        other.scope == PronunciationScope.GLOBAL ||
                            rule.scope == PronunciationScope.GLOBAL ||
                            other.bookId == rule.bookId
                        ) &&
                    (
                        (other.applyToAudio && rule.applyToAudio) ||
                            (other.applyToReaderText && rule.applyToReaderText)
                        )
            }
            if (twins.isNotEmpty()) {
                result[rule.id] = twins.any { it.id in visibleIds }
            }
        }
        result
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                modifier = Modifier.statusBarsPadding(),
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("pronunciation_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text(if(legacyDisplayMode)"Previous display rules"else"Pronunciation rules", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = selectedBook?.title?.let { "Book: $it" } ?: if(legacyDisplayMode)"Existing text changes only"else"Change speech, not book text",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            if(!legacyDisplayMode) FloatingActionButton(
                onClick = {
                    editingRule = null
                    showEditorDialog = true
                },
                modifier = Modifier
                    .navigationBarsPadding()
                    .testTag("add_pronunciation_rule_fab")
            ) {
                Icon(Icons.Default.Add, contentDescription = "Add rule")
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            TabRow(selectedTabIndex = activeTabIdx) {
                RuleFilterTab.entries.forEachIndexed { idx, tab ->
                    Tab(
                        selected = activeTabIdx == idx,
                        onClick = { activeTabIdx = idx },
                        text = { Text(tab.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.testTag("pronunciation_tab_${tab.name.lowercase()}")
                    )
                }
            }

            if(legacyCount>0 || legacyDisplayMode) Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Text(if(legacyDisplayMode)"Existing rules may affect both displayed text and speech."else"Pronunciation changes speech only.",
                    modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                TextButton(onClick={legacyDisplayMode=!legacyDisplayMode;query=""}) {
                    Text(if(legacyDisplayMode)"Pronunciation"else"Previous display rules ($legacyCount)")
                }
            }
            if (allBooks.isNotEmpty() && activeTab != RuleFilterTab.GLOBAL) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    ExposedDropdownMenuBox(
                        expanded = bookDropdownExpanded,
                        onExpandedChange = { bookDropdownExpanded = !bookDropdownExpanded }
                    ) {
                        OutlinedTextField(
                            value = selectedBook?.title ?: "All books",
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Filter by book") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = bookDropdownExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                        )
                        ExposedDropdownMenu(
                            expanded = bookDropdownExpanded,
                            onDismissRequest = { bookDropdownExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("All Books") },
                                onClick = {
                                    selectedBookId = null
                                    bookDropdownExpanded = false
                                }
                            )
                            allBooks.forEach { b ->
                                DropdownMenuItem(
                                    text = { Text(b.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    onClick = {
                                        selectedBookId = b.id
                                        bookDropdownExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(
                    text = if(legacyDisplayMode) "Existing display rules are kept unchanged. Use Edit book text in the reader for new visual edits." else "Pronunciation affects live TTS and new audio exports. Book rules run before global rules.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { exportBackupLauncher.launch(BackupSyncRepository.AUTO_MIRROR_FILENAME) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("rules_export_backup_button")
                ) {
                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Export JSON", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = { importBackupLauncher.launch(arrayOf("application/json", "*/*")) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("rules_import_backup_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import JSON", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            OutlinedTextField(value=query,onValueChange={query=it},singleLine=true,label={Text("Search rules")},
                modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=4.dp))
            if (filteredRules.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(56.dp)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = if(query.isNotBlank())"No matching rules"else"No rules yet",
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if(legacyDisplayMode)"No previous display rules in this view." else "Add a word or phrase and how you want it spoken.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(14.dp))
                        if(!legacyDisplayMode) Button(
                            onClick = {
                                editingRule = null
                                showEditorDialog = true
                            }
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Add a rule")
                        }
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(filteredRules, key = { it.id }) { rule ->
                        PronunciationRuleCard(
                            rule = rule,
                            bookTitle = rule.bookId?.let { bookTitleMap[it] },
                            duplicateTwinVisible = duplicateTwinVisible[rule.id],
                            legacyDisplayMode=legacyDisplayMode,
                            onEdit = {
                                editingRule = rule
                                showEditorDialog = true
                            },
                            onToggleEnabled = { enabled ->
                                scope.launch { if(!legacyDisplayMode && enabled && !rule.applyToAudio)repo.saveRuleFrom(rule.copy(isEnabled=true,applyToAudio=true)) else repo.setRuleEnabled(rule.id, enabled) }
                            },
                            onToggleSpoken = { spoken ->
                                scope.launch { repo.saveRuleFrom(rule.copy(applyToAudio = spoken)) }
                            },
                            onToggleShown = { shown ->
                                scope.launch { repo.saveRuleFrom(rule.copy(applyToReaderText = shown)) }
                            },
                            onTestSpeak = {
                                val targetText = rule.replaceWith.ifBlank { rule.findText }
                                TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_TEST_SPEAK) {
                                    putExtra(TtsPlaybackService.EXTRA_TEXT, targetText)
                                }
                            },
                            onDelete = {
                                scope.launch { repo.deleteRule(rule.id) }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showEditorDialog) {
        PronunciationRuleEditorDialog(
            existingRule = editingRule,
            legacyDisplayMode=legacyDisplayMode,
            defaultFindText = "",
            defaultBookId = selectedBookId,
            availableBooks = allBooks,
            onDismiss = { showEditorDialog = false },
            onSave = { findText, replaceWith, ruleScope, ruleBookId, matchCase, wholeWord, applyToAudio, applyToReaderText ->
                scope.launch {
                    repo.saveRule(
                        id = editingRule?.id ?: 0L,
                        findText = findText,
                        replaceWith = replaceWith,
                        scope = ruleScope,
                        bookId = ruleBookId,
                        matchCase = matchCase,
                        wholeWordOnly = wholeWord,
                        isEnabled = editingRule?.isEnabled ?: true,
                        applyToAudio = applyToAudio,
                        applyToReaderText = applyToReaderText
                    )
                    showEditorDialog = false
                }
            }
        )
    }
}

/**
 * "Spoken" and "Shown" for one rule (8.15). Two compact switches rather than chips:
 * a rule's two jobs are the thing the row exists to show, and today they were read-only.
 */
@Composable
private fun RuleFlagSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PronunciationRuleCard(
    rule: PronunciationRuleEntity,
    bookTitle: String?,
    duplicateTwinVisible: Boolean?,
    legacyDisplayMode:Boolean,
    onEdit: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleSpoken: (Boolean) -> Unit,
    onToggleShown: (Boolean) -> Unit,
    onTestSpeak: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        onClick = onEdit,
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pronunciation_rule_card_${rule.id}")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = rule.findText,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = "speaks as",
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = rule.replaceWith,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if(legacyDisplayMode) {
                            RuleFlagSwitch("Spoken",rule.applyToAudio,onToggleSpoken,"rule_spoken_switch_${rule.id}")
                            RuleFlagSwitch("Shown",rule.applyToReaderText,onToggleShown,"rule_shown_switch_${rule.id}")
                        } else Text(if(rule.applyToAudio)"Speech only"else"Legacy rule · not spoken",
                            style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (duplicateTwinVisible != null) {
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (duplicateTwinVisible) {
                                    "This looks like a duplicate"
                                } else {
                                    "Duplicates a rule outside this view"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = onDelete,
                                modifier = Modifier.testTag("rule_remove_duplicate_${rule.id}")
                            ) {
                                Text("Remove this copy", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Surface(
                            color = if (rule.scope == PronunciationScope.BOOK) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                            ) {
                                Icon(
                                    imageVector = if (rule.scope == PronunciationScope.BOOK) Icons.Default.Book else Icons.Default.Public,
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = if (rule.scope == PronunciationScope.BOOK) {
                                        bookTitle ?: "Book #${rule.bookId ?: 0}"
                                    } else {
                                        "Global"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (rule.matchCase) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = "Match Case",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                        }
                        if (rule.wholeWordOnly) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = "Whole Word",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }

                // Three trailing controls in a row cost ~144 dp of a 360 dp screen and
                // squeezed the text at fontScale 1.3. The switch stays out here; the two
                // icons sit under it at 32 dp, so the row keeps every action and gives the
                // word pair the width instead.
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Switch(
                        checked = rule.isEnabled && (legacyDisplayMode || rule.applyToAudio),
                        onCheckedChange = onToggleEnabled
                    )
                    Row {
                        IconButton(
                            onClick = onTestSpeak,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = "Test Pronunciation",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = onDelete,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "Delete Rule",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PronunciationRuleEditorDialog(
    existingRule: PronunciationRuleEntity? = null,
    legacyDisplayMode:Boolean=false,
    defaultFindText: String = "",
    defaultBookId: Long? = null,
    availableBooks: List<BookEntity> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (
        findText: String,
        replaceWith: String,
        scope: PronunciationScope,
        bookId: Long?,
        matchCase: Boolean,
        wholeWordOnly: Boolean,
        applyToAudio: Boolean,
        applyToReaderText: Boolean
    ) -> Unit
) {
    val context = LocalContext.current
    var findText by remember(existingRule, defaultFindText) {
        mutableStateOf(existingRule?.findText ?: defaultFindText)
    }
    var replaceWith by remember(existingRule) {
        mutableStateOf(existingRule?.replaceWith ?: "")
    }
    var scopeChoice by remember(existingRule, defaultBookId) {
        mutableStateOf(
            existingRule?.scope
                ?: if (defaultBookId != null && defaultBookId > 0L) PronunciationScope.BOOK else PronunciationScope.GLOBAL
        )
    }
    var targetBookId by remember(existingRule, defaultBookId, availableBooks) {
        mutableStateOf(
            existingRule?.bookId
                ?: defaultBookId?.takeIf { it > 0L }
                ?: availableBooks.firstOrNull()?.id
        )
    }
    var matchCase by remember(existingRule) { mutableStateOf(existingRule?.matchCase ?: false) }
    var wholeWordOnly by remember(existingRule) { mutableStateOf(existingRule?.wholeWordOnly ?: true) }
    var applyToAudio by remember(existingRule) { mutableStateOf(if(legacyDisplayMode)existingRule?.applyToAudio ?: true else true) }
    var applyToReaderText by remember(existingRule) { mutableStateOf(legacyDisplayMode && existingRule?.applyToReaderText==true) }
    var bookMenuExpanded by remember { mutableStateOf(false) }

    val selectedBookTitle = remember(targetBookId, availableBooks) {
        availableBooks.firstOrNull { it.id == targetBookId }?.title
            ?: if (targetBookId != null) "Current Book (#$targetBookId)" else "Select Book"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if(legacyDisplayMode)"Edit previous display rule"else if(existingRule==null)"Add pronunciation"else"Edit pronunciation")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = findText,
                    onValueChange = { findText = it },
                    label = { Text("Original word or phrase") },
                    placeholder = { Text("e.g., martial arts or character name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pronunciation_find_input")
                )

                OutlinedTextField(
                    value = replaceWith,
                    onValueChange = { replaceWith = it },
                    label = { Text(if(legacyDisplayMode)"Replacement"else"Speak as") },
                    placeholder = { Text("e.g., maartial arts") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pronunciation_replace_input")
                )

                OutlinedButton(
                    onClick = {
                        val textToSpeak = replaceWith.trim().ifBlank { findText.trim() }
                        if (textToSpeak.isNotBlank()) {
                            TtsPlaybackService.sendAction(context, TtsPlaybackService.ACTION_TEST_SPEAK) {
                                putExtra(TtsPlaybackService.EXTRA_TEXT, textToSpeak)
                            }
                        }
                    },
                    enabled = findText.isNotBlank() || replaceWith.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pronunciation_test_button")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Test Pronunciation")
                }

                HorizontalDivider()

                if(legacyDisplayMode) {
                Text("What it changes", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Spoken", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Changes the voice and the MP3 export",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = applyToAudio,
                        onCheckedChange = { applyToAudio = it },
                        modifier = Modifier.testTag("pronunciation_apply_audio_switch")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Shown", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Changes the text in the reader and in an exported edited book",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = applyToReaderText,
                        onCheckedChange = { applyToReaderText = it },
                        modifier = Modifier.testTag("pronunciation_apply_reader_switch")
                    )
                }
                HorizontalDivider()

                } else Text("Changes speech only; the book text stays unchanged.",
                    style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider()
                Text("Apply to", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = scopeChoice == PronunciationScope.GLOBAL,
                        onClick = { scopeChoice = PronunciationScope.GLOBAL },
                        label = { Text("All books") },
                        modifier = Modifier.testTag("scope_global_chip")
                    )
                    FilterChip(
                        selected = scopeChoice == PronunciationScope.BOOK,
                        onClick = { scopeChoice = PronunciationScope.BOOK },
                        enabled = (targetBookId != null && targetBookId!! > 0L) || availableBooks.isNotEmpty(),
                        label = { Text("This book") },
                        modifier = Modifier.testTag("scope_book_chip")
                    )
                }

                if (scopeChoice == PronunciationScope.BOOK && availableBooks.isNotEmpty()) {
                    ExposedDropdownMenuBox(
                        expanded = bookMenuExpanded,
                        onExpandedChange = { bookMenuExpanded = !bookMenuExpanded }
                    ) {
                        OutlinedTextField(
                            value = selectedBookTitle,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Target Book") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = bookMenuExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                        )
                        ExposedDropdownMenu(
                            expanded = bookMenuExpanded,
                            onDismissRequest = { bookMenuExpanded = false }
                        ) {
                            availableBooks.forEach { b ->
                                DropdownMenuItem(
                                    text = { Text(b.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    onClick = {
                                        targetBookId = b.id
                                        bookMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Match Case", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = matchCase,
                        onCheckedChange = { matchCase = it },
                        modifier = Modifier.testTag("pronunciation_match_case_switch")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Whole Word Only", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = wholeWordOnly,
                        onCheckedChange = { wholeWordOnly = it },
                        modifier = Modifier.testTag("pronunciation_whole_word_switch")
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val bookIdToSave = if (scopeChoice == PronunciationScope.BOOK) targetBookId else null
                    onSave(
                        findText.trim(),
                        replaceWith.trim(),
                        scopeChoice,
                        bookIdToSave,
                        matchCase,
                        wholeWordOnly,
                        applyToAudio,
                        applyToReaderText
                    )
                },
                enabled = findText.isNotBlank() &&
                    (applyToAudio || applyToReaderText) &&
                    (scopeChoice == PronunciationScope.GLOBAL || (targetBookId ?: -1L) > 0L),
                modifier = Modifier.testTag("save_pronunciation_rule_button")
            ) {
                Text("Save Rule")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
