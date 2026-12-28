package com.example.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "watched_folders")
data class WatchedFolderEntity(
    @PrimaryKey
    val uriOrPath: String,
    val displayName: String,
    val isDirectPath: Boolean,
    val addedAt: Long = System.currentTimeMillis(),
    val lastSyncedAt: Long = 0L,
    val bookCount: Int = 0
)

@Entity(
    tableName = "books",
    indices = [
        Index(value = ["fileKey"], unique = true),
        Index(value = ["folderKey"]),
        Index(value = ["title"]),
        Index(value = ["author"]),
        Index(value = ["lastOpenedAt"]),
        Index(value = ["addedAt"]),
        Index(value = ["shelfId"]),
        Index(value = ["isHidden"]),
        Index(value = ["isFinished"]),
        Index(value = ["canonicalFileKey"]),
        Index(value = ["canonicalFolderKey"])
    ]
)
data class BookEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val fileKey: String,
    val folderKey: String,
    val parentFolderName: String = "",
    val isDirectPath: Boolean,
    val title: String,
    val author: String,
    val language: String = "",
    val coverPath: String? = null,
    val chapterCount: Int = 0,
    val fileSizeBytes: Long = 0L,
    val lastModified: Long = 0L,
    val addedAt: Long = System.currentTimeMillis(),
    val lastOpenedAt: Long = 0L,
    val currentChapterIndex: Int = 0,
    val currentSentenceIndex: Int = 0,
    val scrollOffset: Int = 0,
    /**
     * Where Paged mode was left in [currentChapterIndex], 0f..1f, or -1f when the book has
     * never been read in Paged mode. The scroll reader keeps its own place in [scrollOffset];
     * this is the paged surface's equivalent, so reopening a book in Paged mode no longer
     * starts at the top of the chapter (Phase 15.6).
     */
    val pagedRatio: Float = -1f,
    val progressPercent: Float = 0f,
    val shelfId: Long = 0L,
    val isHidden: Boolean = false,
    val isFinished: Boolean = false,
    val canonicalFileKey: String? = null,
    val canonicalFolderKey: String? = null,
    @ColumnInfo(defaultValue = "'LEGACY_UNKNOWN'")
    val provenance: String = "LEGACY_UNKNOWN",
    @ColumnInfo(defaultValue = "0")
    val isIntentionalDuplicate: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val isAliasHidden: Boolean = false,
    val aliasOfId: Long? = null,
    @ColumnInfo(defaultValue = "'AVAILABLE'")
    val availabilityState: String = "AVAILABLE"
)

@Entity(
    tableName = "audiobooks",
    indices = [
        Index(value = ["fileUri"], unique = true),
        Index(value = ["lastPlayedAt"]),
        Index(value = ["addedAt"]),
        Index(value = ["canonicalFileKey"]),
        Index(value = ["canonicalFolderKey"])
    ]
)
data class AudiobookEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val fileUri: String,
    val isDirectPath: Boolean,
    val title: String,
    val author: String,
    val narrator: String = "LexiVoice TTS",
    val year: String = "",
    val genre: String = "Audiobook",
    val coverPath: String? = null,
    val durationMs: Long = 0L,
    val chapterCount: Int = 0,
    val chaptersJson: String = "[]",
    val sourceEpubKey: String? = null,
    val sourceEpubIsDirect: Boolean = false,
    val syncJsonPath: String? = null,
    val isFolderAudiobook: Boolean = false,
    val folderUri: String? = null,
    val chapterFilesJson: String = "[]",
    /**
     * The book chapter this audiobook's first chapter is.
     *
     * 0 for an audiobook of the whole book, 99 for volume 2 of a novel numbered across
     * volumes. The reader uses it to open the volume the book is actually at instead of the
     * first one linked. See [com.example.audiobook.VolumeProgressRules].
     */
    val chapterOffset: Int = 0,
    /** True once the user has listened to the end of this volume. */
    val isFinished: Boolean = false,
    val lastPositionMs: Long = 0L,
    val lastPlayedAt: Long = 0L,
    val addedAt: Long = System.currentTimeMillis(),
    val canonicalFileKey: String? = null,
    val canonicalFolderKey: String? = null,
    @ColumnInfo(defaultValue = "'LEGACY_UNKNOWN'")
    val provenance: String = "LEGACY_UNKNOWN",
    @ColumnInfo(defaultValue = "'UNSET'")
    val epubLinkState: String = "UNSET",
    val foreignSourceEpubHint: String? = null,
    @ColumnInfo(defaultValue = "0")
    val isIntentionalDuplicate: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val isAliasHidden: Boolean = false,
    val aliasOfId: Long? = null,
    @ColumnInfo(defaultValue = "'AVAILABLE'")
    val availabilityState: String = "AVAILABLE"
)

@Entity(
    tableName = "bookmarks",
    indices = [
        Index(value = ["bookId"]),
        Index(value = ["bookId", "chapterIndex", "sentenceIndex"])
    ]
)
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val bookId: Long,
    val chapterIndex: Int,
    val sentenceIndex: Int,
    val selectedText: String,
    val note: String = "",
    val colorHex: String = "#FFEB3B",
    val type: String = "HIGHLIGHT", // HIGHLIGHT or BOOKMARK
    val createdAt: Long = System.currentTimeMillis(),
    /** Character offsets inside the sentence span; 0,0 means "the whole sentence". */
    val startOffset: Int = 0,
    val endOffset: Int = 0,
    /** Base64 JPEG, downscaled, or empty. Kept small enough for the backup JSON. */
    val noteImage: String = "",
    /** Highlight every occurrence of the selected word in this book, not just this one. */
    val highlightAll: Boolean = false,
    /** Additive: legacy highlights retain solid fill. */
    @ColumnInfo(defaultValue = "'FILL'") val highlightStyle: String = "FILL"
)

