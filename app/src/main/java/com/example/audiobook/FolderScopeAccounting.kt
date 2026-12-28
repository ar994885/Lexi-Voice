package com.example.audiobook

import com.example.data.db.AudiobookEntity
import com.example.data.db.BookEntity
import com.example.data.db.FolderScopeEntity
import com.example.data.db.WatchedFolderEntity
import java.util.Locale

/**
 * Pure Kotlin canonical folder grouping and independent media counting for B5.
 *
 * Guarantees:
 * - Same physical folder added through SAF and direct path inside one scope collapses to a single
 *   display row using [CanonicalMediaIdentity.folderIdentityOf].
 * - Same-named folders on different storage volumes stay separate.
 * - Book folders count distinct visible [BookEntity] rows ONLY.
 * - Audio folders count distinct visible [AudiobookEntity] rows ONLY, where a grouped
 *   multi-chapter MP3 folder counts as 1 audiobook (never 1 per track).
 * - Never matches by display name or loose raw URI substring.
 */
object FolderScopeAccounting {

    data class CanonicalFolderGroup(
        val key: String,
        val canonicalFolderKey: String?,
        val displayName: String,
        val lastSyncedAt: Long,
        val isDirectPath: Boolean,
        val isDuplicateRoute: Boolean,
        val members: List<FolderScopeEntity>
    )

    /**
     * Converts legacy [WatchedFolderEntity] rows into scope-shaped models when [FolderScopeEntity]
     * rows are unavailable (e.g., legacy callers/tests without `folderScopeDao`).
     */
    fun watchedFoldersAsEpubScopes(folders: List<WatchedFolderEntity>): List<FolderScopeEntity> =
        folders.map { folder ->
            FolderScopeEntity(
                canonicalFolderKey = CanonicalMediaIdentity.folderIdentityOf(folder.uriOrPath),
                rawUriOrPath = folder.uriOrPath,
                scope = FolderScopeType.EPUB_WATCH.name,
                displayName = folder.displayName,
                isDirectPath = folder.isDirectPath,
                addedAt = folder.addedAt,
                lastSyncedAt = folder.lastSyncedAt,
                cachedItemCount = folder.bookCount,
                provenance = "LEGACY_WATCHED"
            )
        }

    fun groupScopes(scopes: List<FolderScopeEntity>): List<CanonicalFolderGroup> {
        if (scopes.isEmpty()) return emptyList()
        return scopes.groupBy { scope ->
            val canonical = scope.canonicalFolderKey
                ?.takeIf { it.isNotBlank() }
                ?: CanonicalMediaIdentity.folderIdentityOf(scope.rawUriOrPath)
            canonical ?: "raw:${normalizeRaw(scope.rawUriOrPath)}"
        }.map { (groupKey, members) ->
            val canonical = members.firstNotNullOfOrNull {
                it.canonicalFolderKey?.takeIf(String::isNotBlank)
                    ?: CanonicalMediaIdentity.folderIdentityOf(it.rawUriOrPath)
            }
            val preferred = members.firstOrNull { !it.isDirectPath } ?: members.first()
            CanonicalFolderGroup(
                key = groupKey,
                canonicalFolderKey = canonical,
                displayName = preferred.displayName.ifBlank {
                    preferred.rawUriOrPath.substringAfterLast('/').substringAfterLast(':').ifBlank { "Folder" }
                },
                lastSyncedAt = members.maxOf { it.lastSyncedAt },
                isDirectPath = members.all { it.isDirectPath },
                isDuplicateRoute = members.size > 1,
                members = members
            )
        }.sortedBy { it.displayName.lowercase(Locale.ROOT) }
    }

    /**
     * Counts distinct visible EPUB books owned by [group].
     * Uses canonical folder boundary matching whenever both sides are provable; otherwise falls
     * back strictly to exact raw folder key equality or slash-delimited child path.
     */
    fun countDistinctBooksInGroup(
        books: List<BookEntity>,
        group: CanonicalFolderGroup
    ): Int {
        val visible = books.filter { !it.isAliasHidden }
        if (visible.isEmpty()) return 0

        val matchingIds = HashSet<String>()
        for (book in visible) {
            val bookCanonicalFolder = book.canonicalFolderKey?.takeIf { it.isNotBlank() }
                ?: CanonicalMediaIdentity.parentFolderIdentityOfFile(
                    book.canonicalFileKey?.takeIf { it.isNotBlank() }
                        ?: CanonicalMediaIdentity.fileIdentityOf(book.fileKey)
                )
                ?: CanonicalMediaIdentity.folderIdentityOf(book.folderKey)
            if (belongsToGroup(bookCanonicalFolder, book.folderKey, group)) {
                val distinctKey = if (book.id > 0L) "id:${book.id}" else "uri:${book.fileKey}"
                matchingIds.add(distinctKey)
            }
        }
        return matchingIds.size
    }

