package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.example.data.db.PronunciationRuleEntity
import com.example.epub.ReaderParagraphEditAnchor
import com.example.epub.ReaderParagraphEdits
import kotlinx.coroutines.launch

/** Captured at the moment the user taps Edit, not reconstructed after the selection disappears. */
data class ReaderTermSelection(
    val chapterKey: String,
    val sentenceIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
    val occurrenceIndex: Int,
    val originalParagraph:String?=null,
    val existingRuleId:Long?=null
) {
    val valid: Boolean get() = chapterKey.isNotBlank() && sentenceIndex >= 0 && startOffset >= 0 && endOffset > startOffset &&
        (originalParagraph==null || ReaderParagraphEdits.validRange(originalParagraph,startOffset,endOffset))
    val locationScope:String get()=if(originalParagraph!=null)ReaderParagraphEdits.RANGE_SCOPE else "WORD"
}

data class ReaderParagraphSelection(val anchor: ReaderParagraphEditAnchor,val sentenceIndex:Int,
    val sentenceIndices:Set<Int> = setOf(sentenceIndex),val legacyChapterKey:String=anchor.chapterKey)

data class ReaderEditDraft(
    val id: Long = 0L,
    val original: String,
    val replacement: String,
    val scope: String,
    val matchCase: Boolean,
    val anchor: ReaderTermSelection? = null,
    val enabled: Boolean = true,
    val wholeWordOnly: Boolean = true
)

