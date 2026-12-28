package com.example.data.repo

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.example.audiobook.AudiobookChapterMeta
import com.example.audiobook.BookSyncMap
import com.example.audiobook.AudioExclusionMatcher
import com.example.audiobook.AudioFileIdentity
import com.example.audiobook.CanonicalMediaIdentity
import com.example.audiobook.EpubLinkState
import com.example.audiobook.FolderScopeType
import com.example.audiobook.FolderSyncMapImport
import com.example.audiobook.GrantOwnerType
import com.example.audiobook.MapIndexConversion
import com.example.audiobook.MediaAvailabilityState
import com.example.audiobook.MediaProvenance
import com.example.audiobook.Mp3ChapterFileMeta
import com.example.audiobook.SyncAlignmentSegment
import com.example.audiobook.SyncAlignmentSerializer
import com.example.audiobook.SyncMapChapterEntry
import com.example.audiobook.SyncMapMerger
import com.example.audiobook.VolumeProgressRules
import com.example.data.db.AudiobookDao
import com.example.data.db.AudiobookEntity
import com.example.data.db.FolderDao
import com.example.data.db.FolderScopeDao
import com.example.data.db.FolderScopeEntity
import com.example.data.db.UriGrantDao
import com.example.data.db.UriGrantEntity
import com.example.data.prefs.PreferencesRepository
import com.example.util.sortedNaturallyBy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * MediaStore directories that hold music and system sounds rather than audiobooks.
 * The scan groups every .mp3 by folder, so without this the Music directory becomes
 * an audiobook and shows up in Studio's "continue" rows.
 */
private val MUSIC_DIRECTORIES = listOf(
    "Music/",
    "Ringtones/",
    "Alarms/",
    "Notifications/",
    "Podcasts/"
)

private val MUSIC_DIRECTORY_NAMES = listOf("music", "ringtones", "alarms", "notifications", "podcasts")

/**
 * True when a folder key points into a MediaStore music or system-sound directory.
 *
 * Auto-discovered folders are keyed `folder://content://…/tree/primary%3AMusic%2FAlbum`,
 * which decodes to `…/tree/primary:Music/Album` — the separator before the name is a
 * colon, not a slash, so matching only "/music/" missed every SAF folder. Direct paths
 * (`/storage/emulated/0/Music/Album`) use slashes. Both forms are handled, including a
 * bare `…/Music` or `…:Music` with no subfolder.
 */
fun isUnderMusicDirectory(folderKey: String): Boolean {
    val decoded = runCatching { Uri.decode(folderKey) }
        .getOrDefault(folderKey)
        .lowercase(Locale.ROOT)
        .replace('\\', '/')
    return MUSIC_DIRECTORY_NAMES.any { name ->
        decoded.contains("/$name/") ||
            decoded.contains(":$name/") ||
            decoded.endsWith("/$name") ||
            decoded.endsWith(":$name")
    }
}

enum class ExclusionExistingRowsAction {
    KEEP_VISIBLE,
    HIDE_FROM_LIBRARY
}

data class AudioExclusionPreview(
    val canonicalFolderKey: String?,
    val totalMatching: Int,
    val hideableAutoScanCount: Int,
    val protectedCount: Int
)

data class AudioExclusionResult(
    val scope: FolderScopeEntity?,
    val alreadyExcluded: Boolean,
    val hiddenCount: Int
)

