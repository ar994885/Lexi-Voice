package com.example.ui.screens

enum class SettingsPageSection(val title: String) {
    LOOK_AND_FEEL("Look and feel"),
    LISTENING("Listening"),
    LIBRARY_AND_PRODUCTION("Library & production"),
    APP("App")
}

enum class SettingsPageId(
    val title: String,
    val summary: String,
    val section: SettingsPageSection
) {
    APPEARANCE_AND_MOTION(
        title = "Appearance & motion",
        summary = "Theme, colours, density, app motion and floating player",
        section = SettingsPageSection.LOOK_AND_FEEL
    ),
    READING(
        title = "Reading",
        summary = "Default layout, volume keys and display guide",
        section = SettingsPageSection.LOOK_AND_FEEL
    ),
    VOICES_AND_ENGINES(
        title = "Voices & speech engines",
        summary = "Active engine, voice, pronunciation rules and installed engines",
        section = SettingsPageSection.LISTENING
    ),
    PLAYBACK(
        title = "Playback",
        summary = "Skip intervals and lock-screen notification cover",
        section = SettingsPageSection.LISTENING
    ),
    LIBRARY_AND_FOLDERS(
        title = "Library & folders",
        summary = "Folder filters and indexed book folders",
        section = SettingsPageSection.LIBRARY_AND_PRODUCTION
    ),
    EXPORT_DEFAULTS(
        title = "Export defaults",
        summary = "Saved export folders and validator",
        section = SettingsPageSection.LIBRARY_AND_PRODUCTION
    ),
    PERMISSIONS(
        title = "Permissions",
        summary = "Notifications, storage, overlay and background access",
        section = SettingsPageSection.APP
    ),
    BACKUP_AND_RESTORE(
        title = "Backup & restore",
        summary = "Manual JSON backup, import and automatic backups",
        section = SettingsPageSection.APP
    ),
    HELP_AND_TOURS(
        title = "Help & tours",
        summary = "Replay interactive guides and permissions walkthrough",
        section = SettingsPageSection.APP
    ),
    ABOUT_AND_UPDATES(
        title = "About & updates",
        summary = "Version, licence, privacy and updates",
        section = SettingsPageSection.APP
    )
}

enum class SettingsGroupId(val title: String) {
    READING("Reading"),
    LISTENING("Listening & voices"),
    PLAYBACK("Playback"),
    APPEARANCE("Appearance & motion"),
    LIBRARY("Library & folders"),
    PRODUCTION("Export defaults"),
    STORAGE("Permissions"),
    BACKUP("Backup & restore"),
    HELP("Help & tours"),
    ABOUT("About & updates")
}

enum class SettingsRowId {
    READING_MODE,
    VERTICAL_CHAPTER_LAYOUT,
    VOLUME_KEYS,
    READER_DISPLAY_GUIDE,
    SPEECH_ENGINES,
    VOICE_AND_ENGINE,
    PRONUNCIATION_RULES,
    REWIND_SECONDS,
    FORWARD_SECONDS,
    TTS_NOTIFICATION_COVER,
    UI_DENSITY,
    APP_THEME,
    APP_COLOR_THEME,
    APP_MOTION,
    TOUCH_VIBRATION,
    FLOATING_PLAYER,
    SHOW_LIBRARY_FOLDERS,
    BOOK_FOLDERS,
    SAVED_EXPORT_FOLDERS,
    PRODUCTION_EMPTY_GUIDANCE,
    REMEMBERED_EXPORT_DEFAULTS,
    PERM_NOTIFICATIONS,
    PERM_ALL_FILES,
    PERM_AUDIO_MEDIA,
    PERM_OVERLAY,
    PERM_BATTERY,
    VALIDATOR,
    BACKUP_RESTORE,
    AUTO_BACKUP,
    HELP_PERMISSIONS_TOUR,
    HELP_EXPORT_AUDIO_TOUR,
    HELP_EXPORT_EPUB_TOUR,
    HELP_EDIT_TERMS_TOUR,
    HELP_PRONUNCIATION_TOUR,
    ABOUT,
    CHECK_UPDATES
}