/** One book's non-destructive visual edits. Pronunciation remains in its own existing screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderEditedTermsSheet(
    terms: List<PronunciationRuleEntity>,
    prefillText: String = "",
    selection: ReaderTermSelection? = null,
    paragraphSelection: ReaderParagraphSelection? = null,
    onSave: (ReaderEditDraft) -> Unit,
    onDelete: (Long) -> Unit,
    onEnabled: (Long, Boolean) -> Unit,
    onExportCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<PronunciationRuleEntity?>(null) }
    val paragraphs = remember(terms) { terms.filter(ReaderParagraphEdits::isParagraphRule) }
    val localEdits = remember(terms) { terms.filter { it.termScope != "BOOK" } }
    val bookEdits = remember(terms) { terms.filter { it.termScope == "BOOK" } }
    val entries = remember(selectedTab, localEdits,bookEdits,query) {
        (if(selectedTab == 0) localEdits else bookEdits).filter {
            query.isBlank() || it.findText.contains(query,true) || it.replaceWith.contains(query,true) ||
                it.chapterKey.contains(query,true)
        }
    }
    fun ruleDraft(rule: PronunciationRuleEntity) = ReaderEditDraft(rule.id,ReaderParagraphEdits.labelText(rule),rule.replaceWith,
        rule.termScope,rule.matchCase,ReaderTermSelection(rule.chapterKey,rule.sentenceIndex,rule.startOffset,
            rule.endOffset,rule.occurrenceIndex,rule.findText.takeIf{ReaderParagraphEdits.isRangeRule(rule)}),rule.isEnabled,rule.wholeWordOnly)
    val selectedRanges=paragraphSelection?.let { p -> localEdits.filter { ReaderParagraphEdits.isRangeRule(it) &&
        it.chapterKey==p.anchor.chapterKey && it.occurrenceIndex==p.anchor.ordinal && it.isEnabled } }.orEmpty()
    val selectedParagraphRules = paragraphSelection?.let { selection ->
        paragraphs.filter { it.chapterKey == selection.anchor.chapterKey && it.occurrenceIndex == selection.anchor.ordinal }
    }.orEmpty()

    val legacyInParagraph=paragraphSelection?.let{p->localEdits.any{it.termScope=="WORD"&&it.isEnabled&&it.chapterKey==p.legacyChapterKey&&it.sentenceIndex in p.sentenceIndices}}?:false
    val paragraphDraft=paragraphSelection?.takeIf { selectedParagraphRules.size<=1 && selectedRanges.isEmpty() && !legacyInParagraph }?.let { p ->
        selectedParagraphRules.singleOrNull()?.let(::ruleDraft) ?: ReaderEditDraft(
            original=p.anchor.original,replacement=p.anchor.original,scope=ReaderParagraphEdits.SCOPE,matchCase=true,
            anchor=ReaderTermSelection(p.anchor.chapterKey,p.sentenceIndex,0,p.anchor.original.length,p.anchor.ordinal))
    }
    val exact=selection?.let { sel -> localEdits.firstOrNull{it.id==sel.existingRuleId} ?: localEdits.firstOrNull{it.termScope==sel.locationScope&&
        it.chapterKey==sel.chapterKey&&it.occurrenceIndex==sel.occurrenceIndex&&it.startOffset==sel.startOffset&&
        it.endOffset==sel.endOffset&&(sel.originalParagraph!=null||it.sentenceIndex==sel.sentenceIndex)} }
    val overlapping=selection?.let{sel -> sel.originalParagraph!=null && selectedRanges.any {
        it.id!=exact?.id && it.startOffset<sel.endOffset&&sel.startOffset<it.endOffset
    }} ?:false
    val selectionDraft=when{
        exact!=null -> ruleDraft(exact)
        selectedParagraphRules.isNotEmpty() -> paragraphDraft
        selection?.valid==true && !overlapping -> ReaderEditDraft(
            original=selection.originalParagraph?.substring(selection.startOffset,selection.endOffset) ?: prefillText,
            replacement=prefillText,scope=selection.locationScope,matchCase=false,anchor=selection)
        else -> paragraphDraft
    }
    var editing by remember(prefillText,selection,paragraphSelection) {
        mutableStateOf(if(prefillText.isNotBlank())selectionDraft else null)
    }
    // Selection opens the same editor directly. The library of edits is for
    // the Manage action; it does not flash behind the edit dialog.
    if(prefillText.isBlank() || editing==null) ModalBottomSheet(onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.90f).padding(horizontal = 16.dp)) {
            Text("Edit book text", style = MaterialTheme.typography.headlineSmall)
            Text("For this book only. Reader and EPUB export use these edits; original files, TTS and cast remain unchanged.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 6.dp))
            LexiChoiceTabs(
                labels = listOf("Selected text (${localEdits.size})", "This book (${bookEdits.size})"),
                selectedIndex = selectedTab,
                onSelect = { selectedTab = it },
                modifier = Modifier.padding(vertical = 8.dp)
            )
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Column {
                        if (prefillText.isNotBlank()) {
                            if(selectionDraft!=null) Button(onClick={selectedTab=0;editing=selectionDraft},
                                shape = MaterialTheme.shapes.small,
                                modifier=Modifier.fillMaxWidth().padding(top=8.dp).testTag("edited_terms_selected")) {
                                Text("Edit selected text")
                            } else {
                                Text(if(overlapping)"This selection overlaps an existing edit. Edit that entry below instead."
                                    else "This selection cannot be safely anchored. Select text within a supported paragraph or edit an existing entry.",
                                    style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                TextButton(onClick={selectedTab=1;editing=ReaderEditDraft(original=prefillText,replacement=prefillText,scope="BOOK",matchCase=false)}) {
                                    Text("Create book-wide replacement instead")
                                }
                            }
                        } else if(selectedTab==0) {
                            Text("Select a word, phrase or passage in the reader and tap Edit. Expand to the paragraph when needed.",
                                style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(vertical=10.dp))
                        } else {
                            TextButton(onClick={editing=ReaderEditDraft(original="",replacement="",scope="BOOK",matchCase=false)},
                                modifier=Modifier.testTag("edited_terms_add")) { Text("Add book-wide replacement") }
                        }
                        OutlinedTextField(value=query,onValueChange={query=it},singleLine=true,label={Text("Find an edit")},
                            modifier=Modifier.fillMaxWidth().padding(vertical=6.dp))
                    }
                }
                if (entries.isEmpty()) {
                    item {
                        Text(if(query.isNotBlank())"No matching edits." else if(selectedTab==0)"No location-specific edits yet." else "No book-wide edits yet.",
                            style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier=Modifier.padding(vertical=16.dp))
                    }
                }
                items(entries,key={it.id}) { rule ->
                    val conflict=!rule.isEnabled && ReaderParagraphEdits.isLocationRule(rule) && localEdits.any { other ->
                        other.id!=rule.id&&other.isEnabled&&ReaderParagraphEdits.isLocationRule(other)&&
                            other.chapterKey==rule.chapterKey&&other.occurrenceIndex==rule.occurrenceIndex&&
                            (ReaderParagraphEdits.isParagraphRule(other)||ReaderParagraphEdits.isParagraphRule(rule)||
                                other.startOffset<rule.endOffset&&rule.startOffset<other.endOffset)
                    }
                    val colors = MaterialTheme.colorScheme
                    val foreground = if (rule.isEnabled) colors.onPrimaryContainer else colors.onSurface
                    val supporting = if (rule.isEnabled) colors.onPrimaryContainer else colors.onSurfaceVariant
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.small,
                        color = if (rule.isEnabled) colors.primaryContainer else colors.surface,
                        contentColor = foreground,
                        border = BorderStroke(
                            if (rule.isEnabled) 2.dp else 1.dp,
                            if (rule.isEnabled) colors.primary else colors.outlineVariant
                        )
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        ReaderParagraphEdits.labelText(rule),
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "→ " + rule.replaceWith.ifEmpty { "(empty)" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 3, overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    LexiSelectionSwitch(
                                        checked = rule.isEnabled,
                                        enabled = !conflict,
                                        onCheckedChange = { onEnabled(rule.id, it) },
                                        modifier = Modifier.semantics { contentDescription = "Enable text edit" }
                                    )
                                    Text(
                                        if (rule.isEnabled) "Enabled" else "Disabled",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = supporting
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                when (rule.termScope) {
                                    "WORD", ReaderParagraphEdits.RANGE_SCOPE -> "Selected text · ${rule.chapterKey.substringAfterLast('/')}"
                                    ReaderParagraphEdits.SCOPE -> "Selected text · Paragraph ${rule.occurrenceIndex+1} · ${rule.chapterKey.substringAfterLast('/')}"
                                    else -> "This book"
                                }, style = MaterialTheme.typography.labelSmall, color = supporting
                            )
                            if (conflict) Text("Disable the overlapping edit first.",
                                style = MaterialTheme.typography.labelSmall, color = colors.error)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { editing = ruleDraft(rule) }) { Text("Edit") }
                                TextButton(onClick = { deleting = rule }) { Text("Delete", color = colors.error) }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Button(onClick=onExportCopy,shape=MaterialTheme.shapes.small,modifier=Modifier.fillMaxWidth().padding(vertical=8.dp).testTag("reader_edit_export_copy")){
                Text("Export edited EPUB copy")
            }
            Spacer(Modifier.height(8.dp))
        }
    }
    editing?.let { draft ->
        ReaderEditDialog(draft,onDismiss={editing=null;if(prefillText.isNotBlank())onDismiss()},
            onSave={onSave(it);selectedTab=if(it.scope=="BOOK")1 else 0;editing=null;if(prefillText.isNotBlank())onDismiss()},
            onExpand=if(draft.id==0L && draft.scope!=ReaderParagraphEdits.SCOPE && paragraphDraft!=null) {
                { editing=paragraphDraft }
            }else null,
            onNarrow=if(draft.id==0L && draft.scope==ReaderParagraphEdits.SCOPE &&
                selectionDraft!=null&&selectionDraft.scope!=ReaderParagraphEdits.SCOPE){ {editing=selectionDraft} }else null)
    }
    deleting?.let { rule ->
        AlertDialog(onDismissRequest={deleting=null},title={Text("Remove this edit?")},
            text={Text("Other applicable edits will still work. The original EPUB is unchanged.")},
            confirmButton={TextButton(onClick={onDelete(rule.id);deleting=null}){Text("Remove")}},
            dismissButton={TextButton(onClick={deleting=null}){Text("Cancel")}})
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReaderEditDialog(draft: ReaderEditDraft,onDismiss:()->Unit,onSave:(ReaderEditDraft)->Unit,
    onExpand:(()->Unit)?=null,onNarrow:(()->Unit)?=null) {
    val paragraph=draft.scope==ReaderParagraphEdits.SCOPE
    val clipboard=LocalClipboardManager.current
    var original by remember(draft) { mutableStateOf(draft.original) }
    var replacement by remember(draft) { mutableStateOf(draft.replacement) }
    var scope by remember(draft) { mutableStateOf(draft.scope) }
    var matchCase by remember(draft) { mutableStateOf(draft.matchCase) }
    var wholeWordOnly by remember(draft) { mutableStateOf(draft.wholeWordOnly) }
    var pasteError by remember(draft){mutableStateOf(false)}
    val canSave=original.isNotBlank() && replacement.length<=ReaderParagraphEdits.MAX_LENGTH && (!paragraph || replacement.isNotBlank()) &&
        (scope=="BOOK" || draft.anchor?.valid==true || draft.id>0L&&scope=="WORD")
    AlertDialog(onDismissRequest=onDismiss,
        title={Text("Edit book text")},
        text={
            Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if(!paragraph){
                    Text("Apply to",style=MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp), verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        LexiChoiceChip(selected=scope!="BOOK",enabled=draft.anchor?.valid==true && (draft.id==0L || draft.scope!="BOOK"),
                            onClick={scope=draft.anchor?.locationScope ?: "WORD";original=draft.original},label="Selected text",
                            modifier=Modifier.testTag("edited_term_scope_word"))
                        LexiChoiceChip(selected=scope=="BOOK",enabled=draft.id==0L || draft.scope=="BOOK",onClick={scope="BOOK"},label="This book",
                            modifier=Modifier.testTag("edited_term_scope_book"))
                    }
                }else Text("Selected text · whole paragraph",style=MaterialTheme.typography.labelLarge)
                if(onExpand!=null && scope!="BOOK")TextButton(onClick=onExpand,modifier=Modifier.testTag("edited_paragraph_selected")){Text("Expand to whole paragraph")}
                if(onNarrow!=null)TextButton(onClick=onNarrow){Text("Use original selection")}
                if(paragraph || scope!="BOOK")Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                    Text("Original (untouched)",style=MaterialTheme.typography.labelMedium)
                    TextButton(onClick={clipboard.setText(AnnotatedString(original))}){Text("Copy original")}
                }
                OutlinedTextField(value=original,onValueChange={original=it},readOnly=paragraph || scope!="BOOK",
                    label={Text("Original text")},modifier=Modifier.fillMaxWidth().testTag("edited_term_original"),maxLines=5)
                if(paragraph || scope!="BOOK")Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text("Modified text",Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
                    TextButton(onClick={
                        clipboard.getText()?.text?.let { text ->
                            pasteError=text.length>ReaderParagraphEdits.MAX_LENGTH
                            if(!pasteError)replacement=text
                        }
                    }){Text("Paste")}
                    TextButton(onClick={replacement=original;pasteError=false}){Text("Reset")}
                }
                OutlinedTextField(value=replacement,onValueChange={
                    pasteError=it.length>ReaderParagraphEdits.MAX_LENGTH
                    if(!pasteError)replacement=it
                },
                    label={Text("Replacement text")},modifier=Modifier.fillMaxWidth().testTag("edited_term_replacement"),minLines=if(paragraph)4 else 2,maxLines=8)
                if(pasteError)Text("The edit limit is ${ReaderParagraphEdits.MAX_LENGTH} characters. The original draft is unchanged.",
                    style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.error)
                if(paragraph) Text("Only this source paragraph changes. Existing formatting tags are retained; new text uses the style at the edit boundary. Audio and original sentence IDs stay intact, so visual timing may differ if the text changes substantially.",
                    style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                else {
                    if(scope=="BOOK") Row(verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(checked=matchCase,onCheckedChange={matchCase=it},colors=CheckboxDefaults.colors(uncheckedColor=MaterialTheme.colorScheme.outline),modifier=Modifier.testTag("edited_term_match_case"))
                        Text("Match case")
                    }
                    if(scope=="BOOK") Row(verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(checked=wholeWordOnly,onCheckedChange={wholeWordOnly=it},colors=CheckboxDefaults.colors(uncheckedColor=MaterialTheme.colorScheme.outline))
                        Text("Whole word only")
                    }
                    Text(if(scope!="BOOK")"Only this location changes. Other matches use book-wide rules." else "Every matching occurrence in this book changes.",
                        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton={Button(shape=MaterialTheme.shapes.small,enabled=canSave,onClick={onSave(draft.copy(original=if(scope==ReaderParagraphEdits.RANGE_SCOPE)draft.anchor?.originalParagraph ?: original else original,replacement=replacement,scope=scope,
            matchCase=matchCase,anchor=if(scope=="BOOK")null else draft.anchor,wholeWordOnly=wholeWordOnly))},modifier=Modifier.testTag("edited_term_save")){Text("Save")}},
        dismissButton={TextButton(onClick=onDismiss){Text("Cancel")}})
}

/**
 * Shared standalone host for managing one book's Edited terms from Studio or Book Details
 * without launching the Reader, mutating ReaderViewModel, or interrupting active TTS.
 */
