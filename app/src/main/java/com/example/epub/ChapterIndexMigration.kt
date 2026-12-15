package com.example.epub

import android.content.Context
import com.example.data.db.BookEntity
import com.example.data.db.BookmarkEntity
import com.example.data.db.LexiDatabase
import com.example.data.prefs.PreferencesRepository
import com.example.data.repo.AudiobookRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The spine, in order, as the reader saw it the last time this book's chapter numbering changed.
 *
 * One small file per book under `filesDir/chapterIndexSnapshot`. It exists so a *future* change to
 * the chapter list can still translate indices written by this build: without it, the only copy of
 * the old numbering is the reader's stored data, and that is exactly what has to be rewritten.
 */
class ChapterIndexSnapshotStore(private val context: Context) {

    private fun directory(): File = File(context.filesDir, DIRECTORY_NAME).apply { mkdirs() }

    private fun fileFor(bookId: Long): File = File(directory(), "$bookId.json")

    /**
     * The recorded order, or null when this book has no snapshot.
     *
     * [version] is the chapter-numbering version the hrefs were recorded *for*: the migration
     * treats a snapshot at [ChapterIndexMigrator.CURRENT_VERSION] as "this book is already done",
     * which is what makes a re-run after an interrupted migration harmless.
     */
    fun read(bookId: Long): Snapshot? = runCatching {
        val file = fileFor(bookId)
        if (!file.exists()) return null
        val root = JSONObject(file.readText())
        val array = root.optJSONArray("hrefs") ?: return null
        val hrefs = (0 until array.length()).mapNotNull { idx ->
            array.optString(idx).takeIf { it.isNotBlank() }
        }
        Snapshot(version = root.optInt("version", 1), fileKey = root.optString("fileKey"), hrefs = hrefs)
    }.getOrNull()

    fun write(bookId: Long, fileKey: String, hrefs: List<String>, version: Int) {
        runCatching {
            val root = JSONObject().apply {
                put("version", version)
                put("fileKey", fileKey)
                put("hrefs", JSONArray(hrefs))
            }
            val target = fileFor(bookId)
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.writeText(root.toString())
            if (target.exists()) target.delete()
            temp.renameTo(target)
        }
    }

    fun delete(bookId: Long) {
        runCatching { fileFor(bookId).delete() }
    }

    data class Snapshot(val version: Int, val fileKey: String?, val hrefs: List<String>)

    companion object {
        const val DIRECTORY_NAME = "chapterIndexSnapshot"
    }
}

/** What one migration pass did. Logged at start-up; nothing in the UI depends on it yet. */
data class ChapterIndexMigrationReport(
    val booksMigrated: Int = 0,
    val booksSkipped: Int = 0,
    val booksUnreadable: Int = 0,
    val positionsMoved: Int = 0,
    val bookmarksMoved: Int = 0,
    val audiobooksRemapped: Int = 0,
    val audiobooksUnlinked: Int = 0
)

/**
 * Translates every stored chapter index from "one chapter per spine document" to "one chapter per
 * real chapter", once.
 *
 * Merging renumbers the list, and nothing at runtime can tell an old index from a new one: chapter
 * 10 of the old list is inside merged chapter 7, and a bookmark left at 10 would open the wrong
 * page without saying so. So the translation happens at start-up, is recorded per book, and is
 * never repeated.
 *
 * Why this can ship in the same release as the merge: the merged list keeps *every* document, in
 * spine order, so flattening `hrefs` reproduces the old list exactly and `oldIndex -> href ->
 * mergedIndex` is recoverable without a snapshot from an earlier release. The snapshot is still
 * honoured when one exists (an install that shipped the writer first), and is written from now on
 * so the next renumbering has a record.
 */
