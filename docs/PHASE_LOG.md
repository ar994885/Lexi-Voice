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
