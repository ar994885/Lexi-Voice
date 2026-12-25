# LexiVoice — version history

A plain-language record of what each version added, fixed, removed or changed. LexiVoice is an offline-first Android EPUB reader, text-to-speech player and personal audiobook production studio.

**Last checked:** 26 December 2026. [GitHub releases](https://github.com/ar994885/Lexi-Voice/releases) · [Source code](https://github.com/ar994885/Lexi-Voice)

- **Stable:** [v0.1.0](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.1.0) is the latest published stable release.
- **Beta history:** v0.0.9-beta.1 was a published prerelease; v0.0.9-beta.2 and v0.0.9.beta.final were successful test build artifacts before v0.1.0.
- **Unreleased:** reserved for changes after v0.1.0.
- Dates below are GitHub publication dates in UTC. Older numerical suffixes are build identifiers, not separate semantic versions.
- Changes are reconstructed from release tags, source diffs, workflow runs and the supplied latest clone. They describe what is implemented in the corresponding source, not a guarantee that every feature worked on every Android device. Development-only attempts and reverted changes are not advertised as shipping features. Earlier v0.0.1/v0.0.2 are not in the available published release listing, so no history is invented for them.

## Unreleased

No changes recorded yet.

## v0.1.0 — 2026-12-25 (stable)

**Reader Experience & Audiobook Studio Overhaul**

[Release and signed APKs](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.1.0) · [Built source](https://github.com/ar994885/Lexi-Voice/commit/d56efe5bdb7081adf3561ecbc1052b405ca0a3df) · [Changes from v0.0.9](https://github.com/ar994885/Lexi-Voice/compare/v0.0.9...v0.1.0)

This release brings the accumulated beta changes and the new reader customization into stable main.

### Audiobook Studio, import and casts
- Import a folder containing MP3/M4B recordings and a sync map, including audio-only collections that do not have a linked EPUB.
- Preserve existing audio library entries on import, use stronger storage identity to distinguish files, and support reimporting the same folder without carrying obsolete offsets or timing data forward.
- Multi-volume audiobook chapter offsets and progress, linked EPUB chapter mapping, and safe handling of volumes recorded/exported on another device.
- Improved character detection, local voice assignment and verification; portable chapter speaker scripts and import/export tools with exact text matching, cast evidence and per-line provenance. Manual decisions are retained where applicable.
- Local Android TTS remains the speech engine; no Gemini expressive TTS required. Cast attribution remains heuristic and may require reviewing uncertain cases.

### Reader stability and playback
- Smoother chapter transitions in Continuous Flow and Paged mode: prepare neighboring chapters, keep the outgoing page visible until the incoming one is ready, and avoid displaying the wrong text or a black frame.
- Fixed page-turn interruptions from temporary page copies and late image/font layout changes; preserves saved page position during reopen, reflow and exit.
- Prevented stale slider/volume-key navigation commands from affecting another chapter or mode.
- Fresh TTS Play in Paged mode starts from the visible sentence, while paused Resume keeps the spoken position. Manual browsing suspends Follow, and tapping Follow returns to narration.
- Fixed paused Next/Previous chapter navigation and kept the existing audiobook, floating player and headset routing behavior.

### Reader options
- Six clearly grouped tabs: Visual, Themes, Status, Focus, Gestures and Misc; preview, reset and per-book/global preferences.
- More typography controls: publisher fonts and per-book font mapping, heading/quote/code font roles, font import, word/letter spacing, weight, width, size, line/paragraph spacing, margins, indent, ligatures, hyphenation, emphasis and optional wide-screen two-page layout.
- Customized palettes, saved themes, publisher-color overrides, paper/linen and other textures, background images/cover, opacity, warm filter, dimmer and optional subtle Library backdrop.
- Configurable reader status strip: chapter title, real Paged page count, estimated Flow/book progress, battery, clock, size and margin.
- Focus aids: bionic/first-word emphasis, reading ruler, Flow auto-scroll, annotation styling and dictionary lookup.
- Gestures: separate Flow/Paged nine-zone controls, pinch and edge font/brightness adjustment, volume direction, haptics, immersive controls and footer-corner actions.
- Navigation drawer combines Contents, Marks, Notes and Images; image gallery can save original images without overwriting same-named files.
- Book Details: favorite, rating, category, series, tags and foreground reading-time tracking; optional favorite filter.
- Reader settings backup/restore (optional display settings and book details), local diagnostics and opt-in frame measurements. No automatic cloud sync, no new telemetry, and background/font/CSS files are not transferred by the settings backup.

### Text editing and pronunciation
- Unified **Edit book text** menu: edit one selected word, phrase, line or eligible paragraph, or replace repeated matches throughout this book. Local edits win over book-wide rules even if the broad rule was added later.
- Exact location anchoring and safe markup handling; stale/ambiguous selections do not edit another occurrence by guessing. Search and separate edited-EPUB exports use the same rules.
- New pronunciation rules change speech only. Existing combined display/speech rules remain accessible under Previous display rules rather than being silently deleted. The source book and already-created audio remain unchanged.

### Interface and navigation
- Compact interface density is the default; Comfortable restores roomier spacing. The existing palette and book typography are preserved.
- Smaller app bars, cards, covers, headings, sheets and bottom navigation, with accessible touch targets and font-scale support.
- Customizable top and bottom reader toolbars: move or reorder shortcuts, hide optional seek bar, leave any action under More. Previously saved layouts are preserved.
- New default top row: Back, title, Search, Contents, Bookmark, More. Bottom: Previous, Flow/Paged, Themes, Listen, Options, Next. Seek bar is hidden by default.
- Previous/Next are icon-only fixed edges when in the bottom bar. Padding shrinks before center shortcuts become scrollable; the editor warns when shortcuts no longer fit. Text-selection More stays visible while other actions can scroll.
- Book Details pronunciation and saved marks rows now open the correct screen/book.
- Paged mode has independent native touch-coordinate tracking so enabling tap zones does not incorrectly open Contents for every tap. Flow's existing map is retained.

### Compatibility and validation
- Additive Room migrations: 13 → 14 for audio folder/volume state, 14 → 15 for annotation style and 15 → 16 for independent book profiles. Existing library entries, links, progress, casts, audio and notes are intended to remain intact.
- The final reader customization port preserves package IDs, signing, the existing audio services, media-key routing and export synthesis. Standard, Pro and FOSS editions remain available.
- The final beta (`v0.0.9.beta.final`) was [built successfully](https://github.com/ar994885/Lexi-Voice/actions/runs/51822998450) from the exact tested patch at `1628214`; Akhil reported successful device testing before merging. Main app source matches that beta.
- [Stable release build #78](https://github.com/ar994885/Lexi-Voice/actions/runs/51829396512) passed for Standard, Pro and FOSS and published the stable release. [Unit test run #87](https://github.com/ar994885/Lexi-Voice/actions/runs/51829778390) passed all three JVM edition jobs and the reader JavaScript syntax job. Earlier focused reader checks also passed (127 JS checks); these are not a substitute for every possible device test.

## v0.0.9.beta.final — 2026-12-25 (final beta build artifact)

[Signed beta build #77](https://github.com/ar994885/Lexi-Voice/actions/runs/51822998450) · [Built source](https://github.com/ar994885/Lexi-Voice/commit/1628214c3ea368cf924a0ea750a8d11cacc410fb)

- Integrated the reader options, text-editing, customizable toolbars, compact UI and independent Paged tap controls described in v0.1.0.
- All three signed APK builds passed; the developer tested the beta on a phone and approved merging. This artifact was not published as a separate GitHub release.

## v0.0.9-beta.2 — 2026-12-25 (beta build artifact)

[Successful signed beta build](https://github.com/ar994885/Lexi-Voice/actions/runs/51702214062) · [Source commit](https://github.com/ar994885/Lexi-Voice/commit/b9dde1f1e13cf849d44269ae88df8241dfb0d79c) · [Changes from beta.1 built source](https://github.com/ar994885/Lexi-Voice/compare/0d3c574f3973ca387002dca6f09a8c5ab9481a4d...b9dde1f1e13cf849d44269ae88df8241dfb0d79c)

- Improved cast verification/import/export and per-chapter speaker assignment. Portable chapter script sharing, exact text/quote matching, cast evidence and provenance; no online TTS dependency introduced.
- More capable native dialogue/gender/alias filtering and reconciliation, preserving manual decisions where appropriate. Still not a promise of perfect attribution in long MTL books.
- Reader chapter transitions: reuse prepared neighboring content, retain the previous visible page while the new chapter renders, wait for the correct display and position; prevent old-text flashes and blank frames.
- Page-turn stability: temporary page clones and late image/font reflow no longer cancel an active animation; saved page ratios survive late repagination and exit/reentry.
- More accurate page and chapter progress; prevent stale slider/volume-key commands and late callbacks from overwriting real reading positions.
- TTS in Paged mode starts from the visible sentence on fresh Play, while paused Resume retains spoken position. Manual browsing disables Follow until requested; fixed Next/Previous while paused.
- Reader and cast fixes integrated into test-cast while preserving its normal signing/flavors/fast build and media control code.
- This was built successfully, but a new physical headset test is still recommended on this exact APK.

## v0.0.9-beta.1 — 2026-12-18 (beta prerelease)

[Published prerelease](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.9-beta.1) · [Successful build](https://github.com/ar994885/Lexi-Voice/actions/runs/50359447925) · [Actual built source](https://github.com/ar994885/Lexi-Voice/commit/0d3c574f3973ca387002dca6f09a8c5ab9481a4d) · [Changes from v0.0.9](https://github.com/ar994885/Lexi-Voice/compare/v0.0.9...0d3c574f3973ca387002dca6f09a8c5ab9481a4d)

The release tag itself points elsewhere; these notes describe the verified test-cast workflow source, not the tag's main-branch tree.

- Improved local speaker/cast quality checks and filters; keeps voice assignments while reviewing uncertain candidates.
- Added explicit Listen folder + sync-map import for transferred MP3/M4B recordings, without requiring a linked EPUB.
- More reliable audio identity by storage volume/path rather than name/duration alone. Import does not delete existing single-file entries or their saved positions.
- Multi-volume support: chapter offsets, linked EPUB navigation, volume progress, reimport updates and clearing obsolete timing paths when the same folder is reimported without sentences.
- Database 13 → 14 changes add volume/import fields while retaining old links/progress; added data and import regression tests.

## v0.0.9 — 2026-12-15

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.9) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.9) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.8...v0.0.9)

- Fixed paused TTS resume across chapter/book changes: a previous chapter's sentence index cannot start a new chapter in the middle.
- Fixed resuming after the chapter-end sleep timer, invalid chapter indexes and chapter migration retrial behavior.
- Improved headset media routing and session handoffs between TTS and audiobook players, including cases where the first button resumed but subsequent presses did nothing.
- Expanded automated data/regression tests and separated testable resume/media-key decisions from Android UI/services.
- Added About LexiVoice with version, GPLv3 notice, privacy and personal/accessibility audio-export guidance; release workflow supports the distribution editions.

## v0.0.8 — 2026-12-14

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.8) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.8) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.7...v0.0.8)

- Prepared F-Droid distribution: added FOSS flavor and associated packaging/metadata.
- FOSS disables the in-app APK updater and optional downloadable EPUBCheck engine; the built-in EPUB validator remains.
- Standard and Pro builds continue to use their existing identifiers and signing.

## v0.0.7 — 2026-12-14

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.7) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.7) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-157...v0.0.7)