    /**
     * Counts distinct visible audiobooks owned by [group].
     * A grouped MP3 folder counts as 1 audiobook (grouped by canonical folder key or row id),
     * never 1 per chapter track.
     */
    fun countDistinctAudiobooksInGroup(
        audiobooks: List<AudiobookEntity>,
        group: CanonicalFolderGroup
    ): Int {
        val visible = audiobooks.filter { !it.isAliasHidden }
        if (visible.isEmpty()) return 0

        val distinctKeys = HashSet<String>()
        for (item in visible) {
            val rawTarget = if (item.isFolderAudiobook) {
                item.folderUri ?: item.fileUri.removePrefix("folder://")
            } else {
                item.folderUri ?: item.fileUri
            }
            val itemCanonicalFolder = if (item.isFolderAudiobook) {
                item.canonicalFolderKey?.takeIf { it.isNotBlank() }
                    ?: CanonicalMediaIdentity.folderIdentityOf(rawTarget)
            } else {
                item.canonicalFolderKey?.takeIf { it.isNotBlank() }
                    ?: CanonicalMediaIdentity.parentFolderIdentityOfFile(
                        item.canonicalFileKey?.takeIf { it.isNotBlank() }
                            ?: CanonicalMediaIdentity.fileIdentityOf(item.fileUri)
                    )
                    ?: item.folderUri?.let { CanonicalMediaIdentity.folderIdentityOf(it) }
            }
            if (!belongsToGroup(itemCanonicalFolder, rawTarget, group)) continue

            val canonicalId = if (item.isFolderAudiobook) {
                itemCanonicalFolder?.let { "folder:$it" }
            } else {
                (item.canonicalFileKey?.takeIf { it.isNotBlank() }
                    ?: CanonicalMediaIdentity.fileIdentityOf(item.fileUri))
                    ?.let { "file:$it" }
            }
            val key = canonicalId ?: if (item.id > 0L) "id:${item.id}" else "uri:${item.fileUri}"
            distinctKeys.add(key)
        }
        return distinctKeys.size
    }

    private fun belongsToGroup(
        candidateCanonicalFolder: String?,
        candidateRawFolder: String,
        group: CanonicalFolderGroup
    ): Boolean {
        val groupCanonical = group.canonicalFolderKey?.takeIf { it.isNotBlank() }
        if (candidateCanonicalFolder != null && groupCanonical != null) {
            return CanonicalMediaIdentity.isWithinFolderBoundary(candidateCanonicalFolder, groupCanonical)
        }
        val normalizedCandidate = normalizeRaw(candidateRawFolder)
        if (normalizedCandidate.isEmpty()) return false
        return group.members.any { member ->
            val memberRaw = normalizeRaw(member.rawUriOrPath)
            if (memberRaw.isEmpty()) return@any false
            if (member.rawUriOrPath.startsWith("content://") !=
                candidateRawFolder.removePrefix("folder://").startsWith("content://")
            ) {
                return@any false
            }
            normalizedCandidate == memberRaw || normalizedCandidate.startsWith("$memberRaw/")
        }
    }

    private fun normalizeRaw(raw: String): String {
        val cleaned = raw.trim().removePrefix("folder://")
        if (cleaned.isEmpty()) return ""
        return when {
            cleaned.startsWith("content://") ->
                cleaned.substringBefore('?').substringBefore('#').trimEnd('/')
            cleaned.startsWith("file://") ->
                CanonicalMediaIdentity.percentDecode(
                    cleaned.removePrefix("file://").substringBefore('?').substringBefore('#')
                ).replace('\\', '/').trimEnd('/')
            else ->
                cleaned.replace('\\', '/').trimEnd('/')
        }
    }
}
