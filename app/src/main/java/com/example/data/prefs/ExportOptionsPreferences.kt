package com.example.data.prefs

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject

const val EXPORT_OPTIONS_SCHEMA_VERSION = 1

/**
 * Safe, reusable export defaults persisted across export sessions.
 *
 * Intentionally excludes per-book/per-run identities (book fileKey, title, author, series,
 * chapter selections or renames, custom cover temp files/URIs, SAF single-file destinations,
 * temporary credentials, wizard step, pending actions, and Read-along sync which always starts ON
 * for EPUB audio exports).
 */
data class RememberedExportOptions(
    val version: Int = EXPORT_OPTIONS_SCHEMA_VERSION,
    val audioIncludeBookCover: Boolean = true,
    val audioNarrator: String = DEFAULT_AUDIO_NARRATOR,
    val audioGenre: String = DEFAULT_AUDIO_GENRE,
    val audioPreferredFolderUri: String = "",
    val audioPreferredFolderName: String = "",
    val audioFolderClearedByReset: Boolean = false,
    val epubApplyRules: Boolean = true,
    val epubCheckMode: String = EPUB_CHECK_BUILTIN,
    val epubShowMoreDetails: Boolean = false,
    val shareChapterFormat: String = SHARE_FORMAT_MD,
    val shareChapterCopyPromptOnAttach: Boolean = true
) {
    fun sanitized(): RememberedExportOptions {
        val cleanFolderUri = audioPreferredFolderUri.trim()
        val cleanFolderName = if (cleanFolderUri.isBlank()) "" else audioPreferredFolderName.trim()
        return copy(
            version = EXPORT_OPTIONS_SCHEMA_VERSION,
            audioNarrator = audioNarrator.trim().take(MAX_NARRATOR_LENGTH),
            audioGenre = audioGenre.trim().take(MAX_GENRE_LENGTH),
            audioPreferredFolderUri = cleanFolderUri,
            audioPreferredFolderName = cleanFolderName,
            epubCheckMode = normalizeCheckMode(epubCheckMode),
            shareChapterFormat = normalizeShareFormat(shareChapterFormat)
        )
    }

    fun encode(): String {
        val clean = sanitized()
        return JSONObject().apply {
            put("version", clean.version)
            put("audioIncludeBookCover", clean.audioIncludeBookCover)
            put("audioNarrator", clean.audioNarrator)
            put("audioGenre", clean.audioGenre)
            put("audioPreferredFolderUri", clean.audioPreferredFolderUri)
            put("audioPreferredFolderName", clean.audioPreferredFolderName)
            put("audioFolderClearedByReset", clean.audioFolderClearedByReset)
            put("epubApplyRules", clean.epubApplyRules)
            put("epubCheckMode", clean.epubCheckMode)
            put("epubShowMoreDetails", clean.epubShowMoreDetails)
            put("shareChapterFormat", clean.shareChapterFormat)
            put("shareChapterCopyPromptOnAttach", clean.shareChapterCopyPromptOnAttach)
        }.toString()
    }

    /** Encodes portable cross-device preferences without local SAF tree URIs or OS grants. */
    fun encodePortableJson(): JSONObject {
        val clean = sanitized()
        return JSONObject().apply {
            put("version", clean.version)
            put("audioIncludeBookCover", clean.audioIncludeBookCover)
            put("audioNarrator", clean.audioNarrator)
            put("audioGenre", clean.audioGenre)
            put("epubApplyRules", clean.epubApplyRules)
            put("epubCheckMode", clean.epubCheckMode)
            put("epubShowMoreDetails", clean.epubShowMoreDetails)
            put("shareChapterFormat", clean.shareChapterFormat)
            put("shareChapterCopyPromptOnAttach", clean.shareChapterCopyPromptOnAttach)
        }
    }

    companion object {
        const val DEFAULT_AUDIO_NARRATOR = "LexiVoice TTS"
        const val DEFAULT_AUDIO_GENRE = "Audiobook"
        const val EPUB_CHECK_BUILTIN = "builtin"
        const val EPUB_CHECK_OFFICIAL = "official"
        const val EPUB_CHECK_SKIP = "skip"
        const val SHARE_FORMAT_TEXT = "TEXT"
        const val SHARE_FORMAT_TXT = "TXT"
        const val SHARE_FORMAT_MD = "MD"
        const val SHARE_FORMAT_HTML = "HTML"

        private const val MAX_NARRATOR_LENGTH = 120
        private const val MAX_GENRE_LENGTH = 80

        fun normalizeCheckMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
            EPUB_CHECK_OFFICIAL -> EPUB_CHECK_OFFICIAL
            EPUB_CHECK_SKIP -> EPUB_CHECK_SKIP
            else -> EPUB_CHECK_BUILTIN
        }

        fun normalizeShareFormat(raw: String?): String = when (raw?.trim()?.uppercase()) {
            SHARE_FORMAT_TEXT -> SHARE_FORMAT_TEXT
            SHARE_FORMAT_TXT -> SHARE_FORMAT_TXT
            SHARE_FORMAT_HTML -> SHARE_FORMAT_HTML
            else -> SHARE_FORMAT_MD
        }

        fun decode(raw: String?): RememberedExportOptions {
            if (raw.isNullOrBlank()) return RememberedExportOptions()
            return runCatching {
                val obj = JSONObject(raw)
                RememberedExportOptions(
                    version = obj.optInt("version", EXPORT_OPTIONS_SCHEMA_VERSION),
                    audioIncludeBookCover = obj.optBoolean("audioIncludeBookCover", true),
                    audioNarrator = obj.optString("audioNarrator", DEFAULT_AUDIO_NARRATOR),
                    audioGenre = obj.optString("audioGenre", DEFAULT_AUDIO_GENRE),
                    audioPreferredFolderUri = obj.optString("audioPreferredFolderUri", ""),
                    audioPreferredFolderName = obj.optString("audioPreferredFolderName", ""),
                    audioFolderClearedByReset = obj.optBoolean("audioFolderClearedByReset", false),
                    epubApplyRules = obj.optBoolean("epubApplyRules", true),
                    epubCheckMode = obj.optString("epubCheckMode", EPUB_CHECK_BUILTIN),
                    epubShowMoreDetails = obj.optBoolean("epubShowMoreDetails", false),
                    shareChapterFormat = obj.optString("shareChapterFormat", SHARE_FORMAT_MD),
                    shareChapterCopyPromptOnAttach = obj.optBoolean("shareChapterCopyPromptOnAttach", true)
                ).sanitized()
            }.getOrDefault(RememberedExportOptions())
        }

        /** Restores portable export defaults while keeping device-local SAF folder grants intact. */
        fun decodePortableJson(
            raw: JSONObject,
            preserveLocal: RememberedExportOptions
        ): RememberedExportOptions {
            return preserveLocal.copy(
                audioIncludeBookCover = raw.optBoolean("audioIncludeBookCover", preserveLocal.audioIncludeBookCover),
                audioNarrator = if (raw.has("audioNarrator")) {
                    raw.optString("audioNarrator", DEFAULT_AUDIO_NARRATOR)
                } else {
                    preserveLocal.audioNarrator
                },
                audioGenre = if (raw.has("audioGenre")) {
                    raw.optString("audioGenre", DEFAULT_AUDIO_GENRE)
                } else {
                    preserveLocal.audioGenre
                },
                epubApplyRules = raw.optBoolean("epubApplyRules", preserveLocal.epubApplyRules),
                epubCheckMode = raw.optString("epubCheckMode", preserveLocal.epubCheckMode),
                epubShowMoreDetails = raw.optBoolean("epubShowMoreDetails", preserveLocal.epubShowMoreDetails),
                shareChapterFormat = raw.optString("shareChapterFormat", preserveLocal.shareChapterFormat),
                shareChapterCopyPromptOnAttach = raw.optBoolean(
                    "shareChapterCopyPromptOnAttach",
                    preserveLocal.shareChapterCopyPromptOnAttach
                )
            ).sanitized()
        }
    }
}