class AudiobookRepository(
    private val context: Context,
    private val audiobookDao: AudiobookDao,
    private val folderDao: FolderDao,
    private val preferencesRepository: PreferencesRepository? = null,
    private val libraryRepository: LibraryRepository? = null,
    private val identityCoordinator: MediaIdentityCoordinator? = null,
    private val folderScopeDao: FolderScopeDao? = null,
    private val uriGrantDao: UriGrantDao? = null
) {
    val audiobooks: Flow<List<AudiobookEntity>> = audiobookDao.observeAllAudiobooks()

    val excludedAudioFolders: Flow<List<FolderScopeEntity>> =
        folderScopeDao?.observeScopesByType(FolderScopeType.AUDIO_EXCLUDED.name) ?: emptyFlow()

    val audioWatchFolders: Flow<List<FolderScopeEntity>> =
        folderScopeDao?.observeScopesByType(FolderScopeType.AUDIO_WATCH.name) ?: emptyFlow()

    /**
     * Adds an independent `AUDIO_WATCH` folder scope (never touches `EPUB_WATCH` or
     * `watched_folders`). Deduplicates by canonical physical folder key inside the audio scope.
     */
    suspend fun addAudioWatchFolder(
        rawUriOrPath: String,
        displayName: String,
        isDirectPath: Boolean,
        scanAfter: Boolean = true
    ): FolderScopeEntity? = withContext(Dispatchers.IO) {
        val dao = folderScopeDao ?: return@withContext null
        val cleaned = rawUriOrPath.trim().removePrefix("folder://")
        if (cleaned.isEmpty()) return@withContext null

        val canonical = CanonicalMediaIdentity.folderIdentityOf(cleaned)
        val existing = dao.getScopesByTypeOnce(FolderScopeType.AUDIO_WATCH.name).firstOrNull { scope ->
            scope.rawUriOrPath == cleaned || (canonical != null && scope.canonicalFolderKey == canonical)
        }
        val resolved = if (existing != null) {
            existing
        } else {
            val candidate = FolderScopeEntity(
                canonicalFolderKey = canonical,
                rawUriOrPath = cleaned,
                scope = FolderScopeType.AUDIO_WATCH.name,
                displayName = displayName.ifBlank {
                    cleaned.substringAfterLast('/').substringAfterLast(':').ifBlank { "Audio Folder" }
                },
                isDirectPath = isDirectPath,
                addedAt = System.currentTimeMillis(),
                provenance = "USER_ADDED"
            )
            val insertedId = dao.insertScopeIgnore(candidate)
            if (cleaned.startsWith("content://")) {
                uriGrantDao?.insertGrantIgnore(
                    UriGrantEntity(
                        treeOrDocUri = cleaned,
                        ownerType = GrantOwnerType.FOLDER_SCOPE.name,
                        ownerId = "${FolderScopeType.AUDIO_WATCH.name}:$cleaned"
                    )
                )
            }
            if (insertedId != -1L) candidate.copy(id = insertedId)
            else dao.findScope(FolderScopeType.AUDIO_WATCH.name, cleaned)
        }
        if (scanAfter && resolved != null) {
            refreshAudioWatchFolder(resolved)
        }
        resolved
    }

    /**
     * Removes only the `AUDIO_WATCH` scope membership and its own `uri_grants` owner row.
     * Never touches `EPUB_WATCH`, `watched_folders`, `books`, `AUDIO_EXPORT`, `AUDIO_EXCLUDED`,
     * manual/linked/played audiobooks, source files, or shared OS persistable grants.
     */
    suspend fun removeAudioWatchFolder(rawUriOrPath: String) = withContext(Dispatchers.IO) {
        val dao = folderScopeDao ?: return@withContext
        val cleaned = rawUriOrPath.trim().removePrefix("folder://")
        val canonical = CanonicalMediaIdentity.folderIdentityOf(cleaned)
        val targets = dao.getScopesByTypeOnce(FolderScopeType.AUDIO_WATCH.name).filter { scope ->
            scope.rawUriOrPath == cleaned || (canonical != null && scope.canonicalFolderKey == canonical)
        }
        for (target in targets) {
            dao.deleteScope(FolderScopeType.AUDIO_WATCH.name, target.rawUriOrPath)
            uriGrantDao?.removeGrant(
                uri = target.rawUriOrPath,
                ownerType = GrantOwnerType.FOLDER_SCOPE.name,
                ownerId = "${FolderScopeType.AUDIO_WATCH.name}:${target.rawUriOrPath}"
            )
        }
    }

    /** Clear AUDIO_WATCH only; exclusions, export destinations, rows and grants stay intact. */
    suspend fun removeAllAudioWatchFolders() = withContext(Dispatchers.IO) {
        val dao = folderScopeDao ?: return@withContext
        val scope = FolderScopeType.AUDIO_WATCH.name
        for (target in dao.getScopesByTypeOnce(scope)) {
            dao.deleteScope(scope, target.rawUriOrPath)
            uriGrantDao?.removeGrant(
                target.rawUriOrPath, GrantOwnerType.FOLDER_SCOPE.name, "$scope:${target.rawUriOrPath}"
            )
        }
    }

    suspend fun refreshAudioWatchFolder(scope: FolderScopeEntity) = withContext(Dispatchers.IO) {
        val exclusionRules = getAudioExclusionRules()
        val discovered = HashSet<String>()
        if (scope.isDirectPath) {
            scanDirectDirectoryForAudiobooks(File(scope.rawUriOrPath), discovered, exclusionRules)
        } else {
            val treeUri = Uri.parse(scope.rawUriOrPath)
            val rootId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            if (rootId != null) {
                scanSafDirectoryForAudiobooks(treeUri, rootId, discovered, exclusionRules)
            }
        }
        folderScopeDao?.updateSyncStats(
            scope = FolderScopeType.AUDIO_WATCH.name,
            rawUriOrPath = scope.rawUriOrPath,
            timestamp = System.currentTimeMillis(),
            count = scope.cachedItemCount
        )
        identityCoordinator?.reconcileProvenAutoAudioDuplicates()
    }

    suspend fun getAudioExclusionRules(): List<AudioExclusionMatcher.ExclusionRule> =
        folderScopeDao
            ?.getScopesByTypeOnce(FolderScopeType.AUDIO_EXCLUDED.name)
            ?.let(AudioExclusionMatcher::fromScopes)
            .orEmpty()

    suspend fun previewAudioExclusion(rawUriOrPath: String): AudioExclusionPreview =
        withContext(Dispatchers.IO) {
            val cleaned = rawUriOrPath.trim().removePrefix("folder://")
            val canonical = CanonicalMediaIdentity.folderIdentityOf(cleaned)
            val rule = AudioExclusionMatcher.ExclusionRule(canonical, cleaned)
            val matching = audiobookDao.getAllAudiobooksOnce().filter {
                !it.isAliasHidden && AudioExclusionMatcher.isAudiobookExcluded(it, listOf(rule))
            }
            val hideable = matching.count(AudioExclusionMatcher::canHideExistingRowOnExclusion)
            AudioExclusionPreview(
                canonicalFolderKey = canonical,
                totalMatching = matching.size,
                hideableAutoScanCount = hideable,
                protectedCount = matching.size - hideable
            )
        }

    /**
     * Persists a user-controlled audio scan exclusion in `folder_scopes` (`AUDIO_EXCLUDED`)
     * without affecting EPUB scanning, manual imports, exports, or existing source files.
     *
     * By default [existingRowsAction] is [ExclusionExistingRowsAction.KEEP_VISIBLE]. When
     * [ExclusionExistingRowsAction.HIDE_FROM_LIBRARY] is requested, only non-protected
     * `AUTO_SCAN` rows are soft-hidden (`isAliasHidden = true`, `aliasOfId = null`); manual,
     * exported, legacy-unknown, linked, played, finished, and map-bearing rows remain visible.
     */
    suspend fun addAudioExclusion(
        rawUriOrPath: String,
        displayName: String,
        isDirectPath: Boolean,
        existingRowsAction: ExclusionExistingRowsAction = ExclusionExistingRowsAction.KEEP_VISIBLE
    ): AudioExclusionResult = withContext(Dispatchers.IO) {
        val dao = folderScopeDao ?: return@withContext AudioExclusionResult(null, false, 0)
        val cleaned = rawUriOrPath.trim().removePrefix("folder://")
        if (cleaned.isEmpty()) return@withContext AudioExclusionResult(null, false, 0)

        val canonical = CanonicalMediaIdentity.folderIdentityOf(cleaned)
        val existingScopes = dao.getScopesByTypeOnce(FolderScopeType.AUDIO_EXCLUDED.name)
        val existing = existingScopes.firstOrNull { scope ->
            scope.rawUriOrPath == cleaned ||
                (canonical != null && scope.canonicalFolderKey == canonical)
        }

        val resolvedScope = if (existing != null) {
            existing
        } else {
            val candidate = FolderScopeEntity(
                canonicalFolderKey = canonical,
                rawUriOrPath = cleaned,
                scope = FolderScopeType.AUDIO_EXCLUDED.name,
                displayName = displayName.ifBlank {
                    cleaned.substringAfterLast('/').substringAfterLast(':').ifBlank { "Excluded Folder" }
                },
                isDirectPath = isDirectPath,
                addedAt = System.currentTimeMillis(),
                provenance = "USER_EXCLUDED"
            )
            val insertedId = dao.insertScopeIgnore(candidate)
            if (cleaned.startsWith("content://")) {
                uriGrantDao?.insertGrantIgnore(
                    UriGrantEntity(
                        treeOrDocUri = cleaned,
                        ownerType = GrantOwnerType.FOLDER_SCOPE.name,
                        ownerId = "${FolderScopeType.AUDIO_EXCLUDED.name}:$cleaned"
                    )
                )
            }
            if (insertedId != -1L) {
                candidate.copy(id = insertedId)
            } else {
                dao.findScope(FolderScopeType.AUDIO_EXCLUDED.name, cleaned)
            }
        }

        val hiddenCount = if (existingRowsAction == ExclusionExistingRowsAction.HIDE_FROM_LIBRARY) {
            hideAutoScannedAudiobooksInExcludedFolder(cleaned)
        } else {
            0
        }
        AudioExclusionResult(
            scope = resolvedScope,
            alreadyExcluded = existing != null,
            hiddenCount = hiddenCount
        )
    }

    /**
     * Soft-hides only non-protected `AUTO_SCAN` audiobook rows inside [rawUriOrPath].
     * Uses `aliasOfId = null` so exclusion-hidden rows stay distinct from canonical duplicate
     * aliases (`aliasOfId != null`) and can be cleanly un-hidden when the exclusion is removed.
     */
    suspend fun hideAutoScannedAudiobooksInExcludedFolder(rawUriOrPath: String): Int =
        withContext(Dispatchers.IO) {
            val cleaned = rawUriOrPath.trim().removePrefix("folder://")
            val rule = AudioExclusionMatcher.ExclusionRule(
                canonicalFolderKey = CanonicalMediaIdentity.folderIdentityOf(cleaned),
                rawUriOrPath = cleaned
            )
            var hidden = 0
            for (row in audiobookDao.getAllAudiobooksOnce()) {
                if (!AudioExclusionMatcher.canHideExistingRowOnExclusion(row)) continue
                if (!AudioExclusionMatcher.isAudiobookExcluded(row, listOf(rule))) continue
                audiobookDao.updateAudiobookAliasState(
                    id = row.id,
                    isAliasHidden = true,
                    aliasOfId = null
                )
                hidden++
            }
            hidden
        }

    /**
     * Removes an audio folder exclusion, drops only its own `uri_grants` ownership row (never
     * revoking a shared OS persistable grant), and restores rows previously soft-hidden solely by
     * exclusion (`isAliasHidden = true && aliasOfId == null`) unless still matched by another
     * active exclusion rule.
     */
    suspend fun removeAudioExclusion(rawUriOrPath: String): Int = withContext(Dispatchers.IO) {
        val dao = folderScopeDao ?: return@withContext 0
        val cleaned = rawUriOrPath.trim().removePrefix("folder://")
        val canonical = CanonicalMediaIdentity.folderIdentityOf(cleaned)
        val targets = dao.getScopesByTypeOnce(FolderScopeType.AUDIO_EXCLUDED.name).filter { scope ->
            scope.rawUriOrPath == cleaned ||
                (canonical != null && scope.canonicalFolderKey == canonical)
        }
        val removedRules = AudioExclusionMatcher.fromScopes(targets)
        for (target in targets) {
            dao.deleteScope(FolderScopeType.AUDIO_EXCLUDED.name, target.rawUriOrPath)
            uriGrantDao?.removeGrant(
                uri = target.rawUriOrPath,
                ownerType = GrantOwnerType.FOLDER_SCOPE.name,
                ownerId = "${FolderScopeType.AUDIO_EXCLUDED.name}:${target.rawUriOrPath}"
            )
        }

        val remainingRules = getAudioExclusionRules()
        var restored = 0
        for (row in audiobookDao.getAllAudiobooksOnce()) {
            if (!row.isAliasHidden || row.aliasOfId != null) continue
            val wasUnderRemoved = removedRules.isNotEmpty() &&
                AudioExclusionMatcher.isAudiobookExcluded(row, removedRules)
            val stillExcluded = remainingRules.isNotEmpty() &&
                AudioExclusionMatcher.isAudiobookExcluded(row, remainingRules)
            if (wasUnderRemoved && !stillExcluded) {
                audiobookDao.updateAudiobookAliasState(
                    id = row.id,
                    isAliasHidden = false,
                    aliasOfId = null
                )
                restored++
            }
        }
        restored
    }

    fun observeAudiobook(id: Long): Flow<AudiobookEntity?> = audiobookDao.observeAudiobookById(id)

    suspend fun getAudiobookById(id: Long): AudiobookEntity? = audiobookDao.getAudiobookById(id)

    fun observeAudiobooksForEpub(fileKey: String): Flow<List<AudiobookEntity>> =
        audiobookDao.observeAudiobooksBySourceEpubKey(fileKey)

    suspend fun getLatestAudiobookForEpub(fileKey: String): AudiobookEntity? =
        audiobookDao.getLatestAudiobookForEpub(fileKey)

    /**
     * Writes the per-volume finished flag from a position, and only when it changes.
     *
     * Called where progress is written, so the badge cannot drift from the saved position.
     */
    suspend fun updateFinishedFromPosition(id: Long, positionMs: Long, durationMs: Long) =
        withContext(Dispatchers.IO) {
            val row = audiobookDao.getAudiobookById(id) ?: return@withContext
            val finished = VolumeProgressRules.finishedAfter(row.isFinished, positionMs, durationMs)
            if (finished != row.isFinished) audiobookDao.updateAudiobookFinished(id, finished)
        }

    /** The volume of [bookKey] that holds [bookChapterIndex], for the reader to open. */
    suspend fun activeAudiobookFor(bookKey: String, bookChapterIndex: Int): AudiobookEntity? =
        withContext(Dispatchers.IO) {
            val linked = runCatching { audiobookDao.getAudiobooksBySourceEpubKeyOnce(bookKey) }
                .getOrDefault(emptyList())
            val chosen = VolumeProgressRules.activeVolume(
                volumes = linked.map {
                    VolumeProgressRules.VolumeRef(
                        id = it.id,
                        chapterOffset = it.chapterOffset,
                        chapterCount = it.chapterCount,
                        lastPlayedAt = it.lastPlayedAt,
                        isFinished = it.isFinished
                    )
                },
                bookChapterIndex = bookChapterIndex
            ) ?: return@withContext null
            linked.firstOrNull { it.id == chosen.id }
        }

    suspend fun updatePlaybackProgress(
        id: Long,
        positionMs: Long,
        playedAt: Long = System.currentTimeMillis()
    ) = withContext(Dispatchers.IO) {
        audiobookDao.updatePlaybackProgress(id, positionMs, playedAt)
    }

    suspend fun registerExportedM4b(
        fileUri: String,
        title: String,
        author: String,
        narrator: String,
        year: String,
        genre: String,
        coverPath: String?,
        durationMs: Long,
        chapters: List<AudiobookChapterMeta>,
        sourceEpubKey: String?,
        sourceEpubIsDirect: Boolean,
        syncSegments: List<SyncAlignmentSegment>,
        folderUri: String? = null,
        isDirectPath: Boolean = false
    ): Long = withContext(Dispatchers.IO) {
        val syncFile = if (syncSegments.isNotEmpty()) {
            val dir = File(context.filesDir, "sync").apply { mkdirs() }
            val hash = sha256(fileUri)
            File(dir, "$hash.json").also {
                SyncAlignmentSerializer.saveSegments(it, syncSegments)
            }.absolutePath
        } else null

        val canonicalFile = CanonicalMediaIdentity.fileIdentityOf(fileUri)
        val canonicalFolder = CanonicalMediaIdentity.parentFolderIdentityOfFile(canonicalFile)
            ?: folderUri?.let { CanonicalMediaIdentity.folderIdentityOf(it) }
        val existing = audiobookDao.getAudiobookByUri(fileUri)
        val resolvedLinkState = when {
            !sourceEpubKey.isNullOrBlank() -> EpubLinkState.LINKED_LOCAL.name
            else -> existing?.epubLinkState ?: EpubLinkState.UNSET.name
        }
        val entity = AudiobookEntity(
            id = existing?.id ?: 0L,
            fileUri = fileUri,
            isDirectPath = isDirectPath,
            title = title,
            author = author,
            narrator = narrator,
            year = year,
            genre = genre,
            coverPath = coverPath ?: existing?.coverPath,
            durationMs = durationMs,
            chapterCount = chapters.size.coerceAtLeast(1),
            chaptersJson = SyncAlignmentSerializer.encodeChapters(chapters),
            sourceEpubKey = sourceEpubKey ?: existing?.sourceEpubKey,
            sourceEpubIsDirect = if (sourceEpubKey != null) sourceEpubIsDirect else (existing?.sourceEpubIsDirect ?: false),
            syncJsonPath = syncFile ?: existing?.syncJsonPath,
            isFolderAudiobook = false,
            folderUri = folderUri ?: existing?.folderUri,
            chapterFilesJson = "[]",
            lastPositionMs = existing?.lastPositionMs ?: 0L,
            lastPlayedAt = existing?.lastPlayedAt ?: 0L,
            addedAt = existing?.addedAt ?: System.currentTimeMillis(),
            canonicalFileKey = canonicalFile,
            canonicalFolderKey = canonicalFolder,
            provenance = MediaProvenance.EXPORT.name,
            epubLinkState = resolvedLinkState
        )
        if (identityCoordinator != null) {
            identityCoordinator.claimAndUpsertAudiobook(
                candidate = entity,
                resolvedCanonicalFileKey = canonicalFile,
                resolvedCanonicalFolderKey = canonicalFolder,
                provenance = MediaProvenance.EXPORT
            ).audiobookId
        } else {
            audiobookDao.upsertAudiobookPreservingProgress(entity)
        }
    }

    suspend fun registerExportedMp3Folder(
        folderUri: String,
        isDirectPath: Boolean,
        syncMap: BookSyncMap,
        provenance: MediaProvenance = MediaProvenance.EXPORT
    ): Long = withContext(Dispatchers.IO) {
        val bookChapterStart = syncMap.chapterOffset
        val flattened = SyncAlignmentSerializer.flattenToTimeline(
            MapIndexConversion.toBookSpace(syncMap)
        )
        val folderKey = "folder://$folderUri"
        val canonicalFolder = CanonicalMediaIdentity.folderIdentityOf(folderUri)

        val syncFile = if (flattened.segments.isNotEmpty()) {
            val dir = File(context.filesDir, "sync").apply { mkdirs() }
            val hash = sha256(folderKey)
            File(dir, "$hash.json").also {
                SyncAlignmentSerializer.saveSegments(it, flattened.segments)
            }.absolutePath
        } else null

        val existing = audiobookDao.getAudiobookByUri(folderKey)
            ?: canonicalFolder?.let {
                audiobookDao.getFolderAudiobooksByCanonicalFolderKey(it)
                    .firstOrNull { row -> !row.isIntentionalDuplicate && !row.isAliasHidden }
            }

        // Strict link resolution (B3): NO silent title-based pairing!
        // Explicit unlink always wins on rescans and automatic folder discovery.
        val rawHint = syncMap.sourceEpubKey?.takeIf { it.isNotBlank() }
        var resolvedEpubKey: String? = null
        var resolvedEpubDirect = false
        var resolvedLinkState = existing?.epubLinkState ?: EpubLinkState.UNSET.name
        var resolvedForeignHint = existing?.foreignSourceEpubHint ?: rawHint

        if (existing?.epubLinkState == EpubLinkState.EXPLICIT_UNLINKED.name) {
            resolvedEpubKey = null
            resolvedEpubDirect = false
            resolvedLinkState = EpubLinkState.EXPLICIT_UNLINKED.name
            resolvedForeignHint = existing.foreignSourceEpubHint ?: rawHint
        } else if (rawHint != null && libraryRepository != null) {
            val exactLocal = libraryRepository.getBookByFileKey(rawHint)
            val canonicalHint = CanonicalMediaIdentity.fileIdentityOf(rawHint)
            val canonicalLocal = exactLocal ?: if (canonicalHint != null) {
                libraryRepository.findBookByCanonicalFileKey(canonicalHint)
            } else {
                null
            }
            if (canonicalLocal != null) {
                resolvedEpubKey = canonicalLocal.fileKey
                resolvedEpubDirect = canonicalLocal.isDirectPath
                resolvedLinkState = EpubLinkState.LINKED_LOCAL.name
            } else {
                // Foreign/unverified source hint must NOT become a local sourceEpubKey link.
                resolvedEpubKey = null
                resolvedEpubDirect = false
                resolvedLinkState = EpubLinkState.FOREIGN_HINT_ONLY.name
                resolvedForeignHint = rawHint
            }
        } else if (!existing?.sourceEpubKey.isNullOrBlank()) {
            resolvedEpubKey = existing?.sourceEpubKey
            resolvedEpubDirect = existing?.sourceEpubIsDirect ?: false
            resolvedLinkState = if (existing?.epubLinkState == EpubLinkState.UNSET.name) {
                EpubLinkState.LINKED_LOCAL.name
            } else {
                existing?.epubLinkState ?: EpubLinkState.LINKED_LOCAL.name
            }
        } else if (rawHint != null) {
            resolvedEpubKey = null
            resolvedEpubDirect = false
            resolvedLinkState = EpubLinkState.FOREIGN_HINT_ONLY.name
            resolvedForeignHint = rawHint
        }

        val validCoverPath = syncMap.coverPath?.takeIf { File(it).exists() }
            ?: existing?.coverPath?.takeIf { File(it).exists() }

        val entity = AudiobookEntity(
            id = existing?.id ?: 0L,
            fileUri = folderKey,
            isDirectPath = isDirectPath,
            title = syncMap.bookTitle,
            author = syncMap.author,
            narrator = syncMap.narrator,
            year = syncMap.year,
            genre = syncMap.genre,
            coverPath = validCoverPath,
            durationMs = flattened.totalDurationMs,
            chapterCount = flattened.chapterFiles.size.coerceAtLeast(flattened.chapters.size).coerceAtLeast(1),
            chaptersJson = SyncAlignmentSerializer.encodeChapters(flattened.chapters),
            sourceEpubKey = resolvedEpubKey,
            sourceEpubIsDirect = resolvedEpubDirect,
            syncJsonPath = syncFile ?: existing?.syncJsonPath,
            isFolderAudiobook = true,
            folderUri = folderUri,
            chapterFilesJson = SyncAlignmentSerializer.encodeChapterFiles(flattened.chapterFiles),
            lastPositionMs = existing?.lastPositionMs ?: 0L,
            lastPlayedAt = existing?.lastPlayedAt ?: 0L,
            addedAt = existing?.addedAt ?: System.currentTimeMillis(),
            canonicalFileKey = null,
            canonicalFolderKey = canonicalFolder,
            provenance = provenance.name,
            epubLinkState = resolvedLinkState,
            foreignSourceEpubHint = resolvedForeignHint
        )
        val id = if (identityCoordinator != null) {
            identityCoordinator.claimAndUpsertAudiobook(
                candidate = entity,
                resolvedCanonicalFileKey = null,
                resolvedCanonicalFolderKey = canonicalFolder,
                provenance = provenance
            ).audiobookId
        } else {
            audiobookDao.upsertAudiobookPreservingProgress(entity)
        }
        // Conditional on purpose: a rescan rebuilds this map from the files and only
        // carries an offset it was given, so a 0 here may mean "unknown" rather than
        // "starts at the beginning". The explicit import is the path that can clear it.
        if (bookChapterStart != 0) audiobookDao.updateChapterOffset(id, bookChapterStart)
        id
    }


    /** What [importFolderWithSyncMap] did, so the caller reports it instead of guessing. */
    sealed interface FolderImportResult {
        data class Imported(
            val audiobookId: Long,
            val chapterCount: Int,
            val chapterFileCount: Int,
            val repairedPaths: Int,
            val leftoverRows: Int
        ) : FolderImportResult

        /** Nothing was written: the map names audio this device does not have. */
        data class MissingAudio(val missing: List<String>) : FolderImportResult

        /**
         * More than one file in the folder carries a name the map asks for. Binding to the
         * first one plays the wrong volume, so the user is asked to make the names unique.
         */
        data class AmbiguousAudio(val names: List<String>) : FolderImportResult

        data class Unreadable(val reason: String) : FolderImportResult

        /** Nothing was written: the caller has to ask which library book this belongs to. */
        data class NeedsEpubChoice(
            val mapTitle: String,
            val mapEpubKey: String?,
            val candidates: List<EpubCandidate>
        ) : FolderImportResult
    }

    data class EpubCandidate(
        val fileKey: String,
        val isDirectPath: Boolean,
        val title: String,
        val author: String
    )

    /**
     * Imports a folder that already holds a `sync_map.json` as ONE linked folder audiobook.
     *
     * The app could only ever build a linked audiobook from its own exports, so an audiobook
     * made elsewhere — five `.m4b` plus a map plus the matching EPUB — had no way in: the scan
     * made one unlinked row per file, and no path read a hand-placed map for playback.
     *
     * Nothing is written unless every chapter's audio is on this device. A map whose paths are
     * dead because the folder moved is repaired by file name where it can be, and reported
     * where it cannot — a half-linked row that plays silence is the bug this avoids.
     *
     * @param mapLocation where the map itself was read from, so the player can open it directly.
     * @param chosenEpubKey the book the user picked when the map's own key matched nothing here.
     */
    suspend fun importFolderWithSyncMap(
        folderUri: String,
        isDirectPath: Boolean,
        mapText: String,
        mapLocation: String,
        chosenEpubKey: String? = null,
        chosenEpubIsDirect: Boolean = false
    ): FolderImportResult = withContext(Dispatchers.IO) {
        val map = SyncAlignmentSerializer.decodeBookSyncMap(mapText)
            ?: return@withContext FolderImportResult.Unreadable("sync_map.json could not be read")

        if (map.chapters.isEmpty()) {
            return@withContext FolderImportResult.Unreadable("sync_map.json lists no chapters")
        }
        FolderSyncMapImport.timingProblem(map)?.let { problem ->
            return@withContext FolderImportResult.Unreadable(
                "sync_map.json: $problem Nothing was imported. Correct the map or scan the audio without it."
            )
        }
        // null means "ask the user", "" means "the user said no book", anything else is
        // the book they picked — so a refusal is never mistaken for an unanswered question.
        val link: Pair<String, Boolean>? = when {
            chosenEpubKey == null -> resolveEpubForMap(map)
                ?: return@withContext FolderImportResult.NeedsEpubChoice(
                    mapTitle = map.bookTitle,
                    mapEpubKey = map.sourceEpubKey,
                    candidates = epubCandidatesFor(map)
                )

            chosenEpubKey.isBlank() -> null
            else -> chosenEpubKey to chosenEpubIsDirect
        }

        // Enumerate the selected folder once, after the link decision. Old paths outside
        // this folder are never trusted, even if they happen to remain readable.
        val index = buildAudioFolderIndex(folderUri, isDirectPath)
        val resolution = FolderSyncMapImport.resolve(
            map = map,
            fallbackFolderUri = folderUri,
            exists = { uri, _ -> index.contains(uri) },
            findByFileName = index::candidates,
            matchesExistingName = index::matchesName
        )
        if (resolution.ambiguousNames.isNotEmpty()) {
            return@withContext FolderImportResult.AmbiguousAudio(resolution.ambiguousNames)
        }
        if (!resolution.isImportable) {
            return@withContext FolderImportResult.MissingAudio(resolution.missingPaths)
        }

        index.coverageProblem(resolution.map.chapters)?.let { problem ->
            return@withContext FolderImportResult.Unreadable(problem)
        }

        // Where this volume starts in the book, captured before the map is renumbered: the row
        // keeps it so the reader can open the volume the book is at.
        val bookChapterStart = resolution.map.chapterOffset
        // Renumber into the book's chapter space here, once. Everything downstream — the
        // player, the reader, the saved position — then speaks book numbers.
        val resolvedMap = MapIndexConversion.toBookSpace(resolution.map)
        val flattened = SyncAlignmentSerializer.flattenToTimeline(resolvedMap)
        if (flattened.chapters.isEmpty()) {
            return@withContext FolderImportResult.Unreadable("sync_map.json lists no chapters")
        }

        val folderKey = "folder://${resolution.folderUri}"
        val canonicalFolder = CanonicalMediaIdentity.folderIdentityOf(resolution.folderUri)
        val foreignHint = resolvedMap.sourceEpubKey?.takeIf { it.isNotBlank() }
        val resolvedLinkState = when {
            chosenEpubKey != null && chosenEpubKey.isBlank() -> EpubLinkState.EXPLICIT_UNLINKED.name
            link != null -> EpubLinkState.LINKED_LOCAL.name
            foreignHint != null -> EpubLinkState.FOREIGN_HINT_ONLY.name
            else -> EpubLinkState.UNSET.name
        }
        val explicitChoiceMade = chosenEpubKey != null

        val playlistFiles = FolderSyncMapImport.playlistFilesFor(flattened.chapterFiles)
            ?: return@withContext FolderImportResult.Unreadable(
                "This map returns to an audio file it already left (A → B → A). One playlist " +
                    "entry per file cannot represent that order, so nothing was imported."
            )
        // Decided here, not inherited: a replacement map with no sentence timings must leave
        // this audiobook with no timing file, or the reader keeps highlighting against
        // timings that belong to a map it no longer has.
        val newSyncPath = FolderSyncMapImport.syncPathAfterImport(
            hasSentences = flattened.segments.isNotEmpty(),
            resolvedPath = syncMapPathFor(
                folderKey = folderKey,
                mapLocation = mapLocation,
                isDirectPath = isDirectPath,
                segments = flattened.segments
            )
        )
        val existing = audiobookDao.getAudiobookByUri(folderKey)
            ?: canonicalFolder?.let {
                audiobookDao.getFolderAudiobooksByCanonicalFolderKey(it)
                    .firstOrNull { row -> !row.isIntentionalDuplicate && !row.isAliasHidden }
            }
        val entity = AudiobookEntity(
            id = existing?.id ?: 0L,
            fileUri = folderKey,
            isDirectPath = resolution.folderUri.startsWith("/"),
            title = resolvedMap.bookTitle,
            author = resolvedMap.author,
            narrator = resolvedMap.narrator,
            year = resolvedMap.year,
            genre = resolvedMap.genre,
            coverPath = resolvedMap.coverPath?.takeIf { it.startsWith("/") && File(it).isFile }
                ?: existing?.coverPath,
            durationMs = flattened.totalDurationMs,
            chapterCount = flattened.chapters.size.coerceAtLeast(1),
            chaptersJson = SyncAlignmentSerializer.encodeChapters(flattened.chapters),
            sourceEpubKey = link?.first,
            sourceEpubIsDirect = link?.second ?: false,
            syncJsonPath = newSyncPath,
            isFolderAudiobook = true,
            folderUri = resolution.folderUri,
            chapterFilesJson = SyncAlignmentSerializer.encodeChapterFiles(playlistFiles),
            lastPositionMs = existing?.lastPositionMs ?: 0L,
            lastPlayedAt = existing?.lastPlayedAt ?: 0L,
            addedAt = existing?.addedAt ?: System.currentTimeMillis(),
            canonicalFileKey = null,
            canonicalFolderKey = canonicalFolder,
            provenance = MediaProvenance.MANUAL_FOLDER.name,
            epubLinkState = resolvedLinkState,
            foreignSourceEpubHint = foreignHint
        )
        val id = if (identityCoordinator != null) {
            identityCoordinator.claimAndUpsertAudiobook(
                candidate = entity,
                resolvedCanonicalFileKey = null,
                resolvedCanonicalFolderKey = canonicalFolder,
                provenance = MediaProvenance.MANUAL_FOLDER,
                explicitLinkOverride = explicitChoiceMade
            ).audiobookId
        } else {
            audiobookDao.upsertAudiobookPreservingProgress(entity)
        }
        // Written even when it is 0: re-importing a whole-book map over a volume that
        // started at 99 must clear the 99, and the shared upsert never touches this
        // column. Only this path knows the answer, so only this path writes it.
        audiobookDao.updateChapterOffset(id, bookChapterStart)
        if (newSyncPath == null) {
            audiobookDao.clearSyncJsonPath(id)
        } else {
            audiobookDao.updateSyncJsonPath(id, newSyncPath)
        }
        if (link == null) {
            audiobookDao.clearSourceEpubLink(id)
        }
        audiobookDao.updateAudiobookProvenance(id, MediaProvenance.MANUAL_FOLDER.name)
        audiobookDao.updateAudiobookLinkState(id, resolvedLinkState, foreignHint)
        // Standalone rows for the same audio may already exist from the folder scan. They are
        // NOT deleted: an unlinked entry at 0:00 is indistinguishable from a manual import or
        // a book played and reset to the start, so the count is reported and the user decides.
        val leftoverRows = singleFileRowsFor(playlistFiles.map { it.fileUri }, keepId = id)
        FolderImportResult.Imported(
            audiobookId = id,
            chapterCount = flattened.chapters.size,
            chapterFileCount = playlistFiles.size,
            repairedPaths = resolution.repairedPaths,
            leftoverRows = leftoverRows
        )
    }

    /**
     * How many standalone rows describe audio this import now covers.
     *
     * Counted, not cleared. The only thing that could justify deleting one is proof that the
     * scan created it and nobody touched it, and the row carries no such proof: an unlinked
     * entry sitting at 0:00 is equally what a manual import looks like, and equally what a
     * book looks like after the user dragged it back to the start. Deleting on that guess
     * costs a library entry and a place in a book to save a tap.
     */
    private suspend fun singleFileRowsFor(fileUris: List<String>, keepId: Long): Int {
        if (fileUris.isEmpty()) return 0
        val wanted = fileUris.mapNotNull { resolveAudioIdentity(it) }.toSet()
        if (wanted.isEmpty()) return 0
        return runCatching { audiobookDao.getAllAudiobooksOnce() }
            .getOrDefault(emptyList())
            .count { row ->
                row.id != keepId && !row.isFolderAudiobook &&
                    // A row whose identity cannot be resolved is not counted either way: it
                    // stays in the library and the dialog does not claim it is a duplicate.
                    resolveAudioIdentity(row.fileUri)?.let { it in wanted } == true
            }
    }

    /**
     * The audio files an existing folder audiobook already plays.
     *
     * Read once per directory — and again after a folder audiobook is registered — rather than
     * per file: decoding a 441-chapter playlist once per file would make the scan quadratic.
     */
    private suspend fun folderAudiobookFileKeys(): Set<String> {
        val groups = runCatching { audiobookDao.getAllAudiobooksOnce() }
            .getOrDefault(emptyList())
            .filter { it.isFolderAudiobook }
        if (groups.isEmpty()) return emptySet()
        val keys = HashSet<String>()
        for (group in groups) {
            SyncAlignmentSerializer.decodeChapterFiles(group.chapterFilesJson)
                .forEach { file -> resolveAudioIdentity(file.fileUri)?.let { keys += it } }
        }
        return keys
    }

    /**
     * The identity of a stored row's audio, asking MediaStore when the uri is only an id.
     *
     * A row written by the MediaStore scan stores `content://media/external/audio/media/1234`,
     * which names no path, so comparing it as a string skipped it and the leftover count came
     * out short. Reading the row's own metadata is what makes it countable.
     *
     * Returns null when the answer cannot be established — before Android 10 the volume and
     * relative path are not exposed — and a null is never matched against anything.
     */
    private fun resolveAudioIdentity(fileUri: String): String? {
        AudioFileIdentity.of(fileUri)?.let { return it }
        if (!fileUri.startsWith("content://")) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching {
            val columns = arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.VOLUME_NAME
            )
            context.contentResolver.query(Uri.parse(fileUri), columns, null, null, null)
                ?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val name = cursor.getString(0)
                    val relative = cursor.getString(1)
                    val volume = cursor.getString(2)
                    AudioFileIdentity.fromMediaStore(volume, relative, name.orEmpty())
                }
        }.getOrNull()
    }

    /**
     * True when a folder audiobook already plays [fileUri], whichever route named it.
     *
     * A file this device cannot identify counts as not covered: a wrong "covered" would leave
     * audio unreachable, and the fallback is the old behaviour of one row per file.
     */
    private fun isCoveredByGroup(fileUri: String, coveredKeys: Set<String>): Boolean {
        val identity = resolveAudioIdentity(fileUri) ?: return false
        return identity in coveredKeys
    }

    /**
     * Resolves a sync map's `sourceEpubKey` strictly to a verified local book on THIS device.
     *
     * B3 guarantee: NO silent title-based or filename-based auto-pairing. Only an exact
     * local `fileKey` or verified `canonicalFileKey` matches automatically; anything else
     * returns `null` so the user explicitly picks (or explicitly imports without a book).
     */
    private suspend fun resolveEpubForMap(map: BookSyncMap): Pair<String, Boolean>? {
        val library = libraryRepository ?: return null
        val key = map.sourceEpubKey?.takeIf { it.isNotBlank() } ?: return null
        library.getBookByFileKey(key)?.let { return it.fileKey to it.isDirectPath }
        val canonicalKey = CanonicalMediaIdentity.fileIdentityOf(key) ?: return null
        return library.findBookByCanonicalFileKey(canonicalKey)?.let { it.fileKey to it.isDirectPath }
    }

    /**
     * Books the user can pick from when the map cannot be linked on its own: title matches
     * first, the whole library after that, capped so the dialog stays usable.
     */
    private suspend fun epubCandidatesFor(map: BookSyncMap): List<EpubCandidate> {
        val library = libraryRepository ?: return emptyList()
        val all = runCatching {
            library.observeLibraryBooks("", null, com.example.data.db.LibrarySortOption.RECENT).first()
        }.getOrDefault(emptyList())
        val wantedTitle = normalisedTitle(map.bookTitle)
        val wantedName = normalisedTitle(
            map.sourceEpubKey?.substringAfterLast('/')?.substringBeforeLast('.') ?: ""
        )
        val matching = all.filter { book ->
            (wantedTitle.isNotBlank() && normalisedTitle(book.title) == wantedTitle) ||
                (wantedName.isNotBlank() && normalisedTitle(book.title) == wantedName)
        }
        return (matching.ifEmpty { all }).take(MAX_EPUB_CANDIDATES).map {
            EpubCandidate(
                fileKey = it.fileKey,
                isDirectPath = it.isDirectPath,
                title = it.title,
                author = it.author
            )
        }
    }

    private fun normalisedTitle(raw: String): String =
        raw.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")

    /**
     * Build a single bounded traversal index. Direct paths cannot escape the selected
     * directory through symlinks; SAF entries are obtained only through the granted tree.
     */
    private fun buildAudioFolderIndex(
        folderUri: String,
        isDirectPath: Boolean
    ): FolderSyncMapImport.AudioFolderIndex {
        val entries = mutableListOf<Pair<String, String>>()
        val visited = HashSet<String>()
        val audioExtensions = setOf("mp3", "m4b", "m4a", "mp4", "aac", "wav", "flac",
            "ogg", "oga", "opus", "mka", "wma", "amr", "aiff", "aif", "alac", "webm", "ac3")
        fun audioName(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT) in audioExtensions
        if (isDirectPath || folderUri.startsWith("/")) {
            val root = File(folderUri).canonicalFile
            val prefix = root.path.trimEnd(File.separatorChar) + File.separator
            fun visit(dir: File, depth: Int) {
                if (depth > MAX_AUDIO_SEARCH_DEPTH || !visited.add(dir.canonicalPath)) return
                for (child in (dir.listFiles() ?: error("Unable to list files in the selected audio folder."))) {
                    val canonical = child.canonicalFile
                    if (!canonical.path.startsWith(prefix)) continue
                    if (child.isFile && audioName(child.name)) entries += child.name to child.absolutePath
                    else if (child.isDirectory && !child.name.startsWith(".")) visit(canonical, depth + 1)
                }
            }
            check(root.isDirectory) { "Selected audio folder is unavailable." }
            visit(root, 0)
        } else {
            val treeUri = Uri.parse(folderUri)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            val queue = ArrayDeque<Pair<String, Int>>()
            queue.add(DocumentsContract.getTreeDocumentId(treeUri) to 0)
            while (queue.isNotEmpty()) {
                val (id, depth) = queue.removeFirst()
                if (depth > MAX_AUDIO_SEARCH_DEPTH || !visited.add(id)) continue
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, id)
                val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
                    ?: error("Unable to list files in the selected audio folder.")
                cursor.use { c ->
                    val idColumn = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameColumn = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeColumn = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    while (c.moveToNext()) {
                        val childId = c.getString(idColumn) ?: error("Audio folder returned an unreadable document.")
                        val name = c.getString(nameColumn) ?: error("Audio folder returned an unnamed document.")
                        val mime = c.getString(mimeColumn) ?: error("Audio folder returned an unknown document type.")
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            queue.add(childId to depth + 1)
                        } else if (mime.startsWith("audio/", ignoreCase = true) || audioName(name)) {
                            val document = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                            entries += name to document.toString()
                        }
                    }
                }
            }
        }
        return FolderSyncMapImport.AudioFolderIndex(entries)
    }

    /**
     * Where the player should read the sentences from.
     *
     * A real map file at a real path is used as it is. A `content://` map cannot be opened
     * with `File`, so its segments are flattened into the app's own directory instead —
     * the same thing [registerExportedMp3Folder] does for its exports.
     */
    private fun syncMapPathFor(
        folderKey: String,
        mapLocation: String,
        isDirectPath: Boolean,
        segments: List<SyncAlignmentSegment>
    ): String? {
        if (isDirectPath && mapLocation.startsWith("/") && File(mapLocation).isFile) {
            return mapLocation
        }
        if (segments.isEmpty()) return null
        val dir = File(context.filesDir, "sync").apply { mkdirs() }
        val target = File(dir, "${sha256(folderKey)}.json")
        SyncAlignmentSerializer.saveSegments(target, segments)
        return target.absolutePath
    }

    suspend fun importM4bUri(uri: Uri): AudiobookEntity? =
        importM4bUriInternal(uri, provenance = MediaProvenance.MANUAL_FILE)

    private suspend fun importM4bUriInternal(
        uri: Uri,
        provenance: MediaProvenance,
        knownCanonicalFileKey: String? = null,
        knownCanonicalFolderKey: String? = null
    ): AudiobookEntity? = withContext(Dispatchers.IO) {
        val key = uri.toString()
        val canonicalFile = knownCanonicalFileKey ?: CanonicalMediaIdentity.fileIdentityOf(key)
        val canonicalFolder = knownCanonicalFolderKey ?: CanonicalMediaIdentity.parentFolderIdentityOfFile(canonicalFile)
        val existing = audiobookDao.getAudiobookByUri(key)
        val doc = DocumentFile.fromSingleUri(context, uri)
        val fallbackName = doc?.name?.removeSuffix(".m4b")?.removeSuffix(".M4B")?.removeSuffix(".m4a")
            ?: "Audiobook"

        val parsed = inspectM4bFromUri(uri, fallbackName, key)
        val entity = AudiobookEntity(
            id = existing?.id ?: 0L,
            fileUri = key,
            isDirectPath = false,
            title = parsed.title,
            author = parsed.author,
            narrator = parsed.narrator,
            year = parsed.year,
            genre = parsed.genre,
            coverPath = parsed.coverPath ?: existing?.coverPath,
            durationMs = parsed.durationMs,
            chapterCount = parsed.chapters.size.coerceAtLeast(1),
            chaptersJson = SyncAlignmentSerializer.encodeChapters(parsed.chapters),
            sourceEpubKey = existing?.sourceEpubKey,
            sourceEpubIsDirect = existing?.sourceEpubIsDirect ?: false,
            syncJsonPath = existing?.syncJsonPath,
            isFolderAudiobook = false,
            folderUri = existing?.folderUri,
            chapterFilesJson = "[]",
            lastPositionMs = existing?.lastPositionMs ?: 0L,
            lastPlayedAt = existing?.lastPlayedAt ?: 0L,
            addedAt = existing?.addedAt ?: System.currentTimeMillis(),
            canonicalFileKey = canonicalFile,
            canonicalFolderKey = canonicalFolder,
            provenance = provenance.name
        )
        if (identityCoordinator != null) {
            identityCoordinator.claimAndUpsertAudiobook(
                candidate = entity,
                resolvedCanonicalFileKey = canonicalFile,
                resolvedCanonicalFolderKey = canonicalFolder,
                provenance = provenance
            ).audiobook
        } else {
            val id = audiobookDao.upsertAudiobookPreservingProgress(entity)
            audiobookDao.getAudiobookByUri(key) ?: entity.copy(id = id)
        }
    }

    suspend fun scanFoldersForAudiobooks() = withContext(Dispatchers.IO) {
        val audioWatchScopes = if (folderScopeDao != null) {
            folderScopeDao.getScopesByTypeOnce(FolderScopeType.AUDIO_WATCH.name)
        } else {
            folderDao.getAllFolders().map {
                FolderScopeEntity(
                    canonicalFolderKey = CanonicalMediaIdentity.folderIdentityOf(it.uriOrPath),
                    rawUriOrPath = it.uriOrPath,
                    scope = FolderScopeType.AUDIO_WATCH.name,
                    displayName = it.displayName,
                    isDirectPath = it.isDirectPath,
                    addedAt = it.addedAt,
                    lastSyncedAt = it.lastSyncedAt,
                    cachedItemCount = 0,
                    provenance = "LEGACY_WATCHED"
                )
            }
        }
        val exportFolderUris = runCatching {
            preferencesRepository?.savedExportFolders?.first()?.map { it.uri }.orEmpty()
        }.getOrDefault(emptyList())
        val exclusionRules = getAudioExclusionRules()

        val scannedSafTrees = HashSet<String>()
        val discoveredFolderKeys = HashSet<String>()

        // Automatic whole-device discovery through MediaStore first. Audio is
        // media, so this needs no restricted permission and no folder picking.
        scanMediaStoreForAudiobooks(discoveredFolderKeys, exclusionRules)

        for (scope in audioWatchScopes) {
            if (scope.isDirectPath) {
                scanDirectDirectoryForAudiobooks(File(scope.rawUriOrPath), discoveredFolderKeys, exclusionRules)
            } else {
                if (scannedSafTrees.add(scope.rawUriOrPath)) {
                    val treeUri = Uri.parse(scope.rawUriOrPath)
                    val rootId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: continue
                    scanSafDirectoryForAudiobooks(treeUri, rootId, discoveredFolderKeys, exclusionRules)
                }
            }
            folderScopeDao?.updateSyncStats(
                scope = FolderScopeType.AUDIO_WATCH.name,
                rawUriOrPath = scope.rawUriOrPath,
                timestamp = System.currentTimeMillis(),
                count = scope.cachedItemCount
            )
        }

        for (uriStr in exportFolderUris) {
            if (scannedSafTrees.add(uriStr)) {
                val treeUri = Uri.parse(uriStr)
                val rootId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: continue
                scanSafDirectoryForAudiobooks(treeUri, rootId, discoveredFolderKeys, exclusionRules)
            }
        }

        // Non-destructive survival (B3): manual, exported, linked, explicitly unlinked, played,
        // or map-bearing rows are NEVER removed by automated scans. Excluded folders are also
        // skipped so excluding never triggers silent deletion of existing entries.
        if (audioWatchScopes.isNotEmpty() || exportFolderUris.isNotEmpty()) {
            val allExisting = runCatching { audiobookDao.getAllAudiobooksOnce() }.getOrDefault(emptyList())
            for (item in allExisting) {
                if (!item.isFolderAudiobook) continue
                if (AudioExclusionMatcher.isAudiobookExcluded(item, exclusionRules)) continue
                val canonicalFolder = item.canonicalFolderKey
                    ?: CanonicalMediaIdentity.folderIdentityOf(item.folderUri ?: item.fileUri)
                if (item.fileUri in discoveredFolderKeys ||
                    (canonicalFolder != null && canonicalFolder in discoveredFolderKeys)
                ) continue
                val isProtected = isProtectedFromAutoPrune(item)
                if (isProtected) {
                    if (isFolderProvablyGone(item.fileUri)) {
                        audiobookDao.updateAudiobookAvailability(
                            item.id,
                            MediaAvailabilityState.MISSING_UNVERIFIED.name
                        )
                    }
                    continue
                }
                if (isFolderProvablyGone(item.fileUri)) {
                    audiobookDao.deleteAudiobook(item.id)
                }
            }

            fun normalizeFallbackFolder(raw: String): String {
                val cleaned = raw.trim().removePrefix("folder://")
                val normalized = when {
                    cleaned.startsWith("content://") ->
                        CanonicalMediaIdentity.percentDecode(
                            cleaned.substringBefore('?').substringBefore('#')
                        ).lowercase(Locale.ROOT)
                    cleaned.startsWith("file://") ->
                        CanonicalMediaIdentity.percentDecode(
                            cleaned.removePrefix("file://").substringBefore('?').substringBefore('#')
                        ).replace('\\', '/').lowercase(Locale.ROOT)
                    else ->
                        cleaned.replace('\\', '/').lowercase(Locale.ROOT)
                }
                return normalized.trimEnd('/')
            }

            fun matchesAny(folderKey: String, keys: List<String>): Boolean {
                val canonicalTarget = CanonicalMediaIdentity.folderIdentityOf(folderKey)
                val row = normalizeFallbackFolder(folderKey)
                return keys.any { key ->
                    val canonicalKey = CanonicalMediaIdentity.folderIdentityOf(key)
                    if (canonicalTarget != null && canonicalKey != null) {
                        CanonicalMediaIdentity.isWithinFolderBoundary(canonicalTarget, canonicalKey)
                    } else {
                        val decoded = normalizeFallbackFolder(key)
                        decoded.isNotBlank() && (row == decoded || row.startsWith("$decoded/"))
                    }
                }
            }

            val deliberate = audioWatchScopes.map { it.rawUriOrPath } + exportFolderUris
            for (item in allExisting) {
                if (!item.isFolderAudiobook) continue
                if (AudioExclusionMatcher.isAudiobookExcluded(item, exclusionRules)) continue
                if (!isUnderMusicDirectory(item.folderUri ?: item.fileUri)) continue
                if (matchesAny(item.fileUri.removePrefix("folder://"), deliberate)) continue
                if (isProtectedFromAutoPrune(item)) continue
                audiobookDao.deleteAudiobook(item.id)
            }
        }

        // Only soft-hide demonstrably AUTO_SCAN, identical-source, conflict-free duplicates.
        identityCoordinator?.reconcileProvenAutoAudioDuplicates()
    }

    private fun isProtectedFromAutoPrune(item: AudiobookEntity): Boolean {
        if (item.provenance == MediaProvenance.MANUAL_FOLDER.name ||
            item.provenance == MediaProvenance.MANUAL_FILE.name ||
            item.provenance == MediaProvenance.EXPORT.name
        ) return true
        if (item.epubLinkState == EpubLinkState.EXPLICIT_UNLINKED.name) return true
        if (!item.syncJsonPath.isNullOrBlank()) return true
        if (!item.sourceEpubKey.isNullOrBlank()) return true
        if (item.lastPositionMs > 0L) return true
        return false
    }

    suspend fun scanFoldersForM4b() = scanFoldersForAudiobooks()

    /**
     * Automatic audiobook discovery through MediaStore.
     *
     * Audio is media, so on API 33+ READ_MEDIA_AUDIO exposes every .m4b and .mp3
     * on the device, and on API <= 32 READ_EXTERNAL_STORAGE does the same. No
     * folder picking and no All Files Access is involved. Results are stored as
     * content:// URIs with isDirectPath = false so every later read goes through
     * ContentResolver.
     *
     * This complements, rather than replaces, the SAF folders below: SAF remains
     * the route for custom and SD-card directories the user grants explicitly,
     * and anything already indexed by URI is skipped, so the two paths never
     * produce duplicate rows.
     */
    /** One file as MediaStore exposed it, before de-duplication. */
    private data class MediaStoreAudioCandidate(
        val uri: Uri,
        val displayName: String,
        val sizeBytes: Long,
        val fromAudioCollection: Boolean,
        /** MediaStore's volume for the file, `external_primary` or the card's id. */
        val volumeName: String? = null,
        /** Directory inside that volume, with a trailing slash. */
        val relativePath: String? = null
    )

    private suspend fun scanMediaStoreForAudiobooks(
        discoveredFolderKeys: MutableSet<String>,
        exclusionRules: List<AudioExclusionMatcher.ExclusionRule> = emptyList()
    ) {
        val candidates = mutableListOf<MediaStoreAudioCandidate>()

        collectMediaStoreAudio(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, candidates)
        // .m4b is audio/mp4 and normally lands in MediaStore.Audio, but some vendor
        // indexers file it as a generic document, so sweep Files too.
        collectMediaStoreAudio(MediaStore.Files.getContentUri("external"), false, candidates)

        if (candidates.isEmpty()) return

        // The SAME file appears in both collections under different URIs
        // (…/audio/media/<id> and …/file/<id>). Keying on the URI string therefore
        // produced two audiobook rows for every file, so group by name+size and
        // treat each group as a single file.
        // Grouped by file identity, not by name and size. Two different `Vol 1.m4b` files of
        // the same size are two books, and grouping them together let the stray-row cleanup
        // below delete one file's library entry as the other file's duplicate. An unknown
        // identity falls back to the uri, so it never groups with anything.
        val byFile = candidates.groupBy { candidate ->
            AudioFileIdentity.groupingKey(
                identity = AudioFileIdentity.fromMediaStore(
                    volumeName = candidate.volumeName,
                    relativePath = candidate.relativePath,
                    displayName = candidate.displayName
                ),
                uri = candidate.uri.toString()
            )
        }

        // A file a folder audiobook already plays is not also a book of its own, or every
        // refresh would put the split entries back after the user imported the folder once.
        // Compared by file identity, not by uri string: MediaStore names this file differently
        // from the folder picker, and the strings never match even for the same bytes.
        val mediaStoreCoveredFiles = folderAudiobookFileKeys()

        for (group in byFile.values) {
            // Prefer the audio collection: it yields the proper audio content URI.
            val preferred = group.firstOrNull { it.fromAudioCollection } ?: group.first()
            val displayName = preferred.displayName
            val lower = displayName.lowercase(Locale.ROOT)
            val key = preferred.uri.toString()

            val identity = AudioFileIdentity.fromMediaStore(
                volumeName = preferred.volumeName,
                relativePath = preferred.relativePath,
                displayName = displayName
            )
            val folderIdentity = CanonicalMediaIdentity.folderFromMediaStore(
                volumeName = preferred.volumeName,
                relativePath = preferred.relativePath
            )
            // B4 user-controlled recursive exclusion: ignore excluded candidates before any
            // insert, update, or standalone .mp3 cleanup.
            if (AudioExclusionMatcher.isExcluded(identity ?: folderIdentity, key, exclusionRules)) {
                continue
            }

            // The other collection's row for this same file is NOT removed. Same audio is not
            // the same library entry: that row may be the only one carrying the EPUB link or
            // the place the user stopped listening, and identity matching exists to stop new
            // duplicates being made, not to choose which of two entries survives.
            val existing = audiobookDao.getAudiobookByUri(key)

            // Only .m4b is a genuinely single-file audiobook. An .mp3 is chapter
            // material owned by the folder scan, which registers the containing
            // folder as one audiobook with chapters.
            if (!lower.endsWith(".m4b")) {
                // An .mp3 is chapter material owned by the folder scan. A standalone row for
                // it is only cleared when nobody has claimed it: a linked or played entry is
                // somebody's book, and losing it costs their link and their place.
                val claimed = existing != null && (
                    !existing.sourceEpubKey.isNullOrBlank() || existing.lastPositionMs > 0L
                    )
                if (existing != null && !existing.isFolderAudiobook && !claimed) {
                    audiobookDao.deleteAudiobook(existing.id)
                }
                continue
            }

            val canonicalAlreadyExists = identity != null &&
                audiobookDao.getAudiobooksByCanonicalFileKey(identity)
                    .any { !it.isFolderAudiobook && !it.isIntentionalDuplicate && !it.isAliasHidden }
            val createRow = FolderSyncMapImport.shouldCreateStandaloneRow(
                hasRowForFile = existing != null || canonicalAlreadyExists,
                coveredByGroup = identity != null && identity in mediaStoreCoveredFiles
            )
            if (!createRow) continue

            val entity = mediaStoreM4bEntity(preferred.uri, displayName, key)?.copy(
                canonicalFileKey = identity,
                canonicalFolderKey = folderIdentity,
                provenance = MediaProvenance.AUTO_SCAN.name
            ) ?: continue
            if (identityCoordinator != null) {
                identityCoordinator.claimAndUpsertAudiobook(
                    candidate = entity,
                    resolvedCanonicalFileKey = identity,
                    resolvedCanonicalFolderKey = folderIdentity,
                    provenance = MediaProvenance.AUTO_SCAN
                )
            } else {
                audiobookDao.upsertAudiobookPreservingProgress(entity)
            }
            entity.folderUri?.let { discoveredFolderKeys.add(it) }
            folderIdentity?.let { discoveredFolderKeys.add(it) }
        }
    }

    /** Reads one MediaStore collection and appends every .m4b / .mp3 it exposes. */
    private fun collectMediaStoreAudio(
        collection: Uri,
        fromAudioCollection: Boolean,
        out: MutableList<MediaStoreAudioCandidate>
    ) {
        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.VOLUME_NAME
            )
        } else {
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE
            )
        }
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? OR " +
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
        val selectionArgs = arrayOf("%.m4b", "%.mp3")

        runCatching {
            context.contentResolver
                .query(collection, projection, selection, selectionArgs, null)
                ?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                    val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val relIdx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                    val volIdx = cursor.getColumnIndex(MediaStore.MediaColumns.VOLUME_NAME)
                    while (cursor.moveToNext()) {
                        val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                        val lower = name.lowercase(Locale.ROOT)
                        if (!lower.endsWith(".m4b") && !lower.endsWith(".mp3")) continue
                        // Music, ringtones and alarm sounds are audio files too, and the
                        // scan groups every .mp3 by its folder — which turned the user's
                        // Music directory into an audiobook. Skip those directories.
                        if (relIdx >= 0) {
                            val relative = cursor.getString(relIdx).orEmpty()
                            if (MUSIC_DIRECTORIES.any { relative.startsWith(it, ignoreCase = true) }) {
                                continue
                            }
                        }
                        val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else -1L
                        out.add(
                            MediaStoreAudioCandidate(
                                uri = ContentUris.withAppendedId(collection, id),
                                displayName = name,
                                sizeBytes = size,
                                fromAudioCollection = fromAudioCollection,
                                volumeName = if (volIdx >= 0) cursor.getString(volIdx) else null,
                                relativePath = if (relIdx >= 0) cursor.getString(relIdx) else null
                            )
                        )
                    }
                }
        }
    }

    /**
     * True only when the backing folder can be shown to no longer exist. Any doubt —
     * unreadable volume, missing permission, provider error — returns false so the
     * row survives.
     */
    fun isFolderProvablyGone(folderKey: String): Boolean {
        if (!folderKey.startsWith("folder://")) return false
        val target = folderKey.removePrefix("folder://")

        if (target.startsWith("content://")) {
            // SAF: only when the provider still resolves the document and says it is
            // gone. A failed query means "unknown", so the row survives.
            return runCatching {
                DocumentFile.fromSingleUri(context, Uri.parse(target))?.exists() == false
            }.getOrDefault(false)
        }

        // Direct path. File.exists() returns false both for "deleted" and for "this
        // app may not read here" — an SD card without All Files Access looks exactly
        // like a deleted folder. Only trust a negative answer when the parent
        // directory is actually listable, otherwise the row is kept.
        val file = File(target)
        val parent = file.parentFile ?: return false
        if (!parent.canRead()) return false
        return runCatching { !file.exists() }.getOrDefault(false)
    }

    private fun mediaStoreM4bEntity(uri: Uri, displayName: String, key: String): AudiobookEntity? {
        val fallbackTitle = displayName.substringBeforeLast('.')
        val parsed = inspectM4bFromUri(uri, fallbackTitle, key)
        return AudiobookEntity(
            fileUri = key,
            isDirectPath = false,
            title = parsed.title,
            author = parsed.author,
            narrator = parsed.narrator,
            year = parsed.year,
            genre = parsed.genre,
            coverPath = parsed.coverPath,
            durationMs = parsed.durationMs,
            chapterCount = parsed.chapters.size.coerceAtLeast(1),
            chaptersJson = SyncAlignmentSerializer.encodeChapters(parsed.chapters),
            isFolderAudiobook = false,
            folderUri = MEDIASTORE_AUDIO_FOLDER_PREFIX + (uri.lastPathSegment ?: "Device audio"),
            chapterFilesJson = "[]",
            addedAt = System.currentTimeMillis()
        )
    }

    private suspend fun scanDirectDirectoryForAudiobooks(
        root: File,
        discoveredFolderKeys: MutableSet<String>,
        exclusionRules: List<AudioExclusionMatcher.ExclusionRule> = emptyList()
    ) {
        if (!root.exists() || !root.isDirectory) return

        val queue = ArrayDeque<File>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            if (dir.name.startsWith(".")) continue
            val dirCanonical = CanonicalMediaIdentity.folderIdentityOf(dir.absolutePath)
            if (AudioExclusionMatcher.isExcluded(dirCanonical, dir.absolutePath, exclusionRules)) {
                continue
            }
            val children = dir.listFiles() ?: continue

            val mp3Files = mutableListOf<File>()
            val syncMapFiles = mutableListOf<File>()
            // Files a folder audiobook already plays. Recomputed after a folder is registered
            // below, so a refresh cannot re-split one book into a row per file.
            var coveredByGroups = folderAudiobookFileKeys()

            for (child in children) {
                if (child.isDirectory) {
                    if (!child.name.startsWith(".")) {
                        val childCanonical = CanonicalMediaIdentity.folderIdentityOf(child.absolutePath)
                        if (!AudioExclusionMatcher.isExcluded(childCanonical, child.absolutePath, exclusionRules)) {
                            queue.addLast(child)
                        }
                    }
                } else if (child.isFile) {
                    when {
                        child.name.endsWith(".m4b", ignoreCase = true) -> {
                            val canonicalFile = CanonicalMediaIdentity.fileIdentityOf(child.absolutePath)
                            val canonicalFolder = CanonicalMediaIdentity.folderIdentityOf(dir.absolutePath)
                            if (AudioExclusionMatcher.isExcluded(canonicalFile, child.absolutePath, exclusionRules)) {
                                continue
                            }
                            val existingDirect = audiobookDao.getAudiobookByUri(child.absolutePath)
                            val canonicalExists = canonicalFile != null &&
                                audiobookDao.getAudiobooksByCanonicalFileKey(canonicalFile)
                                    .any { !it.isFolderAudiobook && !it.isIntentionalDuplicate && !it.isAliasHidden }
                            val createRow = FolderSyncMapImport.shouldCreateStandaloneRow(
                                hasRowForFile = existingDirect != null || canonicalExists,
                                coveredByGroup = isCoveredByGroup(child.absolutePath, coveredByGroups)
                            )
                            if (createRow) {
                                val parsed = inspectM4bFromFile(child, child.nameWithoutExtension, child.absolutePath)
                                val entity = AudiobookEntity(
                                    fileUri = child.absolutePath,
                                    isDirectPath = true,
                                    title = parsed.title,
                                    author = parsed.author,
                                    narrator = parsed.narrator,
                                    year = parsed.year,
                                    genre = parsed.genre,
                                    coverPath = parsed.coverPath,
                                    durationMs = parsed.durationMs,
                                    chapterCount = parsed.chapters.size.coerceAtLeast(1),
                                    chaptersJson = SyncAlignmentSerializer.encodeChapters(parsed.chapters),
                                    folderUri = dir.absolutePath,
                                    canonicalFileKey = canonicalFile,
                                    canonicalFolderKey = canonicalFolder,
                                    provenance = MediaProvenance.AUTO_SCAN.name
                                )
                                if (identityCoordinator != null) {
                                    identityCoordinator.claimAndUpsertAudiobook(
                                        candidate = entity,
                                        resolvedCanonicalFileKey = canonicalFile,
                                        resolvedCanonicalFolderKey = canonicalFolder,
                                        provenance = MediaProvenance.AUTO_SCAN
                                    )
                                } else {
                                    audiobookDao.upsertAudiobookPreservingProgress(entity)
                                }
                            }
                        }
                        child.name.endsWith(".mp3", ignoreCase = true) -> mp3Files.add(child)
                        isSyncMapFileName(child.name) -> syncMapFiles.add(child)
                    }
                }
            }

            if (mp3Files.isNotEmpty()) {
                val decodedSyncs = syncMapFiles.mapNotNull { f ->
                    runCatching { SyncAlignmentSerializer.decodeBookSyncMap(f.readText()) }
                        .getOrNull()?.let { f to it }
                }
                val validSyncs = decodedSyncs.mapNotNull { FolderSyncMapImport.usableTimingsForScan(it.second) }
                val existingSync = SyncMapMerger.merge(validSyncs)
                    ?.takeIf { FolderSyncMapImport.timingProblem(it) == null }
                val allMapsValid = decodedSyncs.size == syncMapFiles.size &&
                    decodedSyncs.all { FolderSyncMapImport.timingProblem(it.second) == null }
                if (existingSync != null && allMapsValid && validSyncs.size > 1) {
                    val consolidated = decodedSyncs
                        .firstOrNull { it.first.name.equals(SYNC_MAP_FILE_NAME, ignoreCase = true) }
                        ?.second
                    if (!SyncMapMerger.isUpToDate(consolidated, existingSync)) {
                        writeConsolidatedSyncMapToFile(File(dir, SYNC_MAP_FILE_NAME), existingSync)
                    }
                }
                val syncMap = buildBookSyncMapFromDirectMp3s(dir, mp3Files, existingSync)
                discoveredFolderKeys.add("folder://${dir.absolutePath}")
                CanonicalMediaIdentity.folderIdentityOf(dir.absolutePath)?.let { discoveredFolderKeys.add(it) }
                registerExportedMp3Folder(
                    folderUri = dir.absolutePath,
                    isDirectPath = true,
                    syncMap = syncMap,
                    provenance = MediaProvenance.AUTO_SCAN
                )
                coveredByGroups = folderAudiobookFileKeys()
            }
        }
    }


    private suspend fun scanSafDirectoryForAudiobooks(
        treeUri: Uri,
        rootDocId: String,
        discoveredFolderKeys: MutableSet<String>,
        exclusionRules: List<AudioExclusionMatcher.ExclusionRule> = emptyList()
    ) {
        val queue = ArrayDeque<Pair<String, String>>()
        queue.add(rootDocId to "Audiobooks")
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )

        while (queue.isNotEmpty()) {
            val (docId, dirName) = queue.removeFirst()
            val dirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            val dirCanonical = CanonicalMediaIdentity.folderIdentityOf(dirUri.toString())
            val treeCanonical = if (docId == rootDocId) {
                CanonicalMediaIdentity.folderIdentityOf(treeUri.toString())
            } else {
                null
            }
            if (AudioExclusionMatcher.isExcluded(dirCanonical ?: treeCanonical, dirUri.toString(), exclusionRules) ||
                (docId == rootDocId && AudioExclusionMatcher.isExcluded(treeCanonical, treeUri.toString(), exclusionRules))
            ) {
                continue
            }
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)

            val mp3Docs = mutableListOf<Triple<String, String, Uri>>()
            // Same rule as the direct-path scan: a file a folder audiobook already plays does
            // not get a standalone row of its own.
            var coveredByGroups = folderAudiobookFileKeys()
            val syncMapUris = mutableListOf<Uri>()

            runCatching {
                context.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
                    val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    while (c.moveToNext()) {
                        val cid = c.getString(idIdx) ?: continue
                        val name = c.getString(nameIdx).orEmpty()
                        val mime = c.getString(mimeIdx).orEmpty()
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (!name.startsWith(".")) {
                                val childDirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, cid)
                                val childCanonical = CanonicalMediaIdentity.folderIdentityOf(childDirUri.toString())
                                if (!AudioExclusionMatcher.isExcluded(childCanonical, childDirUri.toString(), exclusionRules)) {
                                    queue.addLast(cid to name)
                                }
                            }
                        } else {
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, cid)
                            when {
                                name.endsWith(".m4b", ignoreCase = true) -> {
                                    val canonicalFile = CanonicalMediaIdentity.fileIdentityOf(docUri.toString())
                                    if (AudioExclusionMatcher.isExcluded(canonicalFile, docUri.toString(), exclusionRules)) {
                                        continue
                                    }
                                    val existingSaf = audiobookDao.getAudiobookByUri(docUri.toString())
                                    val canonicalExists = canonicalFile != null &&
                                        audiobookDao.getAudiobooksByCanonicalFileKey(canonicalFile)
                                            .any { !it.isFolderAudiobook && !it.isIntentionalDuplicate && !it.isAliasHidden }
                                    val createRow = FolderSyncMapImport.shouldCreateStandaloneRow(
                                        hasRowForFile = existingSaf != null || canonicalExists,
                                        coveredByGroup = isCoveredByGroup(docUri.toString(), coveredByGroups)
                                    )
                                    if (createRow) {
                                        importM4bUriInternal(
                                            uri = docUri,
                                            provenance = MediaProvenance.AUTO_SCAN,
                                            knownCanonicalFileKey = canonicalFile,
                                            knownCanonicalFolderKey = CanonicalMediaIdentity.parentFolderIdentityOfFile(canonicalFile)
                                        )
                                    }
                                }
                                name.endsWith(".mp3", ignoreCase = true) -> {
                                    mp3Docs.add(Triple(cid, name, docUri))
                                }
                                isSyncMapFileName(name) -> syncMapUris.add(docUri)
                            }
                        }
                    }
                }
            }

            if (mp3Docs.isNotEmpty()) {
                val decodedSyncs = syncMapUris.mapNotNull { uri ->
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { r ->
                            SyncAlignmentSerializer.decodeBookSyncMap(r.readText())
                        }
                    }.getOrNull()
                }
                val validSyncs = decodedSyncs.mapNotNull(FolderSyncMapImport::usableTimingsForScan)
                val existingSync = SyncMapMerger.merge(validSyncs)
                    ?.takeIf { FolderSyncMapImport.timingProblem(it) == null }
                val allMapsValid = decodedSyncs.size == syncMapUris.size &&
                    decodedSyncs.all { FolderSyncMapImport.timingProblem(it) == null }
                if (existingSync != null && allMapsValid && validSyncs.size > 1) {
                    val consolidatedUri = findChildDocument(dirUri, SYNC_MAP_FILE_NAME)
                    val consolidated = consolidatedUri?.let { uri ->
                        runCatching {
                            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { r ->
                                SyncAlignmentSerializer.decodeBookSyncMap(r.readText())
                            }
                        }.getOrNull()
                    }
                    if (!SyncMapMerger.isUpToDate(consolidated, existingSync)) {
                        writeConsolidatedSyncMapToDocument(dirUri, existingSync)
                    }
                }
                val syncMap = buildBookSyncMapFromSafMp3s(
                    folderName = dirName,
                    mp3Docs = mp3Docs,
                    existingSync = existingSync
                )
                discoveredFolderKeys.add("folder://$dirUri")
                CanonicalMediaIdentity.folderIdentityOf(dirUri.toString())?.let { discoveredFolderKeys.add(it) }
                registerExportedMp3Folder(
                    folderUri = dirUri.toString(),
                    isDirectPath = false,
                    syncMap = syncMap,
                    provenance = MediaProvenance.AUTO_SCAN
                )
                coveredByGroups = folderAudiobookFileKeys()
            }
        }
    }



    private fun buildBookSyncMapFromDirectMp3s(
        dir: File,
        mp3Files: List<File>,
        existingSync: BookSyncMap?
    ): BookSyncMap {
        val sorted = mp3Files.sortedNaturallyBy { it.name }
        val existingByName = existingSync?.chapters.orEmpty().associateBy { it.fileName }
        var detectedAlbum = existingSync?.bookTitle.orEmpty()
        var detectedArtist = existingSync?.author.orEmpty()
        var detectedCoverPath = existingSync?.coverPath?.takeIf { File(it).exists() }

        val chapterEntries = sorted.mapIndexed { idx, file ->
            val prev = existingByName[file.name]
            val meta = inspectMp3FromFile(file)
            if (detectedAlbum.isBlank() && meta.album.isNotBlank()) detectedAlbum = meta.album
            if (detectedArtist.isBlank() && meta.artist.isNotBlank()) detectedArtist = meta.artist
            if (detectedCoverPath == null && meta.coverBytes != null) {
                detectedCoverPath = saveCoverBytes(meta.coverBytes, dir.absolutePath)
            }
            SyncMapChapterEntry(
                chapterIndex = prev?.chapterIndex ?: extractChapterIndexFromFileName(file.name, idx),
                title = prev?.title?.takeIf { it.isNotBlank() } ?: meta.title.ifBlank { file.nameWithoutExtension },
                fileName = file.name,
                fileUri = file.absolutePath,
                durationMs = prev?.durationMs?.takeIf { it > 0L } ?: meta.durationMs.coerceAtLeast(1000L),
                isDirectPath = true,
                sentences = prev?.sentences.orEmpty()
            )
        }

        return BookSyncMap(
            bookTitle = detectedAlbum.ifBlank { dir.name },
            author = detectedArtist.ifBlank { "Unknown Author" },
            narrator = existingSync?.narrator ?: "Audiobook",
            year = existingSync?.year ?: "2026",
            genre = existingSync?.genre ?: "Audiobook",
            coverPath = detectedCoverPath,
            sourceEpubKey = existingSync?.sourceEpubKey,
            sourceEpubIsDirect = existingSync?.sourceEpubIsDirect ?: false,
            // Rebuilding the chapter list must not drop the map's numbering: without these
            // the folder reads as whole-book and the position goes back to the wrong chapter.
            chapterOffset = existingSync?.chapterOffset ?: 0,
            sentenceOffset = existingSync?.sentenceOffset ?: 0,
            chapters = chapterEntries
        )
    }

    private fun buildBookSyncMapFromSafMp3s(
        folderName: String,
        mp3Docs: List<Triple<String, String, Uri>>,
        existingSync: BookSyncMap?
    ): BookSyncMap {
        val sorted = mp3Docs.sortedNaturallyBy { it.second }
        val existingByName = existingSync?.chapters.orEmpty().associateBy { it.fileName }
        var detectedAlbum = existingSync?.bookTitle.orEmpty()
        var detectedArtist = existingSync?.author.orEmpty()
        var detectedCoverPath = existingSync?.coverPath?.takeIf { File(it).exists() }

        val chapterEntries = sorted.mapIndexed { idx, (_, name, uri) ->
            val prev = existingByName[name]
            val needMeta = prev == null || prev.durationMs <= 0L || detectedAlbum.isBlank() || detectedCoverPath == null
            val meta = if (!needMeta) {
                ParsedMp3Info(prev!!.title, detectedArtist, detectedAlbum, prev.durationMs, null)
            } else {
                inspectMp3FromUri(uri, name.removeSuffix(".mp3").removeSuffix(".MP3"))
            }
            if (detectedAlbum.isBlank() && meta.album.isNotBlank()) detectedAlbum = meta.album
            if (detectedArtist.isBlank() && meta.artist.isNotBlank()) detectedArtist = meta.artist
            if (detectedCoverPath == null && meta.coverBytes != null) {
                detectedCoverPath = saveCoverBytes(meta.coverBytes, uri.toString())
            }
            SyncMapChapterEntry(
                chapterIndex = prev?.chapterIndex ?: extractChapterIndexFromFileName(name, idx),
                title = prev?.title?.takeIf { it.isNotBlank() }
                    ?: meta.title.ifBlank { name.removeSuffix(".mp3") },
                fileName = name,
                fileUri = uri.toString(),
                durationMs = prev?.durationMs?.takeIf { it > 0L } ?: meta.durationMs.coerceAtLeast(1000L),
                isDirectPath = false,
                sentences = prev?.sentences.orEmpty()
            )
        }

        return BookSyncMap(
            bookTitle = detectedAlbum.ifBlank { folderName },
            author = detectedArtist.ifBlank { "Unknown Author" },
            narrator = existingSync?.narrator ?: "Audiobook",
            year = existingSync?.year ?: "2026",
            genre = existingSync?.genre ?: "Audiobook",
            coverPath = detectedCoverPath,
            sourceEpubKey = existingSync?.sourceEpubKey,
            sourceEpubIsDirect = existingSync?.sourceEpubIsDirect ?: false,
            // Rebuilding the chapter list must not drop the map's numbering: without these
            // the folder reads as whole-book and the position goes back to the wrong chapter.
            chapterOffset = existingSync?.chapterOffset ?: 0,
            sentenceOffset = existingSync?.sentenceOffset ?: 0,
            chapters = chapterEntries
        )
    }

    private fun extractChapterIndexFromFileName(fileName: String, fallbackIdx: Int): Int {
        val prefix = Regex("^(\\d{1,4})\\s*[-_.]").find(fileName)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return if (prefix != null && prefix > 0) prefix - 1 else fallbackIdx
    }

    suspend fun deleteAudiobook(id: Long) = withContext(Dispatchers.IO) {
        audiobookDao.deleteAudiobook(id)
    }

    suspend fun deleteSourceMp3Chapters(audiobook: AudiobookEntity, chapterUris: List<Mp3ChapterFileMeta>) =
        withContext(Dispatchers.IO) {
            for (ch in chapterUris) {
                runCatching {
                    if (ch.isDirectPath) {
                        File(ch.fileUri).delete()
                    } else {
                        DocumentFile.fromSingleUri(context, Uri.parse(ch.fileUri))?.delete()
                    }
                }
            }
            if (audiobook.isFolderAudiobook) {
                audiobookDao.deleteAudiobook(audiobook.id)
            }
        }

    private data class ParsedMp3Info(
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val coverBytes: ByteArray?
    )

    private fun inspectMp3FromUri(uri: Uri, fallbackTitle: String): ParsedMp3Info {
        val retriever = MediaMetadataRetriever()
        var title = fallbackTitle
        var artist = ""
        var album = ""
        var durationMs = 0L
        var coverBytes: ByteArray? = null
        runCatching {
            retriever.setDataSource(context, uri)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() } ?: fallbackTitle
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty()
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty()
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            coverBytes = retriever.embeddedPicture
        }
        runCatching { retriever.release() }
        return ParsedMp3Info(title, artist, album, durationMs, coverBytes)
    }

    private fun inspectMp3FromFile(file: File): ParsedMp3Info {
        val retriever = MediaMetadataRetriever()
        var title = file.nameWithoutExtension
        var artist = ""
        var album = ""
        var durationMs = 0L
        var coverBytes: ByteArray? = null
        runCatching {
            retriever.setDataSource(file.absolutePath)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() } ?: file.nameWithoutExtension
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty()
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty()
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            coverBytes = retriever.embeddedPicture
        }
        runCatching { retriever.release() }
        return ParsedMp3Info(title, artist, album, durationMs, coverBytes)
    }

    private data class ParsedM4bInfo(
        val title: String,
        val author: String,
        val narrator: String,
        val year: String,
        val genre: String,
        val durationMs: Long,
        val coverPath: String?,
        val chapters: List<AudiobookChapterMeta>
    )

    private fun inspectM4bFromUri(uri: Uri, fallbackTitle: String, key: String): ParsedM4bInfo {
        val retriever = MediaMetadataRetriever()
        var title = fallbackTitle
        var author = "Unknown Author"
        var year = ""
        var genre = "Audiobook"
        var durationMs = 0L
        var coverBytes: ByteArray? = null

        runCatching {
            retriever.setDataSource(context, uri)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() } ?: fallbackTitle
            author = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() } ?: "Unknown Author"
            year = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR).orEmpty()
            genre = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)
                ?.takeIf { it.isNotBlank() } ?: "Audiobook"
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            coverBytes = retriever.embeddedPicture
        }
        runCatching { retriever.release() }

        val chapters = runCatching {
            // A file descriptor rather than openInputStream: the chpl box has to be
            // reached by seeking, not by reading the whole file.
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { stream ->
                    readChplChapters(stream, durationMs)
                }
            } ?: emptyList()
        }.getOrDefault(emptyList())

        val coverPath = coverBytes?.let { saveCoverBytes(it, key) }
        return ParsedM4bInfo(
            title = title,
            author = author,
            narrator = "Audiobook",
            year = year,
            genre = genre,
            durationMs = durationMs,
            coverPath = coverPath,
            chapters = chapters.ifEmpty {
                listOf(AudiobookChapterMeta(0, title, 0L, durationMs))
            }
        )
    }

    private fun inspectM4bFromFile(file: File, fallbackTitle: String, key: String): ParsedM4bInfo {
        val retriever = MediaMetadataRetriever()
        var title = fallbackTitle
        var author = "Unknown Author"
        var year = ""
        var genre = "Audiobook"
        var durationMs = 0L
        var coverBytes: ByteArray? = null

        runCatching {
            retriever.setDataSource(file.absolutePath)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() } ?: fallbackTitle
            author = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() } ?: "Unknown Author"
            year = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR).orEmpty()
            genre = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)
                ?.takeIf { it.isNotBlank() } ?: "Audiobook"
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            coverBytes = retriever.embeddedPicture
        }
        runCatching { retriever.release() }

        val chapters = runCatching {
            FileInputStream(file).use { stream ->
                readChplChapters(stream, durationMs)
            }
        }.getOrDefault(emptyList())

        val coverPath = coverBytes?.let { saveCoverBytes(it, key) }
        return ParsedM4bInfo(
            title = title,
            author = author,
            narrator = "Audiobook",
            year = year,
            genre = genre,
            durationMs = durationMs,
            coverPath = coverPath,
            chapters = chapters.ifEmpty {
                listOf(AudiobookChapterMeta(0, title, 0L, durationMs))
            }
        )
    }

    /**
     * Reads the Nero `chpl` chapter atom by walking the MP4 box tree.
     *
     * The previous implementation called `stream.readBytes()`, which pulls the WHOLE
     * file into a single ByteArray just to reach a box of a few hundred bytes. For a
     * 600 MB audiobook that is an immediate OutOfMemoryError; the caller's runCatching
     * swallowed it and the `ifEmpty` fallback turned it into a single chapter, so
     * every large book silently reported "1 ch".
     *
     * Seeking instead means memory use is a few kilobytes regardless of file size,
     * and it works whether `moov` sits at the front (faststart) or the end.
     */
    private fun readChplChapters(
        stream: FileInputStream,
        totalDurationMs: Long
    ): List<AudiobookChapterMeta> {
        val fileSize = runCatching { stream.channel.size() }.getOrDefault(0L)
        if (fileSize <= 16L) return emptyList()

        // moov/udta/chpl is the standard location; a few muxers put it directly
        // under moov.
        val chpl = findBox(stream, 0L, fileSize, listOf("moov", "udta", "chpl"))
            ?: findBox(stream, 0L, fileSize, listOf("moov", "chpl"))
            ?: return emptyList()

        val payloadSize = (chpl.end - chpl.bodyStart).toInt()
        if (payloadSize < 9) return emptyList()
        val payload = ByteArray(payloadSize)
        runCatching { stream.channel.position(chpl.bodyStart) }.getOrElse { return emptyList() }
        if (!readFully(stream, payload)) return emptyList()

        val bb = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        bb.int                    // version + flags
        bb.get()                  // first reserved byte
        val count = bb.int.coerceIn(0, 2000)
        val rawList = mutableListOf<Pair<Long, String>>()
        for (c in 0 until count) {
            if (bb.remaining() < 9) break
            val start100ns = bb.long
            val len = bb.get().toInt() and 0xFF
            if (bb.remaining() < len) break
            val titleBuf = ByteArray(len)
            bb.get(titleBuf)
            rawList.add((start100ns / 10_000L) to String(titleBuf, StandardCharsets.UTF_8))
        }
        if (rawList.isEmpty()) return emptyList()
        return rawList.mapIndexed { i, (startMs, chTitle) ->
            val endMs = rawList.getOrNull(i + 1)?.first ?: totalDurationMs.coerceAtLeast(startMs)
            AudiobookChapterMeta(i, chTitle, startMs, endMs)
        }
    }

    private data class Mp4Box(val type: String, val bodyStart: Long, val end: Long)

    /** Depth-first search for a box path, seeking over media data instead of reading it. */
    private fun findBox(
        stream: FileInputStream,
        start: Long,
        end: Long,
        path: List<String>
    ): Mp4Box? {
        if (path.isEmpty()) return null
        var pos = start
        while (pos + 8 <= end) {
            runCatching { stream.channel.position(pos) }.getOrElse { return null }
            val header = ByteArray(8)
            if (!readFully(stream, header)) return null
            var size = ((header[0].toLong() and 0xFF) shl 24) or
                ((header[1].toLong() and 0xFF) shl 16) or
                ((header[2].toLong() and 0xFF) shl 8) or
                (header[3].toLong() and 0xFF)
            val type = String(header, 4, 4, StandardCharsets.US_ASCII)
            var headerSize = 8L
            if (size == 1L) {
                val ext = ByteArray(8)
                if (!readFully(stream, ext)) return null
                size = 0L
                for (b in ext) size = (size shl 8) or (b.toLong() and 0xFF)
                headerSize = 16L
            } else if (size == 0L) {
                size = end - pos
            }
            if (size < headerSize || pos + size > end) return null

            if (type == path.first()) {
                val box = Mp4Box(type, pos + headerSize, pos + size)
                if (path.size == 1) return box
                findBox(stream, box.bodyStart, box.end, path.drop(1))?.let { return it }
            }
            pos += size
        }
        return null
    }

    private fun readFully(stream: FileInputStream, buf: ByteArray): Boolean {
        var read = 0
        while (read < buf.size) {
            val n = stream.read(buf, read, buf.size - read)
            if (n <= 0) return false
            read += n
        }
        return true
    }

    fun saveCoverBytes(rawBytes: ByteArray, key: String): String? {
        return runCatching {
            val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
            val target = File(coversDir, "m4b_${sha256(key)}.jpg")
            val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return null
            FileOutputStream(target).use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 85, out) }
            bmp.recycle()
            target.absolutePath
        }.getOrNull()
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }.take(32)
    }

    /**
     * True for `sync_map.json` and for the duplicate copies a file manager creates
     * when the same name is copied twice: `sync_map (1).json`, `sync_map_1.json`,
     * `sync_map-2.json`.
     */
    /** What [remapSyncMapsForBook] did, so the caller can log or report it. */
    data class SyncRemapOutcome(val remapped: Int = 0, val unlinked: Int = 0)

    /**
     * Rewrites the chapter indices of every sync map that belongs to an audiobook exported from
     * [bookFileKey], then rebuilds the flattened timeline the player actually reads.
     *
     * Only the JSON changes: the MP3/M4B files are untouched. An audiobook whose maps cannot be
     * read, or whose chapters cannot be mapped, is **unlinked** rather than left pointing at a
     * chapter that moved — the player then asks to re-link instead of jumping to the wrong place.
     */
    suspend fun remapSyncMapsForBook(
        bookFileKey: String,
        remapChapter: suspend (oldChapterIndex: Int) -> Int?,
        remapSentence: suspend (oldChapterIndex: Int, oldSentenceIndex: Int, text: String) -> Int
    ): SyncRemapOutcome = withContext(Dispatchers.IO) {
        var remapped = 0
        var unlinked = 0
        val linked = runCatching { audiobookDao.getAllAudiobooksOnce() }
            .getOrDefault(emptyList())
            .filter { it.sourceEpubKey == bookFileKey }
        for (audiobook in linked) {
            val ok = runCatching { remapOneAudiobook(audiobook, remapChapter, remapSentence) }
                .getOrDefault(false)
            if (ok) {
                remapped++
            } else {
                audiobookDao.clearSourceEpubLink(audiobook.id)
                unlinked++
            }
        }
        SyncRemapOutcome(remapped = remapped, unlinked = unlinked)
    }

    /**
     * Remaps one audiobook's maps in place, then rewrites the consolidated map and the timeline.
     *
     * Every map in the folder is rewritten, not just `sync_map.json`: the folder scan merges all
     * of them by chapter index, so a stale duplicate left behind would merge the old numbering
     * straight back in.
     */
    private suspend fun remapOneAudiobook(
        audiobook: AudiobookEntity,
        remapChapter: suspend (oldChapterIndex: Int) -> Int?,
        remapSentence: suspend (oldChapterIndex: Int, oldSentenceIndex: Int, text: String) -> Int
    ): Boolean {
        val folder = audiobook.folderUri?.takeIf { it.isNotBlank() } ?: return false
        var unmapped = false

        suspend fun remap(map: BookSyncMap): BookSyncMap {
            val chapters = map.chapters.map { chapter ->
                val newIndex = remapChapter(chapter.chapterIndex)
                if (newIndex == null) {
                    unmapped = true
                    chapter
                } else {
                    chapter.copy(
                        chapterIndex = newIndex,
                        sentences = chapter.sentences.map { sentence ->
                            sentence.copy(
                                sentenceIndex = remapSentence(
                                    chapter.chapterIndex,
                                    sentence.sentenceIndex,
                                    sentence.text
                                )
                            )
                        }
                    )
                }
            }
            return map.copy(chapters = chapters.sortedBy { it.chapterIndex })
        }

        // Decode and remap everything first, so a map that cannot be remapped leaves the folder
        // exactly as it was instead of half-written.
        val targets = mutableListOf<Pair<Any, BookSyncMap>>()
        if (audiobook.isDirectPath) {
            val dir = File(folder)
            if (!dir.isDirectory) return false
            val files = (dir.listFiles() ?: emptyArray()).filter { it.isFile && isSyncMapFileName(it.name) }
            if (files.isEmpty()) return false
            for (file in files) {
                val map = runCatching { SyncAlignmentSerializer.decodeBookSyncMap(file.readText()) }
                    .getOrNull() ?: return false
                targets += file to remap(map)
            }
        } else {
            val dirUri = Uri.parse(folder)
            val uris = listSyncMapUris(dirUri)
            if (uris.isEmpty()) return false
            for (uri in uris) {
                val map = runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                        SyncAlignmentSerializer.decodeBookSyncMap(reader.readText())
                    }
                }.getOrNull() ?: return false
                targets += uri to remap(map)
            }
        }
        if (unmapped || targets.isEmpty()) return false

        for ((target, map) in targets) {
            if (target is File) {
                writeConsolidatedSyncMapToFile(target, map)
            } else if (target is Uri) {
                writeSyncMapToDocument(target, map)
            }
        }

        val consolidated = SyncMapMerger.merge(targets.map { it.second }) ?: return false
        if (consolidated.chapters.isEmpty()) return false
        if (audiobook.isDirectPath) {
            writeConsolidatedSyncMapToFile(File(folder, SYNC_MAP_FILE_NAME), consolidated)
        } else {
            writeConsolidatedSyncMapToDocument(Uri.parse(folder), consolidated)
        }
        writeFlattenedSyncFor(audiobook, consolidated)
        return true
    }

    /** Rebuilds the local timeline file the player reads, from the remapped map. */
    private fun writeFlattenedSyncFor(audiobook: AudiobookEntity, map: BookSyncMap) {
        val flattened = SyncAlignmentSerializer.flattenToTimeline(map)
        if (flattened.segments.isEmpty()) return
        val target = audiobook.syncJsonPath?.takeIf { it.isNotBlank() }?.let { File(it) }
            ?: File(
                File(context.filesDir, "sync").apply { mkdirs() },
                "${sha256("folder://${audiobook.folderUri}")}.json"
            )
        target.parentFile?.mkdirs()
        SyncAlignmentSerializer.saveSegments(target, flattened.segments)
    }

    /** Overwrites an existing sync map document, keeping its name. */
    private fun writeSyncMapToDocument(documentUri: Uri, map: BookSyncMap) {
        runCatching {
            val json = SyncAlignmentSerializer.encodeBookSyncMap(map)
            context.contentResolver.openOutputStream(documentUri, "wt")?.use { out ->
                out.write(json.toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }
        }
    }

    /** Every `sync_map*.json` directly inside a tree-backed folder. */
    private fun listSyncMapUris(dirUri: Uri): List<Uri> = runCatching {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            dirUri, DocumentsContract.getDocumentId(dirUri)
        )
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME
        )
        val found = mutableListOf<Uri>()
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIdx) ?: continue
                if (!isSyncMapFileName(name)) continue
                val id = cursor.getString(idIdx) ?: continue
                found += DocumentsContract.buildDocumentUriUsingTree(dirUri, id)
            }
        }
        found
    }.getOrDefault(emptyList())

    private fun isSyncMapFileName(name: String): Boolean {
        val n = name.trim().lowercase(Locale.ROOT)
        return n.startsWith("sync_map") && n.endsWith(".json")
    }

    /**
     * Writes the merged map back so the next scan is a single read. Written to a
     * temporary file and renamed, so an interrupted write cannot leave a truncated
     * map behind.
     */
    private fun writeConsolidatedSyncMapToFile(target: File, map: BookSyncMap) {
        runCatching {
            val json = SyncAlignmentSerializer.encodeBookSyncMap(map)
            val tmp = File(target.parentFile, target.name + ".tmp")
            tmp.writeText(json)
            if (target.exists()) target.delete()
            tmp.renameTo(target)
        }
    }

    /** SAF equivalent of [writeConsolidatedSyncMapToFile]. */
    private fun writeConsolidatedSyncMapToDocument(dirUri: Uri, map: BookSyncMap) {
        runCatching {
            val json = SyncAlignmentSerializer.encodeBookSyncMap(map)
            val resolver = context.contentResolver
            findChildDocument(dirUri, SYNC_MAP_FILE_NAME)?.let { old ->
                runCatching { DocumentsContract.deleteDocument(resolver, old) }
            }
            val created = DocumentsContract.createDocument(
                resolver, dirUri, "application/json", SYNC_MAP_FILE_NAME
            ) ?: return
            resolver.openOutputStream(created)?.use { out ->
                out.write(json.toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }
        }
    }

    /** Resolves a child document by display name inside a tree-backed directory URI. */
    private fun findChildDocument(dirUri: Uri, targetName: String): Uri? {
        return runCatching {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                dirUri, DocumentsContract.getDocumentId(dirUri)
            )
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (c.moveToNext()) {
                    val name = c.getString(nameIdx) ?: continue
                    if (name.equals(targetName, ignoreCase = true)) {
                        return@use DocumentsContract.buildDocumentUriUsingTree(
                            dirUri, c.getString(idIdx)
                        )
                    }
                }
                null
            }
        }.getOrNull()
    }

    private companion object {
        /** Folder key prefix used for audiobooks discovered through MediaStore. */
        const val MEDIASTORE_AUDIO_FOLDER_PREFIX = "mediastore-audio://"

        /** The name the app reads; a consolidated merge is written under this. */
        const val SYNC_MAP_FILE_NAME = "sync_map.json"

        /**
         * How deep the import looks for a chapter's audio by file name. Deep enough for a
         * `Volume 1/…` layout, shallow enough that a whole SD card is never walked.
         */
        const val MAX_AUDIO_SEARCH_DEPTH = 4

        /** How many books the "which EPUB is this?" dialog offers at most. */
        const val MAX_EPUB_CANDIDATES = 25
    }

}
