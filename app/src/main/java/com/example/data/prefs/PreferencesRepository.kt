package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ui.theme.ReaderThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "lexivoice_prefs")

enum class ReaderFontFamily(val label: String) {
    ORIGINAL("Original Book Font"),
    SERIF("Serif"),
    SANS_SERIF("Sans-Serif"),
    MONOSPACE("Monospace"),
    DYSLEXIA("Dyslexia-Friendly"),
    CUSTOM("Custom Imported Font")
}

enum class ReaderTextAlign(val label: String) {
    PUBLISHER("Publisher Default"),
    LEFT("Left"),
    JUSTIFY("Justify"),
    CENTER("Center"),
    RIGHT("Right")
}

enum class ReaderMode(val label: String) {
    SCROLL("Continuous Flow"),
    PAGED("Paged")
}

/** How a page turns in Paged mode. The engine implements each one; this is the choice. */
enum class PageTurnStyle(val label: String) {
    CURL_SHADOW("Paper Curl"),
    SLIDE("Slide"),
    COVER("Cover"),
    SHIFT("Shift"),
    FADE("Fade"),
    NONE("Instant")
}

data class ReaderSettings(
    val fontSizeSp: Float = 19f,
    val lineSpacing: Float = 1.45f,
    val themeMode: ReaderThemeMode = ReaderThemeMode.WARM_SEPIA,
    val horizontalMarginDp: Int = 20,
    val useSerifFont: Boolean = true,
    val audiobookRewindSeconds: Int = 10,
    val audiobookForwardSeconds: Int = 30,
    val fontFamily: ReaderFontFamily = ReaderFontFamily.ORIGINAL,
    val usePublisherStyling: Boolean = true,
    val paragraphSpacingEm: Float = 0.6f,
    val textAlign: ReaderTextAlign = ReaderTextAlign.PUBLISHER,
    val brightnessLevel: Float = -1f,
    val readingMode: ReaderMode = ReaderMode.SCROLL,
    val customCss: String = "",
    val volumeKeysTurnPages: Boolean = false,
    val showLibraryFolders: Boolean = true,
    val customThemeBgHex: String = "#FFFDF9",
    val customThemeTextHex: String = "#171A21",
    val customThemeLinkHex: String = "#1D60A6",
    val customFontName: String = "",
    val showSystemStatusBar: Boolean = true,
    val keepScreenAwake: Boolean = false,
    val pageTurnSound: Boolean = false,
    val pageTurnStyle: PageTurnStyle = PageTurnStyle.CURL_SHADOW,
    val pageTurnSpeedMs: Int = 300,
    val footer: ReaderFooterSettings = ReaderFooterSettings(),
    val typography: ReaderTypographySettings = ReaderTypographySettings(),
    val bookTypographyEnabled: Boolean = false,
    val themeDecor: ReaderThemeDecor = ReaderThemeDecor(),
    val focus: ReaderFocusOptions = ReaderFocusOptions(),
    val gestures: ReaderGestureOptions = ReaderGestureOptions(),
    val publisherFonts: ReaderPublisherFonts = ReaderPublisherFonts(),
    val horizontalForVerticalChapters: Boolean = true
)

data class TtsSettings(
    val enginePackage: String = "",
    val voiceName: String = "",
    val localeTag: String = "",
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
    /** Assign a voice per character instead of one voice for the whole book. */
    val multiVoiceEnabled: Boolean = false,
    /**
     * Engines the reader has switched off. Some engines cannot be uninstalled — Google's
     * speech services ship with the system — so "do not narrate with this" has to be a
     * setting rather than a package removal.
     */
    val disabledEngines: Set<String> = emptySet()
)

data class SavedExportFolder(
    val uri: String,
    val displayName: String,
    val lastUsedAt: Long
)

enum class FloatingAppearanceMode {
    DEFAULT_THEME,
    CUSTOM
}

data class FloatingOverlaySettings(
    val masterEnabled: Boolean = true,
    val appearanceMode: FloatingAppearanceMode = FloatingAppearanceMode.DEFAULT_THEME,
    val backgroundColorArgb: Int = 0xE61E1E24.toInt(),
    val borderColorArgb: Int = 0x33FFFFFF.toInt(),
    val borderWidthDp: Int = 1
)

class PreferencesRepository(private val context: Context) {

    private object Keys {
        val READER_TOOLBAR = stringPreferencesKey("reader_toolbar_json")
        val READER_GESTURES = stringPreferencesKey("reader_gesture_options_v1")
        val READER_FOCUS = stringPreferencesKey("reader_focus_options_v1")
        val READER_THEME_DECOR = stringPreferencesKey("reader_theme_decor_v1")
        val READER_FOOTER = stringPreferencesKey("reader_footer_v1")
        val READER_TYPOGRAPHY = stringPreferencesKey("reader_typography_v1")
        val READER_FONT_SIZE = floatPreferencesKey("reader_font_size")
        val READER_LINE_SPACING = floatPreferencesKey("reader_line_spacing")
        val READER_THEME = stringPreferencesKey("reader_theme")
        val READER_MARGIN = intPreferencesKey("reader_margin")
        val READER_SERIF = booleanPreferencesKey("reader_serif")
        val READER_FONT_FAMILY = stringPreferencesKey("reader_font_family")
        val READER_USE_PUBLISHER_STYLING = booleanPreferencesKey("reader_use_publisher_styling")
        val READER_PARAGRAPH_SPACING = floatPreferencesKey("reader_paragraph_spacing")
        val READER_TEXT_ALIGN = stringPreferencesKey("reader_text_align")
        val READER_BRIGHTNESS = floatPreferencesKey("reader_brightness")
        val READER_MODE = stringPreferencesKey("reader_reading_mode")
        val READER_HORIZONTAL_VERTICAL_CHAPTERS = booleanPreferencesKey("reader_horizontal_vertical_chapters")
        val READER_CUSTOM_CSS = stringPreferencesKey("reader_custom_css")
        val VOLUME_KEYS_TURN_PAGES = booleanPreferencesKey("volume_keys_turn_pages")
        val SHOW_LIBRARY_FOLDERS = booleanPreferencesKey("show_library_folders")
        val CUSTOM_THEME_BG = stringPreferencesKey("custom_theme_bg")
        val CUSTOM_THEME_TEXT = stringPreferencesKey("custom_theme_text")
        val CUSTOM_THEME_LINK = stringPreferencesKey("custom_theme_link")
        val CUSTOM_FONT_NAME = stringPreferencesKey("custom_font_name")
        val READER_SHOW_STATUS_BAR = booleanPreferencesKey("reader_show_status_bar")
        val READER_KEEP_AWAKE = booleanPreferencesKey("reader_keep_awake")
        val READER_PAGE_TURN_SOUND = booleanPreferencesKey("reader_page_turn_sound")
        val READER_PAGED_MODE_INTRODUCED = booleanPreferencesKey("reader_paged_mode_introduced")
        val READER_PAGE_TURN_STYLE = stringPreferencesKey("reader_page_turn_style")
        val READER_PAGE_TURN_SPEED_MS = intPreferencesKey("reader_page_turn_speed_ms")

