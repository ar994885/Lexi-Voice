# Compact interface and reader defaults

Apply after the BookFlow-inspired reader-options patch and
`LexiVoice-reader-controls-and-edits.patch`. This is a separate incremental patch;
it does not contain a release workflow, build setting, database migration, or page-turn animation change. The Paged tap-zone input
fix is included separately from the density controls.

## Defaults and compatibility

- Fresh/unsaved toolbar preferences, and **More → Customize toolbars → Reset →
  Apply**, use the requested arrangement:
  - Top: fixed Back, book/chapter title, Search, Contents, Bookmark, fixed More.
  - Bottom: Previous chapter, Flow/Paged mode, Themes, Listen, Options, Next chapter.
  - Seek bar hidden. It can still be enabled in Customize toolbars.
  - Previous/Next have no labels and stay fixed at the left/right edge, only
    when placed in Bottom. Padding compresses to a safe minimum before middle
    shortcuts scroll independently; there is no arbitrary six-item limit.
    The editor shows a live fit/scroll warning for both bars at current width;
    Previous/Next can still be moved to Top or Menu-only.
- A saved toolbar configuration (including a saved visible seek bar) is not
  overwritten on update (only Previous/Next bottom positions become fixed edges).
  All actions still appear in More; previous/next are
  disabled when at their respective chapter boundaries.
- **Settings → Appearance → Interface density** offers Compact (default) and
  Comfortable. This is a separate application preference, not reader typography,
  Android display scaling, or the application theme. It does not reset the
  selected library layout/columns or any book-specific settings.
- Compact uses the existing colors, fonts, card shapes, and destinations. It
  tightens card/list/section padding, screen headings, book covers in lists and
  recent reading, reader options, speech controls, the native reader bars,
  and the four-tab navigation bar. The latter is 56 dp plus system insets instead
  of the 80 dp Material navigation bar. Larger system font sizes retain the
  original Material tab bar, and center toolbar slots scroll on narrow screens or when
  shortcuts become too numerous. Text selection keeps its More icon fixed while
  shortcuts scroll; every available selection action is also in More (same callbacks
  and existing availability conditions). Existing content text, 48 dp button minimums,
  original EPUB formatting, playback/sync and floating mini-player are untouched.
- Comfortable restores the previous general spacing and headings. The newly
  requested shortcut defaults are independent of the density choice.

## Phone checks (not equivalent to JVM tests)

1. Open Settings, change interface density twice and restart. Verify the selected
   density persisted, palette and book typography did not change.
2. On a 320–360 dp viewport, compare Library grid/list, Listen, Studio, Settings
   and Book Details. Verify the same title, author, progress, filters, links,
   icons and actions are present; long titles use existing ellipsis rules.
3. Open an EPUB, More → Customize toolbars → Reset → Apply. Verify the exact
   requested order in both Continuous Flow and Paged mode; seek bar hidden but
   available in the editor, and every action still in More. Add more than six
   bottom actions, confirm spacing compresses first and the live fit warning
   predicts scrolling, then add more and swipe the center strip; both chapter arrows must remain
   visible, icon-only, and work at the appropriate boundaries. Move either arrow
   to Menu-only, then back to Bottom. Select text, swipe the action strip, and
   confirm the three dots stay visible; open them without swiping, and test
   Copy, Select All, Share, highlight, Note, Read from here, Define and Edit
   when available.
4. Move shortcuts, hide both bars' optional shortcuts, restart, then restore
   defaults. Confirm no jump to another page/reading position. Turn seek on and
   check slider/chapter selection. Test narrow landscape and larger system font.
5. Play TTS and an existing MP3, test both directions of audio handoff and
   headset play/pause. Confirm read-along, word glow, floating popup, cast voices
   and audio export still work normally. None of their service implementations
   was changed.


## Paged-mode tap zones

Paged now uses an independent WebView-local native touch tracker. The existing
DOM click handler first checks selection, highlight and links as before, then
sends a no-coordinate signal to the Paged-only bridge. The native tracker resolves
the real touch position in nine zones from the actual view dimensions. That avoids
the translated document or synthetic click (0,0) being interpreted as Contents.
Flow's coordinate calculation and saved zone maps remain unchanged. Swipe, pinch,
cancel, long press, resize, stale and duplicate taps are ignored; a click with no
recent pointer (e.g. keyboard/TalkBack) maps to the center menu. The page-turn JS
engine itself is unchanged.

Run `node scripts/test-reader-tap-bridge.js` to verify the actual injected click
handler (22 checks: all nine Flow zones, Paged no-coordinate dispatch despite
synthetic coordinates, external/internal/anchor links, selection, and disabled
tap zones). Native tracker JVM tests cover all nine positions at four view sizes,
boundary taps, one-shot and stale tap handling, swipe/selection/pinch/cancel/resize.
On device, turn on custom tap zones. Tap all nine areas in both modes on page 1
and later pages, then repeat with separate maps. Middle must show/hide controls,
only the configured Contents zone opens TOC; swipe and long press must not open
anything, links and highlights retain priority. Test after changing chapters,
rotating and leaving/reopening the reader. No verified on-device result is claimed.
