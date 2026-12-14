# Phase log

Deviations from the Master Plan, one bullet each. The plan document is not edited.

> The Master Plan itself is not in this repository. Each entry stands on its own: what was
> changed, and why.

## Phase 7A — Settings group headers

- The nine S17 groups are not in place yet: the existing cards keep their order and only
  their headers were renamed. Reordering into the nine groups, the search field and the
  one-line explanation per row are deferred to 7B/7C.
- "Reading & library folders" is still one card covering S17's groups 1 and 5; splitting
  them needs the reorder.
- S17 group 3 (Playback) has no home on this screen yet: the rewind, forward and sleep
  defaults still live in the player and the reader sheet.
- Settings lost its temporary drawer button with the group rename, so `onOpenDrawer` is
  gone from `SettingsScreen` and its `drawer_menu_button` tag with it. Settings is a
  top-level destination with its own tab.

## Phase 6D2 — the bubble stops drawing over the app

- Correction to the v1.7 note in the plan: this did **not** need a third §11.1 exception.
  The bubble's visibility is decided in `FloatingOverlayState.kt` (the state computation),
  not in the frozen `FloatingOverlayService.kt`, so `isVisible` can be gated on the app
  being in front from there.
- `FloatingOverlayState` gained `userEnabled` (what the user asked for) alongside
  `isVisible` (what the bubble may draw). In-app surfaces read `userEnabled`, so the app
  being in front no longer hides the mini bar or the in-app popup.
- `builder_blocked_no_chapters` appears twice in `M4bBuilderScreen.kt` (S14 step 2 and
  step 4). The steps are mutually exclusive, so it joins the four intentional duplicates
  already listed in the plan's section 13 — a duplicate-tag scan should whitelist it too.

## Phase 7B1 — the validator row in Settings

- Lands ahead of the S17 group reorder, which does not fit the patch limit: moving the
  existing cards into the nine groups is a ~600-line diff on its own.
- The row shows "Installed" or "Not downloaded" but **not** the installed version, as
  S17 asks. The version constant is private inside `EpubCheckRunner.kt`, a section 11.1
  file, and exposing it would need an exception.
- Appendix B of the plan is empty: heading, one explanatory line, no table. The Phase 7
  wording sweep has no list to work from until that table exists.

## Phase 7B2 — what the floating-overlay setting covers

- The in-app mini bar does **not** follow the floating-overlay setting; the floating popup
  and the bubble do. That is deliberate, not a disagreement: the bar is docked chrome.
  The setting's label now says which surfaces it turns off.
- Duplicate test tags, counted from the source: **five names, eleven occurrences** —
  `builder_next_step` ×3 (546, 587, 623), `builder_blocked_no_chapters` ×2 (577, 656),
  `builder_output_folder` ×2 (1101, 1115), `reader_progress_slider` ×2 (210, 232),
  `library_book_card_${book.id}` ×2 (588, 616). All in `M4bBuilderScreen.kt`,
  `ReaderAppearanceComponents.kt` and `LibraryScreen.kt`; all mutually exclusive on screen.

## Phase 7C1 — Appendix B restored, first sweep batch

- Appendix B's 86-row table is gone from the plan document (heading and one line remain).
  It now lives in `docs/APPENDIX_B_wording_sweep.md`, supplied by the owner, so it is
  diffable and greppable and cannot vanish in the next regeneration.
- Swept in this batch: 20 of the 46 "present" rows — `strings.xml` ×4, Settings ×10,
  ReaderSettingsHub ×1, Listen ×2, Build from audio files ×2, Quick Listen app bar ×1.
- Row "Enable Floating Playback Overlay" read as present but 7B2 had already renamed it to
  "Floating playback overlay"; the appendix's target ("Show the floating player") applied
  on top, so the switch and the S17 vocabulary now agree.
- Skipped, with reason: Listen's "Dismiss" → "Remove from list" (that button clears the
  compile status strip; "Remove from list" is already the row's overflow action, so the
  rename would mislabel a dismiss). "Paste & Speak" → "Quick Listen" is done as a screen
  title, but the remaining occurrences are export and notification default titles, and
  changing those would alter exported metadata.

## Phase 7C2 — dead code out, instead of sweeping it

- The four `tab_*` strings renamed in 7C1 (`tab_audiobooks`, `tab_m4b_builder`,
  `tab_paste_speak`, `tab_folders`) have zero `R.string.` references — the bottom nav uses
  `tab_library` / `tab_listen` / `tab_studio` / `tab_settings`. Deleted rather than left
  renamed, which also removes the two resources that both read "Listen".
- `ReaderMetadataDialog` (and its private `ReaderMetadataField`) had no callers: the
  reader's export route replaced it in 6A. Deleted with `ReaderMetadataDraft`, its
  parameter type, and the imports only they used. `ReaderSettingsHub.kt` drops from 522 to
  351 lines, and the four Appendix B rows that lived inside it are gone with it.
- Still dead in the same file, not deleted here: `ReaderValidationDialog` and
  `ReaderEpubCheckPromptDialog` have no references either. Next patch, so this one stays
  one concern.

## Phase 7C3 — the last two dead reader dialogs

- `ReaderValidationDialog` and `ReaderEpubCheckPromptDialog` deleted; neither had a caller
  since validation moved to S13 in 6A. With them go the four strings only they used, so
  those Appendix B rows are moot. `ReaderSettingsHub.kt` now holds only the hub: 351 → 212
  lines, and the file matches its name.
- Eight imports were **not** shared with the hub above, contrary to the brief: `heightIn`,
  `rememberScrollState`, `verticalScroll`, `CheckCircle`, `Warning`, `AlertDialog`,
  `HorizontalDivider`, `TextButton` were used only by the two dialogs (grep: zero body
  hits each). Removed, so the file leaves no warnings behind.

## Phase 7C4 — the export wizard's strings

- Six rows applied in `ExportChaptersActivity.kt`: Series, Use a cover image, One M4B
  file with chapters, Also keep the MP3 files, Next: output & details, Select a range.
  The seventh, "Start Export (N Ch → MP3 + M4B)", was already gone — the button reads
  "Start export".
- "Select a range" carries its two hint lines with it, so the chip and the mode text
  agree: "Start at Chapter N — tap the last chapter in the range" and "Select a range is
  on: tap the first chapter, scroll, then tap the last". The idle tip was also rewritten
  to the appendix's target wording, although the grep read it absent — two phrasings for
  one gesture is the drift the sweep exists to remove.
- Not verified here: "Next: output & details" is longer than the label it replaces and
  sits beside the selection count. It needs a fontScale 1.3 look on a device.

## Phase 7C5 — the sweep's last rows

- Seven strings applied: "Keep text and audio in step", "Delete the file from this
  device", "Remove from library", "Custom book styling (advanced)", "Use the book's own
  formatting", "Display settings" (the reader hub's title), and the FAB's
  contentDescription "Add rule". One stale KDoc in the builder that still named the old
  "Compile to M4B" label was corrected with them.
- Rows the appendix lists as present but that are gone from the tree, checked by exact
  literal: "Direct Path", "Delete Book", "Pronunciation Rules", "Reader Settings" outside
  the hub, and the four `tab_*` strings deleted in 7C2.
- Deliberately still open: "Paste & Speak" survives as two *default data* strings (the
  author on a scratchpad export and the fallback clip title), not as screen labels.
  Renaming them would change exported metadata, so they stay until that is a decision.
- "Range" and "Dismiss" are not swept as literals: 7C4 already moved the chip to "Select a
  range", and Listen's "Dismiss" clears the compile strip rather than removing a row.

## Phase 7D1 — S15, the rule row's two switches

- The rule row's read-only "TTS/Audio" and "Reader Text" chips are gone; each rule now
  carries **Spoken** and **Shown** switches bound to `applyToAudio` and `applyToReaderText`.
  New tags `rule_spoken_switch_<id>` / `rule_shown_switch_<id>`; the card, test, enable and
  delete affordances are untouched.
- The switches write through a new `PronunciationRepository.saveRuleFrom(entity)`, which
  updates one rule in place. Without it the only way to flip a flag was the editor dialog.