@Entity(tableName = "shelves")
data class ShelfEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val name: String,
    val createdAt: Long = System.currentTimeMillis()
)

enum class PronunciationScope {
    GLOBAL,
    BOOK
}

@Entity(
    tableName = "pronunciation_rules",
    indices = [
        Index(value = ["scope"]),
        Index(value = ["bookId"])
    ]
)
data class PronunciationRuleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val findText: String,
    val replaceWith: String,
    val scope: PronunciationScope = PronunciationScope.GLOBAL,
    val bookId: Long? = null,
    val matchCase: Boolean = false,
    val wholeWordOnly: Boolean = true,
    val isEnabled: Boolean = true,
    val applyToAudio: Boolean = true,
    val applyToReaderText: Boolean = false,
    /** TTS = pronunciation rule. TERM = edited term shown in the reader and exported. */
    val kind: String = "TTS",
    /** WORD = legacy sentence anchor; RANGE = exact source paragraph range; PARAGRAPH = full source paragraph; BOOK = every occurrence. */
    val termScope: String = "BOOK",
    /** WORD uses sentence offsets; RANGE uses normalized original paragraph offsets. */
    val sentenceIndex: Int = 0,
    val startOffset: Int = 0,
    val endOffset: Int = 0,
    /** Zip path of the chapter this term is anchored in; empty for whole-book terms. */
    val chapterKey: String = "",
    /** WORD uses the occurrence index; RANGE and PARAGRAPH use the original XHTML paragraph ordinal. */
    val occurrenceIndex: Int = 0
)

/**
 * One character in a book's cast. A character met in chapter one keeps their inferred
 * gender and their assigned local voice in every later chapter, unless the reader edits
 * them in the Character Voices sheet.
 *
 * [geminiVoiceName] is carried over from an earlier design and is never read or written by
 * anything in this build. It stays so a cloud voice path could be added later without a
 * migration; every row holds the same default.
 */
@Entity(
    tableName = "book_characters",
    indices = [
        Index(value = ["bookId"]),
        Index(value = ["bookId", "canonicalName"], unique = true)
    ]
)
data class BookCharacterEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val bookId: Long,
    val canonicalName: String,
    val aliasesJson: String = "[]",
    /** MALE, FEMALE or NEUTRAL. */
    val gender: String = "NEUTRAL",
    val archetype: String = "",
    val colorHex: String = "#C96528",
    val geminiVoiceName: String = "",
    val localVoiceName: String = "",
    val localEnginePackage: String = "",
    val localLocaleTag: String = "",
    val pitchOffset: Float = 1.0f,
    val rateOffset: Float = 1.0f,
    val isUserCustomized: Boolean = false,
    val firstSeenChapter: Int = 0,
    val confidence: Float = 1.0f,
    val mentionCount: Int = 0
)

/**
 * The sentence-to-speaker script for one chapter, cached so a chapter is analysed once.
 * [contentHash] is a hash of the chapter's sentences: if the text changes, the script is
 * stale and analysis runs again.
 */
@Entity(
    tableName = "chapter_speaker_scripts",
    indices = [
        Index(value = ["bookId", "chapterIndex"], unique = true)
    ]
)
data class ChapterSpeakerScriptEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val bookId: Long,
    val chapterIndex: Int,
    val contentHash: String,
    /** JSON array of {"i": sentenceIndex, "s": canonicalSpeakerName, "c": deliveryCue}. */
    val assignmentsJson: String,
    val analyzedAt: Long = System.currentTimeMillis()
)

/**
 * Route-level alias pointing one discovered raw URI/path back to its canonical library row.
 */
@Entity(
    tableName = "media_aliases",
    indices = [
        Index(value = ["mediaType", "rawUri"], unique = true),
        Index(value = ["mediaType", "canonicalKey"]),
        Index(value = ["targetEntityId"])
    ]
)
data class MediaAliasEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val mediaType: String,
    val targetEntityId: Long,
    val canonicalKey: String?,
    val rawUri: String,
    val routeType: String,
    val isDirectPath: Boolean,
    val isReadable: Boolean = true,
    val lastSeenAt: Long = System.currentTimeMillis()
)

/**
 * Independent folder scope membership (EPUB watch, Audio watch, Audio export, Audio excluded).
 * Physical folder identity is tracked via [canonicalFolderKey] without coupling media scopes.
 */
@Entity(
    tableName = "folder_scopes",
    indices = [
        Index(value = ["scope", "rawUriOrPath"], unique = true),
        Index(value = ["scope", "canonicalFolderKey"])
    ]
)
data class FolderScopeEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val canonicalFolderKey: String?,
    val rawUriOrPath: String,
    val scope: String,
    val displayName: String,
    val isDirectPath: Boolean,
    val addedAt: Long = System.currentTimeMillis(),
    val lastSyncedAt: Long = 0L,
    val cachedItemCount: Int = 0,
    val provenance: String
)

/**
 * Ownership tracking for persistable SAF URI grants so removing one scope never revokes a grant
 * still needed by another scope, book, audiobook, or export destination.
 */
@Entity(
    tableName = "uri_grants",
    primaryKeys = ["treeOrDocUri", "ownerType", "ownerId"]
)
data class UriGrantEntity(
    val treeOrDocUri: String,
    val ownerType: String,
    val ownerId: String
)