data class ResolvedAudioExportDefaults(
    val folderUri: String = "",
    val folderDisplayName: String = "",
    val includeBookCover: Boolean = true,
    val narrator: String = RememberedExportOptions.DEFAULT_AUDIO_NARRATOR,
    val genre: String = RememberedExportOptions.DEFAULT_AUDIO_GENRE,
    val rejectedRevokedUri: String? = null
)

data class ResolvedEpubExportDefaults(
    val applyRules: Boolean = true,
    val checkMode: String = RememberedExportOptions.EPUB_CHECK_BUILTIN,
    val showMoreDetails: Boolean = false,
    val downgradedFromOfficialCheck: Boolean = false
)

/**
 * Pure validation & resolution of remembered export defaults against active folder grants,
 * book capabilities, and edition flags.
 */
object ExportOptionsResolver {

    fun isSafTreeAccessible(
        uriString: String,
        hasPersistedReadWriteGrant: (String) -> Boolean,
        canOpenWritableTree: (String) -> Boolean
    ): Boolean {
        val clean = uriString.trim()
        if (clean.isBlank()) return false
        return hasPersistedReadWriteGrant(clean) && canOpenWritableTree(clean)
    }

    fun isSafFolderAccessible(context: Context, uriString: String): Boolean {
        val clean = uriString.trim()
        if (clean.isBlank()) return false
        val uri = runCatching { Uri.parse(clean) }.getOrNull() ?: return false
        return isSafTreeAccessible(
            uriString = clean,
            hasPersistedReadWriteGrant = {
                context.contentResolver.persistedUriPermissions.any { perm ->
                    perm.uri == uri && perm.isReadPermission && perm.isWritePermission
                }
            },
            canOpenWritableTree = {
                val tree = runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull()
                tree != null && tree.exists() && tree.canWrite()
            }
        )
    }