fun settingsPageForRow(rowId: SettingsRowId): SettingsPageId = when (rowId) {
    SettingsRowId.READING_MODE,
    SettingsRowId.VERTICAL_CHAPTER_LAYOUT,
    SettingsRowId.VOLUME_KEYS,
    SettingsRowId.READER_DISPLAY_GUIDE -> SettingsPageId.READING

    SettingsRowId.SPEECH_ENGINES,
    SettingsRowId.VOICE_AND_ENGINE,
    SettingsRowId.PRONUNCIATION_RULES -> SettingsPageId.VOICES_AND_ENGINES

    SettingsRowId.REWIND_SECONDS,
    SettingsRowId.FORWARD_SECONDS,
    SettingsRowId.TTS_NOTIFICATION_COVER -> SettingsPageId.PLAYBACK

    SettingsRowId.UI_DENSITY,
    SettingsRowId.APP_THEME,
    SettingsRowId.APP_COLOR_THEME,
    SettingsRowId.APP_MOTION,
    SettingsRowId.TOUCH_VIBRATION,
    SettingsRowId.FLOATING_PLAYER -> SettingsPageId.APPEARANCE_AND_MOTION

    SettingsRowId.SHOW_LIBRARY_FOLDERS,
    SettingsRowId.BOOK_FOLDERS -> SettingsPageId.LIBRARY_AND_FOLDERS

    SettingsRowId.SAVED_EXPORT_FOLDERS,
    SettingsRowId.PRODUCTION_EMPTY_GUIDANCE,
    SettingsRowId.REMEMBERED_EXPORT_DEFAULTS,
    SettingsRowId.VALIDATOR -> SettingsPageId.EXPORT_DEFAULTS

    SettingsRowId.PERM_NOTIFICATIONS,
    SettingsRowId.PERM_ALL_FILES,
    SettingsRowId.PERM_AUDIO_MEDIA,
    SettingsRowId.PERM_OVERLAY,
    SettingsRowId.PERM_BATTERY -> SettingsPageId.PERMISSIONS

    SettingsRowId.BACKUP_RESTORE,
    SettingsRowId.AUTO_BACKUP -> SettingsPageId.BACKUP_AND_RESTORE

    SettingsRowId.HELP_PERMISSIONS_TOUR,
    SettingsRowId.HELP_EXPORT_AUDIO_TOUR,
    SettingsRowId.HELP_EXPORT_EPUB_TOUR,
    SettingsRowId.HELP_EDIT_TERMS_TOUR,
    SettingsRowId.HELP_PRONUNCIATION_TOUR -> SettingsPageId.HELP_AND_TOURS

    SettingsRowId.ABOUT,
    SettingsRowId.CHECK_UPDATES -> SettingsPageId.ABOUT_AND_UPDATES
}

data class SettingsSearchCapabilities(
    val hasAllFilesScan: Boolean,
    val epubCheckEnabled: Boolean,
    val inAppUpdaterEnabled: Boolean,
    val hasSavedExportFolders: Boolean
)

data class SettingsRowDescriptor(
    val id: SettingsRowId,
    val group: SettingsGroupId,
    val title: String,
    val description: String,
    val aliases: List<String> = emptyList(),
    val isVisible: (SettingsSearchCapabilities) -> Boolean = { true },
    val showWhenBlank: Boolean = true
)

