# Appendix B — wording sweep checklist
Every string the Master Plan's Appendix B asks Phase 7 to change, with a status column
derived by grepping the current `app/src` tree for each "current" string.

- **present** — the string is still in the source; it needs the sweep.
- **absent** — the string no longer appears; an earlier phase already renamed or removed it. Spot-check before trusting: a row whose *current* column lists several strings joined by " / " cannot be searched as one string and will read as absent.

Rows are ordered by file, then by current string.

| File | Current | New | Status |
|---|---|---|---|
| AudiobooksScreen.kt | "Audiobooks" (screen title) | "Listen" | absent |
| AudiobooksScreen.kt | "Compile to M4B" | "Build audiobook" | present |
| AudiobooksScreen.kt | "Dismiss" | "Remove from list" | present |
| AudiobooksScreen.kt | "Import .M4B" | "Import M4B" | absent |
| AudiobooksScreen.kt | "Scan Folders" / "Scan Folders for M4B and MP3 Books" | "Find audiobooks on device" | absent |
| AudiobooksScreen.kt | "Synced EPUB" | "Read-along" | absent |
| ExportChaptersActivity.kt | "Album / Series" | "Series" | present |
| ExportChaptersActivity.kt | "Embed Cover Art" | "Use a cover image" | present |
| ExportChaptersActivity.kt | "Export as Chaptered M4B Audiobook (.m4b)" | "One M4B file with chapters" | present |
| ExportChaptersActivity.kt | "Export Chapters" / "Export Audio Chapters" | "Create audiobook" | absent |
| ExportChaptersActivity.kt | "Keep individual MP3 chapter files" | "Also keep the MP3 files" | present |
| ExportChaptersActivity.kt | "M4B Audiobook Metadata & Cover Art" | "Details and cover" | absent |
| ExportChaptersActivity.kt | "Output & Export" | "Next: output & details" | present |
| ExportChaptersActivity.kt | "Output Folder & Audiobook Settings" | "Output & details" | absent |
| ExportChaptersActivity.kt | "Pause Live TTS Before Exporting?" | "Read aloud is playing" | absent |
| ExportChaptersActivity.kt | "Pause TTS & Start Export" / "Export Anyway" | "Pause and start" / "Start anyway" | absent |
| ExportChaptersActivity.kt | "Range" | "Select a range" | present |
| ExportChaptersActivity.kt | "Start Export (N Ch → MP3 + M4B)" | "Start export" | absent |
| ExportChaptersActivity.kt | "Sync audio with EPUB read-along" | "Keep text and audio in step" | present |
| ExportChaptersActivity.kt | "Tip: Long-press any chapter and drag…" | "Tip: press and hold a chapter, then drag to select several." | absent |
| ExportChaptersActivity.kt, strings.xml | "Select All" / "Deselect All" | "Select all" / "Deselect all" | absent |
| FoldersAndPermissionsScreen.kt | "Direct Path" | "Add a path directly" | present |
| FoldersAndPermissionsScreen.kt | "Manage Folders" | "Book folders" | present |
| FoldersAndPermissionsScreen.kt | "Pick Folder (SAF)" | "Add a folder" | absent |
| FoldersAndPermissionsScreen.kt | "Sync All Folders" | "Refresh all folders" | absent |
| FoldersAndPermissionsScreen.kt | "Watched Folders (N)" | "Folders (N)" | absent |
| LibraryScreen.kt | "Add Folder" | "Add a folder" | absent |
| LibraryScreen.kt | "All Books" (chip) | removed | absent |
| LibraryScreen.kt | "All Progress" / "Not Started" / "In Progress" / "Finished" | "All" / "Not started" / "In progress" / "Finished" | absent |
| LibraryScreen.kt | "Create a duplicate EPUB with active text rules applied" | "Save a copy with your text replacements applied" | absent |
| LibraryScreen.kt | "Delete Book" | "Delete book" | present |
| LibraryScreen.kt | "Delete File Permanently" | "Delete the file from this device" | present |
| LibraryScreen.kt | "LexiVoice Library" | "Library" | absent |
| LibraryScreen.kt | "N book(s) • M folder(s)" | "N books · M folders" (singular/plural handled) | absent |
| LibraryScreen.kt | "Open EPUB" | "Import an EPUB file" | absent |
| LibraryScreen.kt | "Refresh library" (duplicate dialog) | "Refresh this book" | absent |
| LibraryScreen.kt | "Remove from Library Only" | "Remove from library" | present |
| LibraryScreen.kt | "Scan Device" | "Find books on device" | absent |
| LibraryScreen.kt, ReaderScreen.kt | "Export Edited EPUB" | "Export edited book" | present |
| M4bBuilderScreen.kt | "Compile MP3s to M4B" | "Build audiobook" | present |
| M4bBuilderScreen.kt | "Create from Custom MP3 Files" | "Add audio files" | absent |
| M4bBuilderScreen.kt | "Delete source MP3 files after M4B creation" | "Delete the source files after building" | present |
| M4bBuilderScreen.kt | "M4B Builder" | "Build from audio files" | present |
| PasteAndSpeakScreen.kt | "Audio / Clip Title" | "Title" | absent |
| PasteAndSpeakScreen.kt | "Export Audio (MP3)" | "Export MP3" | absent |
| PasteAndSpeakScreen.kt | "Paste & Speak" | "Quick Listen" | present |
| PasteAndSpeakScreen.kt | "Speak Aloud" | "Read aloud" | absent |
| PreferencesRepository.kt enums | "Paged" / "Scroll" | "Page by page" / "Continuous scroll" | absent |
| ReaderAppearanceComponents.kt | "Custom Reader CSS" | "Custom book styling (advanced)" | present |
| ReaderAppearanceComponents.kt | "Follow Original Book Styling" | "Use the book's own formatting" | present |
| ReaderScreen.kt | "Bookmarks & Highlights (N)" | "Bookmarks & highlights (N)" | absent |
| ReaderScreen.kt | "Edited Terms (N)" | "Text replacements (N)" | absent |
| ReaderScreen.kt | "Highlights (N)" | removed (merged) | absent |
| ReaderScreen.kt | "Open Synced Audiobook" | "Read-along audiobook" | absent |
| ReaderScreen.kt | "Pronunciation Rules" | "Text & pronunciation rules" | present |
| ReaderScreen.kt | "Read Aloud" | "Read aloud" | absent |
| ReaderScreen.kt | "Reader Settings" | "Display settings" | present |
| ReaderScreen.kt, strings.xml | "Export Audio (MP3 / M4B)" | "Create audiobook" | present |
| ReaderSettingsHub.kt | "Blank fields leave the original value untouched." | "Leave a field blank to keep the original." | present |
| ReaderSettingsHub.kt | "Cover Artwork" | "Cover" | present |
| ReaderSettingsHub.kt | "Export Metadata" | "Edit book details" | present |
| ReaderSettingsHub.kt | "Use the built-in checker instead" | "Use the built-in check" | present |
| ReaderSettingsHub.kt | "Validate with EPUBCheck?" | "Check the exported file" | present |
| SettingsScreen.kt | "Audiobook Auto-Discovery" | "Find audiobooks automatically" | present |
| SettingsScreen.kt | "Backup & Sync (Rules, Highlights & Progress)" | "Backup & restore" | absent |
| SettingsScreen.kt | "Battery Optimization (Unrestricted Background)" | "Keep running in the background" | present |
| SettingsScreen.kt | "Check for Updates" | "Check for updates" | present |
| SettingsScreen.kt | "Default Engine, Language & Voice" | "Voice and engine" | present |
| SettingsScreen.kt | "Enable Floating Playback Overlay" | "Show the floating player" | present |
| SettingsScreen.kt | "Floating Overlay Controls" | "Floating player" | absent |
| SettingsScreen.kt | "Full-Device Book Scanning" | "Find books anywhere on the device" | present |
| SettingsScreen.kt | "Notifications (Media & Batch Export)" | "Notifications" | present |
| SettingsScreen.kt | "Rules" (button) | "Manage" | absent |
| SettingsScreen.kt | "Saved Audio Export Folders" | "Where exports are saved" | absent |
| SettingsScreen.kt | "Show Folder Categories in Library" | "Show folder filters in the library" | present |
| SettingsScreen.kt, ReaderSettingsHub.kt | "Volume Keys Turn Pages" | "Volume keys turn pages" | present |
| SettingsScreen.kt, SpeakingTextProcessScreen.kt, MainActivity drawer subtitle | "Speaking Text Process" | "Text & pronunciation rules" | present |
| SpeakingTextProcessScreen.kt | "Add Pronunciation Rule" | "Add rule" | present |
| SpeakingTextProcessScreen.kt | "Apply Rule To: TTS & Audio Export" | "Spoken" | absent |
| SpeakingTextProcessScreen.kt | "Book Filter / Target" | "Showing" | present |
| SpeakingTextProcessScreen.kt | "Global — All Books" / "This Book Only" | "All books" / "This book" | absent |
| SpeakingTextProcessScreen.kt | "Replacement Text (Speak / Display As)" | "Replacement" | present |
| strings.xml | `tab_audiobooks` = "Audiobooks" | "Listen" | present |
| strings.xml | `tab_folders` = "Manage Folders" | "Book folders" | present |
| strings.xml | `tab_m4b_builder` = "M4B Builder" | "Build from audio files" | present |
| strings.xml | `tab_paste_speak` = "Paste & Speak" | "Quick Listen" | present |

**46 of 86** strings are still present.