class ChapterIndexMigrator(
    private val context: Context,
    private val database: LexiDatabase,
    private val preferencesRepository: PreferencesRepository,
    private val audiobookRepository: AudiobookRepository
) {

    private val snapshots = ChapterIndexSnapshotStore(context)

    /** Filled in by the books this pass migrates, for the start-up log line. */
    private var audiobooksRemapped = 0
    private var audiobooksUnlinked = 0

    suspend fun migrateIfNeeded(): ChapterIndexMigrationReport {
        if (preferencesRepository.getChapterIndexVersion() >= CURRENT_VERSION) {
            return ChapterIndexMigrationReport()
        }
        return withContext(Dispatchers.IO) {
            val report = runCatching { migrateAllBooks() }.getOrDefault(ChapterIndexMigrationReport())
            // Record the version only when every book was dealt with. A book whose file is
            // missing or unreadable is NOT done: its stored indices still mean what they meant,
            // and the reader may well restore that file tomorrow. Advancing the flag anyway is
            // what left such a book permanently un-migrated — the next start would return at the
            // guard above and never look at it again.
            //
            // Leaving the flag at 1 is safe to re-run: the per-book snapshot marks the books that
            // did succeed, so they are skipped instead of being translated twice.
            if (report.booksUnreadable == 0) {
                preferencesRepository.setChapterIndexVersion(CURRENT_VERSION)
            }
            report
        }
    }

    private suspend fun migrateAllBooks(): ChapterIndexMigrationReport {
        var report = ChapterIndexMigrationReport()
        val books = database.bookDao().getAllBooksOnce()
        val bookmarksByBook = database.bookmarkDao().getAllBookmarksOnce().groupBy { it.bookId }

        for (book in books) {
            val outcome = runCatching {
                migrateBook(book, bookmarksByBook[book.id].orEmpty())
            }.getOrNull()
            report = when (outcome) {
                null -> report.copy(booksUnreadable = report.booksUnreadable + 1)
                true -> report.copy(booksMigrated = report.booksMigrated + 1)
                false -> report.copy(booksSkipped = report.booksSkipped + 1)
            }
        }
        return report.copy(
            audiobooksRemapped = audiobooksRemapped,
            audiobooksUnlinked = audiobooksUnlinked
        )
    }

    /**
     * True when the book's stored indices were translated, false when there was nothing to do,
     * null when the book could not be read (its data is then left exactly as it was).
     */
    private suspend fun migrateBook(book: BookEntity, bookmarks: List<BookmarkEntity>): Boolean? {
        val recorded = snapshots.read(book.id)
        // A snapshot at the current version means this book was already translated by a run that
        // did not finish the whole library.
        if (recorded?.version == CURRENT_VERSION) return false

        val structure = runCatching {
            EpubParser.parseBookStructure(context, book.fileKey, book.isDirectPath, book.title)
        }.getOrNull() ?: return null
        val chapters = structure.chapters
        if (chapters.isEmpty()) return null

        val flat = chapters.flatMap { it.allHrefs }
        // One summary per document means nothing was merged — no contents, or contents without a
        // chapter in them — so every stored index still means what it meant.
        if (flat.size == chapters.size) return false

        val oldOrder = recorded?.hrefs?.takeIf { it == flat } ?: flat
        val newIndexForHref = HashMap<String, Int>(flat.size * 2)
        chapters.forEach { chapter ->
            chapter.allHrefs.forEach { href -> newIndexForHref.putIfAbsent(href, chapter.index) }
        }
        val bookContext = BookContext(book, chapters, oldOrder, newIndexForHref)

        database.bookDao().updateChapterCount(book.id, chapters.size)
        migrateReadingPosition(bookContext)
        migrateBookmarks(bookContext, bookmarks)
        // Claim the book before the sync maps: a re-run must not translate this book twice, and
        // the reading position is the part that cannot be recovered if it is.
        snapshots.write(book.id, book.fileKey, flat, CURRENT_VERSION)
        // A saved cast script is keyed by chapter index and holds one assignment per sentence.
        // Both numbers just moved, so the script is cheaper to rebuild than to translate.
        database.characterVoiceDao().clearScriptsForBook(book.id)
        migrateSyncMaps(bookContext)
        return true
    }

    private suspend fun migrateReadingPosition(bookContext: BookContext) {
        val book = bookContext.book
        val oldChapterIndex = book.currentChapterIndex
        val oldHref = bookContext.oldOrder.getOrNull(oldChapterIndex) ?: return
        val newChapterIndex = bookContext.newIndexForHref[oldHref] ?: return
        val chapter = bookContext.chapters.getOrNull(newChapterIndex) ?: return
        val ordinal = chapter.allHrefs.indexOf(oldHref).coerceAtLeast(0)
        val sentenceIndex = if (newChapterIndex == oldChapterIndex && ordinal == 0) {
            book.currentSentenceIndex
        } else {
            remapSentence(bookContext, chapter, ordinal, book.currentSentenceIndex, text = null)
        }
        if (newChapterIndex == oldChapterIndex && sentenceIndex == book.currentSentenceIndex) return

        database.bookDao().migrateChapterPosition(
            bookId = book.id,
            chapterIndex = newChapterIndex,
            sentenceIndex = sentenceIndex,
            // A chapter that now starts in a different document has a different page zero, so a
            // pixel offset into the old page points at nothing.
            scrollOffset = if (newChapterIndex == oldChapterIndex) book.scrollOffset else 0,
            pagedRatio = if (newChapterIndex == oldChapterIndex) book.pagedRatio else -1f
        )
    }

    private suspend fun migrateBookmarks(bookContext: BookContext, bookmarks: List<BookmarkEntity>) {
        for (bookmark in bookmarks) {
            val oldHref = bookContext.oldOrder.getOrNull(bookmark.chapterIndex) ?: continue
            val newChapterIndex = bookContext.newIndexForHref[oldHref] ?: continue
            val chapter = bookContext.chapters.getOrNull(newChapterIndex) ?: continue
            val ordinal = chapter.allHrefs.indexOf(oldHref).coerceAtLeast(0)
            // The selected text is what makes this exact: it survives the renumbering even when
            // the sentence it sat on moved, and a highlight with no text (a bare bookmark) falls
            // back to the fragment's offset.
            val sentenceIndex = remapSentence(
                bookContext = bookContext,
                chapter = chapter,
                ordinal = ordinal,
                oldSentenceIndex = bookmark.sentenceIndex,
                text = bookmark.selectedText
            )
            if (newChapterIndex == bookmark.chapterIndex && sentenceIndex == bookmark.sentenceIndex) continue
            database.bookmarkDao().migrateBookmarkPosition(bookmark.id, newChapterIndex, sentenceIndex)
        }
    }

    private suspend fun migrateSyncMaps(bookContext: BookContext) {
        val book = bookContext.book
        val outcome = audiobookRepository.remapSyncMapsForBook(
            bookFileKey = book.fileKey,
            remapChapter = { oldChapterIndex ->
                bookContext.oldOrder.getOrNull(oldChapterIndex)?.let { bookContext.newIndexForHref[it] }
            },
            remapSentence = { oldChapterIndex, oldSentenceIndex, text ->
                val oldHref = bookContext.oldOrder.getOrNull(oldChapterIndex)
                val chapter = oldHref
                    ?.let { bookContext.newIndexForHref[it] }
                    ?.let { bookContext.chapters.getOrNull(it) }
                if (oldHref == null || chapter == null) {
                    oldSentenceIndex
                } else {
                    val ordinal = chapter.allHrefs.indexOf(oldHref).coerceAtLeast(0)
                    remapSentence(bookContext, chapter, ordinal, oldSentenceIndex, text)
                }
            }
        )
        audiobooksRemapped += outcome.remapped
        audiobooksUnlinked += outcome.unlinked
    }

    /**
     * Where sentence [oldSentenceIndex] of the document at [ordinal] now sits in its chapter.
     *
     * Matched by text when the caller has it: merging drops the chapter heading that converters
     * repeat at the top of every fragment, which shifts every sentence after it by one, so
     * counting alone lands one sentence early. Without text the fragment's own start is used as
     * the offset, and the result is clamped into the merged chapter.
     */
    private suspend fun remapSentence(
        bookContext: BookContext,
        chapter: EpubChapterSummary,
        ordinal: Int,
        oldSentenceIndex: Int,
        text: String?
    ): Int {
        val payload = payloadFor(bookContext, chapter.index)
        val total = payload?.sentences?.size ?: 0
        val fallback = (sentencesBefore(bookContext, chapter, ordinal) + oldSentenceIndex.coerceAtLeast(0))
            .coerceIn(0, (total - 1).coerceAtLeast(0))
        if (payload == null || text.isNullOrBlank()) return fallback

        val sentences = payload.sentences
        sentences.getOrNull(fallback)?.let { if (it.text == text) return fallback }
        val exact = sentences.indexOfFirst { it.text == text }
        if (exact >= 0) return exact
        // A highlight stores the selection, which can be a prefix of its sentence.
        val prefix = sentences.indexOfFirst { it.text.startsWith(text) }
        if (prefix >= 0) return prefix
        return fallback
    }

    private suspend fun payloadFor(
        bookContext: BookContext,
        chapterIndex: Int
    ): EpubParser.WebChapterPayload? {
        bookContext.payloads[chapterIndex]?.let { return it.payload }
        val chapter = bookContext.chapters.getOrNull(chapterIndex)
        val payload = chapter?.let {
            runCatching {
                EpubParser.loadChapterForWebView(
                    context = context,
                    fileKey = bookContext.book.fileKey,
                    isDirectPath = bookContext.book.isDirectPath,
                    chapterIndex = it.index,
                    chapterHref = it.href,
                    chapterTitle = it.title,
                    continuationHrefs = it.continuationHrefs
                )
            }.getOrNull()
        }
        bookContext.payloads[chapterIndex] = PayloadSlot(payload)
        return payload
    }

    /** Sentences in the merged chapter before the document at [ordinal] begins. */
    private suspend fun sentencesBefore(
        bookContext: BookContext,
        chapter: EpubChapterSummary,
        ordinal: Int
    ): Int {
        if (ordinal <= 0) return 0
        val key = chapter.index to ordinal
        bookContext.prefixCounts[key]?.let { return it }
        val prefix = runCatching {
            EpubParser.loadChapterForWebView(
                context = context,
                fileKey = bookContext.book.fileKey,
                isDirectPath = bookContext.book.isDirectPath,
                chapterIndex = chapter.index,
                chapterHref = chapter.href,
                chapterTitle = chapter.title,
                continuationHrefs = chapter.allHrefs.drop(1).take(ordinal - 1)
            )
        }.getOrNull()
        val count = prefix?.sentences?.size ?: 0
        bookContext.prefixCounts[key] = count
        return count
    }

    /** One book's parse, kept for the length of its migration so nothing is loaded twice. */
    private class BookContext(
        val book: BookEntity,
        val chapters: List<EpubChapterSummary>,
        /** Document per old chapter index: the old list, exactly. */
        val oldOrder: List<String>,
        val newIndexForHref: Map<String, Int>
    ) {
        val payloads = HashMap<Int, PayloadSlot>()
        val prefixCounts = HashMap<Pair<Int, Int>, Int>()
    }

    /** Distinguishes "not loaded yet" from "loaded and empty". */
    private class PayloadSlot(val payload: EpubParser.WebChapterPayload?)

    companion object {
        /** 1 = one chapter per spine document; 2 = one chapter per real chapter. */
        const val CURRENT_VERSION = 2
    }
}
