# Reader options and tools

This update integrates the BookFlow-inspired options into the existing LexiVoice reader. It retains the Continuous Flow and Paged engines, the existing audio player dock, source EPUBs, playback services, character attribution, and export workflow. The app still follows its own system theme; the book palette is independent.

Target source: Lexi-Voice-Clone main, uploaded base f5b18924643a092912cf125b0bc8212a51467c5d. Do not apply this patch blindly to a different branch. The changes are inspired by the contributor-authorized BookFlow reference, but use LexiVoice's data and rendering architecture.

## Options

| Tab | Included |
| --- | --- |
| Visual | Book-specific typography or global settings; publisher default typography, story font and separate heading/quote/code roles; on-demand declared EPUB font family inventory and per-book mappings; TTF/OTF/WOFF2 import; size, scale, independent margins, spacing, tracking/condense, weight, ligatures, hyphenation, italic/underline/shadow, drop cap; optional wide Paged spread. |
| Themes | Existing palettes and custom colors, named saved palettes, publisher prose-color override, footer color, warm filter and dimmer, static paper/linen/parchment/slate/star textures, bounded image/cover backgrounds, opacity/softness, optional subdued Library backdrop, image invert and transparent CSS background. |
| Status | Fixed-height reader strip; title, real Paged page count, approximate continuous screenfuls/book page estimate, progress, clock/battery, text size and margin, preview and reset. |
| Focus | Existing TTS controller; bionic/first-word emphasis, session auto-scroll (Continuous Flow), reader ruler, default annotation styling/color, installed-app or web lookup. |
| Gestures | Optional edge brightness/font, pinch, volume direction, haptic, immersive, two footer-corner actions, configurable global/per-mode nine-zone map with always-accessible center Menu. |
| Misc | Reading backup, optional display and book details restore, local diagnostics, safe font import, edited EPUB export and opt-in real Window frame metrics/JSON. No BookFlow IndexedDB migration, since LexiVoice does not use that storage. |

The toolbar keeps Contents/reading mode/day-night/Themes/Listen/Options together. Contents, Marks, Notes and Images use the same drawer. Image previews are bounded and gallery export copies original image bytes to the user-selected folder; naming conflicts do not overwrite other files.

Book details retains the original Read/Listen/Create/Export actions, with local favorite, rating, category/series/tags and recorded foreground time. Favorite is an optional existing-library filter; the time only starts being tracked from this version.

## Data safety

- Schema upgrades are additive: 14 to 15 adds a default fill style to existing annotations; 15 to 16 adds only an independent reader-book-profile table. Existing books, links, audio, cast, reading position and annotations are not recreated.
- Per-book typography and font-family mappings have separate saved scopes. The EPUB is never edited on disk by display controls.
- The declared-font inventory scans bounded CSS resources and current chapter inline declarations only when requested. It does not scan a 5,000-chapter book. It changes matching CSS font-family declarations in the live WebView, preserving stylesheet priority and restoring original declarations when disabled. CSS variables, inaccessible rules and unscanned inline declarations are not guessed. EPUB default typography restores original publisher fonts, and explicit story-font override disables named mappings until original mode is chosen again.
- Term/paragraph edits are book-scoped visual modifications. Whole-paragraph edits are anchored to exact source XHTML path, paragraph ordinal and original text. Plain paragraphs and uncomplicated inline formatting are supported. Links, ruby, images and semantic/speaker tags remain protected. New text within formatted paragraphs inherits the style at the edit boundary, and all existing sentence IDs and inline tags are retained. Editing the display does not change spoken audio; extensive rewrites may make visual timing approximate.
- The edited EPUB output is a separate copy via the existing exporter. Original EPUB and audio files are not overwritten by this feature.
- Reading backup reuses the existing format and merge. New reader restore uses exact/unambiguous book identity and later positions only; optional display and book details are opt-in. Repeated restore does not add reading time twice. Font files, raw custom CSS, and local background bitmap assets are not transferred with the settings. Existing Settings backup and automatic mirror behavior is unchanged.
- No new telemetry or network sync. Diagnostics and frame report are collected only on explicit use; reports have no book title, text, file path or device identifier. Real Window frame metrics are not measured WebView compositor FPS.

## Validation

Run the existing project unit test workflow and the same local JS verifier:

    ./gradlew :app:testProDebugUnitTest
    node tools/verify-injected-js.mjs

The optional real Chromium geometry test uses only self-generated offline prose:

    CHROME_BIN=/path/to/chrome-headless-shell node tools/verify-reader-layout-browser.mjs

The browser test checks single/two-column layout with asymmetric margins (390, 801, 1024 CSS pixels), exact viewport translation, readable final spread, no native scroll, and actual reversible CSS family mapping. It is not a substitute for Android WebView/device testing.

### Device smoke checklist

1. Install the new build **over** the prior signed APK; don't fresh-install for the migration check. Verify existing book, progress, notes, cast, and linked audio.
2. Continue in Scroll, turn chapters repeatedly; Paged Paper Curl/Slide/Instant on banner-heavy EPUB, swipe vertically, exit/reopen mid-chapter. No stale/black chapter frame or lost page.
3. Mid-chapter change font, spacing, background and mode. Check original CSS, ruby, italics, and readable audio highlight; toggle book scope and restore global. Try wide spread on tablet/foldable.
4. Turn footer contents off/on; verify page count stable. Configure footer corners, gesture zones, brightness, pinch, volume, haptics, immersive; long press/link/selection retains priority.
5. Bionic/first-word aids, ruler, auto-scroll stops on touch/dialog/TTS; annotations with fill/underline/strike/wavy and lookup.
6. Contents, marks, notes, image gallery jump/edit/delete and original image export; repeated filename exports keep both.
7. Edit one paragraph with repeated original text in another chapter, including basic italic/bold; verify exact one change, disable/reopen, search and export copy. Protected speaker/ruby/link markup remains untouched.
8. Save favorites/rating/tags; favorite filter clears normally. Read then lock phone, elapsed foreground time only. Restore backup with and without optional display data; original library entries/progress remain safe.
9. Live TTS in both modes, paused Next/Previous and Follow. Use a short MP3 to test headset controls in both handoff directions; four taps alternate play/pause, including Book A to B, floating popup and lock screen. No long M4B build needed.
10. Verify Marmalade playback queue/gaps and existing TTS/audiobook word highlight. Enable HUD, turn pages, copy report. Record exact build commit if a device-only issue appears.

A green JVM/JS/Chromium run does not prove real-device touch/earphone behavior or measured Android rendering smoothness. The release workflow, signing, existing app identifiers, TTS playback services, media-key routing, attribution, audio synthesis/export services and floating overlay service are not changed.
