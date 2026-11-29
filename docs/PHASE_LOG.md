# Phase log

Deviations from the Master Plan, one bullet each. The plan document is not edited.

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