- Deferred to 7D2/7D3: the "Book Filter / Target" field becomes the scope control, the two
  remaining Appendix B labels ("Showing", "Replacement"), the row overflow, and duplicate
  detection.
- 7D1 fix: inserting `RuleFlagSwitch` between `@OptIn(ExperimentalLayoutApi::class)` and
  `PronunciationRuleCard` moved the opt-in onto the helper and left the card using
  `FlowRow` without it. Same shape as the 7A failure; the annotation is back on the card.
  The pre-report checks now include "every function that uses an experimental API has its
  own @OptIn", proven against a re-created broken copy before shipping.

## Phase 7D2 — S15's scope control, and the last two labels

- "Book Filter / Target" is relabelled "Showing" and "Replacement Text (Speak / Display
  As)" is "Replacement" — the two rows still open in Appendix B.
- A segmented **All rules / This book only** control sits above the list, shown only when a
  book is in context (8.15). It moves `selectedBookId`, so the existing filtering and the
  book dropdown keep working; the dropdown stays because picking an arbitrary book from
  Settings is a capability, and the segmented control only covers the book in context.
- Not done: duplicate-rule detection (7D3), and the row overflow (Edit / Test / Delete) —
  the inline test, enable and delete controls still do the job.
- 7D2 wording: the segmented control reads **This book only / Any book**, not "All rules".
  With a book picked the pair used to contradict itself ("All rules" beside "Showing:
  Dune"); the axis is *which book*, not *how many rules*. Do not rename it back to "All
  rules" — the two states with "Any book" are "Showing: <book>" and "Showing: All Books",
  and both now read correctly.
- `exportEditedEpubToStream` (internal) now carries a comment saying callers must
  pre-filter on `isEnabled` and `applyToReaderText`. The gate lives in
  `exportEditedEpubToUri`, so the note is what keeps a future direct caller honest.

## Phase 7D4 — duplicate-rule detection (S15's last item)

- A rule is flagged when an **older enabled rule** has the same `findText` (trimmed, case
  insensitive) and a scope that overlaps it: two globals, or a global and a book rule for
  the same book. The note is amber ("This looks like a duplicate") with **Remove this
  copy**, which deletes only the newer row — nothing is merged or removed automatically.
- Detection is display-only and computed from the filtered list on screen, so it follows
  the "Any book / This book only" switch and the dropdown without extra queries.
- The inline test / enable / delete controls and the row overflow are unchanged; the note
  sits above the scope chip row.
- 7D4 correction: a duplicate now needs an **overlapping effect** as well — both spoken, or
  both shown. A spoken-only and a shown-only rule for one word are complementary, and
  flagging them invited deleting a rule that was doing a different job.
- 7D4 correction: detection runs over **all rules**, not the filtered list, so a global and
  a book rule with the same word stay duplicates when the view is narrowed to one book.
  When the twin is not on screen the note says "Duplicates a rule outside this view"; it
  only says "This looks like a duplicate" when the other copy is visible.

## Phase 7E1 — the rule editor's vocabulary

- The editor dialog now speaks the row's language: the "Apply Rule To" header is
  "What it changes", the audio row is **Spoken** and the reader row is **Shown**. The
  Shown row is new — the dialog already carried an `applyToReaderText` value through
  `onSave`, but had no control for it, so a rule created here was spoken-only until the
  row switch was used.
- Scope chips read **All books** / **This book**, matching the list's scope control.

## Phase 7E2 — what Phase 7 did not finish (recorded, not claimed)

- **S17's nine groups are six.** Settings carries "Reading & library folders", "Listening &
  voices", "Appearance", "Storage & permissions", "About & updates", "Backup & restore".
  Missing: a separate **Reading** and **Library & folders** (they are still one card), and
  the **Playback** group (rewind, forward and sleep defaults still live in the player and
  the reader sheet). The reorder into S17's order is also incomplete: Production defaults
  still sits after Backup.
- **S17's search field does not exist.** No `settings_search`, no `SearchBar`. S17 wants a
  client-side filter over row names *and* explanations, which needs every row to carry an
  explanation first — that is the same work as S17's "every row: name, one-line
  explanation, trailing control", and it is the larger half of the screen's rebuild.
- Both are deferred to **Phase 8**, deliberately: the row-level explanations and the
  search are one job, and doing the search over six groups before the nine exist would
  mean filtering a list that is about to be rearranged.
- "Dismiss" (compile strip reset) and "Paste & Speak" (export metadata defaults) remain by
  decision, recorded in 7C1 and 7C5.

## Phase 8A — Production defaults moved into §8.17 order

- "Production defaults" now sits between Appearance and Storage & permissions, as §8.17
  orders it. Settings reads Reading & library folders → Listening & voices → Appearance →
  Production defaults → Storage & permissions → About & updates → Backup & restore.
- One swap still remains for the full §8.17 order: **About & updates should follow Backup &
  restore**, not precede it. That one is a 150-line move and lands with the nine-group
  rebuild, not before it.
- Still open from §8.17 and unchanged by this: Reading and Library & folders are one card,
  there is no Playback group, and no search field (recorded in 7E2).
- 8A fix: moving the Production-defaults block left its two closing braces behind, so every
  `item {}` after it sat inside a stale `if` scope and the build failed with "cannot be
  called in this context with an implicit receiver". Brace *balance* was still zero — the
  orphans were at the old position and the moved block was short by the same two. The
  pre-report checks now include a nesting-depth check: every `item`/`items` inside a
  LazyColumn must sit at the container's depth or one deeper (inside an `if`), which this
  failure breaks.

## Phase 8B — S19 delete-files

- Rows for an edited book and a built audiobook now carry **Delete files**, behind a
  confirmation that names the file and says the library is not affected. The delete
  resolves the file inside the folder grant with `DocumentFile` (SAF), so no new permission
  is needed, and the record is dropped only when the file is actually gone — otherwise the
  row stays and an error line explains why.
- `ExportRecord` gained `fileName`, filled for the two kinds that produce exactly one file
  (the built .m4b, the edited .epub). A chapter export writes a folder of files whose names
  the record does not know, so **it offers no Delete** — deleting by pattern would risk
  another book's export in the same folder. Say the word if you want it, and it needs the
  export to record its file names first (a service change).

## Phase 8C — the edited-book export outlives its screen

- `startExport` now launches into `LexiVoiceApplication.appScope` instead of the screen's
  `rememberCoroutineScope`. Walking away mid-export used to cancel the write: a partial
  file on disk, no record in S19, and nothing said. Now the export finishes, the record is
  written, and the check still runs.
- The job holds `context.applicationContext` rather than the activity, so a long export
  cannot pin a destroyed screen; progress and result writes land on Main.immediate.
- The S19 note that said an edited book is only recorded when the export finishes with the
  screen open is now obsolete — the screen no longer has to be open at all.
- Not done: a second export started while the first is still running is not blocked. The
  wizard's own `exporting` flag is per-composition, so re-entering the screen resets it.
  Worth a guard if it ever bites; the window is a few seconds on a normal book.

## Phase 8D — the export guard, and two empty states

- The job returned by `startExport` is no longer thrown away: it is stored on
  `LexiVoiceApplication.editedBookExportJob`, `startExport` refuses to start a second
  export while that job is active, and the wizard seeds its `exporting` flag from it — so
  returning to the screen mid-export shows the export rather than an idle form.
- Empty states: Listen now shows a "Folder audiobooks (0)" line when there are single
  audiobooks but no folders, and the rules screen's empty state uses the screen's
  vocabulary ("No rules yet", "Add a rule").
- Already in place before this patch, confirmed rather than rebuilt: Recent exports has an
  empty state, and S19 delete-files already resolves both URI shapes — a tree child via
  `fromTreeUri(...).findFile(name)` for the built .m4b, and `fromSingleUri(...)` for the
  edited .epub the SAF `CreateDocument` returned.

## Phase 8E — Settings: the Playback group, and About last

- Added the **Playback** group (rewind / forward skip, five-second steps, clamped to the
  range `PreferencesRepository` enforces) between Listening & voices and Appearance, so
  §8.17's group 3 exists. New tags `settings_rewind_*` / `settings_forward_*`.
- **About & updates** now follows **Backup & restore**, which was the last ordering
  deviation in the tail. Settings reads Reading & library folders → Listening & voices →
  Playback → Appearance → Production defaults → Storage & permissions → Backup & restore
  → About & updates.
- Checked rather than added: every settings row already carries a one-line explanation
  (the prerequisite for S17's search), so no row copy was invented in this patch.
- Still open: Reading and Library & folders are one card — the split is the last structural
  gap before the search can filter by group.

## Phase 8F — Reading and Library & folders are separate groups

- The combined card split in two: **Reading** (volume keys turn pages) and **Library &
  folders** (show folder filters in the library), placed where §8.17 puts them — Library &
  folders after Appearance, before Production defaults. Both switches keep their tags;
  `settings_group_reading` stays on the Reading group and `settings_group_library` is new.
- Settings now carries all nine §8.17 groups in order: Reading, Listening & voices,
  Playback, Appearance, Library & folders, Production defaults, Storage & permissions,
  Backup & restore, About & updates. Production defaults is still conditional on having
  saved folders, which is why it is a plain header rather than a `SettingsGroupHeader`.
- Still thin, and the honest gap in group 1: **Reading holds one row.** Font size, line
  spacing, theme, margins and the rest live in the reader's own display sheet
  (`ReaderSettingsHub`), and S17 asks for them here too. Duplicating them is a screen of
  work, not a line, so it waits.

## Phase 8G — S17 search, and Reading stops looking empty

- A search field at the top of Settings filters the nine groups: a group stays visible when
  the query matches its name, its explanation, or any row inside it. "No setting matches"
  appears when nothing does. Tags `settings_search`, `settings_search_clear`,
  `settings_search_empty`.
- The group bodies are wrapped in `if (show_<group>)` **without re-indenting them**, on
  purpose: re-indenting nine groups would show the whole screen as changed and hide what
  actually moved. Worth one cleanup pass when the file is next touched.
- Reading gets a **Reading appearance** row instead of a second copy of the appearance
  controls: font size, spacing, theme and margins stay in the reader's own sheet, where the
  live preview is. Two editors for one preference is how the shelf, the mini bar and the
  rules scope each went wrong; this keeps one source of truth and stops the group looking
  empty.

## Phase 8H — the two player/library polish items

- Listen rows now read "12h 40m · 41% · 7h 28m left". Remaining time is shown only once a
  book has been opened, so an untouched row does not claim the whole book is "left".
- The player's chapter label pairs elapsed with the chapter percentage — "1:04:12 · 38%" —
  next to the existing "-…" remaining label, so you get position and proportion without
  subtracting.

## Phase 8I — the 1.3 layout fixes and wizard state that survives rotation

- **Buttons grow.** `LexiPrimaryButton` / `LexiSecondaryButton` use `heightIn(min = 48.dp)`
  and their label allows two lines before ellipsising: "Next: output & details" and
  "Check the exported file" were clipping on a 360 dp phone at 1.3.
- **Player labels split.** The whole-book line is now "Book: 1:04:12 / 12:34:56" with
  "7h 28m left" on its own line (new tag `m4b_whole_book_left_label`), and the floating
  chapter chip puts "Chapter N" above the title so a long title is not squeezed by it.
- **Rule row.** The three trailing controls became one column — the enable switch with
  test and delete at 32 dp beneath it — returning ~90 dp to the word pair.
- **Reader top bar: nothing to change.** It already renders "Chapter N of M" with
  `maxLines = 1` and ellipsis; the long "Ch 144/448 · 140. …" line the review describes is
  not in this tree.
- **Wizard state survives rotation.** All three wizards moved their plain `remember` to
  `rememberSaveable`: the export wizard's step, folder, M4B options and metadata; the EPUB
  wizard's step and every text field; the builder's step and fields, plus a `listSaver` for
  its chapter list — saving the step without the chapters would restore onto an empty
  step 2. `progress` stays a plain `remember` because a `Pair` is not Bundle-friendly and
  would throw on save; cover bytes and URIs stay unsaved.

## Phase 8J1 — natural chapter order (device pass, bug 1)

- New `com.example.util.NaturalOrder`: digit runs compare as numbers, everything else
  case-insensitively, leading zeros insignificant. Verified against
  Chapter-1/2/3/10/11/100 — the lexicographic order the device showed is gone.
- Applied at all four sorts: `M4bBuilderScreen` (picked files and folder children) and
  `AudiobookRepository` (folder files and SAF documents). The repository is a section 11.1
  file; both changes are call-site sorts inside existing methods — no query, no schema, no
  behaviour beyond the order — which is what rule 11.1.4 allows. Recorded here rather than
  as a new exception.
- The Library's Title/AUTHOR/PROGRESS sorts are redone in `LibraryRepository` after the DAO
  returns: SQLite has no natural sort and `Daos.kt` keeps its `COLLATE NOCASE` ordering
  untouched. Progress direction is preserved, and the title tie-break is natural in both.
- Deliberately not done: no `COLLATE` added to the schema, no DAO change.

## Phase 8J2 — insets, the missed step state, and the second back arrow

- **Bug 2.** Steps 2-4 of Create audiobook are rendered as siblings of the `Scaffold`, not
  as its content — which is why the app bar appeared to vanish and the step header drew
  from y=0. Each step `Surface` now pays the status-bar inset itself. The two Compose
  wizards are unaffected: their content is the scaffold's, padded by `innerPadding`, and
  the double arrow in bug 7 is the proof their app bar is present.
- **Bug 3.** `StudioExportEpubScreen`'s `step` was the one value 8I missed (its sweep
  matched `mutableStateOf`, not `mutableIntStateOf`). Now `rememberSaveable`; the other two
  wizards were audited and are already saveable.
- **Bug 7.** The builder and the EPUB wizard pass `onBack = null` to `LexiScreenScaffold`:
  the step header's arrow already walks back a step and leaves the flow from step 1, so the
  app bar's arrow was the same job twice, one line apart. No navigation is lost.

## Phase 8J3 — max-font layout, nav labels, and the dead Settings row

- **Bug 4.** Step 1's summary and button were a `SpaceBetween` Row, so at scale 2.0 the
  button got the leftover width and collapsed to one character per line. Now a Column with
  a full-width button. Also the three other primary buttons in the wizard used
  `height(52.dp)`, which clips a two-line label — all four are `heightIn(min = 52.dp)`.
- **Bug 5.** The bottom-nav labels clamp their own font scale to 1.3 rather than allowing
  two lines: at 2.0 they read "Libr…", "List…", "Stud…", "Sett…". Everything else on the
  screen still scales with the system setting.
- **Bug 6.** "Reading appearance" was a card that looked tappable and did nothing. The
  sentence moved into the Reading group's explanation and the row is gone — no dead
  affordance, no second editor for the reader sheet's preferences. The search index picked
  up "font size", "line spacing", "theme" and "margins" so those words still find Reading.
- **Bug 8.** The chapter-list toolbar's three controls wrap (`FlowRow`) instead of
  overflowing and covering the row beneath it, and the step subtitle allows two lines
  instead of truncating to "… · What Should I Do If the Me Insid…".
- 8J3 build fix: `compareBy(NaturalOrder) { it.author }` in `LibraryRepository` could not
  infer its type argument — a `Comparator<String>` gives the compiler nothing to infer `T`
  from, so the selector's `it` was unresolved. It reads `compareBy<BookEntity>(NaturalOrder)`
  now. The two `thenBy` calls were fine: their receiver already fixes `T`.
- 8J3 build fix, second attempt: `compareBy<BookEntity>(NaturalOrder) { it.author }` failed
  again — that overload takes *two* type arguments, so supplying one silently selects the
  vararg overload and the selector no longer resolves. All three orderings are now plain
  `Comparator<BookEntity> { a, b -> … }` lambdas calling `NaturalOrder.compare` directly,
  which leaves nothing for the compiler to infer. The `thenBy(NaturalOrder)` calls went with
  them.


# Phase 9 — device pass on a physical phone

## 9.1 — step headers and the status bar (bug 1)

- **Cause.** `LexiStepHeader` drew with no inset of its own and relied on the scaffold above
  it to have paid the status bar. On the export wizard's steps 2+ the header *is* the top
  element, so it started at y=0 and collided with the clock.
- **Fix.** `LexiStepHeader` now applies
  `windowInsetsPadding(WindowInsets.statusBars.only(Top))`, and both Compose wizards call
  `consumeWindowInsets(innerPadding)` on their content column. That pairing is what makes it
  safe: beneath an app bar the scaffold's padding is consumed and the header's inset resolves
  to zero, so there is no second gap; where nothing has paid the inset, the header pays it.
- The export wizard's steps 2-4 already pay the inset on their full-screen `Surface` (8J2),
  and its step-1 app bar keeps its manual `statusBarsPadding()` — left alone, since that is
  the one step the device reported as correct.

## 9.2 — the player surfaces: mini bar and floating bubble (bugs 2, 3, 4)

- **Bug 2, cause and fix.** `stopPlaybackAndService()` set `isActive`/`isPlaying` false but
  left `sourceType` at its old value, and `resolvedSource` ends with
  `tts.sourceType != NONE -> TTS`, so a stopped reader still resolved to TTS and the docked
  bar outlived the stop. The stop path now clears `sourceType = NONE`, `bookId`,
  `chapterTitle` and `currentSentenceText` as well. Section 11.1 file, confined to the
  existing stop path: no start, query or session behaviour touched.
- **Bug 3, cause and fix.** `userEnabled` ANDed the Settings switch with `cfg.isVisible`,
  which defaults to false and which only the reader's sheet could set — so the advertised
  switch did nothing. `userEnabled` is now `appearance.masterEnabled` alone; the bubble
  needs `isVisible` too, and `isVisible` is started on playback by the new
  `FloatingOverlayController.onPlaybackStarted(context)` (switch on, permission granted;
  it never turns the switch on by itself). The sheet's and the player's overlay buttons are
  now per-session hides that cannot contradict Settings, and both read
  `isTemporarilyHidden` so their icon matches what is on screen.
- **Bug 4, what the investigation found.** The resolver, the `activeSource == NONE` gate in
  `MiniPlayerBar` and the `MINI_BAR_ROUTES` list all already include TTS and Library, and
  bug 2's own symptom — a bar that *stayed* after a stop — proves the TTS branch does
  resolve while a session exists. So nothing in the bar's own path explains a bar that never
  appears, and this patch does not touch that path. What it does change is that the bar is
  no longer reached through a flag the reader sheet owned. If it still fails to appear,
  the remaining suspect is `TtsStateHolder.isPlaying` being false while the service speaks.

## 9.3 — the reader keeps its place, and the chapter toolbar at max font (bugs 5, 6)

- **Bug 5, cause and fix.** `latestScrollY` was a plain `remember`, and it is the only value
  ever handed to `saveScrollProgress`, so a rotation started the new composition at 0 and
  saved that over the real position. It is `rememberSaveable` now, and the reader passes it
  to `EpubWebView(initialScrollY = …)`.
  `EpubWebView.kt` is a section 11.1 file; this is an **additive, defaulted parameter** —
  no caller has to pass it, and parsing, segmentation and scroll bookkeeping are untouched,
  the same shape as the `includeCover` precedent. The restore runs in `onPageFinished`
  (never before layout, which would land at 0) and is guarded by a one-shot
  `AtomicBoolean`, so a pull-to-turn, a chapter change or a renderer restart cannot
  re-apply an offset from a chapter the user has left.
- **Bug 6, cause and fix.** The "Deselect first 4 / Over 12 hours of audio" row was a plain
  `Row`, so at scale 2.0 the second item clipped; it is a `FlowRow` now. The list itself was
  `fillMaxSize()` inside a Column that already held the toolbar, so it asked for the whole
  screen height instead of the remainder — now `weight(1f)`, which is what was putting the
  list's first row under the toolbar.
- 9.1 build fix: `WindowInsets.statusBars` is an extension property and needs
  `import androidx.compose.foundation.layout.statusBars`, which the patch did not add. Every
  new symbol from Phase 9 is now checked against its import — `consumeWindowInsets`,
  `windowInsetsPadding`, `WindowInsetsSides`, `rememberSaveable`, `statusBars` — with the
  check written as a scan over the whole tree rather than a look at the file I edited.

# Phase 10 — the two failed gates from the acceptance run, plus one label

## Bug 1 — the nav-label clamp multiplied instead of dividing

- `fontSize = (12f * density.fontScale.coerceAtMost(1.3f)).sp` capped the *multiplier*, not
  the result: a TextUnit in sp is multiplied by fontScale again at layout, so at 2.0 the
  label rendered at 12 x 1.3 x 2.0 = 31.2 sp — bigger than the 24 sp it meant to cap, which
  is why it truncated harder than before the clamp existed.
- Now `12f * minOf(1f, 1.3f / density.fontScale)`: the division cancels the layout
  multiplication, giving 15.6 sp at any scale above 1.3 and leaving smaller scales alone.
  Grepped the tree for `* fontScale` and `fontScale.coerceAtMost` — this was the only site.

## Bug 2 — the in-app popup was a placeholder, not a player surface

- `InAppFloatingTtsPopup`'s only guard was `!userEnabled`, so with the setting on and
  nothing playing it mounted a card reading "Open an EPUB or Audiobook to play" on every
  route without a mini bar — Book, all three wizards, the rules screen.
- It now also returns when `activeSource == NONE`, which covers both branches: a paused TTS
  or audiobook still resolves to a source, so pausing keeps the popup and only a stop takes
  it away. The default offset moved from (24, 140) / (24, 220) to (24, 720), bottom-right,
  so it cannot land on an app bar or a step header; it is still draggable.

## Bug 3 — step 1's button named the wrong destination

- "Next: output & details" opened Step 2 · Choose a voice. Now "Next: Choose a voice".
- Audited the other two wizards: every `Next: X` there already names the header of the step
  it opens (builder Order / Details / Build; EPUB Text changes / Details & cover / Choose a
  check / Export), and the export wizard's step 2 and 3 buttons are correct — step 1 was the
  only mismatch.

## Bug 4 (Phase 9) — the mini bar while TTS reads: still open

- Re-checked the whole path on this tree: the resolver's first branch is `tts.isPlaying ->
  TTS`; `playFromSentence` writes `isActive`/`isPlaying`/`sourceType` at start; nothing sets
  `isPlaying = false` during healthy playback (the four writes are engine-init failure, TTS
  failure, pause, and stop); `MiniPlayerBar` is gated only on `activeSource != NONE`;
  `MINI_BAR_ROUTES` contains Library; the reader has no stop-on-dispose. So the bar should
  appear on Library while reading, and I could not find the break by reading.
- Not fixed by guesswork. Two candidates remain and each has a one-step test: (a) the
  controller's state is not what the service writes — check `TtsStateHolder.state.value`
  while reading; (b) the user was on the Book screen, which has no mini bar by design
  (`BAR_HIDDEN_ROUTES` contains it). Tell me which screen it was and whether audio was
  audible at the time, and the fix follows from that answer.

# Phase 11 — the player, rebuilt as one persistent surface

## 11A — making the existing surfaces work

- **Bug 1, cause and fix.** `bubbleVisible` needs `cfg.isVisible`, which defaults false and
  which only two UI toggles ever set; and `setVisibleInternal` starts the overlay service
  only when `canDrawOverlays` is granted, doing nothing otherwise. Playback now starts the
  bubble from the service (`onPlaybackStarted` for TTS, the same call in the audiobook's
  `onIsPlayingChanged`), and the popup shows a "Allow the bubble over other apps" button
  whenever the permission is missing, so the failure is no longer silent.
- **Bug 2, instrumented, not guessed.** `FloatingOverlayController` logs `resolvedSource`
  and the four inputs that decide it — `tts.isPlaying`, `tts.isActive`, `tts.sourceType`,
  `m4b.isPlaying`, `m4b.isActive` — once per change, under the tag `LexiOverlay`. Read it
  with `adb logcat -s LexiOverlay` for ten seconds of TTS. What reading the code says so
  far: the resolver's first branch is `tts.isPlaying -> TTS`, the reader's start path goes
  through `ACTION_PLAY_BOOK` -> `playFromSentence`, which writes `isActive`, `isPlaying` and
  `sourceType`, and nothing writes `isPlaying = false` during healthy playback. If the log
  says `resolvedSource=NONE` with `tts.isPlaying=false` while audio is audible, the service
  is not the one speaking and that is the fix; if it says `TTS`, the surface is being
  suppressed downstream and the popup's guards are where to look.
- **Bug 3, fixed.** `ExportChaptersActivity` is a separate Activity, so nothing mounted in
  the main NavHost could draw over it. It now hosts the same popup component over its own
  Scaffold, reading the same controller state — the wizard is no longer the one screen with
  no way to pause playback.
- **Bug 4, fixed by construction.** The popup's offsets were a fixed (24, 720), which
  clears a header on one screen height and lands on the transport row on another. Callers
  now anchor it `BottomEnd` with 16 dp / 96 dp insets and the component's own offsets start
  at zero, so it clears the nav bar and every step header on any size.

## 11C — the audiobook stop clears the overlay, and the log shows transitions

- **Bug 1, cause and fix.** `M4bPlaybackService` had no `setVisible(context, false)` on any
  stop path, so after an audiobook stopped the log read `resolvedSource=NONE isVisible=true`
  and the bubble service stayed flagged visible. `stopAndDismiss()` — which the notification
  stop action, the media-button stop and `onStop()` all reach — now clears it in the same
  place TTS does, and the degraded "start with no audiobook" path clears it before its
  `stopSelf()` too. Section 11.1 file: one added call in existing stop paths, no start,
  query or session behaviour touched.
- **Bug 2, fix.** The instrumentation now keys on
  `resolvedSource|isVisible|appInForeground|userEnabled` and prints the computed
  `BUBBLE=` value, so a start (which flips `isVisible` without changing the source) and a
  background/foreground cycle both print. Still temporary and still under the `LexiOverlay`
  tag: delete the block and `lastLoggedKey` when this closes.

## Phase 12 — the overlay service stops itself while the app is in front

- **Bug 1, cause and fix.** `isVisible` used to mean "the user enabled the overlay"; it now
  means "may draw", which is false whenever LexiVoice is in front. The service's collector
  still read `!isVisible` as "turned off" and called `removeSystemOverlay()` +
  `STOP_FOREGROUND_REMOVE` + `stopSelf()`, so it died the moment the app came forward and
  there was nothing left to draw on the way out. The collector now has three branches:
  **off** (`!userEnabled` or no permission) ends the service; **suppressed** (`!isVisible`)
  removes the view and detaches the notification with `STOP_FOREGROUND_DETACH`, staying
  alive; **visible** rebuilds the view if needed, re-attaches the notification if it was
  detached, and updates the content. Section 11.1 file: one conditional restructured inside
  an existing collector, no new behaviour elsewhere.
- Also fixed with it: `createCompactSystemOverlayView()` reset `savedBubbleX/Y` to the
  default corner on every rebuild, which is why a returning bubble came back at the default
  offset. The defaults are applied once, so it returns where the user left it.
- **Bug 2, cause and fix.** `onPlaybackStarted` was called from the per-sentence path as well
  as the start path, so every sentence started the overlay service; with bug 1 unfixed that
  was a create/destroy cycle per sentence — the reader flicker. It now fires only on the
  transition into playing (`wasPlaying` guard), and `setVisibleInternal` returns early when
  the overlay is already visible, so a repeat call cannot restart the service.
- **Bug 3, cause and fix.** The popup mounted on every route that was not the reader or
  Quick Listen, the audiobook player included, and its offset landed on the player's own
  transport row. `Routes.M4B_PLAYER` is excluded, and the ownership table is recorded in the
  mount site's comment: mini bar on Library/Listen/Studio/Folders/Settings/Recent exports;
  docked bars in the reader and Quick Listen; the full player on the audiobook screen; the
  popup on Book, Export edited book, Build from audio files and Rules; its own surface in
  the Create audiobook Activity.
- **Recorded, not fixed — reader chapter-change flash.** On a light reading theme, changing
  chapter shows a black frame before the new chapter paints. The colour plumbing is right
  (`EpubWebView` sets the WebView background; the reader paints `effectiveBgColor` behind
  it), so it is the frame between `scrollTo(0, 0)` and the new page's first paint. Two
  candidates, in order: move the scroll reset into the load-finished callback, and hold a
  scrim in `effectiveBgColor` over the WebView until the page reports loaded.

## Phase 13 — three player-surface edge cases

- **Bug 1, cause and fix.** `isTemporarilyHidden` ORed in `cfg.readerActive`, which stays true
  when the app is backgrounded from the reader — the route does not change, the app does. So
  the overlay was forced collapsed outside the app and tapping the bubble only cleared
  `cfg.isTemporarilyHidden`, leaving the reader's claim in place. All three branches now read
  `cfg.readerActive && cfg.appInForeground`: backgrounding from the reader gives the expanded
  player, and returning to the reader collapses it again. Section 11.1 file, one expression
  in three existing branches.
- **Bug 2, cause and fix.** `setAppActive` was driven by MainActivity's own lifecycle, and
  ExportChaptersActivity is a second Activity — opening it gave MainActivity ON_STOP, the
  flag went false while the user was still inside LexiVoice, and the system bubble drew over
  the wizard. Foreground is now a process fact: `LexiVoiceApplication` counts started
  Activities (`activityStarted`/`activityStopped`) and clears the flag only when the last one
  stops. Both Activities call it from `onStart`/`onStop` with a per-Activity guard against
  double counting, so a future screen inherits the behaviour by doing the same.
- **Bug 3, cause and fix.** The popup's four offsets were plain `remember`, so every remount
  reset them to the default — which is the corner the docked mini bar occupies. The offset
  now lives in `FloatingOverlayConfig` (`popupOffsetX/Y`, `popupBubbleOffsetX/Y`), written on
  drag end and seeded on mount, so it survives leaving the screen, rotation and process death.
  It is clamped to the current screen bounds on restore, so a landscape position cannot land
  off-screen in portrait.
- **Recorded, not fixed — reader chapter-change flash.** Unchanged from Phase 12: the frame
  between `scrollTo(0, 0)` and the new page's first paint, on light themes. Candidates in
  order: move the scroll reset into the load-finished callback; hold a scrim in
  `effectiveBgColor` until the page reports loaded.

## Phase 14A — the temporary overlay instrumentation is removed

- **Cause.** The `LexiOverlay` block in `FloatingOverlayController.state` was diagnostic, added
  in 11A (bug 2) to prove what the resolver computed and widened in 11C (bug 2) so a start and
  a background/foreground cycle would also print. Both entries said to delete it once the
  resolver question closed. It stayed in the tree through phases 12 and 13, where it ran on
  every state emission — a `String` build plus a `Log.d` on the main dispatcher, in the one
  flow every player surface collects.
- **Fix.** Deleted the `debugKey` / `if (debugKey != lastLoggedKey)` block and the
  `lastLoggedKey` field with its KDoc. Nothing else in the file changed: `resolvedSource`,
  `userEnabled` and `bubbleVisible` are untouched, and `bubbleVisible` is still read by every
  branch that builds `FloatingOverlayState`. `android.util.Log` was fully qualified, so no
  import was orphaned.
- **Deliberately not done.** The resolver expression is left exactly as phases 11C–13 left it,
  including the ordering of its branches. This patch removes a logger, not a decision. No
  surface, no start/stop call, no config field touched. The §6.2 device gates and the new
  reader-jump report are not addressed here.

## Phase 14B — instrumenting the reader's entry scroll (temporary, no behaviour change)

- **Cause, as reported.** After a long scroll, opening a book's reader and leaving it for
  **Export edited book** and coming back scrolls the text further down; doing it again moves
  it down again. Nothing is playing. Opening the themes sheet alone does not do it. Rotation
  was reported with it and is not covered by this patch.
- **Cause, as far as reading the code goes.** `openBook()` restores a position by
  **sentence**, not by offset: it sets `jumpHighlightSentenceIndex = book.currentSentenceIndex`.
  The reader hands that to the WebView as `activeSentenceIndex` whenever TTS is not speaking
  (`ReaderScreen.kt`, the non-TTS branch), and `EpubWebView` answers an active index with
  `lexiHighlightSentence(idx, true)`, whose scroll branch is
  `scrollIntoView({ behavior: 'smooth', block: 'center' })`. So a re-entry centres the stored
  sentence with nothing playing. That is the §4 pattern again — one name, two meanings:
  `activeSentenceIndex` is "the sentence to paint" on entry and "the sentence to follow"
  during playback, and the effect does the playback thing for both.
  `book.scrollOffset` is written on every save and **never read back** (`openBook` passes
  `book.scrollOffset` straight through to `updateReadingProgress`), so the pixel restore the
  reader performs comes only from `latestScrollY`, which is `rememberSaveable`.
- **What is not explained yet.** Why the jump compounds: nothing found writes
  `currentSentenceIndex` from the scroll position, so the same sentence should centre at the
  same place every visit. That is what this instrumentation is for, and why no fix ships here.
- **Fix.** None. Temporary logging only, all under the tag `LexiReaderScroll`, in
  `ReaderScreen.kt`: compose enter/exit with the book id; every chapter load with the chapter
  index, `jumpSentence` and the `initialScrollY` being handed over; every
  `jumpHighlightSentenceIndex` change; and every offset `onScrollChanged` reports, including
  the ones a page load fires before any touch. Read with
  `adb logcat -s LexiReaderScroll`.
- **Deliberately not done.** No behaviour change of any kind — the scroll still jumps, that is
  the point. `EpubWebView.kt` is frozen (§11.1) and is untouched: if the log cannot separate
  "the WebView restored the offset" from "the WebView centred the sentence", the next step is
  one named log line at the restore call inside it. The rotation case, the chapter-change
  flash and the never-read `book.scrollOffset` are all left open. Delete every
  `LexiReaderScroll` line once the cause is proven, in the same patch that fixes it.

## Phase 14C — the reader restored a device-pixel offset as CSS pixels

- **Cause, from the 14B log, not from reading.** Every re-entry after Export edited book ended
  one `onScroll` below the offset it was handed, and the ratio was constant: 9781 → 18868,
  4929 → 13863, 13863 → 18027, and 18868 → 18868. One factor explains all four — 2.8125, the
  device's density (450 dpi ÷ 160). `4929 × 2.8125 = 13862.8`, and it landed on 13863: exact.
  The three that do not match exactly are clamped at the chapter's end, which is why the text
  stops moving once it reaches the bottom of a chapter.
  The units are the defect. `onScrollChanged` reports a **View** offset in device pixels;
  `window.scrollTo(0, restoreY)` takes **CSS** pixels. The reader saved one and restored the
  other, so the position was multiplied by the density on the way back in.
- **Fix.** One expression, inside the approved §11.1 exception for `EpubWebView.kt` and the
  reader's restored scroll offset: the restore divides by `window.devicePixelRatio` (falling
  back to 1), so the offset goes back in the units it was read in. Nothing else in the file
  changed — not the once-per-composition guard, not the 80 ms delay, not the chapter-change
  reset.
- **Also in this patch.** Deleted the Phase 14B `LexiReaderScroll` instrumentation from
  `ReaderScreen.kt`, which 14B said to delete in the patch that closes the jump.
  `ReaderScreen.kt` is now byte-identical to its state before 14B (`48a6d74`).
- **What the log retired.** `jumpSentence=-1` on every entry, so the entry-highlight
  `scrollIntoView` never fired and was not the jump. `compose exit` → `compose enter` on every
  return, so the reader is rebuilt rather than paused — the opposite of what the code reading
  suggested, and the reason the once-per-composition restore was available at all.
- **Deliberately not done — recorded, not fixed.** Each entry loads the chapter **three times**
  in about 100 ms (`idx=3`, `idx=0`, `idx=3`). It does not move the text — the restore still
  lands last — but it parses and re-injects a chapter twice for nothing, and the `idx=0` load
  has no obvious author. Separate defect, separate patch. Also still open: the reader
  chapter-change flash, rotation, and `book.scrollOffset` being written and never read.
- **Not covered.** If the user changes display size or density between sessions, the saved
  offset is in the old density; it will be off by the ratio of the two. Recorded, not fixed.

## Phase 15.1 — speed and pitch on the TTS docked bar

- **What changed.** `TtsDockedBar` no longer prints `1.0x • en-GB` as one line. Under the
  title it now has two chips — `1.0×` and `Pitch 1.0` — and a caption line below them that
  carries the locale and, when a timer is set, the sleep text in the same form as before.
  Tapping a chip opens a small anchored popup with that value's slider; long-pressing it
  cycles the presets (speed 0.75/1.0/1.25/1.5/1.75/2.0, pitch 0.8/0.9/1.0/1.1/1.2). Both
  write through the existing `ACTION_SET_RATE` / `ACTION_SET_PITCH` plus
  `preferencesRepository.updateTtsSettings` — the same pair the controls sheet uses. No new
  preference keys, no change to `TtsPlaybackService` (frozen), no change to the call sites in
  `ReaderAppearanceComponents.kt` or `PasteAndSpeakScreen.kt`.
- **The title keeps its tap-through.** The whole left column used to be clickable to open the
  controls sheet; it now is not, and the click sits on the title text alone. Without that, a
  chip press would also open the sheet, because the chips live in the same column. The tune
  icon is untouched and still the only route to engine, voice, language and sleep timer.
- **One deliberate deviation — a tag name.** The brief asked for `tts_pitch_slider`, but the
  controls sheet already uses that tag for its own pitch slider, and renaming an existing tag
  is not allowed. The bar's popup slider is therefore `tts_bar_pitch_slider`; `tts_speed_chip`,
  `tts_pitch_chip` and `tts_speed_slider` are as specified. Duplicate-tag scan unchanged, and
  no existing tag was renamed.
- **Deliberately not done.** The optional 40 dp cover thumbnail is not included: the bar has
  no cover path in `TtsPlaybackState`, so it would need a repository read and an image load
  inside a component whose call sites are outside this patch's file list. Not cheap enough to
  risk in a patch that must compile first time. No chapter list, no second seek bar, as
  instructed.

## Phase 15.2 — the reader follows the sentence being read

- **What it does.** While TTS reads the chapter on screen, the spoken sentence is held at
  **40% of the viewport height** and the rest of the page recedes to 0.45 opacity. It is on
  while playback runs, off when playback stops, and a manual scroll turns it off.
- **The follow/stop rule, stated as a behaviour** (it is not a bug fix): *following is armed
  when TTS is playing this book in this chapter, and re-armed by every chapter change;
  a drag, a volume-key page turn or a pull-to-turn disarms it; pressing the Follow chip arms
  it again and scrolls immediately; stopping TTS disarms it for good.* There is one flag
  (`followEnabled`) behind both the scrolling and the dimming, so the page cannot follow in
  one sense and not the other.
- **§11.1 named changes in `EpubWebView.kt`** — all additive, none touching parsing,
  segmentation, highlight spans or the chapter bookkeeping:
  1. `scrollToSentence(sentenceIndex, anchorFraction = 0.4f)` — reads the span's rect and
     scrolls so the sentence sits at that fraction of the viewport; no-op when the span is
     missing, which is the case between a load and its first paint.
  2. `setSentenceFocus(enabled, sentenceIndex)` — injects one `<style>` block and marks the
     sentence's block ancestor. Dimming is applied to the `.lexi-s` spans, not to block
     elements, because nested blocks would compound the opacity; **no font size and no line
     height is changed**, since that reflows the page and is what makes a reader jump.
  3. `onUserScrollStarted`, fired once per gesture from the existing scroll-mode `ACTION_MOVE`
     when the drag passes the touch slop — a tap does not disarm following, a drag does.
  4. Four new optional composable parameters (`followTrigger`, `followAnchorFraction`,
     `focusMode`, `onUserScrollStarted`), all defaulted, so every other call site compiles
     unchanged.
- **One existing behaviour changed, deliberately.** The `activeSentenceIndex` effect used to
  call `lexiHighlightSentence(idx, true)`, i.e. it painted the highlight *and* scrolled to it
  with `block:'center'`. It now passes `false`. Two scrollers for one sentence advance would
  fight each other; painting and moving are separate jobs from here on. The highlight itself
  is unchanged.
- **Debounce.** The follow target is set 120 ms after the last sentence change, so a fast
  advance collapses into one scroll instead of a stack of them.
- **Deliberately not done.** No left accent rule on the current paragraph (the brief makes it
  conditional on testing). No change to the docked bar, the appearance bar or the More menu.
  The reader still restores by pixel offset on entry (14C); following takes over only once
  playback starts.

## Phase 15.3 — the docked bar's X stops playback (record written after the fact)

- **Cause.** The X on the reader's docked TTS bar called `onCollapseToAppearance`, which only
  hid the bar and returned to the appearance bar. Audio kept playing, and the reader had
  pause but no stop.
- **Fix, applied as `patches/lexi-voice-clone-stop-tts`.** Not written by the agent; recorded
  here because this log is the authoritative history and the change touched four files.
  `ReaderViewModel.stopTtsPlayback()` copies the TTS chapter and sentence into the in-memory
  book, clears `jumpHighlightSentenceIndex` and sends `TtsPlaybackService.ACTION_STOP`;
  `ReaderAudioPlayerDockedBar`'s parameter is renamed `onStopAndClose`; `ReaderScreen`'s
  lambda calls it, clears `followEnabled` and hides the bar; the icon's content description
  now reads "Stop and close TTS player".
- **The stop path it lands in, verified by reading** (the service was not modified):
  `ACTION_STOP` → `stopPlaybackAndService()`, which clears `isActive`, `isPlaying`,
  `sourceType` and `bookId`, drops the overlay, removes the foreground notification and
  deactivates the media session. No half-stopped state is left behind.
- **Deliberately not done.** The position at stop is not written to the database: it reaches
  the DB only when the reader is left through back, which calls `saveScrollProgress`.
  Stopping and then killing the process loses it. Recorded, not fixed. The collapse-to-
  appearance route is now the centre tap alone, which is intended.
- **Not touched: `patches/patch`.** That one-byte file is the placeholder that keeps the
  `patches/` folder in git, because git does not track an empty directory. It stays.

## Phase 15.4 — re-entering the reader no longer rebuilds the chapter

- **Cause, from the 14B log.** Every entry printed three `chapter load` lines (`idx=3`,
  `idx=0`, `idx=3`). The middle one was not a load: `openBook()` starts with
  `_uiState.value = ReaderUiState(isLoading = true)`, and that nulls `webChapterPayload`. The
  reader's `webChapterPayload != null` branch then leaves the composition, so the WebView is
  destroyed, and the chapter is parsed and rebuilt when the payload returns. The 14B log line
  keyed on `(currentChapterIndex, webChapterPayload)`, so it printed the wipe as if it were a
  load — that was the instrumentation being too coarse, not a third load.
- **Fix.** `openBook()` keeps the state it already has when the same book is loaded
  (`previous.copy(isLoading = true)` instead of a fresh `ReaderUiState`), so the payload
  survives the re-open and the WebView stays mounted. The payload that comes back is
  byte-identical, so `contentKey` is unchanged and the WebView does not reload.
- **Effect.** One entry now costs one `openBook` instead of a WebView teardown and rebuild,
  and the reading position is no longer thrown away on the way back from Export edited book.
  14C's density fix stays as the safety net for the paths that do still restore — rotation
  and a cold open.
- **Deliberately not done.** `EpubParser.parseBookStructure` still runs on every entry: a full
  EPUB structure parse, not just a chapter load. Skipping it when the same book is already
  open is the next step if entry still feels slow, but it changes when the book row is
  refreshed from the database (finished flag, shelf, title), so it deserves its own patch.
  Nothing else in `openBook` was reordered, and `patches/patch` is untouched.

## Phase 15.5 — the ON_START permission refresh referenced a name that does not exist

- **Cause, from the build.** Both flavours failed at the same place:
  `MainActivity.kt:418:72 Unresolved reference 'activity'`. The overlay patch
  (`0002-overlay-restore-the-original-floating-bubble-and-col`) added a permission refresh to
  the activity lifecycle observer inside `LexiVoiceAppRoot` and passed `activity`. That
  composable has no such handle — it declares `val context = LocalContext.current` — and
  nothing else in the file defines `activity`. Every other mention is an import or a comment.
- **Fix.** Pass `context`. `refreshOverlayPermission(context: Context)` only calls
  `Settings.canDrawOverlays(context)`, so the behaviour is identical: in an Activity-hosted
  composition `LocalContext` is that Activity.
- **Checked before shipping.** It is the only unresolved name the compiler reported, and the
  only `activity` reference in the file. The new `setPlayerSurface` API has three call sites
  (`reader_docked_bar`, `quick_listen_docked_bar`, `audiobook_player`), each a
  register/`onDispose` pair, and no stale `setReaderActive` callers are left anywhere.
  `InAppFloatingTtsPopup` returns early on `activeSource == NONE`, so mounting it
  unconditionally is safe — it draws nothing when there is no session.
- **Deliberately not done.** Nothing else in that patch was touched. Its behaviour — bubble
  first, popup only as the no-permission fallback, screens registering their own transport —
  is the author's design and this patch only makes it compile.

## Phase 15.6 — Paged mode remembers its place across restarts

- **Cause.** `chapterProgressRatio` lived in `rememberSaveable`, which survives a rotation, a
  mode switch and a chapter change inside a session but not a process death. Reopening a book
  in Paged mode therefore started at the top of the chapter — "my page is lost when I come
  back". Continuous Flow was unaffected: it restores from `scrollOffset`, which was always
  persisted.
- **Fix.** The paged place is persisted beside the scroll one, as the README for 0003
  suggested: `BookEntity.pagedRatio` (0f..1f, `-1f` = never read in Paged mode), database
  12 → 13 with an additive `ALTER TABLE books ADD COLUMN pagedRatio REAL NOT NULL DEFAULT
  -1.0`, `BookDao.updatePagedRatio`, `LibraryRepository.updatePagedRatio`, and two writers in
  `ReaderViewModel` — `savePagedRatio` (debounced 400 ms, so a fast flick does not put a
  database write behind every page) and `flushPagedRatio` (immediate, for leaving the reader).
- **Restore.** The `rememberSaveable` initialiser seeds from `book.pagedRatio`, behind two
  guards: the book row's chapter must be the chapter on screen (on a chapter change the row is
  stale and the new chapter must start at the top), and the mode must be PAGED (in Continuous
  Flow the ratio is fed to the scroll surface through `scrollFractionTrigger`, so seeding it
  there would be a jump to a place the reader never chose in that mode).
- **What is written when.** Every paged page turn (debounced), a chapter change (0 for the new
  chapter, immediately — so a TOC jump cannot leave the previous chapter's ratio attached to a
  new chapter index), and both ways out of the reader (back button and the top-bar arrow),
  where it is flushed beside `saveScrollProgress`.
- **Checked.** Table name, column name, nullability and default match between the entity and
  the migration; `exportSchema = false`, so no schema JSON to regenerate; every `BookEntity`
  construction uses named arguments, so the new field cannot shift a positional one; six files
  brace/paren balanced with literals stripped.
- **Deliberately not done.** The ratio is not cleared when the reader switches to Continuous
  Flow: it is the last *paged* place, and switching back is expected to return there. A book
  that has never been read in Paged mode keeps `-1f` and starts at the top, which is the old
  behaviour. `BackupSyncRepository` does not carry the ratio, so a restore from backup keeps
  the scroll place and drops the paged one.

## Phase 15.7 — the paged engine's scroll callback was assigned to the parameter, not the view

- **Cause, from the build.** Both flavours failed at `EpubWebView.kt:1008:1`, "'val' cannot be
  reassigned". 0003 added a composable parameter `onScrollFractionChanged: (Float) -> Unit`
  and, in the same patch, wired the WebView's own callback inside the factory's `apply { }`
  block with `onScrollFractionChanged = { fraction -> ... }`. Inside that block an unqualified
  name binds to the enclosing parameter — a `val` — instead of the receiver's
  `var onScrollFractionChanged`, so the assignment was rejected. The view's property was never
  being wired at all: the compile error was the only reason it did not silently do nothing.
- **Fix.** `this.onScrollFractionChanged = { ... }`, which is the pattern the file already uses
  three lines below for `onCenterTapped` — the same collision, solved the same way when that
  callback was added.
- **Checked.** The parameter list and every assignment inside the `apply` block were compared
  by name: `onScrollFractionChanged` is the only assignment whose name is also a parameter.
  `onScrollPositionChanged`, `onPullStateChanged`, `onPullTriggered`, `onFlipPageRequested` and
  the `*Callback` properties have no parameter of that name, and `wv.onScrollFractionChanged =
  null` in the teardown path was already qualified.
- **Deliberately not done.** The parameter and the property keep their names. Renaming either
  would touch the reader's call site for no benefit, and the qualifier is what the file already
  does for the neighbouring callback.

## Phase 15.8 — one chapter per real chapter, and every stored chapter index migrated

- **Cause.** `parseBookStructure` built one `EpubChapterSummary` per spine document. A converter
  that splits a long chapter into `…_part1.xhtml`, `…_scare_1.xhtml`, `…_part2.xhtml` therefore
  made a 407-chapter novel a 692-chapter book: the reader said "Chapter 4 of 692" on the page
  titled "Chapter 1 - Orientation", and one chapter page-turned as if its fragments were separate
  chapters. Patch 0026 fixed the *label* only, because renumbering the list breaks every stored
  chapter index. This is the full version, including that migration.
- **Parser.** `buildChapterList` walks the spine once: a document the contents list starts a
  chapter, every following document the contents do not list is appended to it, and documents
  before the first contents entry that names a chapter are front matter (kept in the list, not
  numbered). Merging only happens when a contents entry actually names a chapter — with no NCX and
  no nav, or a contents list without a chapter in it, the result is one summary per document,
  exactly as before.
- **Loader.** `loadChapterXhtmlRaw`, `loadChapterForWebView` and `loadChapterContent` take
  `continuationHrefs` and append each continuation's **body** to the chapter's own document.
  The first document keeps its `<head>`, so its stylesheet and the payload's base URL still apply
  to the whole chapter; a continuation's relative `src`/`href` is rewritten into the equivalent
  path from the first document's folder. A repeated chapter heading at the top of a continuation
  is dropped — it appeared in the middle of the chapter's own text and shifted every sentence
  after it by one. Each continuation's first block gets `id="lexi-doc-N"`, so a contents entry
  that points at a fragment can scroll to where that fragment begins.
- **Consumers.** All seven reader load sites, neighbour preload, TTS chapter load, the M4b
  read-along payload, the cast scan (both the raw read and the `loadChapterForWebView` fallback)
  and the export pipeline (`SelectableExportChapter.hrefs` → `ExportChapterRequest.hrefs` →
  `AudioExportService`'s `EpubChapterSummary`) now pass the full list. `EpubWebView` needed no
  change: it never read `chapter.href`; neighbours arrive as payloads from the view model.
- **Migration.** `ChapterIndexMigrator` runs once from `Application.onCreate` and translates
  `books.currentChapterIndex`, `books.currentSentenceIndex`, `books.scrollOffset`,
  `bookmarks.chapterIndex`/`sentenceIndex` and every `sync_map*.json` of the audiobooks exported
  from the book, then drops `chapter_speaker_scripts` for that book (cheap to rebuild, and both of
  its keys just moved). Old index → document → merged index is recoverable because the merged list
  keeps every document in spine order, so flattening `hrefs` *is* the old list; a per-book snapshot
  under `filesDir/chapterIndexSnapshot` records the order the indices were written for and is what
  makes a re-run after an interrupted migration harmless.
- **Sentence indices.** They are chapter-local, so they had to move with the chapter. Bookmarks and
  sync entries are matched **by text** — a bookmark's `selectedText`, a sync entry's sentence text —
  because dropping a repeated heading shifts the count by one; the reading position has no text, so
  it uses the fragment's start as the offset and is clamped into the merged chapter. When a chapter
  now starts in a different document, `scrollOffset` goes to 0 and `pagedRatio` to `-1f`: a pixel
  offset into the old page points at nothing.
- **Audiobook sync.** Every `sync_map*.json` in the folder is rewritten, not only `sync_map.json`,
  because the folder scan merges all of them by chapter index and a stale duplicate would merge the
  old numbering back in. The consolidated map and the flattened timeline file the player reads are
  rebuilt from the rewritten maps. An audiobook whose map cannot be read, or whose chapters cannot
  be mapped, has `sourceEpubKey` cleared rather than left pointing at a chapter that moved.
  `SyncMapMerger` now keys chapters by `(chapterIndex, fileName)` rather than `chapterIndex`: one
  merged chapter is several MP3s sharing its index, and keying by index alone dropped every file
  after the first, which would have cut read-along off half-way through 86 chapters of the fixture
  book on the next folder scan.
- **Checked.** `parseBookStructure` mirrored in Python over the 25 MB fixture: 692 spine documents,
  409 contents entries, 3 front matter, 407 story chapters, 86 split chapters, every document
  rendered exactly once and in order; chapter 20's three fragments all present, heading once. Unit
  test `splitChapterMergesIntoOneChapterWithEveryFragment` builds a split-chapter EPUB and asserts
  the merge, the heading drop, both fragments in the rendered payload, and that a caller which
  passes no continuations still reads the first document alone.
- **Deliberately not done.** The migration ships in the same release as the parser change rather
  than a release earlier: the snapshot is not needed for correctness here, only as a record for the
  next renumbering. `chapter_speaker_scripts` are dropped, not translated. The audiobook's own
  chapter list (`chaptersJson`, the MP3 files) is untouched — those are audio chapters; only the
  EPUB-facing indices in the sync map move.

## Phase 15.9 — every chapter said "Front matter" in the bottom bar

- **Symptom.** `The_Nebula_s_Civilization.epub` read "Front matter · N%" in the bottom bar on every
  page instead of "Chapter N of 334".
- **Cause.** Front matter was "everything before the first document whose contents label matches
  `^(chapter|part|prologue|…)`". That book labels its chapters "1. Practice Game, Until Now" …
  "330. …", and only its last four entries read "Chapter 329"–"Chapter 332", so the first match was
  document 332 of 338: 332 documents became front matter and 4 became chapters.
  `What_Should_I_Do_If_the_Me_Inside_the_Simulator_Wants_to_Tea.epub` is the other half of the same
  bug — every label there is a bare number, nothing matched, so its cover, synopsis, title page and
  table of contents were chapters 1–4.
- **Fix.** `CHAPTER_TITLE` also accepts a bare number or a roman numeral followed by a separator
  ("1. …", "12 — …", "IV. …"), which is how most translated web novels label a chapter.
  `frontMatterCount` bounds the front-matter run to `(spineSize / 10).coerceIn(3, 30)` documents: a
  first-chapter label past that is not trusted, and the book is read with no front matter at all
  rather than losing every chapter number.
- **Checked.** All three fixtures through the same rules: Ghost Story unchanged (3 front matter,
  407 chapters, 86 split); Nebula 4 front matter + 334 chapters; Simulator 4 front matter + 444
  chapters. Two unit tests — numbered labels find the first chapter, and a lone late "Chapter 9"
  leaves 6 chapters and no front matter.
- **Deliberately not done.** The test is still a title heuristic. A contents list with no
  chapter-shaped label at all gets no front matter and no merging, which is the old behaviour and
  cannot mislabel a chapter.