@Composable
fun BookEditedTermsManagerSheet(
    bookId: Long,
    onExportCopy: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = remember(context) { context.applicationContext as com.example.LexiVoiceApplication }
    val terms by remember(bookId) { app.pronunciationRepository.observeTermRulesForBook(bookId) }
        .collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()

    ReaderEditedTermsSheet(
        terms = terms,
        prefillText = "",
        selection = null,
        paragraphSelection = null,
        onSave = { edit ->
            scope.launch {
                val saved = app.pronunciationRepository.saveEditedTermForBook(
                    bookId = bookId,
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
                    wholeWordOnly = edit.wholeWordOnly,
                    allowNewLocationAnchor = false
                )
                if (saved) app.backupSyncRepository.scheduleAutoMirror()
            }
        },
        onDelete = { id ->
            scope.launch {
                if (app.pronunciationRepository.deleteEditedTermForBook(bookId, id)) {
                    app.backupSyncRepository.scheduleAutoMirror()
                }
            }
        },
        onEnabled = { id, enabled ->
            scope.launch {
                if (app.pronunciationRepository.setEditedTermEnabledForBook(bookId, id, enabled)) {
                    app.backupSyncRepository.scheduleAutoMirror()
                }
            }
        },
        onExportCopy = {
            onDismiss()
            onExportCopy(bookId)
        },
        onDismiss = onDismiss
    )
}
