package com.example.data.repo

import androidx.room.withTransaction
import com.example.audiobook.CanonicalMediaIdentity
import com.example.audiobook.EpubLinkState
import com.example.audiobook.FolderScopeType
import com.example.audiobook.GrantOwnerType
import com.example.audiobook.MediaAliasType
import com.example.audiobook.MediaAvailabilityState
import com.example.audiobook.MediaProvenance
import com.example.data.db.AudiobookEntity
import com.example.data.db.BookEntity
import com.example.data.db.FolderScopeEntity
import com.example.data.db.LexiDatabase
import com.example.data.db.MediaAliasEntity
import com.example.data.db.UriGrantEntity
import com.example.data.prefs.PreferencesRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class BookClaimResult(
    val bookId: Long,
    val book: BookEntity,
    val createdNewRow: Boolean,
    val matchedByCanonicalAlias: Boolean,
    val exactUriAlreadyExisted: Boolean
)

data class AudiobookClaimResult(
    val audiobookId: Long,
    val audiobook: AudiobookEntity,
    val createdNewRow: Boolean,
    val matchedByCanonicalAlias: Boolean
)

data class BackfillReport(
    val booksBackfilled: Int,
    val audiobooksBackfilled: Int,
    val folderScopesBackfilled: Int,
    val exportFoldersMirrored: Int,
    val aliasesBackfilled: Int,
    val grantsBackfilled: Int
)

/**
 * Serialized, transactional canonical identity claim coordinator for B1–B3.
 *
 * Design guarantees:
 * 1. **Per-media-type serialized claim** via dedicated [Mutex] + Room `withTransaction`:
 *    no partial unique index blocks conflicting legacy rows, manual entries, or "Add anyway" rows.
 * 2. **Preserve existing IDs via UPDATE / INSERT IGNORE** — never `OnConflictStrategy.REPLACE`.
 * 3. **Conservative backfill after Room opens** — DataStore `savedExportFolders` are mirrored
 *    idempotently outside SQLite migration DDL, and unresolvable URIs stay `NULL` (never guessed).
 * 4. **Zero destructive cleanup on `LEGACY_UNKNOWN`** — only demonstrably `AUTO_SCAN`, identical
 *    source, conflict-free alias rows may ever be soft-hidden (`isAliasHidden = true`).
 * 5. **Shared URI grants retained** — B1–B3 only records grant ownership; it never calls
 *    `releasePersistableUriPermission`.
 */