- Major UI redesign: four primary destinations (Library, Listen, Studio, Settings), consistent cards and navigation, Book Details, recents, clearer folder management and grouped/searchable settings.
- Studio: guided audio/edited-EPUB export screens, chapter/range selection, export history, production defaults, ongoing exports survive leaving the screen, clearer validation and file deletion controls.
- Restored Continuous Flow with a chapter-title bubble and a separate Paged engine. Six page effects (Paper Curl, Slide, Cover, Shift, Fade, Instant), adjustable speed and saved page position.
- Improved reader entry/exit, chapter pull and short pages, layout/insets at large font sizes, TTS Follow controls and docked speed/pitch controls.
- Restored floating overlay and in-app mini player handling, returning to the correct reader or audio player, without duplicating player surfaces.
- Local character voices (multicast): assign installed Android TTS engines/voices, genders, pitch and rate to characters; no Gemini expressive TTS required. Network voices may be used when the selected engine needs internet.
- Engine management: list installed engines, disable/re-enable them without hiding the settings switch; group voices by engine/language, disambiguate labels and provide diagnostic status.
- Manual chapter or whole-book cast analysis, possible-character review/add/ignore, reconciliation, clear/import/share cast JSON, and persisted speaker scripts used for playback and export. Whole-book analysis is explicitly requested, not automatically run when opening books; quality and speed still depend on the text.
- Queued TTS to reduce gaps; sentence and word-level highlights using engine range callbacks or estimated timing; shared speech-text mapping and additive word timings for exported audio.
- Audiobook cover-view karaoke and read-along word glow, with timing estimates for older maps; long read-along blocks can be divided for display without changing audio.
- Better natural chapter ordering; merges EPUB fragments that belong to the same real chapter and recognizes numbered chapter titles; migrates saved reading positions, marks and sync-map references. Front matter is not counted as story chapters.
- Added broader database and reader regression checks; fast signed test builds for development where configured.