        val TTS_ENGINE = stringPreferencesKey("tts_engine")
        val TTS_VOICE = stringPreferencesKey("tts_voice")
        val TTS_LOCALE = stringPreferencesKey("tts_locale")
        val TTS_RATE = floatPreferencesKey("tts_rate")
        val TTS_PITCH = floatPreferencesKey("tts_pitch")
        val TTS_MULTI_VOICE_ENABLED = booleanPreferencesKey("tts_multi_voice_enabled")
        val TTS_DISABLED_ENGINES = stringSetPreferencesKey("tts_disabled_engines")
        val TTS_SHOW_BOOK_COVER_IN_NOTIFICATION = booleanPreferencesKey("tts_show_book_cover_in_notification")

        val LIBRARY_GRID_VIEW = booleanPreferencesKey("library_grid_view")
        val APP_THEME_MODE = stringPreferencesKey("app_theme_mode")
        val APP_COLOR_THEME = stringPreferencesKey("app_color_theme")
        val APP_UI_DENSITY = stringPreferencesKey("app_ui_density")
        val APP_MOTION_MODE = stringPreferencesKey("app_motion_mode")
        val APP_TOUCH_VIBRATION = booleanPreferencesKey("app_touch_vibration")
        val LIBRARY_GRID_COLUMNS = intPreferencesKey("library_grid_columns")
        val SAVED_EXPORT_FOLDERS = stringPreferencesKey("saved_export_folders_json")
        val PASTE_SCRATCHPAD_TEXT = stringPreferencesKey("paste_scratchpad_text")
        val PASTE_SCRATCHPAD_TITLE = stringPreferencesKey("paste_scratchpad_title")

        val OVERLAY_MASTER_ENABLED = booleanPreferencesKey("overlay_master_enabled")
        val OVERLAY_APPEARANCE_MODE = stringPreferencesKey("overlay_appearance_mode")
        val OVERLAY_BG_ARGB = intPreferencesKey("overlay_bg_argb")
        val OVERLAY_BORDER_ARGB = intPreferencesKey("overlay_border_argb")
        val OVERLAY_BORDER_WIDTH_DP = intPreferencesKey("overlay_border_width_dp")

        val AUDIOBOOK_REWIND_SEC = intPreferencesKey("audiobook_rewind_sec")
        val AUDIOBOOK_FORWARD_SEC = intPreferencesKey("audiobook_forward_sec")

        val CHAPTER_INDEX_VERSION = intPreferencesKey("chapter_index_version")

        val ONBOARDING_COMPLETED_VERSION = intPreferencesKey("onboarding_completed_version")
        val ONBOARDING_CURRENT_STEP = stringPreferencesKey("onboarding_current_step")
        val ONBOARDING_IN_PROGRESS = booleanPreferencesKey("onboarding_in_progress")
        val AUTO_BACKUP_STATE = stringPreferencesKey("auto_backup_state_json")
        val FEATURE_TOUR_STATE = stringPreferencesKey("feature_tour_state_json")
        val REMEMBERED_EXPORT_OPTIONS = stringPreferencesKey("remembered_export_options_json")
    }

    private fun decodeReaderSettings(prefs: Preferences): ReaderSettings {
        val theme = ReaderThemeMode.fromStoredName(prefs[Keys.READER_THEME])
        val legacySerif = prefs[Keys.READER_SERIF] ?: true
        val fontFamily = prefs[Keys.READER_FONT_FAMILY]?.let { raw ->
            runCatching { ReaderFontFamily.valueOf(raw) }.getOrNull()
        } ?: if (legacySerif) ReaderFontFamily.ORIGINAL else ReaderFontFamily.SANS_SERIF
        val textAlign = prefs[Keys.READER_TEXT_ALIGN]?.let { raw ->
            runCatching { ReaderTextAlign.valueOf(raw) }.getOrNull()
        } ?: ReaderTextAlign.PUBLISHER
        // Paged mode is a real mode again: it has its own reader surface and its own
        // engine, so a stored PAGED value is honoured. Continuous Flow stays the default
        // for anything that never chose.
        //
        // One exception, and it matters: the version before this one forced every install
        // to Continuous Flow, so a PAGED value left in DataStore is a leftover from a mode
        // that was retired, not a choice. The first read after this build ships clears it
        // once, and only after that is a stored PAGED value treated as the reader's choice.
        val pagedModeIntroduced = prefs[Keys.READER_PAGED_MODE_INTRODUCED] ?: false
        val storedMode = prefs[Keys.READER_MODE]?.let { raw ->
            runCatching { ReaderMode.valueOf(raw) }.getOrNull()
        }
        val readingMode = when {
            !pagedModeIntroduced && storedMode == ReaderMode.PAGED -> ReaderMode.SCROLL
            storedMode != null -> storedMode
            else -> ReaderMode.SCROLL
        }
        val pageTurnStyle = prefs[Keys.READER_PAGE_TURN_STYLE]?.let { raw ->
            runCatching { PageTurnStyle.valueOf(raw) }.getOrNull()
        } ?: PageTurnStyle.CURL_SHADOW
        val rawBrightness = prefs[Keys.READER_BRIGHTNESS] ?: -1f
        val brightness = if (rawBrightness < 0f) -1f else rawBrightness.coerceIn(0.05f, 1.0f)

        return ReaderSettings(
            fontSizeSp = (prefs[Keys.READER_FONT_SIZE] ?: 19f).coerceIn(12f, 36f),
            lineSpacing = (prefs[Keys.READER_LINE_SPACING] ?: 1.45f).coerceIn(1.0f, 2.2f),
            themeMode = theme,
            horizontalMarginDp = (prefs[Keys.READER_MARGIN] ?: 20).coerceIn(8, 48),
            useSerifFont = fontFamily == ReaderFontFamily.SERIF || fontFamily == ReaderFontFamily.ORIGINAL,
            audiobookRewindSeconds = (prefs[Keys.AUDIOBOOK_REWIND_SEC] ?: 10).coerceIn(1, 300),
            audiobookForwardSeconds = (prefs[Keys.AUDIOBOOK_FORWARD_SEC] ?: 30).coerceIn(1, 300),
            fontFamily = fontFamily,
            usePublisherStyling = prefs[Keys.READER_USE_PUBLISHER_STYLING] ?: true,
            paragraphSpacingEm = (prefs[Keys.READER_PARAGRAPH_SPACING] ?: 0.6f).coerceIn(0f, 2.0f),
            textAlign = textAlign,
            brightnessLevel = brightness,
            readingMode = readingMode,
            customCss = prefs[Keys.READER_CUSTOM_CSS] ?: "",
            volumeKeysTurnPages = prefs[Keys.VOLUME_KEYS_TURN_PAGES] ?: false,
            showLibraryFolders = prefs[Keys.SHOW_LIBRARY_FOLDERS] ?: true,
            customThemeBgHex = prefs[Keys.CUSTOM_THEME_BG] ?: "#FFFDF9",
            customThemeTextHex = prefs[Keys.CUSTOM_THEME_TEXT] ?: "#171A21",
            customThemeLinkHex = prefs[Keys.CUSTOM_THEME_LINK] ?: "#1D60A6",
            customFontName = prefs[Keys.CUSTOM_FONT_NAME] ?: "",
            showSystemStatusBar = prefs[Keys.READER_SHOW_STATUS_BAR] ?: true,
            keepScreenAwake = prefs[Keys.READER_KEEP_AWAKE] ?: false,
            pageTurnSound = prefs[Keys.READER_PAGE_TURN_SOUND] ?: false,
            pageTurnStyle = pageTurnStyle,
            pageTurnSpeedMs = (prefs[Keys.READER_PAGE_TURN_SPEED_MS] ?: 300).coerceIn(150, 600),
            footer = ReaderFooterSettings.decode(prefs[Keys.READER_FOOTER]),
            typography = ReaderTypographySettings.decode(prefs[Keys.READER_TYPOGRAPHY]),
            themeDecor = ReaderThemeDecor.decode(prefs[Keys.READER_THEME_DECOR]),
            focus = ReaderFocusOptions.decode(prefs[Keys.READER_FOCUS]),
            gestures = ReaderGestureOptions.decode(prefs[Keys.READER_GESTURES]),
            horizontalForVerticalChapters = prefs[Keys.READER_HORIZONTAL_VERTICAL_CHAPTERS] ?: true
        )
    }