class MediaIdentityCoordinator(
    private val database: LexiDatabase
) {
    private val epubClaimMutex = Mutex()
    private val audioClaimMutex = Mutex()
    private val backfillMutex = Mutex()

    /**
     * Idempotent post-open backfill: mirrors DataStore export folders into `folder_scopes` +
     * `uri_grants` and conservatively populates missing canonical keys and aliases from provable
     * stored URIs/paths. Never deletes, merges, or soft-hides rows.
     */
    suspend fun runPostOpenBackfill(
        preferencesRepository: PreferencesRepository? = null
    ): BackfillReport = backfillMutex.withLock {
        withContext(Dispatchers.IO) {
            val exportFolders = runCatching {
                preferencesRepository?.savedExportFolders?.first().orEmpty()
            }.getOrDefault(emptyList())

            var booksUpdated = 0
            var audiobooksUpdated = 0
            var scopesUpdated = 0
            var exportsMirrored = 0
            var aliasesUpdated = 0
            var grantsSeeded = 0

            database.withTransaction {
                val bookDao = database.bookDao()
                val audiobookDao = database.audiobookDao()
                val aliasDao = database.mediaAliasDao()
                val scopeDao = database.folderScopeDao()
                val grantDao = database.uriGrantDao()

                // 1. Mirror DataStore savedExportFolders into folder_scopes + uri_grants.
                for (exportFolder in exportFolders) {
                    val rawUri = exportFolder.uri.trim()
                    if (rawUri.isEmpty()) continue
                    val canonicalFolder = CanonicalMediaIdentity.folderIdentityOf(rawUri)
                    val insertedId = scopeDao.insertScopeIgnore(
                        FolderScopeEntity(
                            canonicalFolderKey = canonicalFolder,
                            rawUriOrPath = rawUri,
                            scope = FolderScopeType.AUDIO_EXPORT.name,
                            displayName = exportFolder.displayName.ifBlank { "Export Folder" },
                            isDirectPath = rawUri.startsWith("/"),
                            addedAt = if (exportFolder.lastUsedAt > 0L) exportFolder.lastUsedAt else System.currentTimeMillis(),
                            provenance = "SAVED_EXPORT"
                        )
                    )
                    if (insertedId != -1L) exportsMirrored++
                    if (rawUri.startsWith("content://")) {
                        grantDao.insertGrantIgnore(
                            UriGrantEntity(
                                treeOrDocUri = rawUri,
                                ownerType = GrantOwnerType.EXPORT_DEST.name,
                                ownerId = rawUri
                            )
                        )
                        grantsSeeded++
                    }
                }

                // 2. Backfill canonicalFolderKey on folder_scopes where provable.
                for (scope in scopeDao.getAllScopesOnce()) {
                    if (scope.canonicalFolderKey == null) {
                        val resolved = CanonicalMediaIdentity.folderIdentityOf(scope.rawUriOrPath)
                            ?: resolveMediaStoreScopeCanonicalKey(scope.rawUriOrPath)
                        if (resolved != null) {
                            scopeDao.updateCanonicalFolderKey(scope.id, resolved)
                            scopesUpdated++
                        }
                    }
                    if (scope.rawUriOrPath.startsWith("content://")) {
                        val ownerType = if (scope.scope == FolderScopeType.AUDIO_EXPORT.name) {
                            GrantOwnerType.EXPORT_DEST.name
                        } else {
                            GrantOwnerType.FOLDER_SCOPE.name
                        }
                        val ownerId = if (scope.scope == FolderScopeType.AUDIO_EXPORT.name) {
                            scope.rawUriOrPath
                        } else {
                            "${scope.scope}:${scope.rawUriOrPath}"
                        }
                        grantDao.insertGrantIgnore(
                            UriGrantEntity(
                                treeOrDocUri = scope.rawUriOrPath,
                                ownerType = ownerType,
                                ownerId = ownerId
                            )
                        )
                    }
                }

                // 3. Backfill canonical keys + primary alias + grant ownership for books.
                for (book in bookDao.getAllBooksOnce()) {
                    val fileKey = book.canonicalFileKey ?: CanonicalMediaIdentity.fileIdentityOf(book.fileKey)
                    val folderKey = book.canonicalFolderKey
                        ?: CanonicalMediaIdentity.parentFolderIdentityOfFile(fileKey)
                        ?: CanonicalMediaIdentity.folderIdentityOf(book.folderKey)
                    if (fileKey != book.canonicalFileKey || folderKey != book.canonicalFolderKey) {
                        bookDao.updateBookCanonicalKeys(book.id, fileKey, folderKey)
                        booksUpdated++
                    }
                    aliasDao.upsertAlias(
                        MediaAliasEntity(
                            mediaType = MediaAliasType.EPUB.name,
                            targetEntityId = book.id,
                            canonicalKey = fileKey,
                            rawUri = book.fileKey,
                            routeType = CanonicalMediaIdentity.routeTypeOf(book.fileKey).name,
                            isDirectPath = book.isDirectPath,
                            lastSeenAt = if (book.lastOpenedAt > 0L) book.lastOpenedAt else book.addedAt
                        )
                    )
                    if (book.fileKey.startsWith("content://")) {
                        grantDao.insertGrantIgnore(
                            UriGrantEntity(
                                treeOrDocUri = book.fileKey,
                                ownerType = GrantOwnerType.BOOK_ROW.name,
                                ownerId = book.id.toString()
                            )
                        )
                    }
                }

                // 4. Backfill canonical keys + primary alias + grant ownership for audiobooks.
                for (audio in audiobookDao.getAllAudiobooksOnce()) {
                    val fileKey = if (audio.isFolderAudiobook) {
                        audio.canonicalFileKey
                    } else {
                        audio.canonicalFileKey ?: CanonicalMediaIdentity.fileIdentityOf(audio.fileUri)
                    }
                    val folderKey = audio.canonicalFolderKey ?: if (audio.isFolderAudiobook) {
                        CanonicalMediaIdentity.folderIdentityOf(audio.folderUri ?: audio.fileUri)
                    } else {
                        CanonicalMediaIdentity.parentFolderIdentityOfFile(fileKey)
                            ?: audio.folderUri?.let { CanonicalMediaIdentity.folderIdentityOf(it) }
                    }
                    if (fileKey != audio.canonicalFileKey || folderKey != audio.canonicalFolderKey) {
                        audiobookDao.updateAudiobookCanonicalKeys(audio.id, fileKey, folderKey)
                        audiobooksUpdated++
                    }
                    val mediaType = if (audio.isFolderAudiobook) {
                        MediaAliasType.AUDIO_FOLDER.name
                    } else {
                        MediaAliasType.AUDIO_FILE.name
                    }
                    val primaryRawUri = if (audio.isFolderAudiobook && !audio.folderUri.isNullOrBlank()) {
                        audio.folderUri
                    } else {
                        audio.fileUri
                    }
                    aliasDao.upsertAlias(
                        MediaAliasEntity(
                            mediaType = mediaType,
                            targetEntityId = audio.id,
                            canonicalKey = if (audio.isFolderAudiobook) folderKey else fileKey,
                            rawUri = audio.fileUri,
                            routeType = CanonicalMediaIdentity.routeTypeOf(primaryRawUri).name,
                            isDirectPath = audio.isDirectPath,
                            lastSeenAt = if (audio.lastPlayedAt > 0L) audio.lastPlayedAt else audio.addedAt
                        )
                    )
                    val grantUri = if (audio.isFolderAudiobook && audio.folderUri?.startsWith("content://") == true) {
                        audio.folderUri
                    } else if (audio.fileUri.startsWith("content://")) {
                        audio.fileUri
                    } else {
                        null
                    }
                    if (grantUri != null) {
                        grantDao.insertGrantIgnore(
                            UriGrantEntity(
                                treeOrDocUri = grantUri,
                                ownerType = GrantOwnerType.AUDIOBOOK_ROW.name,
                                ownerId = audio.id.toString()
                            )
                        )
                    }
                }

                // 5. Backfill canonicalKey on any remaining alias rows whose key is still null.
                for (alias in aliasDao.getAllAliasesOnce()) {
                    if (alias.canonicalKey == null) {
                        val resolved = if (alias.mediaType == MediaAliasType.AUDIO_FOLDER.name) {
                            CanonicalMediaIdentity.folderIdentityOf(alias.rawUri)
                        } else {
                            CanonicalMediaIdentity.fileIdentityOf(alias.rawUri)
                        }
                        if (resolved != null) {
                            aliasDao.updateCanonicalKey(alias.id, resolved)
                            aliasesUpdated++
                        }
                    }
                }
            }

            BackfillReport(
                booksBackfilled = booksUpdated,
                audiobooksBackfilled = audiobooksUpdated,
                folderScopesBackfilled = scopesUpdated,
                exportFoldersMirrored = exportsMirrored,
                aliasesBackfilled = aliasesUpdated,
                grantsBackfilled = grantsSeeded
            )
        }
    }

    /**
     * Transactional canonical claim for an EPUB row.
     *
     * - Never uses `OnConflictStrategy.REPLACE`.
     * - When [allowIntentionalDuplicate] is true and [candidate].fileKey is distinct from the
     *   existing row's `fileKey` (e.g. picker `document/` URI vs scanned `tree/.../document/` URI),
     *   inserts a new row with `isIntentionalDuplicate = true` without collapsing or overwriting.
     * - When [candidate].fileKey already exists verbatim in `books`, updates metadata in place
     *   preserving `id`, progress, edits, and bookmarks even when [allowIntentionalDuplicate] is true.
     * - When [allowIntentionalDuplicate] is false, checks exact URI, alias table, and non-intentional
     *   canonical key matches before creating a row.
     */
    suspend fun claimAndUpsertBook(
        candidate: BookEntity,
        resolvedCanonicalFileKey: String? = CanonicalMediaIdentity.fileIdentityOf(candidate.fileKey),
        resolvedCanonicalFolderKey: String? = CanonicalMediaIdentity.parentFolderIdentityOfFile(resolvedCanonicalFileKey)
            ?: CanonicalMediaIdentity.folderIdentityOf(candidate.folderKey),
        provenance: MediaProvenance = MediaProvenance.AUTO_SCAN,
        allowIntentionalDuplicate: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): BookClaimResult = epubClaimMutex.withLock {
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val bookDao = database.bookDao()
                val aliasDao = database.mediaAliasDao()
                val grantDao = database.uriGrantDao()

                // 1. Exact fileKey match always preserves ID and progress (never REPLACE).
                val exactExisting = bookDao.getBookByFileKey(candidate.fileKey)
                if (exactExisting != null) {
                    bookDao.updateBookMetadataById(
                        bookId = exactExisting.id,
                        parentFolderName = candidate.parentFolderName.ifBlank { exactExisting.parentFolderName },
                        title = candidate.title.ifBlank { exactExisting.title },
                        author = candidate.author.ifBlank { exactExisting.author },
                        language = candidate.language.ifBlank { exactExisting.language },
                        coverPath = candidate.coverPath,
                        chapterCount = candidate.chapterCount.coerceAtLeast(exactExisting.chapterCount),
                        fileSizeBytes = candidate.fileSizeBytes,
                        lastModified = candidate.lastModified,
                        canonicalFileKey = resolvedCanonicalFileKey,
                        canonicalFolderKey = resolvedCanonicalFolderKey,
                        availabilityState = MediaAvailabilityState.AVAILABLE.name
                    )
                    aliasDao.upsertAlias(
                        MediaAliasEntity(
                            mediaType = MediaAliasType.EPUB.name,
                            targetEntityId = exactExisting.id,
                            canonicalKey = resolvedCanonicalFileKey,
                            rawUri = candidate.fileKey,
                            routeType = CanonicalMediaIdentity.routeTypeOf(candidate.fileKey).name,
                            isDirectPath = candidate.isDirectPath,
                            lastSeenAt = nowMs
                        )
                    )
                    if (provenance == MediaProvenance.MANUAL_IMPORT) {
                        bookDao.markBookManuallyImported(exactExisting.id)
                        if (candidate.fileKey.startsWith("content://")) {
                            grantDao.insertGrantIgnore(
                                UriGrantEntity(
                                    treeOrDocUri = candidate.fileKey,
                                    ownerType = GrantOwnerType.BOOK_ROW.name,
                                    ownerId = exactExisting.id.toString()
                                )
                            )
                        }
                    }
                    val refreshed = bookDao.getBookById(exactExisting.id) ?: exactExisting
                    return@withTransaction BookClaimResult(
                        bookId = refreshed.id,
                        book = refreshed,
                        createdNewRow = false,
                        matchedByCanonicalAlias = false,
                        exactUriAlreadyExisted = true
                    )
                }

                // 2. Non-intentional claims check alias table and canonicalFileKey before insert.
                if (!allowIntentionalDuplicate) {
                    val aliasHit = aliasDao.findByRawUri(MediaAliasType.EPUB.name, candidate.fileKey)
                    val targetByAlias = aliasHit?.let { bookDao.getBookById(it.targetEntityId) }
                    val targetByCanonical = if (targetByAlias == null && !resolvedCanonicalFileKey.isNullOrBlank()) {
                        bookDao.getBooksByCanonicalFileKey(resolvedCanonicalFileKey)
                            .firstOrNull { !it.isIntentionalDuplicate && !it.isAliasHidden }
                    } else {
                        null
                    }
                    val existing = targetByAlias ?: targetByCanonical
                    if (existing != null) {
                        bookDao.updateBookMetadataById(
                            bookId = existing.id,
                            parentFolderName = candidate.parentFolderName.ifBlank { existing.parentFolderName },
                            title = candidate.title.ifBlank { existing.title },
                            author = candidate.author.ifBlank { existing.author },
                            language = candidate.language.ifBlank { existing.language },
                            coverPath = candidate.coverPath,
                            chapterCount = candidate.chapterCount.coerceAtLeast(existing.chapterCount),
                            fileSizeBytes = candidate.fileSizeBytes,
                            lastModified = candidate.lastModified,
                            canonicalFileKey = resolvedCanonicalFileKey,
                            canonicalFolderKey = resolvedCanonicalFolderKey,
                            availabilityState = MediaAvailabilityState.AVAILABLE.name
                        )
                        aliasDao.upsertAlias(
                            MediaAliasEntity(
                                mediaType = MediaAliasType.EPUB.name,
                                targetEntityId = existing.id,
                                canonicalKey = resolvedCanonicalFileKey,
                                rawUri = candidate.fileKey,
                                routeType = CanonicalMediaIdentity.routeTypeOf(candidate.fileKey).name,
                                isDirectPath = candidate.isDirectPath,
                                lastSeenAt = nowMs
                            )
                        )
                        if (candidate.fileKey.startsWith("content://")) {
                            grantDao.insertGrantIgnore(
                                UriGrantEntity(
                                    treeOrDocUri = candidate.fileKey,
                                    ownerType = GrantOwnerType.BOOK_ROW.name,
                                    ownerId = existing.id.toString()
                                )
                            )
                        }
                        if (provenance == MediaProvenance.MANUAL_IMPORT) {
                            bookDao.markBookManuallyImported(existing.id)
                        }
                        val refreshed = bookDao.getBookById(existing.id) ?: existing
                        return@withTransaction BookClaimResult(
                            bookId = refreshed.id,
                            book = refreshed,
                            createdNewRow = false,
                            matchedByCanonicalAlias = true,
                            exactUriAlreadyExisted = false
                        )
                    }
                }

                // 3. Insert new row (preserving UNIQUE(fileKey) via INSERT IGNORE).
                val toInsert = candidate.copy(
                    canonicalFileKey = resolvedCanonicalFileKey,
                    canonicalFolderKey = resolvedCanonicalFolderKey,
                    provenance = provenance.name,
                    isIntentionalDuplicate = allowIntentionalDuplicate,
                    isAliasHidden = false,
                    aliasOfId = null,
                    availabilityState = MediaAvailabilityState.AVAILABLE.name
                )
                val insertedId = bookDao.insertBookIgnore(toInsert)
                val finalId = if (insertedId != -1L) {
                    insertedId
                } else {
                    bookDao.getBookByFileKey(toInsert.fileKey)?.id ?: -1L
                }
                if (finalId > 0L) {
                    aliasDao.upsertAlias(
                        MediaAliasEntity(
                            mediaType = MediaAliasType.EPUB.name,
                            targetEntityId = finalId,
                            canonicalKey = resolvedCanonicalFileKey,
                            rawUri = toInsert.fileKey,
                            routeType = CanonicalMediaIdentity.routeTypeOf(toInsert.fileKey).name,
                            isDirectPath = toInsert.isDirectPath,
                            lastSeenAt = nowMs
                        )
                    )
                    if (toInsert.fileKey.startsWith("content://")) {
                        grantDao.insertGrantIgnore(
                            UriGrantEntity(
                                treeOrDocUri = toInsert.fileKey,
                                ownerType = GrantOwnerType.BOOK_ROW.name,
                                ownerId = finalId.toString()
                            )
                        )
                    }
                }
                val stored = bookDao.getBookById(finalId) ?: toInsert.copy(id = finalId)
                BookClaimResult(
                    bookId = finalId,
                    book = stored,
                    createdNewRow = insertedId != -1L,
                    matchedByCanonicalAlias = false,
                    exactUriAlreadyExisted = insertedId == -1L
                )
            }
        }
    }

    /**
     * Transactional canonical claim for both single-file audiobooks (`.m4b` / manual `.mp3`)
     * and grouped MP3 folder audiobooks.
     *
     * Rules enforced:
     * - Never uses `OnConflictStrategy.REPLACE`.
     * - Preserves original row `id`, `lastPositionMs`, `lastPlayedAt`, `isFinished`, `addedAt`,
     *   `coverPath` (when candidate cover is null), and manual provenance (`MANUAL_*` / `EXPORT`
     *   is never downgraded to `AUTO_SCAN`).
     * - **Explicit unlink always wins:** if an existing row has `epubLinkState == EXPLICIT_UNLINKED`,
     *   non-explicit updates cannot re-populate `sourceEpubKey`.
     * - Unknown/opaque URIs (`canonicalKey == null`) dedupe strictly by exact `fileUri`.
     */
    suspend fun claimAndUpsertAudiobook(
        candidate: AudiobookEntity,
        resolvedCanonicalFileKey: String? = if (candidate.isFolderAudiobook) null else CanonicalMediaIdentity.fileIdentityOf(candidate.fileUri),
        resolvedCanonicalFolderKey: String? = if (candidate.isFolderAudiobook) {
            CanonicalMediaIdentity.folderIdentityOf(candidate.folderUri ?: candidate.fileUri)
        } else {
            CanonicalMediaIdentity.parentFolderIdentityOfFile(resolvedCanonicalFileKey)
                ?: candidate.folderUri?.let { CanonicalMediaIdentity.folderIdentityOf(it) }
        },
        provenance: MediaProvenance = MediaProvenance.AUTO_SCAN,
        explicitLinkOverride: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): AudiobookClaimResult = audioClaimMutex.withLock {
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val audiobookDao = database.audiobookDao()
                val aliasDao = database.mediaAliasDao()
                val grantDao = database.uriGrantDao()

                val aliasType = if (candidate.isFolderAudiobook) {
                    MediaAliasType.AUDIO_FOLDER.name
                } else {
                    MediaAliasType.AUDIO_FILE.name
                }
                val aliasCanonicalKey = if (candidate.isFolderAudiobook) {
                    resolvedCanonicalFolderKey
                } else {
                    resolvedCanonicalFileKey
                }

                // 1. Exact fileUri lookup.
                var matchedByAlias = false
                var existing = audiobookDao.getAudiobookByUri(candidate.fileUri)

                // 2. Alias table lookup (e.g., MediaStore Audio/Files/SAF/Direct already recorded).
                if (existing == null) {
                    val aliasHit = aliasDao.findByRawUri(aliasType, candidate.fileUri)
                    if (aliasHit != null) {
                        val target = audiobookDao.getAudiobookById(aliasHit.targetEntityId)
                        if (target != null && target.isFolderAudiobook == candidate.isFolderAudiobook) {
                            existing = target
                            matchedByAlias = true
                        }
                    }
                }

                // 3. Canonical key lookup (non-intentional, visible, matching file-vs-folder kind).
                if (existing == null && !aliasCanonicalKey.isNullOrBlank()) {
                    val canonicalMatches = if (candidate.isFolderAudiobook) {
                        audiobookDao.getFolderAudiobooksByCanonicalFolderKey(aliasCanonicalKey)
                    } else {
                        audiobookDao.getAudiobooksByCanonicalFileKey(aliasCanonicalKey)
                            .filter { !it.isFolderAudiobook }
                    }
                    val chosen = canonicalMatches.firstOrNull { !it.isIntentionalDuplicate && !it.isAliasHidden }
                    if (chosen != null) {
                        existing = chosen
                        matchedByAlias = true
                    }
                }

                if (existing != null) {
                    val finalProvenance = resolveMergedProvenance(existing.provenance, provenance.name)
                    val (finalEpubKey, finalEpubDirect, finalLinkState, finalForeignHint) =
                        resolveMergedLink(
                            existing = existing,
                            candidate = candidate,
                            explicitLinkOverride = explicitLinkOverride
                        )
                    audiobookDao.updateAudiobookContent(
                        id = existing.id,
                        isDirectPath = candidate.isDirectPath,
                        title = candidate.title.ifBlank { existing.title },
                        author = candidate.author.ifBlank { existing.author },
                        narrator = candidate.narrator.ifBlank { existing.narrator },
                        year = candidate.year.ifBlank { existing.year },
                        genre = candidate.genre.ifBlank { existing.genre },
                        coverPath = candidate.coverPath ?: existing.coverPath,
                        durationMs = if (candidate.durationMs > 0L) candidate.durationMs else existing.durationMs,
                        chapterCount = if (candidate.chapterCount > 0) candidate.chapterCount else existing.chapterCount,
                        chaptersJson = if (candidate.chaptersJson.isNotBlank() && candidate.chaptersJson != "[]") {
                            candidate.chaptersJson
                        } else {
                            existing.chaptersJson
                        },
                        sourceEpubKey = finalEpubKey,
                        sourceEpubIsDirect = finalEpubDirect,
                        syncJsonPath = candidate.syncJsonPath ?: existing.syncJsonPath,
                        isFolderAudiobook = existing.isFolderAudiobook,
                        folderUri = candidate.folderUri ?: existing.folderUri,
                        chapterFilesJson = if (candidate.chapterFilesJson.isNotBlank() && candidate.chapterFilesJson != "[]") {
                            candidate.chapterFilesJson
                        } else {
                            existing.chapterFilesJson
                        }
                    )
                    audiobookDao.updateAudiobookCanonicalKeys(
                        id = existing.id,
                        canonicalFileKey = resolvedCanonicalFileKey,
                        canonicalFolderKey = resolvedCanonicalFolderKey
                    )
                    audiobookDao.updateAudiobookProvenance(existing.id, finalProvenance)
                    audiobookDao.updateAudiobookLinkState(existing.id, finalLinkState, finalForeignHint)
                    audiobookDao.updateAudiobookAvailability(existing.id, MediaAvailabilityState.AVAILABLE.name)

                    aliasDao.upsertAlias(
                        MediaAliasEntity(
                            mediaType = aliasType,
                            targetEntityId = existing.id,
                            canonicalKey = aliasCanonicalKey,
                            rawUri = candidate.fileUri,
                            routeType = CanonicalMediaIdentity.routeTypeOf(
                                if (candidate.isFolderAudiobook) (candidate.folderUri ?: candidate.fileUri) else candidate.fileUri
                            ).name,
                            isDirectPath = candidate.isDirectPath,
                            lastSeenAt = nowMs
                        )
                    )
                    val grantUri = if (candidate.isFolderAudiobook && candidate.folderUri?.startsWith("content://") == true) {
                        candidate.folderUri
                    } else if (candidate.fileUri.startsWith("content://")) {
                        candidate.fileUri
                    } else {
                        null
                    }
                    if (grantUri != null) {
                        grantDao.insertGrantIgnore(
                            UriGrantEntity(
                                treeOrDocUri = grantUri,
                                ownerType = GrantOwnerType.AUDIOBOOK_ROW.name,
                                ownerId = existing.id.toString()
                            )
                        )
                    }
                    val refreshed = audiobookDao.getAudiobookById(existing.id) ?: existing
                    return@withTransaction AudiobookClaimResult(
                        audiobookId = refreshed.id,
                        audiobook = refreshed,
                        createdNewRow = false,
                        matchedByCanonicalAlias = matchedByAlias
                    )
                }

                // 4. Insert brand-new row via INSERT IGNORE.
                val toInsert = candidate.copy(
                    id = 0L,
                    canonicalFileKey = resolvedCanonicalFileKey,
                    canonicalFolderKey = resolvedCanonicalFolderKey,
                    provenance = provenance.name,
                    isAliasHidden = false,
                    aliasOfId = null,
                    availabilityState = MediaAvailabilityState.AVAILABLE.name
                )
                val insertedId = audiobookDao.insertAudiobookIgnore(toInsert)
                val finalId = if (insertedId != -1L) {
                    insertedId
                } else {
                    audiobookDao.getAudiobookByUri(toInsert.fileUri)?.id ?: -1L
                }
                if (finalId > 0L) {
                    aliasDao.upsertAlias(
                        MediaAliasEntity(
                            mediaType = aliasType,
                            targetEntityId = finalId,
                            canonicalKey = aliasCanonicalKey,
                            rawUri = toInsert.fileUri,
                            routeType = CanonicalMediaIdentity.routeTypeOf(
                                if (toInsert.isFolderAudiobook) (toInsert.folderUri ?: toInsert.fileUri) else toInsert.fileUri
                            ).name,
                            isDirectPath = toInsert.isDirectPath,
                            lastSeenAt = nowMs
                        )
                    )
                    val grantUri = if (toInsert.isFolderAudiobook && toInsert.folderUri?.startsWith("content://") == true) {
                        toInsert.folderUri
                    } else if (toInsert.fileUri.startsWith("content://")) {
                        toInsert.fileUri
                    } else {
                        null
                    }
                    if (grantUri != null) {
                        grantDao.insertGrantIgnore(
                            UriGrantEntity(
                                treeOrDocUri = grantUri,
                                ownerType = GrantOwnerType.AUDIOBOOK_ROW.name,
                                ownerId = finalId.toString()
                            )
                        )
                    }
                }
                val stored = audiobookDao.getAudiobookById(finalId) ?: toInsert.copy(id = finalId)
                AudiobookClaimResult(
                    audiobookId = finalId,
                    audiobook = stored,
                    createdNewRow = insertedId != -1L,
                    matchedByCanonicalAlias = false
                )
            }
        }
    }

    /**
     * Reconciles ONLY demonstrably `AUTO_SCAN`, identical-source, conflict-free duplicate rows
     * by soft-hiding the secondary row (`isAliasHidden = true`, `aliasOfId = representative.id`).
     *
     * Never deletes any row and never touches `LEGACY_UNKNOWN`, `MANUAL_*`, `EXPORT`, linked,
     * played, edited, or bookmarked rows.
     */
    suspend fun reconcileProvenAutoAudioDuplicates(): Int = audioClaimMutex.withLock {
        withContext(Dispatchers.IO) {
            var hiddenCount = 0
            database.withTransaction {
                val audiobookDao = database.audiobookDao()
                val all = audiobookDao.getAllAudiobooksOnce().filter { !it.isAliasHidden }
                val grouped = all.mapNotNull { row ->
                    val key = if (row.isFolderAudiobook) {
                        row.canonicalFolderKey?.let { "folder:$it" }
                    } else {
                        row.canonicalFileKey?.let { "file:$it" }
                    }
                    key?.let { it to row }
                }.groupBy({ it.first }, { it.second })

                for ((_, rows) in grouped) {
                    if (rows.size < 2) continue
                    val sorted = rows.sortedWith(
                        compareByDescending<AudiobookEntity> { it.lastPositionMs > 0L }
                            .thenByDescending { !it.sourceEpubKey.isNullOrBlank() }
                            .thenByDescending { it.provenance == MediaProvenance.MANUAL_FOLDER.name || it.provenance == MediaProvenance.MANUAL_FILE.name }
                            .thenBy { it.id }
                    )
                    val representative = sorted.first()
                    val repKey = if (representative.isFolderAudiobook) {
                        representative.canonicalFolderKey
                    } else {
                        representative.canonicalFileKey
                    }
                    for (candidate in sorted.drop(1)) {
                        val candKey = if (candidate.isFolderAudiobook) {
                            candidate.canonicalFolderKey
                        } else {
                            candidate.canonicalFileKey
                        }
                        if (CanonicalMediaIdentity.canSoftHideAutomaticAudiobookAlias(
                                candidateProvenance = candidate.provenance,
                                candidateIntentionalDuplicate = candidate.isIntentionalDuplicate,
                                candidateCanonicalKey = candKey,
                                candidateLastPositionMs = candidate.lastPositionMs,
                                candidateIsFinished = candidate.isFinished,
                                candidateSourceEpubKey = candidate.sourceEpubKey,
                                candidateSyncJsonPath = candidate.syncJsonPath,
                                candidateEpubLinkState = candidate.epubLinkState,
                                existingProvenance = representative.provenance,
                                existingCanonicalKey = repKey
                            )
                        ) {
                            audiobookDao.updateAudiobookAliasState(
                                id = candidate.id,
                                isAliasHidden = true,
                                aliasOfId = representative.id
                            )
                            hiddenCount++
                        }
                    }
                }
            }
            hiddenCount
        }
    }

    private fun resolveMergedProvenance(existing: String, incoming: String): String {
        val rank = mapOf(
            MediaProvenance.LEGACY_UNKNOWN.name to 1,
            MediaProvenance.AUTO_SCAN.name to 0,
            MediaProvenance.EXPORT.name to 2,
            MediaProvenance.MANUAL_FILE.name to 3,
            MediaProvenance.MANUAL_FOLDER.name to 3,
            MediaProvenance.MANUAL_IMPORT.name to 3
        )
        val existingRank = rank[existing] ?: 1
        val incomingRank = rank[incoming] ?: 0
        return if (incomingRank > existingRank) incoming else existing
    }

    private data class MergedLinkDecision(
        val sourceEpubKey: String?,
        val sourceEpubIsDirect: Boolean,
        val linkState: String,
        val foreignHint: String?
    )

    private fun resolveMergedLink(
        existing: AudiobookEntity,
        candidate: AudiobookEntity,
        explicitLinkOverride: Boolean
    ): MergedLinkDecision {
        if (explicitLinkOverride) {
            return MergedLinkDecision(
                sourceEpubKey = candidate.sourceEpubKey,
                sourceEpubIsDirect = candidate.sourceEpubIsDirect,
                linkState = candidate.epubLinkState,
                foreignHint = candidate.foreignSourceEpubHint ?: existing.foreignSourceEpubHint
            )
        }
        // Explicit unlink always wins on rescans and automatic imports.
        if (existing.epubLinkState == EpubLinkState.EXPLICIT_UNLINKED.name) {
            return MergedLinkDecision(
                sourceEpubKey = null,
                sourceEpubIsDirect = false,
                linkState = EpubLinkState.EXPLICIT_UNLINKED.name,
                foreignHint = existing.foreignSourceEpubHint ?: candidate.foreignSourceEpubHint
            )
        }
        // Preserve verified existing local link if candidate does not supply one.
        if (!existing.sourceEpubKey.isNullOrBlank() && candidate.sourceEpubKey.isNullOrBlank()) {
            return MergedLinkDecision(
                sourceEpubKey = existing.sourceEpubKey,
                sourceEpubIsDirect = existing.sourceEpubIsDirect,
                linkState = if (existing.epubLinkState == EpubLinkState.UNSET.name) {
                    EpubLinkState.LINKED_LOCAL.name
                } else {
                    existing.epubLinkState
                },
                foreignHint = existing.foreignSourceEpubHint ?: candidate.foreignSourceEpubHint
            )
        }
        // Candidate brings a verified local link or foreign hint only.
        return MergedLinkDecision(
            sourceEpubKey = candidate.sourceEpubKey,
            sourceEpubIsDirect = candidate.sourceEpubIsDirect,
            linkState = when {
                !candidate.sourceEpubKey.isNullOrBlank() -> candidate.epubLinkState.ifBlank { EpubLinkState.LINKED_LOCAL.name }
                !candidate.foreignSourceEpubHint.isNullOrBlank() -> EpubLinkState.FOREIGN_HINT_ONLY.name
                else -> existing.epubLinkState
            },
            foreignHint = candidate.foreignSourceEpubHint ?: existing.foreignSourceEpubHint
        )
    }

    private fun resolveMediaStoreScopeCanonicalKey(raw: String): String? {
        if (!raw.startsWith("mediastore://")) return null
        val payload = raw.removePrefix("mediastore://")
        val colon = payload.indexOf(':')
        if (colon <= 0) return null
        val volumeRaw = payload.substring(0, colon)
        val volume = CanonicalMediaIdentity.normaliseVolume(volumeRaw)
        if (volume.isBlank()) return null
        val rel = payload.substring(colon + 1)
        val parts = rel.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        if (parts.any { it == "." || it == ".." }) return null
        if (parts.isEmpty()) return "$volume:"
        val joined = parts.joinToString("/")
        val normRel = if (CanonicalMediaIdentity.isVerifiedCaseInsensitiveVolume(volume)) {
            joined.lowercase(java.util.Locale.ROOT)
        } else {
            joined
        }
        return "$volume:$normRel"
    }
}