## v0.0.6-157 — 2026-11-27

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-157) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-157) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-156...v0.0.6-157)

- One-off edits now take precedence over whole-book replacements, regardless of which was created first.
- Added Match case to Edited Terms and moved visible text editing away from the normal speech-rule editor.

## v0.0.6-156 — 2026-11-27

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-156) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-156) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-154...v0.0.6-156)

- Fixed the exporter omitting single-occurrence edits by supplying the complete set of display rules.

## v0.0.6-154 — 2026-11-27

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-154) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-154) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-153...v0.0.6-154)

- Improved single-occurrence edit anchoring by chapter and occurrence, and made the selection Edit action open the matching editor.
- Edited EPUB export now applies one-off text changes without changing every occurrence.

## v0.0.6-153 — 2026-11-27

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-153) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-153) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-151...v0.0.6-153)

- Added book-specific Edited Terms with whole-book replacements or one selected occurrence; pronunciation rules are separate.
- Added persistent edit data and backup support; improved pull resistance and reserved a dedicated edge space for the chapter ring.

## v0.0.6-151 — 2026-11-27

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-151) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-151) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-150...v0.0.6-151)

- Improved scroll chapter pulling so text selection does not activate accidentally; backward chapter changes land at the previous chapter's end.

## v0.0.6-150 — 2026-11-27

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-150) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-150) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-149...v0.0.6-150)

