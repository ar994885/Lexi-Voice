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
import com.example.audiobook.AudioFileIdentity
import com.example.audiobook.FolderSyncMapImport
import com.example.audiobook.MapIndexConversion
import com.example.audiobook.Mp3ChapterFileMeta
import com.example.audiobook.SyncAlignmentSegment
import com.example.audiobook.SyncAlignmentSerializer
import com.example.audiobook.SyncMapChapterEntry
import com.example.audiobook.SyncMapMerger
import com.example.audiobook.VolumeProgressRules
import com.example.data.db.AudiobookDao
import com.example.data.db.AudiobookEntity
import com.example.data.db.FolderDao
import com.example.data.prefs.PreferencesRepository
import com.example.util.sortedNaturallyBy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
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

class AudiobookRepository(
    private val context: Context,
    private val audiobookDao: AudiobookDao,
    private val folderDao: FolderDao,
    private val preferencesRepository: PreferencesRepository? = null,
    private val libraryRepository: LibraryRepository? = null
) {
    val audiobooks: Flow<List<AudiobookEntity>> = audiobookDao.observeAllAudiobooks()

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

        val existing = audiobookDao.getAudiobookByUri(fileUri)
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
            addedAt = existing?.addedAt ?: System.currentTimeMillis()
        )
        audiobookDao.upsertAudiobookPreservingProgress(entity)
    }

    suspend fun registerExportedMp3Folder(
        folderUri: String,
        isDirectPath: Boolean,
        syncMap: BookSyncMap
    ): Long = withContext(Dispatchers.IO) {
        // Same one conversion, for the maps this path reads: a folder of exported MP3s can
        // carry a volume-relative map just as a hand-placed one can.
        val bookChapterStart = syncMap.chapterOffset
        val flattened = SyncAlignmentSerializer.flattenToTimeline(
            MapIndexConversion.toBookSpace(syncMap)
        )
        val folderKey = "folder://$folderUri"

        val syncFile = if (flattened.segments.isNotEmpty()) {
            val dir = File(context.filesDir, "sync").apply { mkdirs() }
            val hash = sha256(folderKey)
            File(dir, "$hash.json").also {
                SyncAlignmentSerializer.saveSegments(it, flattened.segments)
            }.absolutePath
        } else null

        val existing = audiobookDao.getAudiobookByUri(folderKey)

        // Resolve local EPUB key on this device (falling back to Book Title match across devices)
        var resolvedEpubKey = syncMap.sourceEpubKey ?: existing?.sourceEpubKey
        var resolvedEpubDirect = if (syncMap.sourceEpubKey != null) syncMap.sourceEpubIsDirect else (existing?.sourceEpubIsDirect ?: false)

        if (libraryRepository != null) {
            val localMatchByKey = resolvedEpubKey?.let { libraryRepository.getBookByFileKey(it) }
            if (localMatchByKey == null && syncMap.bookTitle.isNotBlank()) {
                val localMatchByTitle = runCatching {
                    libraryRepository.observeLibraryBooks(
                        searchQuery = syncMap.bookTitle,
                        folderFilter = null,
                        sortOption = com.example.data.db.LibrarySortOption.RECENT
                    ).first().firstOrNull {
                        it.title.equals(syncMap.bookTitle, ignoreCase = true)
                    }
                }.getOrNull()
                if (localMatchByTitle != null) {
                    resolvedEpubKey = localMatchByTitle.fileKey
                    resolvedEpubDirect = localMatchByTitle.isDirectPath
                }
            }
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
            addedAt = existing?.addedAt ?: System.currentTimeMillis()
        )
        val id = audiobookDao.upsertAudiobookPreservingProgress(entity)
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

        val resolution = FolderSyncMapImport.resolve(
            map = map,
            fallbackFolderUri = folderUri,
            exists = { uri, direct -> audioFileExists(uri, direct) },
            findByFileName = { name -> findAudioFileInFolder(folderUri, isDirectPath, name) }
        )
        if (resolution.ambiguousNames.isNotEmpty()) {
            return@withContext FolderImportResult.AmbiguousAudio(resolution.ambiguousNames)
        }
        if (!resolution.isImportable) {
            return@withContext FolderImportResult.MissingAudio(resolution.missingPaths)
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

        // null means "ask the user", "" means "the user said no book", anything else is
        // the book they picked — so a refusal is never mistaken for an unanswered question.
        val link: Pair<String, Boolean>? = when {
            chosenEpubKey == null -> resolveEpubForMap(resolvedMap)
                ?: return@withContext FolderImportResult.NeedsEpubChoice(
                    mapTitle = resolvedMap.bookTitle,
                    mapEpubKey = resolvedMap.sourceEpubKey,
                    candidates = epubCandidatesFor(resolvedMap)
                )

            chosenEpubKey.isBlank() -> null
            else -> chosenEpubKey to chosenEpubIsDirect
        }

        val folderKey = "folder://${resolution.folderUri}"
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
        // One playlist entry per audio FILE, not per chapter: the player seeks with
        // setMediaItems(...) index == chapter index, so 441 entries pointing at five files
        // would build 441 media items for the same five. Chapters keep their own indices and
        // their sentences stay absolute in the timeline, which is what read-along reads.
        val playlistFiles = FolderSyncMapImport.playlistFilesFor(flattened.chapterFiles)
            ?: return@withContext FolderImportResult.Unreadable(
                "This map returns to an audio file it already left (A → B → A). One playlist " +
                    "entry per file cannot represent that order, so nothing was imported."
            )
        val existing = audiobookDao.getAudiobookByUri(folderKey)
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
            addedAt = existing?.addedAt ?: System.currentTimeMillis()
        )
        // Keyed by folder, so importing the same folder twice updates the row it made the
        // first time instead of adding a second one beside it.
        val id = audiobookDao.upsertAudiobookPreservingProgress(entity)
        // Written even when it is 0: re-importing a whole-book map over a volume that
        // started at 99 must clear the 99, and the shared upsert never touches this
        // column. Only this path knows the answer, so only this path writes it.
        audiobookDao.updateChapterOffset(id, bookChapterStart)
        // The shared upsert reads a null as "keep what was there", which is right for every
        // other caller and wrong for this one: "Import without a book" is an instruction to
        // unlink, not a blank field. Clearing is done here so nothing else changes behaviour.
        // The upsert keeps a null as "leave the old value", so both answers are written here
        // explicitly — including the "no timings" one, which the upsert cannot express.
        if (newSyncPath == null) {
            audiobookDao.clearSyncJsonPath(id)
        } else {
            audiobookDao.updateSyncJsonPath(id, newSyncPath)
        }
        if (link == null) {
            audiobookDao.clearSourceEpubLink(id)
        }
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
     * The book this map belongs to on THIS device, or null when the answer is not certain.
     *
     * Exact key first (the map may have been made here), then the file name, then a single
     * unambiguous title match. Two books with the same title are left for the user to pick.
     */
    private suspend fun resolveEpubForMap(map: BookSyncMap): Pair<String, Boolean>? {
        val library = libraryRepository ?: return null
        val key = map.sourceEpubKey?.takeIf { it.isNotBlank() }
        if (key != null) {
            // Exact key first: the map may have been made on this device.
            library.getBookByFileKey(key)?.let { return it.fileKey to it.isDirectPath }
            // Then the file name, but only when exactly one book carries it. The single-row
            // lookup this used to call answers "most recently opened", which silently binds
            // the map to one edition of two.
            val name = runCatching { Uri.decode(key.substringAfterLast('/')) }.getOrDefault("")
            if (name.isNotBlank()) {
                val byName = library.getBooksByFileKeyEndingWith(name)
                if (byName.size == 1) return byName.first().fileKey to byName.first().isDirectPath
                if (byName.size > 1) return null
            }
        }
        val wanted = normalisedTitle(map.bookTitle)
        if (wanted.isBlank()) return null
        val matches = runCatching {
            library.observeLibraryBooks("", null, com.example.data.db.LibrarySortOption.RECENT).first()
        }.getOrDefault(emptyList()).filter { normalisedTitle(it.title) == wanted }
        return if (matches.size == 1) matches.first().fileKey to matches.first().isDirectPath else null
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

    private fun audioFileExists(uri: String, isDirectPath: Boolean): Boolean = runCatching {
        if (isDirectPath || uri.startsWith("/")) {
            File(uri).isFile
        } else {
            DocumentFile.fromSingleUri(context, Uri.parse(uri))?.isFile == true
        }
    }.getOrDefault(false)

    /**
     * Looks for one chapter's audio by name inside the imported folder.
     *
     * Depth-capped on purpose: this runs on a user-initiated import, not in a scan loop,
     * and a whole-card walk would stall the import on a large library.
     */
    private fun findAudioFileInFolder(
        folderUri: String,
        isDirectPath: Boolean,
        fileName: String
    ): List<String> {
        if (isDirectPath || folderUri.startsWith("/")) {
            val root = File(folderUri)
            if (!root.isDirectory) return emptyList()
            return findFilesByName(root, fileName, 0)
        }
        val tree = runCatching { DocumentFile.fromTreeUri(context, Uri.parse(folderUri)) }
            .getOrNull() ?: return emptyList()
        return findDocumentsByName(tree, fileName, 0)
    }

    private fun findFilesByName(dir: File, fileName: String, depth: Int): List<String> {
        if (depth > MAX_AUDIO_SEARCH_DEPTH) return emptyList()
        val children = dir.listFiles() ?: return emptyList()
        val found = mutableListOf<String>()
        children.filter { it.isFile && it.name.equals(fileName, ignoreCase = true) }
            .forEach { found += it.absolutePath }
        for (child in children) {
            if (child.isDirectory && !child.name.startsWith(".")) {
                found += findFilesByName(child, fileName, depth + 1)
            }
        }
        return found
    }

    private fun findDocumentsByName(dir: DocumentFile, fileName: String, depth: Int): List<String> {
        if (depth > MAX_AUDIO_SEARCH_DEPTH) return emptyList()
        val found = mutableListOf<String>()
        runCatching { dir.findFile(fileName) }.getOrNull()?.takeIf { it.isFile }
            ?.let { found += it.uri.toString() }
        for (child in runCatching { dir.listFiles() }.getOrDefault(emptyArray())) {
            if (child.isDirectory) {
                found += findDocumentsByName(child, fileName, depth + 1)
            }
        }
        return found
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

    suspend fun importM4bUri(uri: Uri): AudiobookEntity? = withContext(Dispatchers.IO) {
        val key = uri.toString()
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
            addedAt = existing?.addedAt ?: System.currentTimeMillis()
        )
        val id = audiobookDao.upsertAudiobookPreservingProgress(entity)
        audiobookDao.getAudiobookByUri(key) ?: entity.copy(id = id)
    }

    suspend fun scanFoldersForAudiobooks() = withContext(Dispatchers.IO) {
        val watched = folderDao.getAllFolders()
        val exportFolderUris = runCatching {
            preferencesRepository?.savedExportFolders?.first()?.map { it.uri }.orEmpty()
        }.getOrDefault(emptyList())

        val scannedSafTrees = HashSet<String>()
        val discoveredFolderKeys = HashSet<String>()

        // Automatic whole-device discovery through MediaStore first. Audio is
        // media, so this needs no restricted permission and no folder picking.
        scanMediaStoreForAudiobooks(discoveredFolderKeys)

        for (folder in watched) {
            if (folder.isDirectPath) {
                scanDirectDirectoryForAudiobooks(File(folder.uriOrPath), discoveredFolderKeys)
            } else {
                if (scannedSafTrees.add(folder.uriOrPath)) {
                    val treeUri = Uri.parse(folder.uriOrPath)
                    val rootId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: continue
                    scanSafDirectoryForAudiobooks(treeUri, rootId, discoveredFolderKeys)
                }
            }
        }

        for (uriStr in exportFolderUris) {
            if (scannedSafTrees.add(uriStr)) {
                val treeUri = Uri.parse(uriStr)
                val rootId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: continue
                scanSafDirectoryForAudiobooks(treeUri, rootId, discoveredFolderKeys)
            }
        }

        // Remove stale/renamed folder rows from Room (never deletes files on storage)
        if (watched.isNotEmpty() || exportFolderUris.isNotEmpty()) {
            val allExisting = runCatching { audiobookDao.observeAllAudiobooks().first() }.getOrDefault(emptyList())
            for (item in allExisting) {
                if (!item.isFolderAudiobook) continue
                if (item.fileUri in discoveredFolderKeys) continue
                // "Not rediscovered" is not proof the folder is gone: a revoked
                // permission, an unmounted volume or a lost SAF grant all look the
                // same, and deleting on that basis silently wipes library rows the
                // user never removed. Only drop a row when the folder is provably
                // absent.
                if (isFolderProvablyGone(item.fileUri)) {
                    audiobookDao.deleteAudiobook(item.id)
                }
            }

            // Rows the old scan created for music and system-sound folders. Removed here
            // rather than only hidden in one screen, so Listen and Studio agree — and
            // kept when the user pointed at that folder on purpose, or it is an export
            // target, because those are deliberate.
            fun matchesAny(folderKey: String, keys: List<String>): Boolean {
                val row = runCatching { Uri.decode(folderKey) }.getOrDefault(folderKey)
                    .lowercase(Locale.ROOT)
                return keys.any { key ->
                    val decoded = runCatching { Uri.decode(key) }.getOrDefault(key)
                        .lowercase(Locale.ROOT)
                    decoded.isNotBlank() && (row == decoded || row.startsWith(decoded))
                }
            }

            val deliberate = watched.map { it.uriOrPath } + exportFolderUris
            for (item in allExisting) {
                if (!item.isFolderAudiobook) continue
                if (!isUnderMusicDirectory(item.folderUri ?: item.fileUri)) continue
                if (matchesAny(item.fileUri.removePrefix("folder://"), deliberate)) continue
                // A group that carries its own map, a book link or a saved position is a
                // decision, not scan debris — the import button is not a watched folder, so
                // without this an imported book under Music/ vanished on the next refresh.
                if (!item.syncJsonPath.isNullOrBlank()) continue
                if (!item.sourceEpubKey.isNullOrBlank()) continue
                if (item.lastPositionMs > 0L) continue
                audiobookDao.deleteAudiobook(item.id)
            }
        }

        // Nothing is collapsed here any more. This used to group rows by title and duration
        // and delete all but the richest, which removed a different edition of the same book
        // sitting unlinked at 0:00 — two recordings of one novel have the same title and can
        // round to the same duration. Preventing duplicates is done where rows are created
        // (see shouldCreateStandaloneRow), by file identity, and never by deleting a row the
        // user may have imported, linked or played.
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

    private suspend fun scanMediaStoreForAudiobooks(discoveredFolderKeys: MutableSet<String>) {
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

            val identity = AudioFileIdentity.fromMediaStore(
                volumeName = preferred.volumeName,
                relativePath = preferred.relativePath,
                displayName = displayName
            )
            val createRow = FolderSyncMapImport.shouldCreateStandaloneRow(
                hasRowForFile = existing != null,
                coveredByGroup = identity != null && identity in mediaStoreCoveredFiles
            )
            if (!createRow) continue

            val entity = mediaStoreM4bEntity(preferred.uri, displayName, key) ?: continue
            audiobookDao.upsertAudiobookPreservingProgress(entity)
            entity.folderUri?.let { discoveredFolderKeys.add(it) }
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
        discoveredFolderKeys: MutableSet<String>
    ) {
        if (!root.exists() || !root.isDirectory) return

        val queue = ArrayDeque<File>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            if (dir.name.startsWith(".")) continue
            val children = dir.listFiles() ?: continue

            val mp3Files = mutableListOf<File>()
            val syncMapFiles = mutableListOf<File>()
            // Files a folder audiobook already plays. Recomputed after a folder is registered
            // below, so a refresh cannot re-split one book into a row per file.
            var coveredByGroups = folderAudiobookFileKeys()

            for (child in children) {
                if (child.isDirectory) {
                    if (!child.name.startsWith(".")) queue.addLast(child)
                } else if (child.isFile) {
                    when {
                        child.name.endsWith(".m4b", ignoreCase = true) -> {
                            val createRow = FolderSyncMapImport.shouldCreateStandaloneRow(
                                hasRowForFile = audiobookDao.getAudiobookByUri(child.absolutePath) != null,
                                coveredByGroup = isCoveredByGroup(child.absolutePath, coveredByGroups)
                            )
                            if (createRow) {
                                val parsed = inspectM4bFromFile(child, child.nameWithoutExtension, child.absolutePath)
                                audiobookDao.upsertAudiobook(
                                    AudiobookEntity(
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
                                        folderUri = dir.absolutePath
                                    )
                                )
                            }
                        }
                        child.name.endsWith(".mp3", ignoreCase = true) -> mp3Files.add(child)
                        isSyncMapFileName(child.name) -> syncMapFiles.add(child)
                    }
                }
            }

            if (mp3Files.isNotEmpty()) {
                // A folder can hold several sync maps (sync_map.json, sync_map (1).json,
                // sync_map_2.json ...) after recordings move between devices. Merge them
                // so chapters outside the first file are not silently invisible.
                val decodedSyncs = syncMapFiles.mapNotNull { f ->
                    runCatching { SyncAlignmentSerializer.decodeBookSyncMap(f.readText()) }
                        .getOrNull()?.let { f to it }
                }
                val existingSync = SyncMapMerger.merge(decodedSyncs.map { it.second })
                if (existingSync != null && decodedSyncs.size > 1) {
                    val consolidated = decodedSyncs
                        .firstOrNull { it.first.name.equals(SYNC_MAP_FILE_NAME, ignoreCase = true) }
                        ?.second
                    if (!SyncMapMerger.isUpToDate(consolidated, existingSync)) {
                        writeConsolidatedSyncMapToFile(File(dir, SYNC_MAP_FILE_NAME), existingSync)
                    }
                }
                val syncMap = buildBookSyncMapFromDirectMp3s(dir, mp3Files, existingSync)
                discoveredFolderKeys.add("folder://${dir.absolutePath}")
                registerExportedMp3Folder(
                    folderUri = dir.absolutePath,
                    isDirectPath = true,
                    syncMap = syncMap
                )
                coveredByGroups = folderAudiobookFileKeys()
            }
        }
    }


    private suspend fun scanSafDirectoryForAudiobooks(
        treeUri: Uri,
        rootDocId: String,
        discoveredFolderKeys: MutableSet<String>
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
                            if (!name.startsWith(".")) queue.addLast(cid to name)
                        } else {
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, cid)
                            when {
                                name.endsWith(".m4b", ignoreCase = true) -> {
                                    val createRow = FolderSyncMapImport.shouldCreateStandaloneRow(
                                        hasRowForFile = audiobookDao.getAudiobookByUri(docUri.toString()) != null,
                                        coveredByGroup = isCoveredByGroup(docUri.toString(), coveredByGroups)
                                    )
                                    if (createRow) {
                                        importM4bUri(docUri)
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
                // See the direct-path branch above: merge every sync_map*.json in the
                // folder so a transfer that produced duplicates does not hide chapters.
                val decodedSyncs = syncMapUris.mapNotNull { uri ->
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { r ->
                            SyncAlignmentSerializer.decodeBookSyncMap(r.readText())
                        }
                    }.getOrNull()
                }
                val existingSync = SyncMapMerger.merge(decodedSyncs)
                if (existingSync != null && decodedSyncs.size > 1) {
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
                registerExportedMp3Folder(
                    folderUri = dirUri.toString(),
                    isDirectPath = false,
                    syncMap = syncMap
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
