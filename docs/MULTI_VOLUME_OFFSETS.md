# Multi-volume maps: what is done, what is deferred

A map recorded against one volume carries `chapterIndex` 0..98 because that volume's EPUB
started at 0. The book here is the whole novel, so playing volume 2 used to write "chapter 0"
into a book whose chapter 99 was on screen — the reading position, the read-along highlight
and "continue where I left off" all inherited the wrong number.

## Done

- `BookSyncMap.chapterOffset` and `BookSyncMap.sentenceOffset`, both defaulting to 0, so every
  map written before this keeps working unchanged. They are written only when non-zero, which
  leaves a whole-book map byte-identical to what it was.
- `MapIndexConversion` — pure functions, and `toBookSpace(map)` as the single place the offset
  is applied. It clears the offset on the way out, so a second pass cannot shift twice.
- Applied once, where a map becomes the timeline the player reads: `importFolderWithSyncMap`
  and `registerExportedMp3Folder`. Nothing downstream adjusts a number on its own, and
  `M4bPlaybackService.persistProgressNow` needs no change because the segments it writes from
  already carry book numbers.
- `SyncMapMerger.merge` renumbers every map into book chapters **before** merging. Two volumes
  both start at their own chapter 0, so merging them as they are collides chapter 0 with
  chapter 0, and applying one map's offset to the merged result moves the other volume's
  chapters. The merged map therefore carries no offset: it is whole-book by construction.
- Carried, not dropped, by the other rebuilders: `mergeChapterIntoSyncMap`,
  `buildBookSyncMapFromDirectMp3s`, `buildBookSyncMapFromSafMp3s`. A rebuild that silently
  reset the offset would put the position back where it started.

## Duplicate library entries

Importing a folder as one audiobook can leave the standalone rows an earlier scan made for the
same files. Those rows are **counted and reported, never deleted**. The only thing that would
justify deleting one is proof that the scan created it and nobody touched it, and the row
carries no such proof: an unlinked entry sitting at 0:00 is equally what a manual import looks
like, and equally what a book looks like after the user dragged it back to the start.

What changed instead is creation. All three scan paths — direct directory, SAF tree, MediaStore
— now ask `FolderSyncMapImport.shouldCreateStandaloneRow` before adding a row, and a file that
an existing folder audiobook already plays gets none. That is what stops a refresh from
re-splitting one book into N+1 entries.

Those checks compare **file identity, not uri strings**. The same `.m4b` is an absolute path to
the directory scan, a `content://…/document/…` uri to the folder picker, and a `media/<id>` uri
to MediaStore, so a string comparison says "different files" about one file — and the guard
missed, and the leftover count came out short. `AudioFileIdentity` reduces every route to
storage volume plus path inside it:

- `/storage/0000-0000/A/B.m4b` → `0000-0000:a/b.m4b`
- `content://…/document/0000-0000%3AA%2FB.m4b` → the same key, after percent-decoding
- `/storage/emulated/0/…` and `/sdcard/…` and SAF's `primary:` → `primary:a/b.m4b`, which is
  also what MediaStore's `external_primary` plus `RELATIVE_PATH` gives

Deliberately not the file name alone: every volume of a series has a `Vol 1.m4b`. Two files with
the same name in different folders, or on different volumes, stay two files. A uri the app
cannot resolve (a bare MediaStore id, a blank string) is never matched — it falls back to the
old behaviour rather than guessing.

Three places needed this, not just the guard:

- **MediaStore grouping.** Results used to be grouped by name + size before any check ran, so
  two different `Vol 1.m4b` files of the same size collapsed into one group and the old
  stray-row cleanup deleted one file's library entry as the other's duplicate. Grouping is now
  by identity, and an unknown identity falls back to its own uri so it never groups with
  anything.
- **The leftover count.** Rows written by the MediaStore scan store only an id, which names no
  path. `resolveAudioIdentity` reads the row's own `DISPLAY_NAME`, `RELATIVE_PATH` and
  `VOLUME_NAME` before counting it, so those rows are counted instead of silently skipped. Before
  Android 10 those columns do not exist, the identity stays unknown, and the row is neither
  counted nor removed.

## The scan never deletes an existing entry

Identity matching exists to stop a duplicate being *created*. It is not a licence to decide which
of two existing entries survives, so no scan path deletes a row for the same audio any more:

- The MediaStore stray-row cleanup is gone. The row at the other collection's uri may be the only
  one carrying the EPUB link or the saved position, and losing it costs both.
- The title-and-duration dedupe still runs, but it will not remove a row that is linked to a book
  or has a saved position.
- A standalone `.mp3` row superseded by its folder audiobook is only cleared when it is neither
  linked nor played.

An unknown identity is also no longer guessed at: `AudioFileIdentity.fromMediaStore` requires both
the volume and the relative path. A missing volume used to default to internal storage and a
missing path to that volume's root, which invented a location and could match a file nobody said
this was.

## Deferred, with the reason

1. **Which volume is active for a book.** `BookScreen` still takes the first audiobook linked
   to the book's `fileKey`. Picking the one whose chapter range contains the book's current
   chapter needs the offset stored on `AudiobookEntity`, which is a Room column and a schema
   migration — out of scope for a patch that could not be compiled here.
2. **Per-volume finished state.** `AudiobookEntity` has `lastPositionMs` and `durationMs` but
   no `isFinished`; a Listen badge needs the same migration as (1).
3. **Switching volumes while another plays.** Depends on (1): there is no stored "active"
   volume to switch between.

## Testing it on a device

Import a volume-relative map (one whose first chapter is 0 while the book is the whole novel),
set `chapterOffset` to that volume's first book chapter, play into the middle of a chapter,
then open the EPUB. The reader should land on the chapter being narrated, not on chapter 0.
`MapIndexConversionTest` covers the conversion itself; `FolderSyncMapImportTest` covers which
scan rows the import may clear and which it must leave alone.

## Refresh, ambiguity, linking and navigation

Four ways the import could still lose or misplace a book, and what each now does:

- **Refresh kept deleting an imported group.** The cleanup for folders under `Music/`,
  `Ringtones/` and the like removes folder audiobooks that are not watched folders — and the
  import button is not a watched folder. A row that carries its own map (`syncJsonPath`), a book
  link or a saved position is now preserved: that is a decision the user made, not scan debris.
- **Audio repair took the first name match.** Two volumes both hold a `Vol 1.m4b`, so the first
  walk-order match could bind the wrong book. Every match is collected now, and the import
  proceeds only on exactly one; two or more is reported as `AmbiguousAudio` with the names, and
  nothing is written.
- **The EPUB fallback picked the most recently opened edition.** It now requires an exact key, or
  a file name carried by exactly one book, or a title carried by exactly one book. Anything else
  opens the picker.
- **"Import without a book" did not unlink.** The shared upsert reads a null as "keep what was
  there", which is right for every other caller. This import path clears the link itself
  afterwards, and clears the stale sync path when the new map has no sentence timings. No other
  caller changes behaviour.
- **The chapter list shrank to one entry per file.** `M4bPlaybackService` used to replace the
  chapter list with the file list whenever the counts differed, so 441 chapters became five
  parts. The map's chapters are now always the navigation list; the files are only what gets
  seeked and resumed, and the chapter for the current position is found from the timeline rather
  than from the media item index.
- **A map that returns to an earlier file (`A → B → A`) is refused.** One range per file cannot
  represent that order — collapsing it would give A a span covering B's chapters — so the import
  fails with an explanation instead of playing it wrong.