- Can open some malformed EPUBs with missing/broken container, package or spine data by finding HTML/XHTML documents in the archive.
- Added visual pull-to-change-chapter ring and gesture feedback.

## v0.0.6-149 — 2026-11-27

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-149) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-149) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-148...v0.0.6-149)

- Update checker selects the correct Standard or Pro APK and verifies the downloaded package identity before installation.

## v0.0.6-148 — 2026-11-27

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-148) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-148) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-147...v0.0.6-148)

- Library Add menu now distinguishes Open EPUB from Add Folder.
- If a file is already indexed by a watched folder, offers Add anyway, Refresh library or Cancel instead of silently making another entry.

## v0.0.6-147 — 2026-11-26

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-147) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-147) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-145...v0.0.6-147)

- Improved media-session ownership: stopped players no longer claim playback or steal headset buttons, and TTS reactivates its session when needed.
- Kept the reader controls and audio bar hide/show behavior consistent.

## v0.0.6-145 — 2026-11-26

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-145) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-145) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-144...v0.0.6-145)

- Restricted in-app update downloads to the project's own GitHub release assets; clarified offline-first behavior and the two explicit download features.

## v0.0.6-144 — 2026-11-26

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-144) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-144) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-143...v0.0.6-144)

- Temporarily removed Paged mode from the reader UI and migrated old Paged preferences to scrolling; it returned in v0.0.7.
- Strips brackets before TTS so engines do not voice stray symbols; separated Bookmarks and Highlights views.

