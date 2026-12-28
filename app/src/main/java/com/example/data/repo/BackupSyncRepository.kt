package com.example.data.repo

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.example.data.db.BookmarkEntity
import com.example.data.db.LexiDatabase
import com.example.data.db.PronunciationRuleEntity
import com.example.data.db.PronunciationScope
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.ReaderOptionsRestoreSummary
import com.example.export.LowStorageException
import com.example.export.PreflightVerdict
import com.example.export.SafPromoteHelper
import com.example.export.StoragePreflight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID

data class ImportBackupSummary(
    val addedRules: Int = 0,
    val skippedRules: Int = 0,
    val addedBookmarks: Int = 0,
    val skippedBookmarks: Int = 0,
    val restoredReadingPositions: Int = 0,
    val restoredAudiobookPositions: Int = 0,
    val skippedBookRules: Int = 0,
    val readerOptions: ReaderOptionsRestoreSummary = ReaderOptionsRestoreSummary(),
    val restoredReaderDetails: Int = 0,
    val skippedReadingPositions:Int=0
)

class BackupSyncRepository(
    private val context: Context,
    private val database: LexiDatabase,
    private val preferencesRepository: PreferencesRepository
) {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mirrorMutex = Mutex()

    suspend fun exportToJsonString(includeReaderOptions: Boolean = false): String = withContext(Dispatchers.IO) {
        val books = database.bookDao().getAllBooksOnce()
        val booksById = books.associateBy { it.id }
        val rules = database.pronunciationRuleDao().getAllRulesOnce()
        val bookmarks = database.bookmarkDao().getAllBookmarksOnce()

        val root = JSONObject().apply {
            put("version", BACKUP_SCHEMA_VERSION)
            put("exportedAt", System.currentTimeMillis())

            val rulesArr = JSONArray()
            rules.forEach { rule ->
                val matchedBook = rule.bookId?.let { booksById[it] }
                rulesArr.put(
                    JSONObject().apply {
                        put("findText", rule.findText)
                        put("replaceWith", rule.replaceWith)
                        put("scope", rule.scope.name)
                        put("bookTitle", matchedBook?.title ?: JSONObject.NULL)
                        put("bookFileKey", matchedBook?.fileKey ?: JSONObject.NULL)
                        put("matchCase", rule.matchCase)
                        put("wholeWordOnly", rule.wholeWordOnly)
                        put("isEnabled", rule.isEnabled)
                        put("applyToAudio", rule.applyToAudio)
                        put("applyToReaderText", rule.applyToReaderText)
                        put("kind", rule.kind)
                        put("termScope", rule.termScope)
                        put("sentenceIndex", rule.sentenceIndex)
                        put("startOffset", rule.startOffset)
                        put("endOffset", rule.endOffset)
                        put("chapterKey", rule.chapterKey)
                        put("occurrenceIndex", rule.occurrenceIndex)
                        if (includeReaderOptions || rule.kind == "TERM" && rule.termScope in setOf("PARAGRAPH","RANGE")) {
                            put("bookAuthor", matchedBook?.author ?: "")
                            put("bookFileSize", matchedBook?.fileSizeBytes ?: 0L)
                        }
                    }
                )
            }
            put("pronunciationRules", rulesArr)

            val bookmarksArr = JSONArray()
            bookmarks.forEach { bm ->
                val matchedBook = booksById[bm.bookId]
                bookmarksArr.put(
                    JSONObject().apply {
                        put("bookTitle", matchedBook?.title ?: "")
                        put("bookFileKey", matchedBook?.fileKey ?: "")
                        if(includeReaderOptions){
                            put("bookAuthor",matchedBook?.author.orEmpty())
                            put("bookFileSize",matchedBook?.fileSizeBytes?:0L)
                        }
                        put("chapterIndex", bm.chapterIndex)
                        put("sentenceIndex", bm.sentenceIndex)
                        put("selectedText", bm.selectedText)
                        put("note", bm.note)
                        put("colorHex", bm.colorHex)
                        put("type", bm.type)
                        put("createdAt", bm.createdAt)
                        put("startOffset", bm.startOffset)
                        put("endOffset", bm.endOffset)
                        put("highlightAll", bm.highlightAll)
                        put("highlightStyle", bm.highlightStyle)
                        // A downscaled JPEG as base64: around 20-40 KB, so a whole
                        // notebook of images still fits in the JSON.
                        put("noteImage", bm.noteImage)
                    }
                )
            }
            put("bookmarks", bookmarksArr)

            // Reading positions. Without these a restored backup brings back the
            // rules and highlights but every book still opens at page one.
            val progressArr = JSONArray()
            books.forEach { book ->
                val started = book.progressPercent > 0f ||
                    book.currentChapterIndex > 0 ||
                    book.currentSentenceIndex > 0 ||
                    book.isFinished
                if (!started) return@forEach
                progressArr.put(
                    JSONObject().apply {
                        put("title", book.title)
                        put("fileKey", book.fileKey)
                        if(includeReaderOptions){
                            put("bookAuthor",book.author)
                            put("bookFileSize",book.fileSizeBytes)
                        }
                        put("chapterIndex", book.currentChapterIndex)
                        put("sentenceIndex", book.currentSentenceIndex)
                        put("scrollOffset", book.scrollOffset)
                        // Paged mode keeps its place in its own field, so a backup taken
                        // there has to carry it or the restore lands on the right chapter
                        // and the wrong page.
                        put("pagedRatio", book.pagedRatio.toDouble())
                        put("progressPercent", book.progressPercent.toDouble())
                        put("lastOpenedAt", book.lastOpenedAt)
                        put("isFinished", book.isFinished)
                    }
                )
            }
            put("readingProgress", progressArr)

            val audioProgressArr = JSONArray()
            database.audiobookDao().getAllAudiobooksOnce().forEach { audio ->
                if (audio.lastPositionMs <= 0L) return@forEach
                audioProgressArr.put(
                    JSONObject().apply {
                        put("title", audio.title)
                        put("fileUri", audio.fileUri)
                        put("sourceEpubKey", audio.sourceEpubKey ?: JSONObject.NULL)
                        put("positionMs", audio.lastPositionMs)
                        put("durationMs", audio.durationMs)
                        put("lastPlayedAt", audio.lastPlayedAt)
                    }
                )
            }
            put("audiobookProgress", audioProgressArr)
        }
        if (includeReaderOptions) {
            root.put("readerOptions", preferencesRepository.exportReaderOptions(books))
            val details=JSONArray()
            database.readerBookProfileDao().all().forEach { profile ->
                val book=booksById[profile.bookId] ?: return@forEach
                details.put(JSONObject().put("book",com.example.data.prefs.ReaderOptionsBackup.identity(book))
                    .put("favorite",profile.favorite).put("rating",profile.rating)
                    .put("category",profile.category).put("series",profile.series).put("tags",profile.tags)
                    .put("readingMillis",profile.readingMillis))
            }
            root.put("readerBookDetails",details)
        }
        root.toString(2)
    }

    suspend fun importFromJsonString(rawJson: String, restoreReaderOptions: Boolean = false,strictBookIdentity:Boolean=false): ImportBackupSummary = withContext(Dispatchers.IO) {
        val root = JSONObject(rawJson)
        val books = database.bookDao().getAllBooksOnce()
        val booksByFileKey = books.associateBy { it.fileKey }
        val booksByTitleLower = books.groupBy { it.title.trim().lowercase() }
        // A file key can differ between installs even on the same device (a folder
        // picker hands back a different tree URI). The file name usually survives,
        // so it is the last fallback before a book rule is dropped.
        val booksByFileName = books.groupBy { it.fileKey.substringAfterLast('/').lowercase() }

        fun resolveBookId(fileKey: String?, title: String?): Long? {
            if (!fileKey.isNullOrBlank()) {
                booksByFileKey[fileKey]?.let { return it.id }
            }
            if (!title.isNullOrBlank()) {
                booksByTitleLower[title.trim().lowercase()]?.firstOrNull()?.let { return it.id }
            }
            if (!fileKey.isNullOrBlank()) {
                booksByFileName[fileKey.substringAfterLast('/').lowercase()]
                    ?.firstOrNull()
                    ?.let { return it.id }
            }
            return null
        }

        val paragraphBookResolver = com.example.data.prefs.ReaderOptionsBackup.BookResolver(books)
        // The new reader restore uses strict identity, not the old Settings import's
        // first matching title. Legacy backups can still restore their exact file.
        // A moved legacy book needs a unique agreement of both title and filename.
        fun resolveReaderBook(obj:JSONObject,key:String?,title:String?):Long? {
            val identity=JSONObject().put("fileKey",key.orEmpty()).put("title",title.orEmpty())
                .put("author",obj.optString("bookAuthor")).put("size",obj.optLong("bookFileSize"))
            paragraphBookResolver.resolve(identity)?.let{return it}
            if(obj.optLong("bookFileSize")>0L || key.isNullOrBlank() || title.isNullOrBlank())return null
            val candidates=booksByTitleLower[title.trim().lowercase()].orEmpty()
                .filter{it.fileKey.substringAfterLast('/').equals(key.substringAfterLast('/'),true)}
            // Never fall back if the original path exists but is a different title/edition.
            if(booksByFileKey.containsKey(key))return null
            return candidates.singleOrNull()?.id
        }
        var addedRules = 0
        var skippedRules = 0
        var skippedBookRules = 0
        val existingRules = database.pronunciationRuleDao().getAllRulesOnce().toMutableList()
        val rulesArr = root.optJSONArray("pronunciationRules") ?: JSONArray()
        for (i in 0 until rulesArr.length()) {
            val obj = rulesArr.optJSONObject(i) ?: continue
            val findText = obj.optString("findText").trim()
            val replaceWith = obj.optString("replaceWith").let{ if(obj.optString("kind")=="TERM"&&obj.optString("termScope")=="RANGE")it else it.trim() }
            // An empty replacement is a real rule: it deletes the matched text before
            // the engine sees it. Only the find side has to be non-empty.
            if (findText.isEmpty()) {
                skippedRules++
                continue
            }
            val scope = runCatching {
                PronunciationScope.valueOf(obj.optString("scope", PronunciationScope.GLOBAL.name))
            }.getOrDefault(PronunciationScope.GLOBAL)
            val bookFileKey = obj.optString("bookFileKey").takeIf { it.isNotBlank() && it != "null" }
            val bookTitle = obj.optString("bookTitle").takeIf { it.isNotBlank() && it != "null" }
            val isParagraph = obj.optString("kind") == "TERM" && obj.optString("termScope") in setOf("PARAGRAPH","RANGE")
            val resolvedBookId = if (scope == PronunciationScope.BOOK) {
                if (isParagraph) paragraphBookResolver.resolve(JSONObject()
                    .put("fileKey", bookFileKey.orEmpty()).put("title",bookTitle.orEmpty())
                    .put("author",obj.optString("bookAuthor")).put("size",obj.optLong("bookFileSize")))
                else if(strictBookIdentity)resolveReaderBook(obj,bookFileKey,bookTitle)
                else resolveBookId(bookFileKey, bookTitle)
            } else {
                null
            }
            if (scope == PronunciationScope.BOOK && resolvedBookId == null) {
                skippedBookRules++
                continue
            }
            val matchCase = obj.optBoolean("matchCase", false)
            val wholeWordOnly = obj.optBoolean("wholeWordOnly", true)
            val isEnabled = obj.optBoolean("isEnabled", true)
            val applyToAudio = obj.optBoolean("applyToAudio", true)
            val applyToReaderText = obj.optBoolean("applyToReaderText", false)
            val kind = obj.optString("kind", "TTS")
            val termScope = obj.optString("termScope", "BOOK")
            val sentenceIndex = obj.optInt("sentenceIndex", 0)
            val startOffset = obj.optInt("startOffset", 0)
            val endOffset = obj.optInt("endOffset", 0)
            val chapterKey = obj.optString("chapterKey", "")
            val occurrenceIndex = obj.optInt("occurrenceIndex", 0)

            if (isParagraph && (scope != PronunciationScope.BOOK || resolvedBookId == null ||
                    chapterKey.isBlank() || occurrenceIndex < 0 || (termScope=="PARAGRAPH" && replaceWith.isBlank()) ||
                    (termScope=="RANGE" && !com.example.epub.ReaderParagraphEdits.validRange(findText,startOffset,endOffset)) ||
                    replaceWith.length > 20_000 || findText.length > 20_000)) {
                skippedRules++
                continue
            }
            val isDup = existingRules.any { existing ->
                if (isParagraph) {
                    existing.kind=="TERM" && existing.termScope in setOf("PARAGRAPH","RANGE") &&
                        existing.bookId==resolvedBookId && existing.chapterKey==chapterKey &&
                        existing.occurrenceIndex==occurrenceIndex &&
                        (termScope=="PARAGRAPH" || existing.termScope=="PARAGRAPH" ||
                            existing.startOffset<endOffset && startOffset<existing.endOffset)
                } else if(kind=="TERM"&&termScope=="WORD") {
                    existing.kind=="TERM"&&existing.termScope=="WORD"&&existing.bookId==resolvedBookId&&
                        existing.chapterKey==chapterKey&&existing.sentenceIndex==sentenceIndex&&
                        existing.startOffset==startOffset&&existing.endOffset==endOffset
                } else
                !(existing.kind=="TERM"&&existing.termScope!="BOOK") &&
                existing.findText == findText &&
                existing.replaceWith == replaceWith &&
                existing.scope == scope &&
                existing.bookId == resolvedBookId &&
                existing.matchCase == matchCase &&
                existing.wholeWordOnly == wholeWordOnly &&
                existing.applyToAudio == applyToAudio &&
                existing.applyToReaderText == applyToReaderText
            }
            if (isDup) {
                skippedRules++
                continue
            }
            val newRule = PronunciationRuleEntity(
                findText = findText,
                replaceWith = replaceWith,
                scope = scope,
                bookId = resolvedBookId,
                matchCase = if (isParagraph) true else matchCase,
                wholeWordOnly = if (isParagraph) false else wholeWordOnly,
                isEnabled = isEnabled,
                applyToAudio = if (isParagraph) false else applyToAudio,
                applyToReaderText = if (isParagraph) true else applyToReaderText,
                kind = kind,
                termScope = termScope,
                sentenceIndex = sentenceIndex,
                startOffset = startOffset,
                endOffset = endOffset,
                chapterKey = chapterKey,
                occurrenceIndex = occurrenceIndex
            )
            val insertedId = database.pronunciationRuleDao().insertRule(newRule)
            existingRules.add(newRule.copy(id = insertedId))
            addedRules++
        }

        var addedBookmarks = 0
        var skippedBookmarks = 0
        val existingBookmarks = database.bookmarkDao().getAllBookmarksOnce().toMutableList()
        val bookmarksArr = root.optJSONArray("bookmarks") ?: JSONArray()
        for (i in 0 until bookmarksArr.length()) {
            val obj = bookmarksArr.optJSONObject(i) ?: continue
            val bookFileKey = obj.optString("bookFileKey").takeIf { it.isNotBlank() && it != "null" }
            val bookTitle = obj.optString("bookTitle").takeIf { it.isNotBlank() && it != "null" }
            val resolvedBookId = if(strictBookIdentity)resolveReaderBook(obj,bookFileKey,bookTitle)else resolveBookId(bookFileKey, bookTitle)
            if (resolvedBookId == null) {
                skippedBookmarks++
                continue
            }
            val chapterIndex = obj.optInt("chapterIndex", 0)
            val sentenceIndex = obj.optInt("sentenceIndex", 0)
            val selectedText = obj.optString("selectedText").trim()
            val note = obj.optString("note", "")
            val colorHex = obj.optString("colorHex", "#FFEB3B")
            val type = obj.optString("type", "HIGHLIGHT")
            val createdAt = obj.optLong("createdAt", System.currentTimeMillis())
            val startOffset = obj.optInt("startOffset", 0)
            val endOffset = obj.optInt("endOffset", 0)
            val highlightAll = obj.optBoolean("highlightAll", false)
            val highlightStyle = com.example.data.prefs.ReaderAnnotationStyle.fromStored(obj.optString("highlightStyle")).name
            val noteImage = obj.optString("noteImage", "")

            val isDup = existingBookmarks.any { existing ->
                existing.bookId == resolvedBookId &&
                    existing.chapterIndex == chapterIndex &&
                    existing.sentenceIndex == sentenceIndex &&
                    existing.type == type &&
                    existing.selectedText.trim() == selectedText &&
                    existing.startOffset == startOffset
            }
            if (isDup) {
                skippedBookmarks++
                continue
            }
            val entity = BookmarkEntity(
                bookId = resolvedBookId,
                chapterIndex = chapterIndex,
                sentenceIndex = sentenceIndex,
                selectedText = selectedText,
                note = note,
                colorHex = colorHex,
                type = type,
                createdAt = createdAt,
                startOffset = startOffset,
                endOffset = endOffset,
                noteImage = noteImage,
                highlightAll = highlightAll,
                highlightStyle = highlightStyle
            )
            val insertedId = database.bookmarkDao().insertBookmark(entity)
            existingBookmarks.add(entity.copy(id = insertedId))
            addedBookmarks++
        }

        if (addedRules > 0 || addedBookmarks > 0) {
            scheduleAutoMirror()
        }

        // Reading positions are restored only when the backup is further along than
        // this device, so importing an older file never rewinds a book. Files written
        // by schema v1 have neither array and simply restore nothing here.
        var restoredReadingPositions = 0
        var skippedReadingPositions=0
        val progressBooks=books.associateBy{it.id}.toMutableMap()
        val progressArr = root.optJSONArray("readingProgress") ?: JSONArray()
        for (i in 0 until progressArr.length()) {
            val obj = progressArr.optJSONObject(i) ?: continue
            val bookId = (if(strictBookIdentity)resolveReaderBook(obj,obj.optString("fileKey"),obj.optString("title"))
                else resolveBookId(obj.optString("fileKey"),obj.optString("title")))
            if(bookId==null){skippedReadingPositions++;continue}
            val local=progressBooks[bookId] ?: continue
            val backupPercent = obj.optDouble("progressPercent", 0.0).toFloat()
            val backupChapter = obj.optInt("chapterIndex", 0)
            if(strictBookIdentity && (!backupPercent.isFinite()||backupPercent !in 0f..1f||backupChapter<0||
                    (local.chapterCount>0&&backupChapter>=local.chapterCount)||
                    obj.optInt("sentenceIndex",0)<0||obj.optInt("scrollOffset",0)<0)){
                skippedReadingPositions++;continue
            }
            val backupRatio = obj.optDouble("pagedRatio", -1.0).toFloat()
            val backupSentence=obj.optInt("sentenceIndex",0)
            val backupOffset=obj.optInt("scrollOffset",0)
            val backupAhead = if(strictBookIdentity)
                com.example.data.prefs.ReaderBackupProgress.isAhead(local,backupChapter,backupSentence,backupOffset,backupRatio)
            else backupPercent > local.progressPercent ||
                (backupPercent >= local.progressPercent && backupChapter > local.currentChapterIndex)
            if (!backupAhead) continue
            database.bookDao().updateReadingProgress(
                bookId = bookId,
                chapterIndex = backupChapter,
                sentenceIndex = backupSentence,
                scrollOffset = backupOffset,
                progressPercent = backupPercent,
                lastOpenedAt = obj.optLong("lastOpenedAt", local.lastOpenedAt)
            )
            // Backups written before this field existed carry no value; -1f leaves the
            // local position alone rather than resetting it.
            if (backupRatio in 0f..1f) {
                database.bookDao().updatePagedRatio(bookId, backupRatio)
            }
            if(strictBookIdentity)progressBooks[bookId]=local.copy(progressPercent=backupPercent,currentChapterIndex=backupChapter,
                currentSentenceIndex=backupSentence,scrollOffset=backupOffset,
                pagedRatio=if(backupRatio in 0f..1f)backupRatio else local.pagedRatio)
            restoredReadingPositions++
        }

        var restoredAudiobookPositions = 0
        val audioProgressArr = root.optJSONArray("audiobookProgress") ?: JSONArray()
        for (i in 0 until audioProgressArr.length()) {
            val obj = audioProgressArr.optJSONObject(i) ?: continue
            val fileUri = obj.optString("fileUri")
            if (fileUri.isBlank()) continue
            val local = database.audiobookDao().getAudiobookByUri(fileUri) ?: continue
            val positionMs = obj.optLong("positionMs", 0L)
            if (strictBookIdentity && (positionMs<0L || local.durationMs>0L && positionMs>local.durationMs))continue
            if (positionMs <= local.lastPositionMs) continue
            database.audiobookDao().updatePlaybackProgress(
                id = local.id,
                positionMs = positionMs,
                playedAt = obj.optLong("lastPlayedAt", local.lastPlayedAt)
            )
            restoredAudiobookPositions++
        }

        var restoredReaderDetails=0
        if (restoreReaderOptions) {
            val details = root.optJSONArray("readerBookDetails") ?: JSONArray()
            val resolved=mutableListOf<Pair<Long,JSONObject>>()
            for (i in 0 until minOf(details.length(),10000)) {
                val entry=details.optJSONObject(i) ?: continue
                val id=entry.optJSONObject("book")?.let(paragraphBookResolver::resolve) ?: continue
                resolved.add(id to entry)
            }
            for ((id,entry) in resolved.groupBy{it.first}.values.mapNotNull{it.singleOrNull()}) {
                database.readerBookProfileDao().restoreProfile(com.example.data.db.ReaderBookProfile(
                    bookId=id,favorite=entry.optBoolean("favorite"),rating=entry.optInt("rating"),
                    category=entry.optString("category"),series=entry.optString("series"),tags=entry.optString("tags"),
                    readingMillis=entry.optLong("readingMillis")),applyOrganization=true)
                restoredReaderDetails++
            }
        }
        ImportBackupSummary(
            addedRules = addedRules,
            skippedRules = skippedRules,
            addedBookmarks = addedBookmarks,
            skippedBookmarks = skippedBookmarks,
            restoredReadingPositions = restoredReadingPositions,
            restoredAudiobookPositions = restoredAudiobookPositions,
            skippedBookRules = skippedBookRules,
            readerOptions = if (restoreReaderOptions) root.optJSONObject("readerOptions")?.let {
                preferencesRepository.restoreReaderOptions(it, books)
            } ?: ReaderOptionsRestoreSummary() else ReaderOptionsRestoreSummary(),
            restoredReaderDetails = restoredReaderDetails,
            skippedReadingPositions = skippedReadingPositions
        )
    }

    suspend fun exportToUriChecked(uri: Uri, includeReaderOptions: Boolean = false): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val jsonBytes = exportToJsonString(includeReaderOptions).toByteArray(StandardCharsets.UTF_8)
            val preflight = StoragePreflight.preflightBackupUri(context, uri, jsonBytes.size.toLong())
            if (preflight is PreflightVerdict.Insufficient) {
                return@withContext Result.failure(LowStorageException(preflight.message))
            }
            if (uri.scheme.equals("file", ignoreCase = true)) {
                val path = uri.path ?: return@withContext Result.failure(IOException("Cannot open backup destination"))
                writeFileAtomically(File(path), jsonBytes)
                return@withContext Result.success(Unit)
            }
            val stream = context.contentResolver.openOutputStream(uri, "wt")
                ?: context.contentResolver.openOutputStream(uri)
                ?: return@withContext Result.failure(IOException("Cannot open backup destination"))
            stream.use { out ->
                out.write(jsonBytes)
                out.flush()
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is LowStorageException) {
                Result.failure(t)
            } else if (StoragePreflight.isOutOfSpaceError(t)) {
                Result.failure(
                    LowStorageException(
                        "Not enough storage to save the backup. Your previous backup file was not modified.",
                        t
                    )
                )
            } else {
                Result.failure(t)
            }
        }
    }

    suspend fun exportToUri(uri: Uri, includeReaderOptions: Boolean = false): Boolean =
        exportToUriChecked(uri, includeReaderOptions).isSuccess

    suspend fun importFromUri(uri: Uri, restoreReaderOptions: Boolean = false, strictBookIdentity: Boolean = false): Result<ImportBackupSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val declaredSize = StoragePreflight.queryDeclaredSize(context, uri)
            if (declaredSize != null && declaredSize > MAX_BACKUP_IMPORT_BYTES) {
                throw IllegalArgumentException("Backup file is too large to import safely (${StoragePreflight.formatNeedMb(declaredSize)}).")
            }
            val json = context.contentResolver.openInputStream(uri)?.use { input ->
                readBoundedUtf8(input, MAX_BACKUP_IMPORT_BYTES)
            } ?: throw IllegalStateException("Cannot read selected backup file")
            importFromJsonString(json, restoreReaderOptions, strictBookIdentity)
        }
    }

    fun scheduleAutoMirror() {
        ioScope.launch {
            mirrorToConfiguredExportFolder()
        }
    }

    suspend fun mirrorToConfiguredExportFolder(): Boolean = withContext(Dispatchers.IO) {
        mirrorMutex.withLock {
            runCatching {
                val jsonBytes = exportToJsonString().toByteArray(StandardCharsets.UTF_8)
                var wroteAny = false

                // 1. Write to saved SAF export folder safely via SafPromoteHelper
                val folders = preferencesRepository.savedExportFolders.first()
                for (folder in folders.take(1)) {
                    runCatching {
                        val tree = DocumentFile.fromTreeUri(context, Uri.parse(folder.uri)) ?: return@runCatching
                        if (!tree.canWrite()) return@runCatching
                        val ops = safOpsForFolder(tree, jsonBytes)
                        val res = SafPromoteHelper.writeAndPromote(
                            displayName = AUTO_MIRROR_FILENAME,
                            ops = ops,
                            expectedBytes = jsonBytes.size.toLong(),
                            allowAlternateName = false
                        )
                        if (res is SafPromoteHelper.Result.Saved) {
                            wroteAny = true
                        }
                    }
                }

                // 2. Mirror into <ExternalStorage>/LexiVoice/Export only when the app
                //    can genuinely write there. All Files Access is no longer
                //    requested, so this direct path is only reachable on API <= 32
                //    where the legacy storage permission still applies.
                val hasDirectWrite =
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        Environment.isExternalStorageManager()) ||
                        (Build.VERSION.SDK_INT < Build.VERSION_CODES.R &&
                            Environment.getExternalStorageDirectory().canWrite())
                if (hasDirectWrite) {
                    runCatching {
                        val exportDir = File(Environment.getExternalStorageDirectory(), "LexiVoice/Export")
                        val preflight = StoragePreflight.preflightBackupFile(exportDir, jsonBytes.size.toLong())
                        if (preflight is PreflightVerdict.Proceeding && (exportDir.exists() || exportDir.mkdirs())) {
                            writeFileAtomically(File(exportDir, AUTO_MIRROR_FILENAME), jsonBytes)
                            wroteAny = true
                        }
                    }
                }

                // 3. Always keep an internal app-private mirror for zero-permission resilience
                runCatching {
                    val internalDir = context.filesDir
                    val preflight = StoragePreflight.preflightBackupFile(internalDir, jsonBytes.size.toLong())
                    if (preflight is PreflightVerdict.Proceeding) {
                        writeFileAtomically(File(internalDir, AUTO_MIRROR_FILENAME), jsonBytes)
                        wroteAny = true
                    }
                }
                wroteAny
            }.getOrDefault(false)
        }
    }

    private fun safOpsForFolder(folderDoc: DocumentFile, jsonBytes: ByteArray): SafPromoteHelper.Ops<Uri> =
        object : SafPromoteHelper.Ops<Uri> {
            override fun findByName(name: String): Uri? =
                folderDoc.findFile(name)?.uri

            override fun createDocument(name: String): Uri? =
                folderDoc.createFile("application/json", name)?.uri

            override fun writeAllBytes(doc: Uri): Long {
                return try {
                    val out = context.contentResolver.openOutputStream(doc, "wt")
                        ?: context.contentResolver.openOutputStream(doc)
                        ?: return -1L
                    out.use { stream ->
                        stream.write(jsonBytes)
                        stream.flush()
                    }
                    jsonBytes.size.toLong()
                } catch (_: Throwable) {
                    -1L
                }
            }

            override fun renameDocument(doc: Uri, newName: String): Uri? =
                runCatching { DocumentsContract.renameDocument(context.contentResolver, doc, newName) }.getOrNull()

            override fun deleteDocument(doc: Uri): Boolean =
                runCatching { DocumentFile.fromSingleUri(context, doc)?.delete() == true }.getOrDefault(false)

            override fun displayNameOf(doc: Uri): String? =
                runCatching { DocumentFile.fromSingleUri(context, doc)?.name }.getOrNull()
        }

    private fun writeFileAtomically(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: target.absoluteFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Cannot create backup directory")
        }
        val token = UUID.randomUUID().toString().replace("-", "").take(8)
        val tempFile = File(parent, ".${target.name}.$token.tmp")
        try {
            FileOutputStream(tempFile).use { out ->
                out.write(bytes)
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (!tempFile.renameTo(target)) {
                if (target.exists()) {
                    val backupFile = File(parent, ".${target.name}.$token.bak")
                    if (!target.renameTo(backupFile)) {
                        throw IOException("Could not replace existing backup file")
                    }
                    if (!tempFile.renameTo(target)) {
                        backupFile.renameTo(target)
                        throw IOException("Could not promote backup file")
                    }
                    runCatching { backupFile.delete() }
                } else {
                    throw IOException("Could not finalize backup file")
                }
            }
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            if (StoragePreflight.isOutOfSpaceError(t)) {
                throw LowStorageException(
                    "Not enough storage to save the backup. Your previous backup file was not modified.",
                    t
                )
            }
            throw t
        }
    }

    private fun readBoundedUtf8(input: java.io.InputStream, maxBytes: Long): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("Backup file exceeds maximum supported size (${StoragePreflight.formatNeedMb(maxBytes)}).")
            }
            out.write(buf, 0, read)
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    companion object {
        const val BACKUP_SCHEMA_VERSION = 2
        const val AUTO_MIRROR_FILENAME = "lexivoice_sync_backup.json"
        const val MAX_BACKUP_IMPORT_BYTES = 64L * 1024L * 1024L
    }
}