    /** Native chrome preferences are independent of the WebView rendering settings.
     * Rearranging buttons does not reinject CSS, repaginate, or reload the book. */
    val readerToolbarSettings:Flow<ReaderToolbarSettings> = context.dataStore.data.map{
        ReaderToolbarSettings.decode(it[Keys.READER_TOOLBAR])
    }.distinctUntilChanged()
    suspend fun saveReaderToolbarSettings(settings:ReaderToolbarSettings){
        context.dataStore.edit{it[Keys.READER_TOOLBAR]=settings.encode()}
    }

    val readerSettings: Flow<ReaderSettings> = context.dataStore.data.map { prefs ->
        decodeReaderSettings(prefs)
    }.distinctUntilChanged()

    private fun bookProfileKey(bookId: Long) = stringPreferencesKey("reader_book_typography_v1_$bookId")
    private fun bookProfileEnabledKey(bookId: Long) = booleanPreferencesKey("reader_book_typography_enabled_v1_$bookId")
    private fun publisherFontsKey(bookId:Long)=stringPreferencesKey("reader_publisher_fonts_v1_$bookId")

    private fun decodeBookReaderSettings(prefs: Preferences, bookId: Long): ReaderSettings {
        val global = decodeReaderSettings(prefs)
        if(bookId<=0)return global
        val scoped = if(prefs[bookProfileEnabledKey(bookId)]==true)
            ReaderBookTypography.decode(prefs[bookProfileKey(bookId)],global).copy(bookTypographyEnabled=true)
        else global
        return scoped.copy(publisherFonts=ReaderPublisherFonts.decode(prefs[publisherFontsKey(bookId)]))
    }

    fun readerSettingsForBook(bookId: Long): Flow<ReaderSettings> =
        context.dataStore.data.map { decodeBookReaderSettings(it, bookId) }.distinctUntilChanged()

    /** Apply book-local typography and global non-typography changes in a single DataStore edit. */
    suspend fun updateReaderSettingsForBook(bookId: Long, transform: (ReaderSettings) -> ReaderSettings) {
        if (bookId <= 0) { updateReaderSettings(transform); return }
        context.dataStore.edit { prefs ->
            val global = decodeReaderSettings(prefs)
            val effective = decodeBookReaderSettings(prefs, bookId)
            val updated = transform(effective)
            val enabled = updated.bookTypographyEnabled
            if(updated.publisherFonts!=effective.publisherFonts) {
                val mapping=updated.publisherFonts.entries()
                if(mapping.isEmpty())prefs.remove(publisherFontsKey(bookId))
                else prefs[publisherFontsKey(bookId)]=ReaderPublisherFonts(mapping).encode()
            }
            if (enabled) {
                val profile = if (!effective.bookTypographyEnabled)
                    ReaderBookTypography.decode(prefs[bookProfileKey(bookId)], updated)
                else updated
                prefs[bookProfileKey(bookId)] = ReaderBookTypography.encode(profile)
            }
            prefs[bookProfileEnabledKey(bookId)] = enabled
            // Turning on/off changes scope only. Neither switch overwrites global typography.
            val globalUpdated = if (enabled || effective.bookTypographyEnabled)
                ReaderBookTypography.copyStyle(global, updated) else updated
            writeReaderSettings(prefs, globalUpdated)
        }
    }

    /** Read one consistent preference snapshot, including disabled saved book profiles. */
    suspend fun exportReaderOptions(books: List<com.example.data.db.BookEntity>): JSONObject {
        val prefs = context.dataStore.data.first()
        val global = decodeReaderSettings(prefs)
        val profiles = JSONArray()
        books.forEach { book ->
            val saved = prefs[bookProfileKey(book.id)] ?: return@forEach
            profiles.put(JSONObject().put("book", ReaderOptionsBackup.identity(book))
                .put("enabled", prefs[bookProfileEnabledKey(book.id)] == true)
                .put("typography", ReaderOptionsBackup.encodeTypography(ReaderBookTypography.decode(saved,global))))
        }
        val publisherFonts=JSONArray()
        books.forEach{book->
            val raw=prefs[publisherFontsKey(book.id)] ?: return@forEach
            val maps=ReaderPublisherFonts.decode(raw)
            if(maps.entries().isNotEmpty())publisherFonts.put(JSONObject().put("book",ReaderOptionsBackup.identity(book))
                .put("mappings",JSONArray(maps.encode())))
        }
        return JSONObject().put("version",ReaderOptionsBackup.VERSION)
            .put("global",ReaderOptionsBackup.encodeGlobal(global)).put("profiles",profiles).put("publisherFonts",publisherFonts)
            .put("toolbar",JSONObject(ReaderToolbarSettings.decode(prefs[Keys.READER_TOOLBAR]).encode()))
    }