## v0.0.6-143 — 2026-11-26

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-143) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-143) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-142...v0.0.6-143)

- Made ordinary taps toggle reader controls (removed the old screen-tap-zone behavior); page navigation remained swipe/arrow based at this stage.
- Improved highlight hit-testing and page transition fade; center tap also hides the audio controls.

## v0.0.6-142 — 2026-11-26

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-142) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-142) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-140...v0.0.6-142)

- Made the selection menu's Read from here action a smaller icon-based control.

## v0.0.6-140 — 2026-11-26

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-140) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-140) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-138...v0.0.6-140)

- Merged detached closing brackets into the previous spoken sentence and fixed Previous Sentence getting stuck on unspeakable text.

## v0.0.6-138 — 2026-11-26

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-138) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-138) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-137...v0.0.6-138)

- Added a direct Note action beside Highlight in the selection menu and improved note creation/editing/deletion.

## v0.0.6-137 — 2026-11-26

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-137) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-137) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.6-136...v0.0.6-137)

- Precise text-range highlights rather than full sentences, with a whole-sentence fallback on unsupported WebViews.
- Tap a highlight to open its note; add text and an optional small image; highlight other occurrences in the same book.
- Saves highlight range, note and image details in backup/restore.

## v0.0.6-136 — 2026-11-26

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.6-136) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.6-136) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.5-135...v0.0.6-136)

- Added optional official EPUBCheck validation (about 21 MB download) with a built-in checker fallback; export remains possible if the extra checker is skipped or unavailable.
- Improved validation of XML and common HTML entities.

## v0.0.5-135 — 2026-11-25

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.5-135) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.5-135) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.5-134...v0.0.5-135)

- Added a Reader Settings hub with Visual, Control, Metadata and Miscellaneous categories.
- Added page-turn animation and optional paper-turn sound.
- Edited-EPUB export can customize title, author, subtitle, description, subjects and cover without rewriting the original book.
- Added built-in EPUB structural validation and a report after export.

## v0.0.5-134 — 2026-11-25

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.5-134) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.5-134) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.5-133...v0.0.5-134)

- Fixed the status-bar and keep-awake switches snapping back because their values were not saved.

## v0.0.5-133 — 2026-11-25

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.5-133) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.5-133) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.5-132...v0.0.5-133)

- Improved update detection using release/asset timestamps as well as the installed version, reducing false update prompts.
- Improved full-screen/status-bar handling on devices where one Android API does not respond.

## v0.0.5-132 — 2026-11-25

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.5-132) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.5-132) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.5-130...v0.0.5-132)

- Added optional in-app update checking, downloading and installation from GitHub Releases.
- Moved screen-awake/status-bar controls into reader appearance and made the window flags more reliable.
- Improved rule restoration across storage paths and preserved empty replacements.

## v0.0.5-130 — 2026-11-25

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.5-130) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.5-130) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.5-129...v0.0.5-130)

- Backup and sync now includes EPUB reading positions and audiobook playback progress.
- Restores only further-along positions rather than rewinding a book to an older backup.

## v0.0.5-129 — 2026-11-25

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.5-129) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.5-129) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.5-128...v0.0.5-129)

- Open an EPUB directly from a file manager/share intent and go to its reader.
- Added reader status-bar and keep-screen-awake settings; returning to active TTS opens its controls.
- Improved headset button handling and skipped empty/punctuation-only speech chunks.
- Reduced Library flicker by batching reading-position saves; fixed the delete dialog layout.
- Rewrites merged sync maps when a chapter gains richer timing data; pronunciation rules can delete matched speech with an empty replacement.

## v0.0.5-128 — 2026-11-23

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.5-128) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.5-128) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.5-127...v0.0.5-128)

