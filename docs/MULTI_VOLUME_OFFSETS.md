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

## Which volume, and when it is finished

Both needed a stored answer, so `AudiobookEntity` gained two columns in schema version 14
(`MIGRATION_13_14`, two `ALTER TABLE … ADD COLUMN` with defaults, so no backfill and no
destructive fallback):

- `chapterOffset` — the book chapter this audiobook starts at. 0 for a whole-book audiobook,
  99 for volume 2 of a novel numbered across volumes. Never written by `updateAudiobookContent`,
  which the rescans use, so a scan that knows nothing about volumes cannot reset it.

  Who writes it differs, and the difference matters:

  - `importFolderWithSyncMap` writes it **always**, zero included. Re-importing a whole-book map
    over a volume that started at 99 has to clear the 99, and a "write only if non-zero" guard
    leaves the row claiming a volume it no longer is.
  - `registerExportedMp3Folder` writes it only when non-zero. That path also runs from the folder
    scan, which rebuilds the map from the files and can only carry an offset it was handed — so
    a 0 there may mean "unknown", and writing it would wipe a real offset.
- `isFinished` — per volume, written where the position is written
  (`updateFinishedFromPosition`), so the badge cannot drift from the saved place.

`VolumeProgressRules` holds the two decisions as pure functions:

- `activeVolume(volumes, bookChapterIndex)` picks the volume whose chapter range contains the
  chapter the book is open at, falling back to the one played most recently. `BookScreen` uses
  it instead of `firstOrNull`, which opened volume 1 of a book sitting at chapter 103.
- `finishedAfter(wasFinished, position, duration)` turns the flag on at the end, clears it when
  the user rewinds more than ten seconds, and leaves it alone in between — a one-second scrub
  at the end must not flip the badge on and off.

Listen shows a **Finished** chip per volume, and opening a different volume of the book that is
playing asks first, naming the chapter the reading position will move to and saying that the
volume being listened to keeps its own place.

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

## Two more things the scan was still doing

- **It collapsed rows by title and duration.** Two recordings of one novel share a title and
  can round to the same duration, so the "keep the richest" pass could delete a different
  edition sitting unlinked at 0:00. That pass is gone. Duplicates are prevented where rows are
  created, by file identity; nothing removes a row the user may have imported, linked or played.
- **A replacement map without timings kept the old timing file.** The import now decides the
  timing file from its own map (`syncPathAfterImport`) and writes that answer explicitly, path
  or clear, because the shared upsert reads a null as "keep the old value" — which pointed the
  reader at sentence times for audio that had been replaced.

## What an offset does not mean

`chapterOffset: 0` says the audiobook's first chapter is book chapter 1. It says nothing about
where the user is. Re-importing never resets the listening position (the row keeps
`lastPositionMs` and `lastPlayedAt`) and never touches the book's reading position; a position
moves only when the user moves it, or when a matched sentence is played.

The corollary is that the book's place is written only from a sentence that **contains** the
position — `startMs <= position < endMs`. Two separate traps, both fixed:

- The player used to fall back to the audiobook's own chapter index when no segment covered the
  position, which is exactly the state a map re-imported without timings leaves behind.
- `findSegmentAtPosition` answers with the nearest *earlier* sentence, so that the subtitle box
  keeps showing something through an intro or a gap. That answer is right for display and wrong
  for a bookmark: it records a line that has not started. `findSegmentContaining` is the strict
  lookup, and only the bookmark write uses it; display and audiobook resume keep the lenient one.

Without a containing sentence the link and the audiobook's own progress are kept, and the
book's place is left alone.

## Importing with no library at all

"Import without a book" is available even when the library holds no EPUBs. The picker used to be
replaced by a message in that case, which left the folder impossible to add until something
unrelated had been imported first. The audiobook still plays and still records its own position;
only read-along has nothing to attach to until a book is linked.