    /** Explicit opt-in from the reader restore dialog; one DataStore transaction for all preferences. */
    suspend fun restoreReaderOptions(raw: JSONObject, books: List<com.example.data.db.BookEntity>): ReaderOptionsRestoreSummary {
        val plan = ReaderOptionsBackup.plan(raw,books) ?: return ReaderOptionsRestoreSummary()
        val installedFonts = ReaderFontFiles.names(java.io.File(context.filesDir,"custom_fonts")).toSet()
        val publisherPlan=ReaderOptionsBackup.publisherFontPlan(raw,books)
        context.dataStore.edit { prefs ->
            val previous = decodeReaderSettings(prefs)
            val global = plan.global?.let { ReaderOptionsBackup.decodeGlobal(it,previous,installedFonts) } ?: previous
            if (plan.global != null) writeReaderSettings(prefs, global)
            raw.optJSONObject("toolbar")?.takeIf{it.optJSONArray("top")!=null&&it.optJSONArray("bottom")!=null&&it.has("showSeek")}
                ?.let { prefs[Keys.READER_TOOLBAR]=ReaderToolbarSettings.decode(it.toString()).encode() }
            for (profile in plan.profiles) {
                val current = ReaderBookTypography.decode(prefs[bookProfileKey(profile.id)],global)
                val restored = ReaderOptionsBackup.decodeTypography(profile.typography,current,installedFonts)
                prefs[bookProfileKey(profile.id)] = ReaderBookTypography.encode(restored)
                prefs[bookProfileEnabledKey(profile.id)] = profile.enabled
            }
            publisherPlan.forEach{(id,maps)->
                val restored=maps.resolve(installedFonts)
                if(restored.entries().isNotEmpty())prefs[publisherFontsKey(id)]=restored.encode()
            }
        }
        return ReaderOptionsRestoreSummary(plan.global != null,plan.profiles.size,plan.skipped)
    }

    /** A deliberately deleted font must not leave a broken selection in a saved book profile. */
    suspend fun clearDeletedReaderFont(name: String) {
        context.dataStore.edit { prefs ->
            val global = decodeReaderSettings(prefs)
            fun clear(s: ReaderSettings): ReaderSettings {
                val body = if (s.fontFamily == ReaderFontFamily.CUSTOM && s.customFontName == name)
                    s.copy(fontFamily = ReaderFontFamily.ORIGINAL, customFontName = "") else s
                return body.copy(typography=body.typography.copy(roleFonts=body.typography.roleFonts.withoutDeleted(name)))
            }
            if (clear(global) != global) writeReaderSettings(prefs, clear(global))
            val publisherKeys=prefs.asMap().keys.filter{it.name.startsWith("reader_publisher_fonts_v1_")}
            publisherKeys.forEach{rawKey->
                val key=stringPreferencesKey(rawKey.name)
                val before=ReaderPublisherFonts.decode(prefs[key])
                val after=before.withoutDeleted(name)
                if(after!=before){if(after.entries().isEmpty())prefs.remove(key)else prefs[key]=after.encode()}
            }
            val keys = prefs.asMap().keys.filter { it.name.startsWith("reader_book_typography_v1_") }
            for (key in keys) {
                val profileKey = stringPreferencesKey(key.name)
                val old = ReaderBookTypography.decode(prefs[profileKey], global)
                val new = clear(old)
                if (new != old) prefs[profileKey] = ReaderBookTypography.encode(new)
            }
        }
    }

    val ttsSettings: Flow<TtsSettings> = context.dataStore.data.map { prefs ->
        TtsSettings(
            enginePackage = prefs[Keys.TTS_ENGINE] ?: "",
            voiceName = prefs[Keys.TTS_VOICE] ?: "",
            localeTag = prefs[Keys.TTS_LOCALE] ?: "",
            speechRate = prefs[Keys.TTS_RATE] ?: 1.0f,
            pitch = prefs[Keys.TTS_PITCH] ?: 1.0f,
            multiVoiceEnabled = prefs[Keys.TTS_MULTI_VOICE_ENABLED] ?: false,
            disabledEngines = prefs[Keys.TTS_DISABLED_ENGINES] ?: emptySet()
        )
    }

    val showBookCoverInTtsNotification: Flow<Boolean> = context.dataStore.data
        .map { it[Keys.TTS_SHOW_BOOK_COVER_IN_NOTIFICATION] ?: true }
        .distinctUntilChanged()

    suspend fun setShowBookCoverInTtsNotification(enabled: Boolean) {
        context.dataStore.edit { it[Keys.TTS_SHOW_BOOK_COVER_IN_NOTIFICATION] = enabled }
    }

    val appThemeMode: Flow<AppThemeMode> = context.dataStore.data.map {
        AppThemeMode.fromStored(it[Keys.APP_THEME_MODE])
    }

    val appColorTheme: Flow<AppColorTheme> = context.dataStore.data.map {
        AppColorTheme.fromStored(it[Keys.APP_COLOR_THEME])
    }.distinctUntilChanged()

    suspend fun setAppColorTheme(theme: AppColorTheme) {
        context.dataStore.edit { it[Keys.APP_COLOR_THEME] = theme.name }
    }

    val appUiDensity: Flow<AppUiDensity> = context.dataStore.data.map {
        AppUiDensity.fromStored(it[Keys.APP_UI_DENSITY])
    }.distinctUntilChanged()

    suspend fun setAppUiDensity(density: AppUiDensity) {
        context.dataStore.edit { it[Keys.APP_UI_DENSITY] = density.name }
    }

    val appMotionMode: Flow<AppMotionMode> = context.dataStore.data.map {
        AppMotionMode.fromStored(it[Keys.APP_MOTION_MODE])
    }.distinctUntilChanged()

    suspend fun setAppMotionMode(mode: AppMotionMode) {
        context.dataStore.edit { it[Keys.APP_MOTION_MODE] = mode.name }
    }

    val touchVibrationEnabled: Flow<Boolean> = context.dataStore.data.map {
        it[Keys.APP_TOUCH_VIBRATION] ?: true
    }.distinctUntilChanged()