    fun resolveAudioDefaults(
        remembered: RememberedExportOptions,
        savedFolders: List<SavedExportFolder>,
        isFolderAccessible: (String) -> Boolean
    ): ResolvedAudioExportDefaults {
        val clean = remembered.sanitized()
        var folderUri = ""
        var folderName = ""
        var revokedUri: String? = null

        if (clean.audioPreferredFolderUri.isNotBlank()) {
            if (isFolderAccessible(clean.audioPreferredFolderUri)) {
                folderUri = clean.audioPreferredFolderUri
                folderName = clean.audioPreferredFolderName.ifBlank {
                    savedFolders.firstOrNull { it.uri == clean.audioPreferredFolderUri }?.displayName
                        ?: "Export Folder"
                }
            } else {
                // Remembered folder's SAF grant was revoked or deleted — never pre-select it.
                revokedUri = clean.audioPreferredFolderUri
            }
        } else if (!clean.audioFolderClearedByReset) {
            val validSaved = savedFolders.firstOrNull { isFolderAccessible(it.uri) }
            if (validSaved != null) {
                folderUri = validSaved.uri
                folderName = validSaved.displayName
            }
        }

        return ResolvedAudioExportDefaults(
            folderUri = folderUri,
            folderDisplayName = folderName,
            includeBookCover = clean.audioIncludeBookCover,
            narrator = clean.audioNarrator,
            genre = clean.audioGenre,
            rejectedRevokedUri = revokedUri
        )
    }

    fun resolveEpubDefaults(
        remembered: RememberedExportOptions,
        epubCheckSupportedInEdition: Boolean,
        eligibleDisplayRuleCount: Int? = null
    ): ResolvedEpubExportDefaults {
        val clean = remembered.sanitized()
        val downgraded = !epubCheckSupportedInEdition &&
            clean.epubCheckMode == RememberedExportOptions.EPUB_CHECK_OFFICIAL
        val effectiveCheckMode = if (downgraded) {
            RememberedExportOptions.EPUB_CHECK_BUILTIN
        } else {
            clean.epubCheckMode
        }
        val effectiveApplyRules = if (eligibleDisplayRuleCount != null && eligibleDisplayRuleCount <= 0) {
            false
        } else {
            clean.epubApplyRules
        }
        return ResolvedEpubExportDefaults(
            applyRules = effectiveApplyRules,
            checkMode = effectiveCheckMode,
            showMoreDetails = clean.epubShowMoreDetails,
            downgradedFromOfficialCheck = downgraded
        )
    }
}