val SETTINGS_SEARCH_CATALOG: List<SettingsRowDescriptor> = listOf(
    SettingsRowDescriptor(
        id = SettingsRowId.READING_MODE,
        group = SettingsGroupId.READING,
        title = "Reading mode",
        description = "Default layout for turning pages or scrolling while reading",
        aliases = listOf("scroll", "paged", "page turn", "layout", "default reading mode")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.VERTICAL_CHAPTER_LAYOUT,
        group = SettingsGroupId.READING,
        title = "Horizontal layout for vertical chapters",
        description = "Reflow vertical Japanese/Chinese chapters horizontally by default",
        aliases = listOf("vertical", "horizontal", "vertical-rl", "vertical-lr", "writing mode", "cjk", "japanese")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.VOLUME_KEYS,
        group = SettingsGroupId.READING,
        title = "Volume keys turn pages",
        description = "Use Volume Down / Up to turn pages or scroll while reading",
        aliases = listOf("volume", "volume down", "volume up", "hardware keys", "buttons", "page turn")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.READER_DISPLAY_GUIDE,
        group = SettingsGroupId.READING,
        title = "Display & typography (In Reader Options)",
        description = "Font size, line spacing, margins, and reading themes are adjusted inside each book's Reader Options → Visual / Themes",
        aliases = listOf("font", "font size", "text size", "line spacing", "margins", "book theme", "typography", "reader options")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.SPEECH_ENGINES,
        group = SettingsGroupId.LISTENING,
        title = "Speech engines",
        description = "Switch installed text-to-speech engines on or off",
        aliases = listOf("tts engine", "disable engine", "enable engine", "voices", "engine")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.VOICE_AND_ENGINE,
        group = SettingsGroupId.LISTENING,
        title = "Voice and engine",
        description = "Default engine, language, voice, speed and pitch",
        aliases = listOf("voice", "engine", "language", "locale", "speed", "pitch", "tts", "configure")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.PRONUNCIATION_RULES,
        group = SettingsGroupId.LISTENING,
        title = "Pronunciation rules",
        description = "Custom pronunciation & word replacement rules for TTS and audio export",
        aliases = listOf("pronunciation", "rules", "speech rules", "word replacement", "tts", "export")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.REWIND_SECONDS,
        group = SettingsGroupId.PLAYBACK,
        title = "Rewind",
        description = "How far the rewind skip button jumps back in the audiobook player",
        aliases = listOf("skip", "skip back", "jump back", "seconds", "audiobook", "rewind")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.FORWARD_SECONDS,
        group = SettingsGroupId.PLAYBACK,
        title = "Forward",
        description = "How far the forward skip button jumps ahead in the audiobook player",
        aliases = listOf("skip", "skip forward", "jump ahead", "seconds", "audiobook", "forward")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.TTS_NOTIFICATION_COVER,
        group = SettingsGroupId.PLAYBACK,
        title = "Show book cover in TTS notification",
        description = "Display the active book's cover on the TTS notification and lock screen",
        aliases = listOf("notification", "cover", "artwork", "lock screen", "tts", "media card", "album art")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.UI_DENSITY,
        group = SettingsGroupId.APPEARANCE,
        title = "Interface density",
        description = "Controls and panels only; book typography and phone text size are unchanged",
        aliases = listOf("compact", "comfortable", "density", "spacing", "size", "layout density")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.APP_THEME,
        group = SettingsGroupId.APPEARANCE,
        title = "Appearance mode",
        description = "System, light, and dark appearance for LexiVoice only",
        aliases = listOf("dark", "light", "system", "dark mode", "theme", "app theme")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.APP_COLOR_THEME,
        group = SettingsGroupId.APPEARANCE,
        title = "App theme",
        description = "Select Classic Orange or Material You wallpaper colours independently of light or dark appearance",
        aliases = listOf("theme", "app theme", "palette", "color", "colour", "classic", "orange", "material you", "wallpaper", "dynamic colors", "monet")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.APP_MOTION,
        group = SettingsGroupId.APPEARANCE,
        title = "App motion",
        description = "Full, Reduced, or Off animations for app menus, cards, and guides",
        aliases = listOf("motion", "animation", "animations", "reduced motion", "off", "full", "transitions", "preview")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.TOUCH_VIBRATION,
        group = SettingsGroupId.APPEARANCE,
        title = "Vibration on touch",
        description = "Subtle haptic pulse when tapping app controls and previews",
        aliases = listOf("vibration", "haptic", "haptics", "touch", "feedback", "buzz")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.FLOATING_PLAYER,
        group = SettingsGroupId.APPEARANCE,
        title = "Show the floating player",
        description = "The bubble over other apps and the floating popup appearance, colors and border",
        aliases = listOf("floating", "bubble", "overlay", "popup", "custom colors", "border", "opacity")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.SHOW_LIBRARY_FOLDERS,
        group = SettingsGroupId.LIBRARY,
        title = "Show folder filters in the library",
        description = "Display indexed folder filter pills in the Library screen",
        aliases = listOf("folder", "folders", "filter", "pills", "library")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.BOOK_FOLDERS,
        group = SettingsGroupId.LIBRARY,
        title = "Book folders",
        description = "Manage indexed folders and scan permissions for your books",
        aliases = listOf("folder", "folders", "manage folders", "scan folders", "epub folders", "indexed folders")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.SAVED_EXPORT_FOLDERS,
        group = SettingsGroupId.PRODUCTION,
        title = "Saved export folders",
        description = "Where exports are saved; remove saved destination folders",
        aliases = listOf("production", "export folder", "saved folders", "output folder", "destination", "folder"),
        isVisible = { it.hasSavedExportFolders }
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.PRODUCTION_EMPTY_GUIDANCE,
        group = SettingsGroupId.PRODUCTION,
        title = "Saved export folders",
        description = "No export folders saved yet. Pick a destination during export in Studio.",
        aliases = listOf("production", "export folder", "saved folders", "output folder", "destination", "folder"),
        isVisible = { !it.hasSavedExportFolders },
        showWhenBlank = false
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.PERM_NOTIFICATIONS,
        group = SettingsGroupId.STORAGE,
        title = "Notifications",
        description = "Lock-screen media controls and export progress notifications",
        aliases = listOf("notification", "permission", "media controls", "export progress", "android 13")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.PERM_ALL_FILES,
        group = SettingsGroupId.STORAGE,
        title = "Find books anywhere on the device",
        description = "Allow scanning all folders for EPUBs automatically",
        aliases = listOf("all files", "storage", "permission", "scan", "epub", "folders"),
        isVisible = { it.hasAllFilesScan }
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.PERM_AUDIO_MEDIA,
        group = SettingsGroupId.STORAGE,
        title = "Find audiobooks automatically",
        description = "Allow finding .m4b and .mp3 audiobooks on this device",
        aliases = listOf("audio", "audiobooks", "m4b", "mp3", "permission", "storage", "scan")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.PERM_OVERLAY,
        group = SettingsGroupId.STORAGE,
        title = "Floating TTS Overlay",
        description = "Permission to draw the floating reading bar over other apps",
        aliases = listOf("overlay", "permission", "floating", "bubble", "other apps")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.PERM_BATTERY,
        group = SettingsGroupId.STORAGE,
        title = "Keep running in the background",
        description = "Allow unrestricted background use so TTS and exports do not pause",
        aliases = listOf("battery", "background", "unrestricted", "optimization", "permission")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.VALIDATOR,
        group = SettingsGroupId.PRODUCTION,
        title = "EPUBCheck",
        description = "Checks exported EPUBs for formatting and compatibility errors. Optional download (~21 MB).",
        aliases = listOf("validator", "downloaded validator", "epubcheck", "epub check", "remove validator", "download", "check"),
        isVisible = { it.epubCheckEnabled }
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.REMEMBERED_EXPORT_DEFAULTS,
        group = SettingsGroupId.PRODUCTION,
        title = "Remembered export choices",
        description = "Last-used output, text rules, check and share preferences; reset to defaults",
        aliases = listOf("export options", "reset defaults", "reusable defaults", "narrator", "genre", "share format", "remembered")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.BACKUP_RESTORE,
        group = SettingsGroupId.BACKUP,
        title = "Backup & restore",
        description = "Export rules, bookmarks and progress (.json), or import and merge them back",
        aliases = listOf("backup", "restore", "export", "import", "merge", "json", "mirror")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.AUTO_BACKUP,
        group = SettingsGroupId.BACKUP,
        title = "Automatic backup",
        description = "Schedule verified periodic backups to a chosen folder",
        aliases = listOf("auto backup", "automatic", "schedule", "daily", "weekly", "backup folder", "periodic")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.HELP_PERMISSIONS_TOUR,
        group = SettingsGroupId.HELP,
        title = "Permissions walkthrough",
        description = "Review app permissions and backup setup without resetting anything",
        aliases = listOf("help", "tour", "walkthrough", "guide", "onboarding", "welcome", "permissions")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.HELP_EXPORT_AUDIO_TOUR,
        group = SettingsGroupId.HELP,
        title = "Export Audio walkthrough",
        description = "Step-by-step interactive guide inside Export Audio",
        aliases = listOf("help", "tour", "walkthrough", "guide", "export audio", "mp3", "audiobook")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.HELP_EXPORT_EPUB_TOUR,
        group = SettingsGroupId.HELP,
        title = "Export EPUB walkthrough",
        description = "Step-by-step interactive guide inside Export Edited EPUB",
        aliases = listOf("help", "tour", "walkthrough", "guide", "export epub", "edited epub")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.HELP_EDIT_TERMS_TOUR,
        group = SettingsGroupId.HELP,
        title = "Edit Terms walkthrough",
        description = "Start in the reader to select text and open the terms editor",
        aliases = listOf("help", "tour", "walkthrough", "guide", "edit terms", "edit text", "replace word")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.HELP_PRONUNCIATION_TOUR,
        group = SettingsGroupId.HELP,
        title = "Pronunciation Rules walkthrough",
        description = "Start in the reader to select text and add a pronunciation rule",
        aliases = listOf("help", "tour", "walkthrough", "guide", "pronunciation", "speech rule", "tts rule")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.ABOUT,
        group = SettingsGroupId.ABOUT,
        title = "About LexiVoice",
        description = "Version, licence, copyright notice and privacy",
        aliases = listOf("about", "version", "licence", "license", "privacy", "credits", "copyright")
    ),
    SettingsRowDescriptor(
        id = SettingsRowId.CHECK_UPDATES,
        group = SettingsGroupId.ABOUT,
        title = "Check for updates",
        description = "Check GitHub releases for a newer build",
        aliases = listOf("update", "updates", "upgrade", "release", "new version"),
        isVisible = { it.inAppUpdaterEnabled }
    )
)

fun filterSettingsRows(
    query: String,
    capabilities: SettingsSearchCapabilities
): Set<SettingsRowId> = searchSettingsDescriptors(query, capabilities).mapTo(linkedSetOf()) { it.id }

fun searchSettingsDescriptors(
    query: String,
    capabilities: SettingsSearchCapabilities
): List<SettingsRowDescriptor> {
    val trimmed = query.trim()
    val visible = SETTINGS_SEARCH_CATALOG.filter { it.isVisible(capabilities) }
    if (trimmed.isBlank()) {
        return visible.filter { it.showWhenBlank }
    }
    val wordStartPattern = Regex("(^|[^a-zA-Z0-9])${Regex.escape(trimmed)}", RegexOption.IGNORE_CASE)
    fun matches(text: String): Boolean = wordStartPattern.containsMatchIn(text)

    val directMatches = visible.filter { row ->
        matches(row.title) ||
            matches(row.description) ||
            row.aliases.any { matches(it) }
    }
    if (directMatches.isNotEmpty()) {
        return directMatches
    }
    return visible.filter { row ->
        matches(row.group.title) || matches(settingsPageForRow(row.id).title)
    }
}
