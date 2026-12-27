# LexiVoice data regression checks

Run the Unit tests workflow on the exact commit proposed for merge. Check that
Standard, Pro, FOSS and the reader JavaScript job all pass. The JVM jobs save
edition-specific XML and HTML reports even when tests fail. The summary separates
failures from skips and treats zero executed tests as a problem.

Locally, with JDK 21 and Android SDK 36.1:

```sh
./gradlew :app:testStandardDebugUnitTest :app:testProDebugUnitTest :app:testFossDebugUnitTest
```

## What these checks protect

| Area | Checks |
| --- | --- |
| Library, EPUB and upgrades | EPUB fixtures cover metadata, navigation, split chapters, search, styling and export. Room tests cover storage and backup round trips. The new split-chapter migration check verifies resume text, highlight text and note data after a restart. |
| TTS and cast | Existing suites cover resume rules, queue boundaries, media key routing, pronunciation, word paint, chapter attribution, and whole-book commits. |
| Audiobook storage and export | Existing MP3/M4B and sync suites plus new MP3 URI round trips, old/corrupt data, a 512-segment seek oracle, export-history state, and numerical chapter sorting. |
| Editions | Application IDs, storage-discovery resources and the FOSS updater/EPUBCheck switches are checked in each flavor. |
| Reader JS | Run Paged engine syntax, injected JS regression checks and native/JS tap bridge checks. These checks cannot replace device WebView testing. |

Run the browser-independent reader checks from the repository root:

```sh
node --check app/src/main/assets/paged-engine.js
node tools/verify-injected-js.mjs
node scripts/test-reader-tap-bridge.js
```

## Export recovery regression gate

Run `ExportIntegrityAndRetryTest` across each public edition. The tests cover verified MP3 duration and complete frames, missing/failed chapters, retry identity, journal recovery during provider mutations, backup cleanup only after the ledger is durable, and retirement of M4B creation while playback remains available. A green JVM run does not verify a physical storage provider, TTS engine, or the final signed APK.

## Known bug probe: unavailable EPUB during upgrade

On the Actions dispatch form, turn on `known_bug_probes`. Normal test runs
show this probe as skipped. Locally:

```sh
LEXIVOICE_KNOWN_BUG_PROBES=true ./gradlew :app:testStandardDebugUnitTest \
  --tests '*LexiVoiceCoreTest.chapterUpgradeRetriesAfterAnUnavailableEpubReturns'
```

The probe starts migration with an unavailable EPUB, then restores the fixture
and reruns migration. The correct result is that the old chapter position is
remapped once. The current code can mark migration globally complete after it
skips the unreadable book, so this probe is expected to fail on the base commit.
This is a separate existing behavior; this patch does not change app logic.

## Still needs device or integration coverage

- Physical headset buttons, audio focus, notifications, and audiobook-to-TTS
  handoff; use a short existing MP3 and an installed TTS engine.
- Real WebView paging, selection, read-along positioning and overlay gestures.
- Storage providers that reject or delay writes, restart/rescan of migrated
  audiobook sidecars, and low-disk/cancel mid-export.
- Long-book attribution quality, scan latency, and the differences between
  real TTS engine callbacks. A passing JVM run cannot establish those.