    suspend fun setTouchVibrationEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.APP_TOUCH_VIBRATION] = enabled }
    }

    val isGridView: Flow<Boolean> = context.dataStore.data.map { it[Keys.LIBRARY_GRID_VIEW] ?: true }
    val libraryGridColumns: Flow<Int> = context.dataStore.data.map { (it[Keys.LIBRARY_GRID_COLUMNS] ?: 3).coerceIn(2, 5) }

    val savedExportFolders: Flow<List<SavedExportFolder>> = context.dataStore.data.map { prefs ->
        parseSavedFolders(prefs[Keys.SAVED_EXPORT_FOLDERS].orEmpty())
    }

    val scratchpadText: Flow<String> = context.dataStore.data.map { it[Keys.PASTE_SCRATCHPAD_TEXT] ?: "" }
    val scratchpadTitle: Flow<String> = context.dataStore.data.map { it[Keys.PASTE_SCRATCHPAD_TITLE] ?: "Quick Read" }

    val floatingOverlaySettings: Flow<FloatingOverlaySettings> = context.dataStore.data.map { prefs ->
        val mode = runCatching {
            FloatingAppearanceMode.valueOf(prefs[Keys.OVERLAY_APPEARANCE_MODE] ?: FloatingAppearanceMode.DEFAULT_THEME.name)
        }.getOrDefault(FloatingAppearanceMode.DEFAULT_THEME)
        FloatingOverlaySettings(
            masterEnabled = prefs[Keys.OVERLAY_MASTER_ENABLED] ?: true,
            appearanceMode = mode,
            backgroundColorArgb = prefs[Keys.OVERLAY_BG_ARGB] ?: 0xE61E1E24.toInt(),
            borderColorArgb = prefs[Keys.OVERLAY_BORDER_ARGB] ?: 0x33FFFFFF.toInt(),
            borderWidthDp = (prefs[Keys.OVERLAY_BORDER_WIDTH_DP] ?: 1).coerceIn(0, 2)
        )
    }

    suspend fun updateReaderSettings(transform: (ReaderSettings) -> ReaderSettings) {
        context.dataStore.edit { prefs ->
            val current = decodeReaderSettings(prefs)
            writeReaderSettings(prefs, transform(current))
        }
    }

    private fun writeReaderSettings(prefs: MutablePreferences, updated: ReaderSettings) {
        val rawBrightness = updated.brightnessLevel
        val safeBrightness = if (rawBrightness < 0f) -1f else rawBrightness.coerceIn(0.05f, 1.0f)

        prefs[Keys.READER_FONT_SIZE] = updated.fontSizeSp.coerceIn(12f, 36f)
        prefs[Keys.READER_LINE_SPACING] = updated.lineSpacing.coerceIn(1.0f, 2.2f)
        prefs[Keys.READER_THEME] = updated.themeMode.name
        prefs[Keys.READER_MARGIN] = updated.horizontalMarginDp.coerceIn(8, 48)
        prefs[Keys.READER_SERIF] = updated.fontFamily == ReaderFontFamily.SERIF || updated.fontFamily == ReaderFontFamily.ORIGINAL
        prefs[Keys.AUDIOBOOK_REWIND_SEC] = updated.audiobookRewindSeconds.coerceIn(1, 300)
        prefs[Keys.AUDIOBOOK_FORWARD_SEC] = updated.audiobookForwardSeconds.coerceIn(1, 300)
        prefs[Keys.READER_FONT_FAMILY] = updated.fontFamily.name
        prefs[Keys.READER_USE_PUBLISHER_STYLING] = updated.usePublisherStyling
        prefs[Keys.READER_PARAGRAPH_SPACING] = updated.paragraphSpacingEm.coerceIn(0f, 2.0f)
        prefs[Keys.READER_TEXT_ALIGN] = updated.textAlign.name
        prefs[Keys.READER_BRIGHTNESS] = safeBrightness
        prefs[Keys.READER_MODE] = updated.readingMode.name
        prefs[Keys.READER_CUSTOM_CSS] = updated.customCss
        prefs[Keys.VOLUME_KEYS_TURN_PAGES] = updated.volumeKeysTurnPages
        prefs[Keys.SHOW_LIBRARY_FOLDERS] = updated.showLibraryFolders
        prefs[Keys.CUSTOM_THEME_BG] = updated.customThemeBgHex
        prefs[Keys.CUSTOM_THEME_TEXT] = updated.customThemeTextHex
        prefs[Keys.CUSTOM_THEME_LINK] = updated.customThemeLinkHex
        prefs[Keys.CUSTOM_FONT_NAME] = updated.customFontName
        // Every field is written by hand here, so a field that is added to
        // ReaderSettings and decoded but not listed below is silently dropped:
        // the transform runs, nothing is stored, and the switch snaps back.
        prefs[Keys.READER_SHOW_STATUS_BAR] = updated.showSystemStatusBar
        prefs[Keys.READER_KEEP_AWAKE] = updated.keepScreenAwake
        prefs[Keys.READER_PAGE_TURN_SOUND] = updated.pageTurnSound
        prefs[Keys.READER_PAGED_MODE_INTRODUCED] = true
        prefs[Keys.READER_PAGE_TURN_STYLE] = updated.pageTurnStyle.name
        prefs[Keys.READER_PAGE_TURN_SPEED_MS] = updated.pageTurnSpeedMs.coerceIn(150, 600)
        prefs[Keys.READER_FOOTER] = updated.footer.encode()
        prefs[Keys.READER_TYPOGRAPHY] = updated.typography.encode()
        prefs[Keys.READER_THEME_DECOR] = updated.themeDecor.encode()
        prefs[Keys.READER_FOCUS] = updated.focus.encode()
        prefs[Keys.READER_GESTURES] = updated.gestures.encode()
        prefs[Keys.READER_HORIZONTAL_VERTICAL_CHAPTERS] = updated.horizontalForVerticalChapters
    }

    suspend fun updateTtsSettings(transform: (TtsSettings) -> TtsSettings) {
        context.dataStore.edit { prefs ->
            val current = TtsSettings(
                enginePackage = prefs[Keys.TTS_ENGINE] ?: "",
                voiceName = prefs[Keys.TTS_VOICE] ?: "",
                localeTag = prefs[Keys.TTS_LOCALE] ?: "",
                speechRate = prefs[Keys.TTS_RATE] ?: 1.0f,
                pitch = prefs[Keys.TTS_PITCH] ?: 1.0f,
                multiVoiceEnabled = prefs[Keys.TTS_MULTI_VOICE_ENABLED] ?: false,
                disabledEngines = prefs[Keys.TTS_DISABLED_ENGINES] ?: emptySet()
            )
            val updated = transform(current)
            prefs[Keys.TTS_ENGINE] = updated.enginePackage
            prefs[Keys.TTS_VOICE] = updated.voiceName
            prefs[Keys.TTS_LOCALE] = updated.localeTag
            prefs[Keys.TTS_RATE] = updated.speechRate
            prefs[Keys.TTS_PITCH] = updated.pitch
            prefs[Keys.TTS_MULTI_VOICE_ENABLED] = updated.multiVoiceEnabled
            prefs[Keys.TTS_DISABLED_ENGINES] = updated.disabledEngines
        }
    }

    suspend fun setAppThemeMode(mode: AppThemeMode) {
        context.dataStore.edit { it[Keys.APP_THEME_MODE] = mode.name }
    }

    /**
     * Which chapter numbering the stored chapter indices were written in.
     *
     * 1 = one chapter per spine document, which is every build before chapters were merged;
     * 2 = merged chapters. An install that has never run the migrator reads 1, which is what
     * makes the migration run exactly once and never again.
     */
    suspend fun getChapterIndexVersion(): Int =
        context.dataStore.data.first()[Keys.CHAPTER_INDEX_VERSION] ?: 1

    suspend fun setChapterIndexVersion(version: Int) {
        context.dataStore.edit { it[Keys.CHAPTER_INDEX_VERSION] = version }
    }

    suspend fun setGridView(grid: Boolean) {
        context.dataStore.edit { it[Keys.LIBRARY_GRID_VIEW] = grid }
    }

    suspend fun setGridColumns(cols: Int) {
        context.dataStore.edit { it[Keys.LIBRARY_GRID_COLUMNS] = cols.coerceIn(2, 5) }
    }

    suspend fun saveScratchpad(title: String, text: String) {
        context.dataStore.edit {
            it[Keys.PASTE_SCRATCHPAD_TITLE] = title
            it[Keys.PASTE_SCRATCHPAD_TEXT] = text
        }
    }

    suspend fun updateFloatingOverlaySettings(transform: (FloatingOverlaySettings) -> FloatingOverlaySettings) {
        context.dataStore.edit { prefs ->
            val currentMode = runCatching {
                FloatingAppearanceMode.valueOf(prefs[Keys.OVERLAY_APPEARANCE_MODE] ?: FloatingAppearanceMode.DEFAULT_THEME.name)
            }.getOrDefault(FloatingAppearanceMode.DEFAULT_THEME)
            val current = FloatingOverlaySettings(
                masterEnabled = prefs[Keys.OVERLAY_MASTER_ENABLED] ?: true,
                appearanceMode = currentMode,
                backgroundColorArgb = prefs[Keys.OVERLAY_BG_ARGB] ?: 0xE61E1E24.toInt(),
                borderColorArgb = prefs[Keys.OVERLAY_BORDER_ARGB] ?: 0x33FFFFFF.toInt(),
                borderWidthDp = (prefs[Keys.OVERLAY_BORDER_WIDTH_DP] ?: 1).coerceIn(0, 2)
            )
            val updated = transform(current)
            prefs[Keys.OVERLAY_MASTER_ENABLED] = updated.masterEnabled
            prefs[Keys.OVERLAY_APPEARANCE_MODE] = updated.appearanceMode.name
            prefs[Keys.OVERLAY_BG_ARGB] = updated.backgroundColorArgb
            prefs[Keys.OVERLAY_BORDER_ARGB] = updated.borderColorArgb
            prefs[Keys.OVERLAY_BORDER_WIDTH_DP] = updated.borderWidthDp.coerceIn(0, 2)
        }
    }

    suspend fun addSavedExportFolder(uri: String, displayName: String) {
        context.dataStore.edit { prefs ->
            val list = parseSavedFolders(prefs[Keys.SAVED_EXPORT_FOLDERS].orEmpty())
                .filterNot { it.uri == uri }
                .toMutableList()
            list.add(0, SavedExportFolder(uri = uri, displayName = displayName, lastUsedAt = System.currentTimeMillis()))
            val trimmed = list.take(10)
            val jsonArray = JSONArray()
            trimmed.forEach { folder ->
                jsonArray.put(
                    JSONObject().apply {
                        put("uri", folder.uri)
                        put("displayName", folder.displayName)
                        put("lastUsedAt", folder.lastUsedAt)
                    }
                )
            }
            prefs[Keys.SAVED_EXPORT_FOLDERS] = jsonArray.toString()
            val curExport = RememberedExportOptions.decode(prefs[Keys.REMEMBERED_EXPORT_OPTIONS])
            prefs[Keys.REMEMBERED_EXPORT_OPTIONS] = curExport.copy(
                audioPreferredFolderUri = uri,
                audioPreferredFolderName = displayName,
                audioFolderClearedByReset = false
            ).sanitized().encode()
        }
    }

    suspend fun removeSavedExportFolder(uri: String) {
        context.dataStore.edit { prefs ->
            val list = parseSavedFolders(prefs[Keys.SAVED_EXPORT_FOLDERS].orEmpty())
                .filterNot { it.uri == uri }
            val jsonArray = JSONArray()
            list.forEach { folder ->
                jsonArray.put(
                    JSONObject().apply {
                        put("uri", folder.uri)
                        put("displayName", folder.displayName)
                        put("lastUsedAt", folder.lastUsedAt)
                    }
                )
            }
            prefs[Keys.SAVED_EXPORT_FOLDERS] = jsonArray.toString()
            val curExport = RememberedExportOptions.decode(prefs[Keys.REMEMBERED_EXPORT_OPTIONS])
            if (curExport.audioPreferredFolderUri == uri) {
                prefs[Keys.REMEMBERED_EXPORT_OPTIONS] = curExport.copy(
                    audioPreferredFolderUri = "",
                    audioPreferredFolderName = ""
                ).sanitized().encode()
            }
        }
    }

    val onboardingState: Flow<OnboardingState> = context.dataStore.data.map { prefs ->
        OnboardingState(
            completedVersion = prefs[Keys.ONBOARDING_COMPLETED_VERSION] ?: 0,
            currentStep = OnboardingStep.fromStored(prefs[Keys.ONBOARDING_CURRENT_STEP]),
            inProgress = prefs[Keys.ONBOARDING_IN_PROGRESS] ?: false
        )
    }.distinctUntilChanged()

    suspend fun getOnboardingStateOnce(): OnboardingState = onboardingState.first()

    suspend fun saveOnboardingProgress(step: OnboardingStep) {
        context.dataStore.edit { prefs ->
            prefs[Keys.ONBOARDING_CURRENT_STEP] = step.name
            prefs[Keys.ONBOARDING_IN_PROGRESS] = true
        }
    }

    suspend fun completeOnboarding(version: Int = ONBOARDING_SCHEMA_VERSION) {
        context.dataStore.edit { prefs ->
            prefs[Keys.ONBOARDING_COMPLETED_VERSION] = version
            prefs[Keys.ONBOARDING_CURRENT_STEP] = OnboardingStep.DONE.name
            prefs[Keys.ONBOARDING_IN_PROGRESS] = false
        }
    }

    /**
     * True if this install already contains persisted user configuration from before onboarding existed.
     * Excludes startup-written internal migration flags such as [Keys.CHAPTER_INDEX_VERSION], which
     * [com.example.epub.ChapterIndexMigrator] advances even on an empty fresh install.
     */
    suspend fun hasExistingUserPreferenceSignals(): Boolean {
        val prefs = context.dataStore.data.first()
        return prefs[Keys.SAVED_EXPORT_FOLDERS]?.isNotBlank() == true ||
            prefs[Keys.READER_MODE] != null ||
            prefs[Keys.APP_THEME_MODE] != null ||
            prefs[Keys.TTS_ENGINE]?.isNotBlank() == true ||
            prefs[Keys.TTS_VOICE]?.isNotBlank() == true
    }

    internal suspend fun clearAllForTest() {
        context.dataStore.edit { it.clear() }
    }

    val featureTourState: Flow<FeatureTourState> = context.dataStore.data.map { prefs ->
        FeatureTourState.decode(prefs[Keys.FEATURE_TOUR_STATE])
    }.distinctUntilChanged()

    suspend fun getFeatureTourStateOnce(): FeatureTourState = featureTourState.first()

    suspend fun markFeatureTourCompleted(
        id: FeatureTourId,
        version: Int = FEATURE_TOUR_SCHEMA_VERSION
    ): FeatureTourState {
        var result = FeatureTourState()
        context.dataStore.edit { prefs ->
            val current = FeatureTourState.decode(prefs[Keys.FEATURE_TOUR_STATE])
            result = current.markCompleted(id, version)
            prefs[Keys.FEATURE_TOUR_STATE] = result.encode()
        }
        return result
    }

    suspend fun resetFeatureTour(id: FeatureTourId): FeatureTourState {
        var result = FeatureTourState()
        context.dataStore.edit { prefs ->
            val current = FeatureTourState.decode(prefs[Keys.FEATURE_TOUR_STATE])
            result = current.reset(id)
            prefs[Keys.FEATURE_TOUR_STATE] = result.encode()
        }
        return result
    }

    suspend fun resetAllFeatureTours(): FeatureTourState {
        val result = FeatureTourState()
        context.dataStore.edit { prefs ->
            prefs[Keys.FEATURE_TOUR_STATE] = result.encode()
        }
        return result
    }

    val autoBackupState: Flow<AutoBackupState> = context.dataStore.data.map { prefs ->
        AutoBackupState.decode(prefs[Keys.AUTO_BACKUP_STATE])
    }.distinctUntilChanged()

    suspend fun getAutoBackupStateOnce(): AutoBackupState = autoBackupState.first()

    suspend fun updateAutoBackupState(transform: (AutoBackupState) -> AutoBackupState): AutoBackupState {
        var result = AutoBackupState()
        context.dataStore.edit { prefs ->
            val current = AutoBackupState.decode(prefs[Keys.AUTO_BACKUP_STATE])
            result = transform(current)
            prefs[Keys.AUTO_BACKUP_STATE] = result.encode()
        }
        return result
    }

    val rememberedExportOptions: Flow<RememberedExportOptions> = context.dataStore.data.map { prefs ->
        RememberedExportOptions.decode(prefs[Keys.REMEMBERED_EXPORT_OPTIONS])
    }.distinctUntilChanged()

    suspend fun getRememberedExportOptionsOnce(): RememberedExportOptions = rememberedExportOptions.first()

    suspend fun updateRememberedExportOptions(
        transform: (RememberedExportOptions) -> RememberedExportOptions
    ): RememberedExportOptions {
        var result = RememberedExportOptions()
        context.dataStore.edit { prefs ->
            val current = RememberedExportOptions.decode(prefs[Keys.REMEMBERED_EXPORT_OPTIONS])
            result = transform(current).sanitized()
            prefs[Keys.REMEMBERED_EXPORT_OPTIONS] = result.encode()
        }
        return result
    }

    suspend fun clearRevokedAudioPreferredFolder(revokedUri: String) {
        if (revokedUri.isBlank()) return
        updateRememberedExportOptions { cur ->
            if (cur.audioPreferredFolderUri == revokedUri) {
                cur.copy(audioPreferredFolderUri = "", audioPreferredFolderName = "")
            } else {
                cur
            }
        }
    }

    suspend fun resetAudioExportOptions(): RememberedExportOptions =
        updateRememberedExportOptions { cur ->
            val defaults = RememberedExportOptions()
            cur.copy(
                audioIncludeBookCover = defaults.audioIncludeBookCover,
                audioNarrator = defaults.audioNarrator,
                audioGenre = defaults.audioGenre,
                audioPreferredFolderUri = "",
                audioPreferredFolderName = "",
                audioFolderClearedByReset = true
            )
        }

    suspend fun resetEpubExportOptions(): RememberedExportOptions =
        updateRememberedExportOptions { cur ->
            val defaults = RememberedExportOptions()
            cur.copy(
                epubApplyRules = defaults.epubApplyRules,
                epubCheckMode = defaults.epubCheckMode,
                epubShowMoreDetails = defaults.epubShowMoreDetails
            )
        }

    suspend fun resetAllExportOptions(): RememberedExportOptions =
        updateRememberedExportOptions { cur ->
            RememberedExportOptions(
                audioFolderClearedByReset = true
            ).also { _ -> cur }
        }

    /** Exports non-secret, portable app-level preferences for full JSON backups. */
    suspend fun exportPortableAppPreferencesJson(): JSONObject {
        val prefs = context.dataStore.data.first()
        return JSONObject().apply {
            put("appThemeMode", AppThemeMode.fromStored(prefs[Keys.APP_THEME_MODE]).name)
            put("appColorTheme", AppColorTheme.fromStored(prefs[Keys.APP_COLOR_THEME]).name)
            put("appUiDensity", AppUiDensity.fromStored(prefs[Keys.APP_UI_DENSITY]).name)
            put("appMotionMode", AppMotionMode.fromStored(prefs[Keys.APP_MOTION_MODE]).name)
            put("appTouchVibration", prefs[Keys.APP_TOUCH_VIBRATION] ?: true)
            put("isGridView", prefs[Keys.LIBRARY_GRID_VIEW] ?: true)
            put("libraryGridColumns", (prefs[Keys.LIBRARY_GRID_COLUMNS] ?: 3).coerceIn(2, 5))
            put("showLibraryFolders", prefs[Keys.SHOW_LIBRARY_FOLDERS] ?: true)
            put("audiobookRewindSec", (prefs[Keys.AUDIOBOOK_REWIND_SEC] ?: 10).coerceIn(1, 300))
            put("audiobookForwardSec", (prefs[Keys.AUDIOBOOK_FORWARD_SEC] ?: 30).coerceIn(1, 300))
            put("ttsShowBookCoverInNotification", prefs[Keys.TTS_SHOW_BOOK_COVER_IN_NOTIFICATION] ?: true)
            put("tts", JSONObject().apply {
                put("enginePackage", prefs[Keys.TTS_ENGINE] ?: "")
                put("voiceName", prefs[Keys.TTS_VOICE] ?: "")
                put("localeTag", prefs[Keys.TTS_LOCALE] ?: "")
                put("speechRate", (prefs[Keys.TTS_RATE] ?: 1.0f).toDouble())
                put("pitch", (prefs[Keys.TTS_PITCH] ?: 1.0f).toDouble())
                put("multiVoiceEnabled", prefs[Keys.TTS_MULTI_VOICE_ENABLED] ?: false)
                val disabled = JSONArray()
                (prefs[Keys.TTS_DISABLED_ENGINES] ?: emptySet()).sorted().forEach { disabled.put(it) }
                put("disabledEngines", disabled)
            })
            put("floatingOverlay", JSONObject().apply {
                put("masterEnabled", prefs[Keys.OVERLAY_MASTER_ENABLED] ?: true)
                put("appearanceMode", prefs[Keys.OVERLAY_APPEARANCE_MODE] ?: FloatingAppearanceMode.DEFAULT_THEME.name)
                put("backgroundColorArgb", prefs[Keys.OVERLAY_BG_ARGB] ?: 0xE61E1E24.toInt())
                put("borderColorArgb", prefs[Keys.OVERLAY_BORDER_ARGB] ?: 0x33FFFFFF.toInt())
                put("borderWidthDp", (prefs[Keys.OVERLAY_BORDER_WIDTH_DP] ?: 1).coerceIn(0, 2))
            })
            put(
                "exportDefaults",
                RememberedExportOptions.decode(prefs[Keys.REMEMBERED_EXPORT_OPTIONS]).encodePortableJson()
            )
        }
    }

    /** Restores portable app-level preferences without copying credentials or OS grants. */
    suspend fun restorePortableAppPreferencesJson(raw: JSONObject) {
        context.dataStore.edit { prefs ->
            raw.optString("appThemeMode").takeIf { it.isNotBlank() }?.let {
                prefs[Keys.APP_THEME_MODE] = AppThemeMode.fromStored(it).name
            }
            raw.optString("appColorTheme").takeIf { it.isNotBlank() }?.let {
                prefs[Keys.APP_COLOR_THEME] = AppColorTheme.fromStored(it).name
            }
            raw.optString("appUiDensity").takeIf { it.isNotBlank() }?.let {
                prefs[Keys.APP_UI_DENSITY] = AppUiDensity.fromStored(it).name
            }
            raw.optString("appMotionMode").takeIf { it.isNotBlank() }?.let {
                prefs[Keys.APP_MOTION_MODE] = AppMotionMode.fromStored(it).name
            }
            if (raw.has("appTouchVibration")) {
                prefs[Keys.APP_TOUCH_VIBRATION] = raw.optBoolean("appTouchVibration", true)
            }
            if (raw.has("isGridView")) prefs[Keys.LIBRARY_GRID_VIEW] = raw.optBoolean("isGridView", true)
            if (raw.has("libraryGridColumns")) {
                prefs[Keys.LIBRARY_GRID_COLUMNS] = raw.optInt("libraryGridColumns", 3).coerceIn(2, 5)
            }
            if (raw.has("showLibraryFolders")) {
                prefs[Keys.SHOW_LIBRARY_FOLDERS] = raw.optBoolean("showLibraryFolders", true)
            }
            if (raw.has("audiobookRewindSec")) {
                prefs[Keys.AUDIOBOOK_REWIND_SEC] = raw.optInt("audiobookRewindSec", 10).coerceIn(1, 300)
            }
            if (raw.has("audiobookForwardSec")) {
                prefs[Keys.AUDIOBOOK_FORWARD_SEC] = raw.optInt("audiobookForwardSec", 30).coerceIn(1, 300)
            }
            if (raw.has("ttsShowBookCoverInNotification")) {
                prefs[Keys.TTS_SHOW_BOOK_COVER_IN_NOTIFICATION] = raw.optBoolean("ttsShowBookCoverInNotification", true)
            }
            raw.optJSONObject("tts")?.let { tts ->
                prefs[Keys.TTS_ENGINE] = tts.optString("enginePackage", "")
                prefs[Keys.TTS_VOICE] = tts.optString("voiceName", "")
                prefs[Keys.TTS_LOCALE] = tts.optString("localeTag", "")
                val rate = tts.optDouble("speechRate", 1.0).toFloat()
                if (rate.isFinite()) prefs[Keys.TTS_RATE] = rate.coerceIn(0.3f, 4.0f)
                val pitch = tts.optDouble("pitch", 1.0).toFloat()
                if (pitch.isFinite()) prefs[Keys.TTS_PITCH] = pitch.coerceIn(0.3f, 2.5f)
                prefs[Keys.TTS_MULTI_VOICE_ENABLED] = tts.optBoolean("multiVoiceEnabled", false)
                val disabledSet = linkedSetOf<String>()
                tts.optJSONArray("disabledEngines")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val pkg = arr.optString(i)
                        if (pkg.isNotBlank()) disabledSet.add(pkg)
                    }
                }
                prefs[Keys.TTS_DISABLED_ENGINES] = disabledSet
            }
            raw.optJSONObject("floatingOverlay")?.let { ov ->
                prefs[Keys.OVERLAY_MASTER_ENABLED] = ov.optBoolean("masterEnabled", true)
                val mode = runCatching {
                    FloatingAppearanceMode.valueOf(ov.optString("appearanceMode", FloatingAppearanceMode.DEFAULT_THEME.name))
                }.getOrDefault(FloatingAppearanceMode.DEFAULT_THEME)
                prefs[Keys.OVERLAY_APPEARANCE_MODE] = mode.name
                if (ov.has("backgroundColorArgb")) prefs[Keys.OVERLAY_BG_ARGB] = ov.optInt("backgroundColorArgb")
                if (ov.has("borderColorArgb")) prefs[Keys.OVERLAY_BORDER_ARGB] = ov.optInt("borderColorArgb")
                if (ov.has("borderWidthDp")) prefs[Keys.OVERLAY_BORDER_WIDTH_DP] = ov.optInt("borderWidthDp", 1).coerceIn(0, 2)
            }
            raw.optJSONObject("exportDefaults")?.let { exp ->
                val currentLocal = RememberedExportOptions.decode(prefs[Keys.REMEMBERED_EXPORT_OPTIONS])
                prefs[Keys.REMEMBERED_EXPORT_OPTIONS] = RememberedExportOptions.decodePortableJson(
                    raw = exp,
                    preserveLocal = currentLocal
                ).encode()
            }
        }
    }

    private fun parseSavedFolders(raw: String): List<SavedExportFolder> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { idx ->
                val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                val uri = obj.optString("uri")
                val name = obj.optString("displayName")
                if (uri.isBlank()) null
                else SavedExportFolder(uri = uri, displayName = name.ifBlank { uri }, lastUsedAt = obj.optLong("lastUsedAt", 0L))
            }
        }.getOrDefault(emptyList())
    }
}