- Transferred sync maps can find a local EPUB by filename even when its original recording-device path has changed.
- Release builds are launched on demand instead of every push.

## v0.0.5-127 — 2026-11-22

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.5-127) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.5-127) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.5-126...v0.0.5-127)

- Rebuild of the same source commit as build 126; no new app feature.

## v0.0.5-126 — 2026-11-22

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.5-126) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.5-126) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.5-121...v0.0.5-126)

- Added further duplicate audiobook cleanup for different storage/discovery routes reaching the same recording. This release used title/duration matching; later test-cast changes use stronger file identity.
- Reduced Gradle memory usage for builds.

## v0.0.5-121 — 2026-11-21

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.5-121) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.5-121) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.4-120...v0.0.5-121)

- Improved large M4B chapter detection and duplicate audio discovery; chapter counts are read from the MP4 structure without loading the entire book.
- Sleep timers remain armed after pausing and restart when playback resumes, including chapter-end mode.
- Folder counts and library cleanup improved; a revoked storage permission or unavailable folder is not automatically treated as a deleted folder.

## v0.0.4-120 — 2026-11-20

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.4-120) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.4-120) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.4-119...v0.0.4-120)

- Read-along now matches recorded sentence text to the current EPUB sentences, even after splitting or combining sentences, rather than blindly matching array indexes.
- Fixed duplicate MP3 entries by registering chapter folders as audiobooks instead of treating each MP3 as a single M4B.

## v0.0.4-119 — 2026-11-20

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.4-119) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.4-119) · [Changes](https://github.com/ar994885/Lexi-Voice/compare/v0.0.3-118...v0.0.4-119)

- Introduced Standard and Pro editions. Pro adds optional full-device book scanning; Standard keeps restricted storage access. Each has a different application ID and its own library.
- Merges duplicate sync-map files when scanning transferred recording folders, so chapters from the other maps are visible.

## v0.0.3-118 — 2026-11-19

[Release](https://github.com/ar994885/Lexi-Voice/releases/tag/v0.0.3-118) · [Source](https://github.com/ar994885/Lexi-Voice/tree/v0.0.3-118)

- First public release still present in GitHub's release history. Android 8+ EPUB reader with publisher styling, themes, font controls, continuous scrolling, the original paged layout, search and bookmarks.
- Library: folder discovery, list/grid layouts, shelves, sorting and filters; local covers and metadata.
- Listening: Android TTS, speed/pitch and voice choice, background playback, media controls, pronunciation rules, paste-and-speak and floating mini-player.
- Studio: chapter-by-chapter MP3 export with covers, chaptered M4B export, standalone M4B builder, sentence timing maps and linked audiobook read-along with tap-to-seek.
- Local backup/sync of rules and highlights, EPUB internal links and anchors, and export stability improvements were already present by this snapshot.
- Release readiness: API 36 target; smaller R8 builds; restricted storage permission model (SAF and MediaStore instead of All Files Access); automatic audio scanning and security hardening.

## How to maintain this history

Keep this file in the repository root as `CHANGELOG.md`. Add a short entry under **Unreleased** for every meaningful app update. When packaging a beta or stable release, move the relevant entries into the actual version, record the exact **built commit** (not merely the branch or tag), and link its release or successful workflow. Keep previous versions unchanged. Do not treat an uploaded or staged patch as a published feature.

Suggested entry:

```markdown
## vX.Y.Z — YYYY-MM-DD (stable / beta)
[Release or build](...) · [Built source](...) · [Changes](...)

### Added
- Feature: what the reader can now do.

### Changed
- Behavior: what is different from the last release.

### Fixed
- Bug: what was broken, and the new expected behavior.

### Removed / compatibility
- Deliberate removals, permission or data migration changes (if any).

### Verification
- Build/tests and any remaining phone-only checks.
```

The detailed implementation notes belong in the existing `docs/PHASE_LOG.md` and feature-specific docs. Keep this changelog short and user-facing; link these notes instead of duplicating code-level detail.
