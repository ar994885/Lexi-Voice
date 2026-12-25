# Edit book text and pronunciation

Follow-up to the 70-file BookFlow reader-options patch for the uploaded Clone main
f5b18924643a092912cf125b0bc8212a51467c5d. Apply the BookFlow patch first. This
follow-up does not touch the build configuration, media services, character cast,
audio export, or source EPUBs.

## Reader text edits
- Select text in the reader and tap Edit. The same dialog supports Selected text
  (default) and This book. A selection within an eligible paragraph can span
  words, punctuation and sentence boundaries without inventing a new audio ID.
  Expand to the whole paragraph from the same dialog if needed.
- Manage edits under Edit book text: Selected text includes word, range and
  paragraph records; This book is for repeated matches. Existing WORD and
  PARAGRAPH records are retained, not migrated or deleted. New RANGE records
  use the existing fields: exact original normalized paragraph, source XHTML
  path, paragraph ordinal, UTF-16 range, and literal replacement. No Room
  schema increment is necessary.
- A local replacement claims the location first and is protected from book-wide
  replacements. Compatible disjoint legacy WORD edits and new ranges coexist.
  Conflicting or stale anchors do not guess another repeated occurrence.
  Full paragraph edits claim that paragraph; disjoint range edits only protect
  their own text. Reader, search and edited EPUB export use the same precedence.
- Selection maps back to original text, including full length-changing
  book-wide substitutions when the reconstructed display matches exactly.
  Partial selections of substitutions or unsupported markup are not guessed.
  Protected links, ruby, images and semantic/speaker tags keep the existing
  safe-edit restrictions. Legacy exact single-sentence word editing remains
  available where a source range can be verified.
- Backup imports preserve location identity; overlapping imports do not replace
  an existing local edit. Range replacement text and empty replacements are
  kept literally. Use the newer app for new RANGE records; an older version
  does not understand that scope.
- A changed visual passage may no longer match the original spoken word timing;
  the underlying sentence IDs, spoken text, cast and audio are unchanged.

## Pronunciation
New pronunciation rules only affect speech. The dialog says Original word or
phrase, Speak as, Test Pronunciation, and Apply to (all books or one book).
The old Shown switch is absent from the normal rule editor; TERM records do not
appear in pronunciation management. Existing mixed/display-only rules are kept
under Previous display rules, with their old controls intact. No automatic
conversion, deletion or change to their effect. Backup import/export remains.

## Device smoke tests
1. Select the second of three identical terms, make a local edit. Set a
   different book-wide replacement of the original term, in either creation
   order. The first/third use the broad rule, second uses the local edit.
2. Select a phrase spanning two sentences. Expand to paragraph or edit only
   the selected phrase. Add a second disjoint edit to the same paragraph.
   Check formatting, both reading modes, reopen, search, EPUB copy, and TTS.
3. Select a whole book-wide substitution that changed length. Confirm selected
   source is correct. Unsupported/ambiguous selection must not edit a random
   occurrence. Disable/remove an existing local edit and verify the broad rule
   becomes visible again.
4. Existing word and paragraph rows are listed together, editable and
   reversible. Restore a backup with distinct ranges and repeated names.
5. Add a new pronunciation rule and test its voice. It must not change reader
   display. Existing mixed/legacy display rules remain accessible in their
   explicitly separate view; check book/global filtering and backup actions.
6. On both reader modes, test a selection crossing inline formatting, and make
   sure normal highlights, tap/scroll/page gestures and actual headset
   playback remain intact.

## Customizable reader toolbars and repaired Book details routes

- More → Customize toolbars: move any existing reader action into Top bar, Bottom
  bar or Menu only, and reorder pinned actions. Default matches the existing
  three top icons and six bottom controls. Apply commits the whole draft at once.
- Disable the seek bar to remove its entire slider and arrows. Previous/next,
  mode, search, themes, character cast, book edits, pronunciation, marks and all
  other actions remain available in More regardless of placement. Back and More
  stay visible. Extra pinned controls scroll horizontally; empty bottom bars
  leave no empty capsule. The audio-player dock is not changed.
- Toolbar settings use independent native-chrome preferences, separate from
  reader styling and page engines. They persist across books/restarts and are
  included in opt-in Reader Options backups; older backups leave them unchanged.
- Book details → Pronunciation rules now invokes the book-specific pronunciation
  screen, not an unused function reference; Bookmarks & highlights opens the
  reader with its existing Marks drawer already selected, including when empty.
- Test moving Search to bottom, Contents to top, leaving four bottom shortcuts,
  hiding the seek bar, reordering, restarting, opening every action from More
  even with no pinned shortcuts, then restoring defaults. Test both reader modes
  and make sure changing toolbars does not reflow a page or interrupt TTS. From
  Book details, tap the rules row and the saved-marks row; verify the correct
  book, empty state, and back navigation. These are device checks, not claimed
  verified solely by JVM tests.
