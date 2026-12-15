package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audiobook.AudiobookChapterMeta
import com.example.audiobook.BookSyncMap
import com.example.audiobook.M4bPlayerStateHolder
import com.example.audiobook.Mp3ChapterFileMeta
import com.example.audiobook.SyncAlignmentSegment
import com.example.audiobook.SyncAlignmentSerializer
import com.example.audiobook.SyncMapChapterEntry
import com.example.audiobook.SyncMapSentenceEntry
import com.example.data.db.AudiobookEntity
import com.example.data.db.BookEntity
import com.example.data.db.LexiDatabase
import com.example.data.db.LibrarySortOption
import com.example.epub.EpubParser
import com.example.epub.continuationHrefs
import com.example.export.ChapterTiming
import com.example.export.M4aMetadataConfig
import com.example.export.Mp3AudioEncoder
import com.example.export.Mp4ChapterAndMetadataWriter
import com.example.overlay.FloatingOverlayController
import com.example.overlay.UnifiedOverlaySource
import com.example.tts.TtsSourceType
import com.example.tts.TtsStateHolder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
class LexiVoiceCoreTest {

    @Test
    fun `epub parser extracts metadata chapters webview spans and css`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val epubFile = File(context.cacheDir, "sample_test.epub")
        createSampleEpub(epubFile)

        val meta = EpubParser.extractMetadataForIndexing(
            context = context,
            fileKey = epubFile.absolutePath,
            isDirectPath = true,
            fallbackFileName = epubFile.name
        )
        assertEquals("The Time Machine", meta.title)
        assertEquals("H. G. Wells", meta.author)
        assertEquals(2, meta.chapterCount)

        val structure = EpubParser.parseBookStructure(
            context = context,
            fileKey = epubFile.absolutePath,
            isDirectPath = true,
            fallbackTitle = "Fallback"
        )
        assertEquals(2, structure.chapters.size)
        assertEquals("Chapter I: Introduction", structure.chapters[0].title)
        assertEquals("Chapter II: The Machine", structure.chapters[1].title)

        val webPayload = EpubParser.loadChapterForWebView(
            context = context,
            fileKey = epubFile.absolutePath,
            isDirectPath = true,
            chapterIndex = 0,
            chapterHref = structure.chapters[0].href,
            chapterTitle = structure.chapters[0].title
        )
        assertTrue(webPayload.paragraphs.size >= 2)
        assertTrue(webPayload.sentences.size >= 3)
        assertTrue(webPayload.htmlWithSentenceSpans.contains("lexi-s"))
        assertTrue(webPayload.htmlWithSentenceSpans.contains("data-idx=\"0\""))
        assertTrue(webPayload.htmlWithSentenceSpans.contains("styles.css"))
        assertTrue(webPayload.htmlWithSentenceSpans.contains("lexiHighlightSentence"))
        epubFile.delete()
    }

    @Test
    fun `sync alignment binary search resolves active sentence and json roundtrips`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val syncFile = File(context.cacheDir, "sync_test.json")
        val segments = listOf(
            SyncAlignmentSegment(0, 0, "First sentence.", 0L, 2100L),
            SyncAlignmentSegment(0, 1, "Second sentence.", 2100L, 4800L),
            SyncAlignmentSegment(1, 0, "Chapter two begins.", 4800L, 7500L)
        )
        SyncAlignmentSerializer.saveSegments(syncFile, segments)
        val decoded = SyncAlignmentSerializer.loadSegments(syncFile)
        assertEquals(3, decoded.size)

        val hit1 = SyncAlignmentSerializer.findSegmentAtPosition(decoded, 2500L)
        assertNotNull(hit1)
        assertEquals(0, hit1?.chapterIndex)
        assertEquals(1, hit1?.sentenceIndex)

        val hit2 = SyncAlignmentSerializer.findSegmentAtPosition(decoded, 6200L)
        assertEquals(1, hit2?.chapterIndex)
        assertEquals(0, hit2?.sentenceIndex)

        val chaptersJson = SyncAlignmentSerializer.encodeChapters(
            listOf(AudiobookChapterMeta(0, "Ch 1", 0L, 4800L))
        )
        val decodedCh = SyncAlignmentSerializer.decodeChapters(chaptersJson)
        assertEquals(1, decodedCh.size)
        assertEquals("Ch 1", decodedCh[0].title)

        // Test loading BookSyncMap JSON file into flat segments
        val bsm = com.example.audiobook.BookSyncMap(
            bookTitle = "Sync Book",
            author = "Author",
            chapters = listOf(
                com.example.audiobook.SyncMapChapterEntry(
                    chapterIndex = 0,
                    title = "Ch 1",
                    fileName = "001.mp3",
                    fileUri = "/export/001.mp3",
                    durationMs = 5000L,
                    sentences = listOf(
                        com.example.audiobook.SyncMapSentenceEntry(0, "BSM sent 1", 0L, 2000L),
                        com.example.audiobook.SyncMapSentenceEntry(1, "BSM sent 2", 2000L, 5000L)
                    )
                )
            )
        )
        val bsmFile = File(context.cacheDir, "bsm_sync.json")
        bsmFile.writeText(SyncAlignmentSerializer.encodeBookSyncMap(bsm))
        val bsmLoaded = SyncAlignmentSerializer.loadSegments(bsmFile)
        assertEquals(2, bsmLoaded.size)
        assertEquals("BSM sent 1", bsmLoaded[0].text)
        assertEquals("BSM sent 2", bsmLoaded[1].text)
        bsmFile.delete()
        syncFile.delete()
    }

    @Test
    fun `mp3 audio encoder merges wav chunks into valid mp3 with id3`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val wav1 = File(context.cacheDir, "chunk1.wav")
        val wav2 = File(context.cacheDir, "chunk2.wav")
        val outMp3 = File(context.cacheDir, "merged_chapter.mp3")

        writeTestWav(wav1, sampleRate = 22050, durationMs = 200)
        writeTestWav(wav2, sampleRate = 22050, durationMs = 200)

        val ok = Mp3AudioEncoder.mergeWavChunksToMp3(
            wavFiles = listOf(wav1, wav2),
            outputMp3 = outMp3,
            title = "Chapter 1",
            artist = "Test Author",
            album = "Test Book",
            trackNumber = 1,
            bitrateKbps = 96
        )

        assertTrue(ok)
        assertTrue(outMp3.exists() && outMp3.length() > 500L)
        val header = outMp3.readBytes().take(3).map { it.toInt() and 0xFF }
        val hasId3 = header == listOf('I'.code, 'D'.code, '3'.code)
        val hasSync = header[0] == 0xFF && (header[1] and 0xE0) == 0xE0
        assertTrue(hasId3 || hasSync)

        wav1.delete()
        wav2.delete()
        outMp3.delete()
    }

    @Test
    fun `mp4 chapter writer injects m4b brand chpl covr and ilst metadata cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rawMp4 = File(context.cacheDir, "raw_test.m4b")
        val taggedMp4 = File(context.cacheDir, "tagged_test.m4b")

        val ftyp = wrapAtom("ftyp", "M4A ".toByteArray() + ByteArray(4) + "M4A mp42isom".toByteArray())
        val mdat = wrapAtom("mdat", ByteArray(64))
        val stcoPayload = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply {
                writeInt(0)
                writeInt(1)
                writeInt(ftyp.size + 8)
            }
        }.toByteArray()
        val stco = wrapAtom("stco", stcoPayload)
        val stbl = wrapAtom("stbl", stco)
        val minf = wrapAtom("minf", stbl)
        val mdia = wrapAtom("mdia", minf)
        val trak = wrapAtom("trak", mdia)
        val moov = wrapAtom("moov", trak)

        FileOutputStream(rawMp4).use {
            it.write(ftyp)
            it.write(mdat)
            it.write(moov)
        }

        Mp4ChapterAndMetadataWriter.injectChaptersAndMetadata(
            inputFile = rawMp4,
            outputFile = taggedMp4,
            chapters = listOf(
                ChapterTiming("001 - Opening", 0L, 12000L),
                ChapterTiming("002 - Finale", 12000L, 25000L)
            ),
            metadata = M4aMetadataConfig(
                enabled = true,
                title = "My M4B Audiobook",
                author = "Author Name",
                album = "Book Series",
                narrator = "LexiVoice",
                year = "2026",
                genre = "Audiobook"
            ),
            coverBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()),
            useM4bBrand = true
        )

        val resultText = String(taggedMp4.readBytes(), StandardCharsets.ISO_8859_1)
        assertTrue(resultText.contains("M4B "))
        assertTrue(resultText.contains("chpl"))
        assertTrue(resultText.contains("covr"))
        assertTrue(resultText.contains("001 - Opening"))
        assertTrue(resultText.contains("002 - Finale"))
        assertTrue(resultText.contains("My M4B Audiobook"))
        assertTrue(resultText.contains("Author Name"))

        rawMp4.delete()
        taggedMp4.delete()
    }

    @Test
    fun `room database indexes books and m4b audiobooks efficiently`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val bookDao = db.bookDao()
        val audiobookDao = db.audiobookDao()

        bookDao.upsertPreservingProgress(
            listOf(
                BookEntity(
                    fileKey = "/books/dune.epub",
                    folderKey = "/books",
                    isDirectPath = true,
                    title = "Dune",
                    author = "Frank Herbert",
                    chapterCount = 48,
                    addedAt = 100L
                ),
                BookEntity(
                    fileKey = "/books/foundation.epub",
                    folderKey = "/books",
                    isDirectPath = true,
                    title = "Foundation",
                    author = "Isaac Asimov",
                    chapterCount = 22,
                    addedAt = 200L
                )
            )
        )

        val searchResults = bookDao.observeLibraryBooks("Herbert", null, LibrarySortOption.TITLE).first()
        assertEquals(1, searchResults.size)
        assertEquals("Dune", searchResults.first().title)

        val sortedByAuthor = bookDao.observeLibraryBooks("", null, LibrarySortOption.AUTHOR).first()
        assertEquals("Dune", sortedByAuthor[0].title)
        assertEquals("Foundation", sortedByAuthor[1].title)

        val m4bId = audiobookDao.upsertAudiobook(
            AudiobookEntity(
                fileUri = "/books/Dune.m4b",
                isDirectPath = true,
                title = "Dune",
                author = "Frank Herbert",
                durationMs = 120_000L,
                chapterCount = 48,
                sourceEpubKey = "/books/dune.epub",
                syncJsonPath = "/files/sync/dune.json"
            )
        )
        assertTrue(m4bId > 0L)
        audiobookDao.updatePlaybackProgress(m4bId, 45_000L, 999L)
        val loaded = audiobookDao.getAudiobookById(m4bId)
        assertEquals(45_000L, loaded?.lastPositionMs)

        val folderFiles = listOf(
            Mp3ChapterFileMeta(0, "Chapter 1", "001 - Chapter 1.mp3", "/export/Book/001 - Chapter 1.mp3", 0L, 5000L, 5000L, true),
            Mp3ChapterFileMeta(2, "Chapter 3", "003 - Chapter 3.mp3", "/export/Book/003 - Chapter 3.mp3", 5000L, 12000L, 7000L, true)
        )
        val folderId = audiobookDao.upsertAudiobook(
            AudiobookEntity(
                fileUri = "folder:///export/Book",
                isDirectPath = true,
                title = "Dune MP3 Folder",
                author = "Frank Herbert",
                durationMs = 12_000L,
                chapterCount = 2,
                chaptersJson = SyncAlignmentSerializer.encodeChapters(
                    listOf(
                        AudiobookChapterMeta(0, "Chapter 1", 0L, 5000L),
                        AudiobookChapterMeta(1, "Chapter 3", 5000L, 12_000L)
                    )
                ),
                isFolderAudiobook = true,
                folderUri = "/export/Book",
                chapterFilesJson = SyncAlignmentSerializer.encodeChapterFiles(folderFiles)
            )
        )
        val loadedFolder = audiobookDao.getAudiobookById(folderId)
        assertNotNull(loadedFolder)
        assertTrue(loadedFolder!!.isFolderAudiobook)
        assertEquals(2, SyncAlignmentSerializer.decodeChapterFiles(loadedFolder.chapterFilesJson).size)

        db.close()
    }

    @Test
    fun `book sync map merges incremental chapters flattens timeline and remaps for m4b`() {
        val ch1 = SyncMapChapterEntry(
            chapterIndex = 0,
            title = "Chapter 1",
            fileName = "001 - Chapter 1.mp3",
            fileUri = "/books/Dune/001 - Chapter 1.mp3",
            durationMs = 4000L,
            isDirectPath = true,
            sentences = listOf(
                SyncMapSentenceEntry(0, "Ch1 S1", 0L, 1800L),
                SyncMapSentenceEntry(1, "Ch1 S2", 1800L, 4000L)
            )
        )
        val ch3 = SyncMapChapterEntry(
            chapterIndex = 2,
            title = "Chapter 3",
            fileName = "003 - Chapter 3.mp3",
            fileUri = "/books/Dune/003 - Chapter 3.mp3",
            durationMs = 6000L,
            isDirectPath = true,
            sentences = listOf(
                SyncMapSentenceEntry(0, "Ch3 S1", 0L, 3000L),
                SyncMapSentenceEntry(1, "Ch3 S2", 3000L, 6000L)
            )
        )

        val step1 = SyncAlignmentSerializer.mergeChapterIntoSyncMap(
            existing = null,
            newChapter = ch1,
            bookTitle = "Dune",
            author = "Frank Herbert",
            narrator = "LexiVoice",
            year = "2026",
            genre = "Audiobook",
            coverPath = null,
            sourceEpubKey = "/books/dune.epub",
            sourceEpubIsDirect = true
        )
        val step2 = SyncAlignmentSerializer.mergeChapterIntoSyncMap(
            existing = step1,
            newChapter = ch3,
            bookTitle = "Dune",
            author = "Frank Herbert",
            narrator = "LexiVoice",
            year = "2026",
            genre = "Audiobook",
            coverPath = null,
            sourceEpubKey = "/books/dune.epub",
            sourceEpubIsDirect = true
        )

        val encoded = SyncAlignmentSerializer.encodeBookSyncMap(step2)
        val decoded = SyncAlignmentSerializer.decodeBookSyncMap(encoded)
        assertNotNull(decoded)
        assertEquals(2, decoded!!.chapters.size)

        val timeline = SyncAlignmentSerializer.flattenToTimeline(decoded)
        assertEquals(10_000L, timeline.totalDurationMs)
        assertEquals(2, timeline.chapters.size)
        assertEquals(0, timeline.chapters[0].index)
        assertEquals(1, timeline.chapters[1].index)
        assertEquals(4, timeline.segments.size)
        assertEquals(2, timeline.segments[2].chapterIndex)
        assertEquals(4000L, timeline.segments[2].startMs)

        val remapped = SyncAlignmentSerializer.remapSyncSegmentsForM4b(
            compiledChapters = listOf(2 to 0L, 0 to 6000L),
            syncMap = decoded
        )
        assertEquals(4, remapped.size)
        assertEquals(2, remapped[0].chapterIndex)
        assertEquals(0L, remapped[0].startMs)
        assertEquals(0, remapped[2].chapterIndex)
        assertEquals(6000L, remapped[2].startMs)
    }

    @Test
    fun `floating overlay controller tracks active source and builds deep link intent`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        TtsStateHolder.updateState {
            it.copy(
                isActive = false,
                isPlaying = false,
                sourceType = TtsSourceType.NONE,
                bookId = -1L,
                currentSentenceText = ""
            )
        }
        M4bPlayerStateHolder.updateState {
            it.copy(
                isActive = true,
                isPlaying = true,
                audiobookId = 42L,
                title = "Dune M4B",
                hasSyncedEpub = true,
                activeSyncChapterIndex = 3,
                activeSyncSentenceIndex = 7,
                activeSyncText = "Fear is the mind-killer."
            )
        }
        FloatingOverlayController.markActiveSource(UnifiedOverlaySource.AUDIOBOOK)
        kotlinx.coroutines.delay(100)

        val snapshot = FloatingOverlayController.state.value
        assertEquals(UnifiedOverlaySource.AUDIOBOOK, snapshot.activeSource)
        assertTrue(snapshot.isPlaying)
        assertEquals("Fear is the mind-killer.", snapshot.displayText)
        assertEquals(42L, snapshot.audiobookId)
        assertEquals(3, snapshot.chapterIndex)
        assertEquals(7, snapshot.sentenceIndex)

        val intent = FloatingOverlayController.buildDeepLinkIntent(context, snapshot)
        assertEquals(UnifiedOverlaySource.AUDIOBOOK.name, intent.getStringExtra(FloatingOverlayController.EXTRA_OVERLAY_SOURCE))
        assertEquals(42L, intent.getLongExtra(FloatingOverlayController.EXTRA_AUDIOBOOK_ID, -1L))
        assertEquals(3, intent.getIntExtra(FloatingOverlayController.EXTRA_CHAPTER_INDEX, -1))
        assertEquals(7, intent.getIntExtra(FloatingOverlayController.EXTRA_SENTENCE_INDEX, -1))

        M4bPlayerStateHolder.updateState { com.example.audiobook.M4bPlaybackState() }
    }

    @Test
    fun `pronunciation processor applies book rules before global rules cleanly`() {
        val rules = listOf(
            com.example.data.db.PronunciationRuleEntity(
                id = 1L,
                findText = "qi",
                replaceWith = "chee",
                scope = com.example.data.db.PronunciationScope.GLOBAL,
                bookId = null,
                matchCase = false,
                wholeWordOnly = true,
                isEnabled = true
            ),
            com.example.data.db.PronunciationRuleEntity(
                id = 2L,
                findText = "martial arts",
                replaceWith = "maartial arts",
                scope = com.example.data.db.PronunciationScope.GLOBAL,
                bookId = null,
                matchCase = false,
                wholeWordOnly = true,
                isEnabled = true
            ),
            com.example.data.db.PronunciationRuleEntity(
                id = 3L,
                findText = "qi",
                replaceWith = "internal energy",
                scope = com.example.data.db.PronunciationScope.BOOK,
                bookId = 7L,
                matchCase = false,
                wholeWordOnly = true,
                isEnabled = true
            ),
            com.example.data.db.PronunciationRuleEntity(
                id = 4L,
                findText = "hero",
                replaceWith = "champion",
                scope = com.example.data.db.PronunciationScope.GLOBAL,
                bookId = null,
                matchCase = true,
                wholeWordOnly = true,
                isEnabled = true
            ),
            com.example.data.db.PronunciationRuleEntity(
                id = 5L,
                findText = "disabled",
                replaceWith = "SHOULD_NOT_APPLY",
                scope = com.example.data.db.PronunciationScope.GLOBAL,
                bookId = null,
                matchCase = false,
                wholeWordOnly = true,
                isEnabled = false
            )
        )

        val input = "True martial arts channels qi quickly while quiet hero Hero stays disabled."
        val spoken = com.example.tts.PronunciationProcessor.applyRules(
            rawText = input,
            rules = rules,
            bookId = 7L
        )
        assertTrue(spoken.contains("maartial arts"))
        assertTrue(spoken.contains("internal energy"))
        assertTrue(spoken.contains("quiet"))
        assertTrue(spoken.contains("champion Hero"))
        assertTrue(spoken.contains("disabled."))
        assertTrue(!spoken.contains("SHOULD_NOT_APPLY"))
    }

    @Test
    fun `room v4 stores pronunciation rules and orders book rules before global`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dao = db.pronunciationRuleDao()

        dao.insertRule(
            com.example.data.db.PronunciationRuleEntity(
                findText = "Dao",
                replaceWith = "Dow",
                scope = com.example.data.db.PronunciationScope.GLOBAL,
                bookId = null
            )
        )
        dao.insertRule(
            com.example.data.db.PronunciationRuleEntity(
                findText = "Dao",
                replaceWith = "Way",
                scope = com.example.data.db.PronunciationScope.BOOK,
                bookId = 15L
            )
        )
        dao.insertRule(
            com.example.data.db.PronunciationRuleEntity(
                findText = "OtherBookTerm",
                replaceWith = "IgnoreMe",
                scope = com.example.data.db.PronunciationScope.BOOK,
                bookId = 99L
            )
        )

        val rulesForBook15 = dao.getEnabledRulesForPlayback(15L)
        assertEquals(2, rulesForBook15.size)
        assertEquals(com.example.data.db.PronunciationScope.BOOK, rulesForBook15[0].scope)
        assertEquals("Way", rulesForBook15[0].replaceWith)
        assertEquals(com.example.data.db.PronunciationScope.GLOBAL, rulesForBook15[1].scope)

        val globalOnly = dao.getEnabledRulesForPlayback(-1L)
        assertEquals(1, globalOnly.size)
        assertEquals("Dow", globalOnly[0].replaceWith)

        db.close()
    }

    @Test
    fun `floating overlay style helper resolves custom contrast and master switch`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lightCustom = com.example.data.prefs.FloatingOverlaySettings(
            masterEnabled = true,
            appearanceMode = com.example.data.prefs.FloatingAppearanceMode.CUSTOM,
            backgroundColorArgb = 0xFFFDF6E3.toInt(),
            borderColorArgb = 0xFF00BFA5.toInt(),
            borderWidthDp = 2
        )
        val resolvedLight = com.example.overlay.OverlayStyleHelper.resolveColors(lightCustom)
        assertEquals(0xFFFDF6E3.toInt(), resolvedLight.backgroundArgb)
        assertEquals(0xFF00BFA5.toInt(), resolvedLight.borderArgb)
        assertEquals(2, resolvedLight.borderWidthDp)
        assertEquals(0xFF1A1A22.toInt(), resolvedLight.primaryTextArgb)

        FloatingOverlayController.setVisible(context, true)
        FloatingOverlayController.setMasterEnabled(context, false)
        kotlinx.coroutines.delay(50)
        assertEquals(false, FloatingOverlayController.state.value.isVisible)
        FloatingOverlayController.setMasterEnabled(context, true)
    }

    @Test
    fun `audiobook progressive export updates chapter count 2 to 10 preserving id and progress`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dao = db.audiobookDao()

        val initialFiles = (1..2).map { idx ->
            val start = (idx - 1) * 5000L
            Mp3ChapterFileMeta(
                chapterIndex = idx - 1,
                title = "Chapter $idx",
                fileName = "%03d - Chapter %d.mp3".format(idx, idx),
                fileUri = "/export/Dune/%03d - Chapter %d.mp3".format(idx, idx),
                startMs = start,
                endMs = start + 5000L,
                durationMs = 5000L,
                isDirectPath = true
            )
        }
        val initialChapters = initialFiles.mapIndexed { i, cf ->
            AudiobookChapterMeta(i, cf.title, cf.startMs, cf.endMs)
        }

        val initialId = dao.upsertAudiobookPreservingProgress(
            AudiobookEntity(
                fileUri = "folder:///export/Dune",
                isDirectPath = true,
                title = "Dune",
                author = "Frank Herbert",
                durationMs = 10_000L,
                chapterCount = 2,
                chaptersJson = SyncAlignmentSerializer.encodeChapters(initialChapters),
                isFolderAudiobook = true,
                folderUri = "/export/Dune",
                chapterFilesJson = SyncAlignmentSerializer.encodeChapterFiles(initialFiles)
            )
        )
        assertTrue(initialId > 0L)
        dao.updatePlaybackProgress(initialId, 7500L, 123456L)

        val expandedFiles = (1..10).map { idx ->
            val start = (idx - 1) * 5000L
            Mp3ChapterFileMeta(
                chapterIndex = idx - 1,
                title = "Chapter $idx",
                fileName = "%03d - Chapter %d.mp3".format(idx, idx),
                fileUri = "/export/Dune/%03d - Chapter %d.mp3".format(idx, idx),
                startMs = start,
                endMs = start + 5000L,
                durationMs = 5000L,
                isDirectPath = true
            )
        }
        val expandedChapters = expandedFiles.mapIndexed { i, cf ->
            AudiobookChapterMeta(i, cf.title, cf.startMs, cf.endMs)
        }

        val updatedId = dao.upsertAudiobookPreservingProgress(
            AudiobookEntity(
                fileUri = "folder:///export/Dune",
                isDirectPath = true,
                title = "Dune",
                author = "Frank Herbert",
                durationMs = 50_000L,
                chapterCount = 10,
                chaptersJson = SyncAlignmentSerializer.encodeChapters(expandedChapters),
                isFolderAudiobook = true,
                folderUri = "/export/Dune",
                chapterFilesJson = SyncAlignmentSerializer.encodeChapterFiles(expandedFiles)
            )
        )

        assertEquals(initialId, updatedId)
        val observed = dao.observeAudiobookById(initialId).first()
        assertNotNull(observed)
        assertEquals(10, observed!!.chapterCount)
        assertEquals(50_000L, observed.durationMs)
        assertEquals(7500L, observed.lastPositionMs)
        assertEquals(10, SyncAlignmentSerializer.decodeChapters(observed.chaptersJson).size)
        assertEquals(10, SyncAlignmentSerializer.decodeChapterFiles(observed.chapterFilesJson).size)

        db.close()
    }

    @Test
    fun `linked audiobook lookup and bidirectional library progress inheritance works cleanly`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val bookDao = db.bookDao()
        val audiobookDao = db.audiobookDao()

        val epubKey = "/books/mistborn.epub"
        bookDao.upsertPreservingProgress(
            listOf(
                BookEntity(
                    fileKey = epubKey,
                    folderKey = "/books",
                    isDirectPath = true,
                    title = "Mistborn",
                    author = "Brandon Sanderson",
                    chapterCount = 10,
                    addedAt = 100L
                )
            )
        )
        val book = bookDao.getBookByFileKey(epubKey)!!

        val syncFile = File(context.cacheDir, "mistborn_sync.json")
        val segments = listOf(
            SyncAlignmentSegment(0, 0, "Ash fell from the sky.", 0L, 2500L),
            SyncAlignmentSegment(1, 0, "Chapter two begins.", 2500L, 5000L),
            SyncAlignmentSegment(1, 4, "Kelsier smiled.", 5000L, 8000L)
        )
        SyncAlignmentSerializer.saveSegments(syncFile, segments)

        val audiobookId = audiobookDao.upsertAudiobookPreservingProgress(
            AudiobookEntity(
                fileUri = "folder:///export/Mistborn",
                isDirectPath = true,
                title = "Mistborn",
                author = "Brandon Sanderson",
                durationMs = 8000L,
                chapterCount = 2,
                sourceEpubKey = epubKey,
                sourceEpubIsDirect = true,
                syncJsonPath = syncFile.absolutePath,
                isFolderAudiobook = true,
                folderUri = "/export/Mistborn"
            )
        )

        val linkedList = audiobookDao.observeAudiobooksBySourceEpubKey(epubKey).first()
        assertEquals(1, linkedList.size)
        assertEquals(audiobookId, linkedList.first().id)

        val latest = audiobookDao.getLatestAudiobookForEpub(epubKey)
        assertNotNull(latest)
        assertEquals(audiobookId, latest?.id)

        // Simulate Audiobook Player syncing progress back to Library BookEntity
        val syncTs = 500_000L
        val seg = SyncAlignmentSerializer.findSegmentAtPosition(segments, 6000L)!!
        audiobookDao.updatePlaybackProgress(audiobookId, 6000L, syncTs)
        bookDao.updateReadingProgress(
            bookId = book.id,
            chapterIndex = seg.chapterIndex,
            sentenceIndex = seg.sentenceIndex,
            scrollOffset = 0,
            progressPercent = (seg.chapterIndex + 1).toFloat() / 10f,
            lastOpenedAt = syncTs
        )

        val syncedBook = bookDao.getBookById(book.id)!!
        assertEquals(1, syncedBook.currentChapterIndex)
        assertEquals(4, syncedBook.currentSentenceIndex)
        assertEquals(syncTs, syncedBook.lastOpenedAt)
        assertEquals(0.2f, syncedBook.progressPercent, 0.001f)

        syncFile.delete()
        db.close()
    }

    @Test
    fun `reader theme presets migrate legacy names and expose 6 themes`() {
        assertEquals(7, com.example.ui.theme.ReaderThemeMode.entries.size)
        assertEquals(
            com.example.ui.theme.ReaderThemeMode.PAPER_WHITE,
            com.example.ui.theme.ReaderThemeMode.fromStoredName("LIGHT")
        )
        assertEquals(
            com.example.ui.theme.ReaderThemeMode.WARM_SEPIA,
            com.example.ui.theme.ReaderThemeMode.fromStoredName("SEPIA")
        )
        assertEquals(
            com.example.ui.theme.ReaderThemeMode.DARK_SLATE,
            com.example.ui.theme.ReaderThemeMode.fromStoredName("DARK")
        )
        assertTrue(com.example.ui.theme.ReaderThemeMode.DARK_SLATE.isDark)
        assertTrue(com.example.ui.theme.ReaderThemeMode.AMOLED_BLACK.isDark)
        assertTrue(!com.example.ui.theme.ReaderThemeMode.EYE_COMFORT_GREEN.isDark)
    }

    @Test
    fun `preferences repository persists custom css paged mode and typography settings`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.example.data.prefs.PreferencesRepository(context)
        repo.updateReaderSettings {
            it.copy(
                themeMode = com.example.ui.theme.ReaderThemeMode.AMOLED_BLACK,
                fontSizeSp = 24f,
                lineSpacing = 1.8f,
                horizontalMarginDp = 32,
                fontFamily = com.example.data.prefs.ReaderFontFamily.DYSLEXIA,
                usePublisherStyling = false,
                paragraphSpacingEm = 1.2f,
                textAlign = com.example.data.prefs.ReaderTextAlign.JUSTIFY,
                brightnessLevel = 0.65f,
                readingMode = com.example.data.prefs.ReaderMode.PAGED,
                customCss = "p { text-indent: 1.5em; }"
            )
        }

        val loaded = repo.readerSettings.first()
        assertEquals(com.example.ui.theme.ReaderThemeMode.AMOLED_BLACK, loaded.themeMode)
        assertEquals(24f, loaded.fontSizeSp, 0.01f)
        assertEquals(1.8f, loaded.lineSpacing, 0.01f)
        assertEquals(32, loaded.horizontalMarginDp)
        assertEquals(com.example.data.prefs.ReaderFontFamily.DYSLEXIA, loaded.fontFamily)
        assertEquals(false, loaded.usePublisherStyling)
        assertEquals(1.2f, loaded.paragraphSpacingEm, 0.01f)
        assertEquals(com.example.data.prefs.ReaderTextAlign.JUSTIFY, loaded.textAlign)
        assertEquals(0.65f, loaded.brightnessLevel, 0.01f)
        assertEquals(com.example.data.prefs.ReaderMode.PAGED, loaded.readingMode)
        assertEquals("p { text-indent: 1.5em; }", loaded.customCss)
    }

    @Test
    fun `epub parser preserves ruby annotations tables inline styles and omits rt from tts`() {
        val html = """
            <html>
              <head>
                <link rel="stylesheet" href="styles.css"/>
                <style>.dropcap { font-size: 2.5em; float: left; }</style>
              </head>
              <body>
                <p><span class="dropcap">T</span>his reads <ruby>漢字<rt>かんじ</rt></ruby> <em>properly</em> without splitting.</p>
                <table><tr><td>Cell One.</td></tr></table>
              </body>
            </html>
        """.trimIndent()

        val payload = EpubParser.buildWebChapterPayload(
            chapterIndex = 0,
            chapterTitle = "Test Chapter",
            chapterHref = "OEBPS/ch1.xhtml",
            rawHtml = html
        )

        assertTrue(payload.htmlWithSentenceSpans.contains("<ruby>"))
        assertTrue(payload.htmlWithSentenceSpans.contains("<rt>かんじ</rt>"))
        assertTrue(payload.htmlWithSentenceSpans.contains(".dropcap"))
        assertTrue(payload.htmlWithSentenceSpans.contains("<table>"))
        assertTrue(payload.htmlWithSentenceSpans.contains("lexiFlipPage"))
        assertTrue(payload.sentences.any { it.text.contains("漢字") && !it.text.contains("かんじ") })
        assertTrue(payload.sentences.any { it.text.contains("properly") && it.text.contains("without splitting") })
    }

    @Test
    fun `webview css generators emit publisher styling theme colours font faces and custom css`() {
        val fontScript = com.example.ui.components.buildFontFaceInjectionScript()
        assertTrue(fontScript.contains("LexiLiterata"))
        assertTrue(fontScript.contains("LexiSans"))
        assertTrue(fontScript.contains("LexiMono"))
        assertTrue(fontScript.contains("LexiDyslexia"))
        assertTrue(fontScript.contains("atkinson_hyperlegible.ttf"))

        val pagedPublisherSettings = com.example.data.prefs.ReaderSettings(
            themeMode = com.example.ui.theme.ReaderThemeMode.EYE_COMFORT_GREEN,
            fontFamily = com.example.data.prefs.ReaderFontFamily.ORIGINAL,
            usePublisherStyling = true,
            readingMode = com.example.data.prefs.ReaderMode.PAGED,
            horizontalMarginDp = 24
        )
        val pagedScript = com.example.ui.components.buildThemeInjectionScript(pagedPublisherSettings)
        // No column rules are asserted: in-WebView paging is switched off
        // (IN_WEBVIEW_PAGING_ENABLED = false, paging moved to PagedReader), so the paged
        // column CSS is never emitted. The theme colour and the "publisher styling wins over
        // our font" rule still are.
        assertTrue(pagedScript.contains("#DDEBD8"))
        assertTrue(!pagedScript.contains("font-family: LexiLiterata"))

        val customCssScript = com.example.ui.components.buildUserCustomCssScript("p { text-indent: 1.5em; }")
        assertTrue(customCssScript.contains("lexi-user-css"))
        assertTrue(customCssScript.contains("text-indent: 1.5em;"))
    }

    @Test
    fun `epub parser searches book chapters case insensitively and returns sentence coordinates`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val epubFile = File(context.cacheDir, "search_test.epub")
        createSampleEpub(epubFile)

        val structure = EpubParser.parseBookStructure(
            context = context,
            fileKey = epubFile.absolutePath,
            isDirectPath = true,
            fallbackTitle = "Fallback"
        )
        val hits = EpubParser.searchBookChapters(
            context = context,
            fileKey = epubFile.absolutePath,
            isDirectPath = true,
            chapters = structure.chapters,
            query = "recondite"
        )
        assertEquals(1, hits.size)
        assertEquals(0, hits.first().chapterIndex)
        assertTrue(hits.first().snippet.contains("recondite", ignoreCase = true))

        val ch2Hits = EpubParser.searchBookChapters(
            context = context,
            fileKey = epubFile.absolutePath,
            isDirectPath = true,
            chapters = structure.chapters,
            query = "LEVER"
        )
        assertEquals(1, ch2Hits.size)
        assertEquals(1, ch2Hits.first().chapterIndex)

        epubFile.delete()
    }

    @Test
    fun `room v6 persists folders languages shelves finished hidden filters and chapter bookmark toggle`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val bookDao = db.bookDao()
        val shelfDao = db.shelfDao()
        val bookmarkDao = db.bookmarkDao()

        val shelfId = shelfDao.insertShelf(com.example.data.db.ShelfEntity(name = "Sci-Fi Classics"))
        assertTrue(shelfId > 0L)
        assertEquals(1, shelfDao.observeShelves().first().size)

        bookDao.upsertPreservingProgress(
            listOf(
                BookEntity(
                    fileKey = "/Downloads/SciFi/dune.epub",
                    folderKey = "/Downloads/SciFi",
                    parentFolderName = "SciFi",
                    isDirectPath = true,
                    title = "Dune",
                    author = "Frank Herbert",
                    language = "en",
                    chapterCount = 10,
                    addedAt = 100L
                ),
                BookEntity(
                    fileKey = "/Downloads/French/petit.epub",
                    folderKey = "/Downloads/French",
                    parentFolderName = "French",
                    isDirectPath = true,
                    title = "Le Petit Prince",
                    author = "Antoine de Saint-Exupery",
                    language = "fr",
                    chapterCount = 5,
                    addedAt = 200L
                )
            )
        )

        val dune = bookDao.getBookByFileKey("/Downloads/SciFi/dune.epub")!!
        val petit = bookDao.getBookByFileKey("/Downloads/French/petit.epub")!!
        assertEquals("SciFi", dune.parentFolderName)
        assertEquals("en", dune.language)

        bookDao.updateBookShelf(dune.id, shelfId)
        bookDao.updateBookFinished(dune.id, true)
        bookDao.updateBookHidden(petit.id, true)

        val shelfBooks = bookDao.observeLibraryBooks(shelfId = shelfId).first()
        assertEquals(1, shelfBooks.size)
        assertEquals("Dune", shelfBooks.first().title)

        val finishedBooks = bookDao.observeLibraryBooks(progressFilter = "FINISHED").first()
        assertEquals(1, finishedBooks.size)
        assertEquals("Dune", finishedBooks.first().title)

        val hiddenBooks = bookDao.observeLibraryBooks(showHidden = true).first()
        assertEquals(1, hiddenBooks.size)
        assertEquals("Le Petit Prince", hiddenBooks.first().title)

        val frenchBooks = bookDao.observeLibraryBooks(languageFilter = "fr", showHidden = true).first()
        assertEquals(1, frenchBooks.size)

        // Chapter bookmark toggle & highlights
        assertEquals(false, bookmarkDao.hasBookmarkForChapter(dune.id, 2))
        bookmarkDao.insertBookmark(
            com.example.data.db.BookmarkEntity(
                bookId = dune.id,
                chapterIndex = 2,
                sentenceIndex = 0,
                selectedText = "Chapter 3",
                type = "BOOKMARK"
            )
        )
        bookmarkDao.insertBookmark(
            com.example.data.db.BookmarkEntity(
                bookId = dune.id,
                chapterIndex = 2,
                sentenceIndex = 4,
                selectedText = "Fear is the mind-killer.",
                colorHex = "#FFF59D",
                type = "HIGHLIGHT"
            )
        )
        assertEquals(true, bookmarkDao.hasBookmarkForChapter(dune.id, 2))
        bookmarkDao.deleteBookmarkForChapter(dune.id, 2)
        assertEquals(false, bookmarkDao.hasBookmarkForChapter(dune.id, 2))
        val remaining = bookmarkDao.observeBookmarksForBook(dune.id).first()
        assertEquals(1, remaining.size)
        assertEquals("HIGHLIGHT", remaining.first().type)

        db.close()
    }

    @Test
    fun `preferences repository persists custom theme hexes volume key nav folders toggle and grid columns`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.example.data.prefs.PreferencesRepository(context)
        repo.updateReaderSettings {
            it.copy(
                themeMode = com.example.ui.theme.ReaderThemeMode.CUSTOM,
                volumeKeysTurnPages = true,
                showLibraryFolders = false,
                customThemeBgHex = "#102030",
                customThemeTextHex = "#EEEEEE",
                customThemeLinkHex = "#44AAFF",
                customFontName = "Merriweather.ttf",
                fontFamily = com.example.data.prefs.ReaderFontFamily.CUSTOM
            )
        }
        repo.setGridColumns(4)

        val loaded = repo.readerSettings.first()
        assertEquals(com.example.ui.theme.ReaderThemeMode.CUSTOM, loaded.themeMode)
        assertEquals(true, loaded.volumeKeysTurnPages)
        assertEquals(false, loaded.showLibraryFolders)
        assertEquals("#102030", loaded.customThemeBgHex)
        assertEquals("#EEEEEE", loaded.customThemeTextHex)
        assertEquals("#44AAFF", loaded.customThemeLinkHex)
        assertEquals("Merriweather.ttf", loaded.customFontName)
        assertEquals(com.example.data.prefs.ReaderFontFamily.CUSTOM, loaded.fontFamily)
        assertEquals(4, repo.libraryGridColumns.first())
    }

    @Test
    fun `chapter ordinals normalize offset m4b chapters while preserving epub sync indices`() {
        // Simulate skipping 6 front-matter EPUB pages (0..5), so Chapter 1 is EPUB index 6 and Chapter 9 is EPUB index 14
        val legacyOffsetChapters = (0 until 10).map { offsetIdx ->
            val epubIdx = offsetIdx + 6
            AudiobookChapterMeta(
                index = epubIdx,
                title = "Chapter ${offsetIdx + 1}",
                startMs = offsetIdx * 10_000L,
                endMs = (offsetIdx + 1) * 10_000L
            )
        }
        val normalized = SyncAlignmentSerializer.normalizeChapterOrdinals(legacyOffsetChapters)
        assertEquals(10, normalized.size)
        assertEquals(0, normalized[0].index)
        assertEquals("Chapter 1", normalized[0].title)
        assertEquals(0L, normalized[0].startMs)
        assertEquals(8, normalized[8].index)
        assertEquals("Chapter 9", normalized[8].title)
        assertEquals(80_000L, normalized[8].startMs)

        val syncMap = BookSyncMap(
            bookTitle = "Offset Test",
            author = "Author",
            chapters = (0 until 10).map { ordinal ->
                SyncMapChapterEntry(
                    chapterIndex = ordinal + 6,
                    title = "Chapter ${ordinal + 1}",
                    fileName = "%03d - Chapter %d.mp3".format(ordinal + 7, ordinal + 1),
                    fileUri = "/export/%03d.mp3".format(ordinal + 7),
                    durationMs = 10_000L,
                    isDirectPath = true,
                    sentences = listOf(
                        SyncMapSentenceEntry(0, "Sentence in Chapter ${ordinal + 1}", 0L, 5000L)
                    )
                )
            }
        )
        val timeline = SyncAlignmentSerializer.flattenToTimeline(syncMap)
        // Chapter playback list uses 0-based ordinals (no +6 offset)
        assertEquals(0, timeline.chapters[0].index)
        assertEquals("Chapter 1", timeline.chapters[0].title)
        assertEquals(8, timeline.chapters[8].index)
        assertEquals("Chapter 9", timeline.chapters[8].title)
        // Sync alignment segments preserve EPUB spine index (6..15) for Read-Along lookup
        val hitCh1 = SyncAlignmentSerializer.findSegmentAtPosition(timeline.segments, 1000L)
        assertEquals(6, hitCh1?.chapterIndex)
        val hitCh9 = SyncAlignmentSerializer.findSegmentAtPosition(timeline.segments, 81_000L)
        assertEquals(14, hitCh9?.chapterIndex)
    }

    @Test
    fun `m4a audiobook builder handles empty inputs without throwing or leaking raw mux file`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val outM4b = File(context.cacheDir, "empty_guard_test.m4b")
        val rawM4b = File(context.cacheDir, "empty_guard_test_raw.m4b")
        outM4b.delete()
        rawM4b.delete()

        val wavResult = com.example.export.M4aAudiobookBuilder.buildChapteredM4bFromWavs(
            chapters = emptyList(),
            outputM4bFile = outM4b,
            metadata = M4aMetadataConfig(enabled = true, title = "Empty"),
            coverBytes = null,
            onProgress = {}
        )
        assertEquals(false, wavResult.success)
        assertEquals(0L, wavResult.totalDurationMs)
        assertTrue(!rawM4b.exists())

        val mp3Result = com.example.export.M4aAudiobookBuilder.buildChapteredM4bFromMp3Inputs(
            context = context,
            chapters = emptyList(),
            outputM4bFile = outM4b,
            metadata = M4aMetadataConfig(enabled = true, title = "Empty"),
            coverBytes = null,
            onProgress = {}
        )
        assertEquals(false, mp3Result.success)
        assertTrue(!rawM4b.exists())

        val m4aResult = com.example.export.M4aAudiobookBuilder.buildChapteredM4a(
            chapters = emptyList(),
            outputM4aFile = outM4b,
            metadata = M4aMetadataConfig(enabled = true, title = "Empty"),
            coverBytes = null,
            onProgress = {}
        )
        assertEquals(false, m4aResult)
        assertTrue(!rawM4b.exists())
    }

    @Test
    fun `pronunciation rules separate audio vs reader text targets migrate cleanly from v6 to v7 and transform text nodes`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Verify MIGRATION_6_7 exists and sets expected defaults on a v6 table
        assertEquals(6, LexiDatabase.MIGRATION_6_7.startVersion)
        assertEquals(7, LexiDatabase.MIGRATION_6_7.endVersion)

        val db = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dao = db.pronunciationRuleDao()

        dao.insertRule(
            com.example.data.db.PronunciationRuleEntity(
                findText = "Zhao",
                replaceWith = "Jao",
                scope = com.example.data.db.PronunciationScope.GLOBAL,
                bookId = null,
                applyToAudio = true,
                applyToReaderText = false
            )
        )
        dao.insertRule(
            com.example.data.db.PronunciationRuleEntity(
                findText = "OldName",
                replaceWith = "NewName",
                scope = com.example.data.db.PronunciationScope.BOOK,
                bookId = 5L,
                applyToAudio = false,
                applyToReaderText = true
            )
        )
        dao.insertRule(
            com.example.data.db.PronunciationRuleEntity(
                findText = "BothTerm",
                replaceWith = "UnifiedTerm",
                scope = com.example.data.db.PronunciationScope.GLOBAL,
                bookId = null,
                applyToAudio = true,
                applyToReaderText = true
            )
        )

        val audioRules = dao.getEnabledRulesForPlayback(5L)
        assertEquals(2, audioRules.size)
        assertTrue(audioRules.any { it.findText == "Zhao" })
        assertTrue(audioRules.any { it.findText == "BothTerm" })
        assertTrue(audioRules.none { it.findText == "OldName" })

        val visualRules = dao.getEnabledRulesForReaderDisplay(5L)
        assertEquals(2, visualRules.size)
        assertTrue(visualRules.any { it.findText == "OldName" })
        assertTrue(visualRules.any { it.findText == "BothTerm" })
        assertTrue(visualRules.none { it.findText == "Zhao" })

        val doc = org.jsoup.Jsoup.parse("<p class=\"intro\"><em>OldName</em> and Zhao met <ruby>漢字<rt>OldName</rt></ruby> with BothTerm.</p>")
        com.example.tts.PronunciationProcessor.applyReaderRulesToTextNodes(
            root = doc.body(),
            rules = visualRules + audioRules,
            bookId = 5L
        )
        val outHtml = doc.body().html()
        assertTrue(outHtml.contains("class=\"intro\""))
        assertTrue(outHtml.contains("<em>NewName</em>"))
        assertTrue(outHtml.contains("Zhao")) // audio-only rule did not alter visual text
        assertTrue(outHtml.contains("UnifiedTerm"))
        assertTrue(outHtml.contains("<rt>OldName</rt>")) // ruby annotation untouched

        db.close()
    }

    @Test
    fun `epub parser applies visual reader rules while preserving original tts sentences and emits selection rect bridge`() {
        val html = """
            <html>
              <body>
                <p>OldHero entered the hall. Zhao spoke softly.</p>
              </body>
            </html>
        """.trimIndent()
        val rules = listOf(
            com.example.data.db.PronunciationRuleEntity(
                id = 1L,
                findText = "OldHero",
                replaceWith = "NewHero",
                scope = com.example.data.db.PronunciationScope.GLOBAL,
                applyToAudio = false,
                applyToReaderText = true
            ),
            com.example.data.db.PronunciationRuleEntity(
                id = 2L,
                findText = "Zhao",
                replaceWith = "Jao",
                scope = com.example.data.db.PronunciationScope.GLOBAL,
                applyToAudio = true,
                applyToReaderText = false
            )
        )

        val payload = EpubParser.buildWebChapterPayload(
            chapterIndex = 0,
            chapterTitle = "Tale of OldHero",
            chapterHref = "OEBPS/ch1.xhtml",
            rawHtml = html,
            visualRules = rules,
            bookId = null
        )

        assertEquals("Tale of NewHero", payload.chapterTitle)
        assertTrue(payload.htmlWithSentenceSpans.contains("NewHero"))
        assertTrue(payload.htmlWithSentenceSpans.contains("data-idx=\"0\""))
        assertTrue(payload.htmlWithSentenceSpans.contains("data-idx=\"1\""))
        // Original TTS sentences remain unmutated by visual-only rule
        assertEquals("OldHero entered the hall.", payload.sentences[0].text)
        assertEquals("Zhao spoke softly.", payload.sentences[1].text)
        assertTrue(payload.htmlWithSentenceSpans.contains("onTextSelectedWithRect"))
        assertTrue(payload.htmlWithSentenceSpans.contains("lexiSelectAll"))
    }

    @Test
    fun `epub exporter streams mimetype stored first preserves assets verbatim and rewrites xhtml text nodes`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val srcEpub = File(context.cacheDir, "export_src.epub")
        val outEpub = File(context.cacheDir, "export_dst.epub")
        createSampleEpub(srcEpub)

        val rules = listOf(
            com.example.data.db.PronunciationRuleEntity(
                id = 10L,
                findText = "Time Traveller",
                replaceWith = "Chrono Voyager",
                scope = com.example.data.db.PronunciationScope.GLOBAL,
                applyToAudio = false,
                applyToReaderText = true
            )
        )

        java.util.zip.ZipFile(srcEpub).use { zip ->
            FileOutputStream(outEpub).use { fos ->
                val result = com.example.export.EpubExporter.exportEditedEpubToStream(
                    zip = zip,
                    bookId = null,
                    visualRules = rules,
                    outputStream = fos
                )
                assertTrue(result.success)
                assertEquals(2, result.processedChapters)
            }
        }

        java.util.zip.ZipFile(outEpub).use { outZip ->
            val entries = outZip.entries().toList()
            assertTrue(entries.isNotEmpty())
            assertEquals("mimetype", entries.first().name)
            assertEquals(ZipEntry.STORED, entries.first().method)

            val cssText = outZip.getInputStream(outZip.getEntry("OEBPS/styles.css")).bufferedReader().readText()
            assertEquals("body { font-family: serif; }", cssText)

            val ch1Text = outZip.getInputStream(outZip.getEntry("OEBPS/ch1.xhtml")).bufferedReader().readText()
            assertTrue(ch1Text.contains("Chrono Voyager"))
            assertTrue(!ch1Text.contains("Time Traveller"))
            assertTrue(ch1Text.contains("styles.css"))
        }

        srcEpub.delete()
        outEpub.delete()
    }

    @Test
    fun `webview theme script preserves publisher accent colors in dark modes and disables tap highlight`() {
        val darkPublisherSettings = com.example.data.prefs.ReaderSettings(
            themeMode = com.example.ui.theme.ReaderThemeMode.AMOLED_BLACK,
            usePublisherStyling = true,
            readingMode = com.example.data.prefs.ReaderMode.SCROLL
        )
        val script = com.example.ui.components.buildThemeInjectionScript(darkPublisherSettings)
        assertTrue(script.contains("-webkit-tap-highlight-color: rgba(0, 0, 0, 0) !important"))
        assertTrue(script.contains("-webkit-touch-callout: none !important"))
        assertTrue(script.contains("user-select: text !important"))
        // Publisher styling in Dark/AMOLED should NOT clobber inline span or heading colors with !important
        assertTrue(!script.contains("body span,"))
        assertTrue(!script.contains("body h1,"))
        assertTrue(script.contains("background-color: transparent !important"))
    }

    @Test
    fun `backup sync repository exports and imports rules and bookmarks deduplicating across reimports`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = com.example.data.prefs.PreferencesRepository(context)
        val syncRepo = com.example.data.repo.BackupSyncRepository(context, db, prefs)

        db.bookDao().upsertPreservingProgress(
            listOf(
                BookEntity(
                    fileKey = "/books/shared_book.epub",
                    folderKey = "/books",
                    isDirectPath = true,
                    title = "Shared Chronicle",
                    author = "Author A",
                    chapterCount = 5
                )
            )
        )
        val book = db.bookDao().getBookByFileKey("/books/shared_book.epub")!!
        db.pronunciationRuleDao().insertRule(
            com.example.data.db.PronunciationRuleEntity(
                findText = "Aether",
                replaceWith = "Ether",
                scope = com.example.data.db.PronunciationScope.BOOK,
                bookId = book.id,
                applyToAudio = true,
                applyToReaderText = true
            )
        )
        db.bookmarkDao().insertBookmark(
            com.example.data.db.BookmarkEntity(
                bookId = book.id,
                chapterIndex = 2,
                sentenceIndex = 4,
                selectedText = "Important highlight quote.",
                note = "Check later",
                colorHex = "#FFF59D",
                type = "HIGHLIGHT"
            )
        )

        val json = syncRepo.exportToJsonString()
        assertTrue(json.contains("Shared Chronicle"))
        assertTrue(json.contains("applyToReaderText"))

        // Re-import into same DB should skip duplicates
        val dupSummary = syncRepo.importFromJsonString(json)
        assertEquals(0, dupSummary.addedRules)
        assertEquals(1, dupSummary.skippedRules)
        assertEquals(0, dupSummary.addedBookmarks)
        assertEquals(1, dupSummary.skippedBookmarks)

        // Import into a second DB where the same book has a different fileKey but same title
        val db2 = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        db2.bookDao().upsertPreservingProgress(
            listOf(
                BookEntity(
                    fileKey = "/other_device/shared_book.epub",
                    folderKey = "/other_device",
                    isDirectPath = true,
                    title = "Shared Chronicle",
                    author = "Author A",
                    chapterCount = 5
                )
            )
        )
        val syncRepo2 = com.example.data.repo.BackupSyncRepository(context, db2, prefs)
        val restored = syncRepo2.importFromJsonString(json)
        assertEquals(1, restored.addedRules)
        assertEquals(1, restored.addedBookmarks)

        val book2 = db2.bookDao().getBookByFileKey("/other_device/shared_book.epub")!!
        val restoredRules = db2.pronunciationRuleDao().getEnabledRulesForReaderDisplay(book2.id)
        assertEquals(1, restoredRules.size)
        assertEquals("Ether", restoredRules.first().replaceWith)
        val restoredBookmarks = db2.bookmarkDao().getAllBookmarksOnce()
        assertEquals(1, restoredBookmarks.size)
        assertEquals(book2.id, restoredBookmarks.first().bookId)
        assertEquals("Check later", restoredBookmarks.first().note)

        db.close()
        db2.close()
    }

    @Test
    fun `inline epub toc internal links resolve relative paths anchors and preserve center tap js`() {
        val chapters = listOf(
            com.example.epub.EpubChapterSummary(0, "Table of Contents", "OEBPS/Text/toc.xhtml"),
            com.example.epub.EpubChapterSummary(1, "Chapter 1", "OEBPS/Text/ch01.xhtml"),
            com.example.epub.EpubChapterSummary(2, "Chapter 2", "OEBPS/Text/Section%202/ch02.xhtml")
        )

        // 1. Resolved ASSET_BASE_URL link with fragment anchor
        val assetLink = com.example.ui.ReaderViewModel.resolveInternalLinkTarget(
            rawHref = "${EpubParser.ASSET_BASE_URL}OEBPS/Text/ch01.xhtml#heading_1",
            currentChapterIndex = 0,
            currentChapterHref = chapters[0].href,
            chapters = chapters
        )
        assertEquals(1, assetLink.first)
        assertEquals("heading_1", assetLink.second)

        // 2. Relative ../ navigation across directories with URL-encoded segment
        val relativeLink = com.example.ui.ReaderViewModel.resolveInternalLinkTarget(
            rawHref = "../Text/Section%202/ch02.xhtml#sec-3",
            currentChapterIndex = 1,
            currentChapterHref = chapters[1].href,
            chapters = chapters
        )
        assertEquals(2, relativeLink.first)
        assertEquals("sec-3", relativeLink.second)

        // 3. Pure same-page #anchor or about:blank#anchor
        val pureAnchor = com.example.ui.ReaderViewModel.resolveInternalLinkTarget(
            rawHref = "#footnote_4",
            currentChapterIndex = 1,
            currentChapterHref = chapters[1].href,
            chapters = chapters
        )
        assertEquals(-2, pureAnchor.first)
        assertEquals("footnote_4", pureAnchor.second)

        val aboutBlankAnchor = com.example.ui.ReaderViewModel.resolveInternalLinkTarget(
            rawHref = "about:blank#note_9",
            currentChapterIndex = 1,
            currentChapterHref = chapters[1].href,
            chapters = chapters
        )
        assertEquals(-2, aboutBlankAnchor.first)
        assertEquals("note_9", aboutBlankAnchor.second)

        // 4. normalizeZipPath collapses dot segments cleanly
        assertEquals("OEBPS/Text/ch02.xhtml", EpubParser.normalizeZipPath("OEBPS/Part1/../Text/./ch02.xhtml"))

        // 5. Generated chapter HTML includes both internal link handler and center-tap overlay toggle JS
        val tocHtml = """
            <html><body>
              <nav id="toc">
                <a href="ch01.xhtml#start">Go to Chapter 1</a>
                <a href="#local-note">Local Note</a>
              </nav>
              <p>Reader body text.</p>
            </body></html>
        """.trimIndent()
        val payload = EpubParser.buildWebChapterPayload(
            chapterIndex = 0,
            chapterTitle = "Contents",
            chapterHref = "OEBPS/Text/toc.xhtml",
            rawHtml = tocHtml
        )
        assertTrue(payload.htmlWithSentenceSpans.contains("onInternalLinkClicked"))
        assertTrue(payload.htmlWithSentenceSpans.contains("lexiScrollToAnchor"))
        assertTrue(payload.htmlWithSentenceSpans.contains("onCenterTapped"))
    }

    private fun wrapAtom(type: String, payload: ByteArray): ByteArray {
        val sz = 8 + payload.size
        return ByteBuffer.allocate(sz).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(sz)
            put(type.toByteArray(StandardCharsets.US_ASCII))
            put(payload)
        }.array()
    }

    private fun writeTestWav(file: File, sampleRate: Int, durationMs: Int) {
        val sampleCount = (sampleRate * durationMs) / 1000
        val dataBytes = sampleCount * 2
        val totalSize = 36 + dataBytes
        val bb = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray())
        bb.putInt(totalSize)
        bb.put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray())
        bb.putInt(16)
        bb.putShort(1)
        bb.putShort(1)
        bb.putInt(sampleRate)
        bb.putInt(sampleRate * 2)
        bb.putShort(2)
        bb.putShort(16)
        bb.put("data".toByteArray())
        bb.putInt(dataBytes)
        for (i in 0 until sampleCount) {
            val s = (sin(2.0 * Math.PI * 440.0 * i / sampleRate) * 12000.0).toInt().toShort()
            bb.putShort(s)
        }
        file.writeBytes(bb.array())
    }

    /**
     * A chapter split across two documents must read as one chapter.
     *
     * Converters split long chapters into `_part1` / `_part2` files and repeat the chapter heading
     * in each. Counting documents turned a 407-chapter novel into a 692-chapter one, and the
     * reader paged a single chapter as if its fragments were separate chapters.
     */
    @Test
    fun splitChapterMergesIntoOneChapterWithEveryFragment() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val epubFile = File(context.cacheDir, "split-chapter.epub")
        createSplitChapterEpub(epubFile)

        val structure = EpubParser.parseBookStructure(
            context = context,
            fileKey = epubFile.absolutePath,
            isDirectPath = true,
            fallbackTitle = "Split"
        )

        assertEquals(3, structure.chapters.size)
        assertTrue(structure.chapters[0].isFrontMatter)
        assertEquals("Chapter 1 - Orientation", structure.chapters[1].title)
        assertEquals("OEBPS/ch1_part1.xhtml", structure.chapters[1].href)
        assertEquals(
            listOf("OEBPS/ch1_part1.xhtml", "OEBPS/ch1_part2.xhtml"),
            structure.chapters[1].hrefs
        )
        assertEquals("Chapter 2 - Next", structure.chapters[2].title)

        val chapter = structure.chapters[1]
        val payload = EpubParser.loadChapterForWebView(
            context = context,
            fileKey = epubFile.absolutePath,
            isDirectPath = true,
            chapterIndex = chapter.index,
            chapterHref = chapter.href,
            chapterTitle = chapter.title,
            continuationHrefs = chapter.continuationHrefs
        )
        // Both fragments are in the rendered chapter, not just the one it starts in.
        assertTrue(payload.htmlWithSentenceSpans.contains("The first fragment ends here."))
        assertTrue(payload.htmlWithSentenceSpans.contains("The second fragment begins here."))
        // The heading the converter repeated at the top of the second fragment appears once:
        // the chapter's own.
        val body = payload.htmlWithSentenceSpans.substringAfter("<body")
        assertEquals(1, Regex("Chapter 1 - Orientation").findAll(body).count())

        val raw = EpubParser.loadChapterXhtmlRaw(
            context = context,
            fileKey = epubFile.absolutePath,
            isDirectPath = true,
            chapterHref = chapter.href,
            continuationHrefs = chapter.continuationHrefs
        ).orEmpty()
        assertTrue(raw.contains("The first fragment ends here."))
        assertTrue(raw.contains("The second fragment begins here."))

        // Reading the chapter's own document alone still works, which is what every caller that
        // has not been taught about continuations keeps doing.
        val single = EpubParser.loadChapterXhtmlRaw(
            context = context,
            fileKey = epubFile.absolutePath,
            isDirectPath = true,
            chapterHref = chapter.href
        ).orEmpty()
        assertTrue(single.contains("The first fragment ends here."))
        assertTrue(!single.contains("The second fragment begins here."))

        epubFile.delete()
    }

    /**
     * A contents list of bare numbers — "1. The Tribulation of Inner Demons" — is a chapter list.
     *
     * Reading it as front matter put a cover, a synopsis and a table of contents in the chapter
     * list and gave the reader "Chapter 1 of 448" on the cover page.
     */
    @Test
    fun numberedChapterLabelsFindTheFirstChapter() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val epubFile = File(context.cacheDir, "numbered-chapters.epub")
        createEpubWithToc(
            dest = epubFile,
            documents = listOf(
                "Cover" to "cover.xhtml",
                "Synopsis" to "synopsis.xhtml",
                "1. The Tribulation of Inner Demons" to "ch1.xhtml",
                "2. I've already completed my tribulation" to "ch2.xhtml"
            )
        )

        val structure = EpubParser.parseBookStructure(
            context = context,
            fileKey = epubFile.absolutePath,
            isDirectPath = true,
            fallbackTitle = "Numbered"
        )

        assertEquals(4, structure.chapters.size)
        assertTrue(structure.chapters[0].isFrontMatter)
        assertTrue(structure.chapters[1].isFrontMatter)
        assertEquals("1. The Tribulation of Inner Demons", structure.chapters[2].title)
        assertEquals(2, structure.chapters.count { !it.isFrontMatter })
        epubFile.delete()
    }

    /**
     * One "Chapter" label near the end of an otherwise numbered contents list must not turn the
     * whole book into front matter: that made every chapter lose its number and the reader said
     * "Front matter" on every page.
     */
    @Test
    fun aChapterLabelOnlyNearTheEndDoesNotMakeTheWholeBookFrontMatter() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val epubFile = File(context.cacheDir, "late-chapter-label.epub")
        createEpubWithToc(
            dest = epubFile,
            documents = listOf(
                "Cover" to "cover.xhtml",
                "First" to "ch1.xhtml",
                "Second" to "ch2.xhtml",
                "Third" to "ch3.xhtml",
                "Fourth" to "ch4.xhtml",
                "Chapter 9" to "ch5.xhtml"
            )
        )

        val structure = EpubParser.parseBookStructure(
            context = context,
            fileKey = epubFile.absolutePath,
            isDirectPath = true,
            fallbackTitle = "Late label"
        )

        assertEquals(6, structure.chapters.size)
        assertEquals(0, structure.chapters.count { it.isFrontMatter })
        epubFile.delete()
    }

    /** A minimal EPUB 2 book: one spine document per pair, labelled by the contents list. */
    private fun createEpubWithToc(dest: File, documents: List<Pair<String?, String>>) {
        ZipOutputStream(FileOutputStream(dest)).use { zip ->
            fun entry(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray())
                zip.closeEntry()
            }

            entry("mimetype", "application/epub+zip")
            entry(
                "META-INF/container.xml",
                """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent()
            )
            val manifest = documents.mapIndexed { idx, (_, file) ->
                """    <item id="d$idx" href="$file" media-type="application/xhtml+xml"/>"""
            }
            val spine = documents.indices.map { idx -> """    <itemref idref="d$idx"/>""" }
            // Built with buildString, not a trimIndent template: the manifest and the spine are
            // generated, and an interpolated multi-line value defeats trimIndent — it leaves the
            // `<?xml` declaration indented, which an XML parser rejects outright, and the book
            // then parses to zero chapters.
            entry(
                "OEBPS/content.opf",
                buildString {
                    appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
                    appendLine("""<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="BookId">""")
                    appendLine("""  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">""")
                    appendLine("""    <dc:title>Contents List Book</dc:title>""")
                    appendLine("""    <dc:creator>A. Writer</dc:creator>""")
                    appendLine("""    <dc:language>en</dc:language>""")
                    appendLine("""  </metadata>""")
                    appendLine("""  <manifest>""")
                    appendLine("""    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""")
                    manifest.forEach { appendLine(it) }
                    appendLine("""  </manifest>""")
                    appendLine("""  <spine toc="ncx">""")
                    spine.forEach { appendLine(it) }
                    appendLine("""  </spine>""")
                    appendLine("""</package>""")
                }
            )
            val navPoints = documents.mapIndexedNotNull { idx, (label, file) ->
                if (label == null) return@mapIndexedNotNull null
                """
                    <navPoint id="np$idx" playOrder="${idx + 1}">
                      <navLabel><text>$label</text></navLabel>
                      <content src="$file"/>
                    </navPoint>
                """.trimIndent()
            }
            entry(
                "OEBPS/toc.ncx",
                buildString {
                    appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
                    appendLine("""<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">""")
                    appendLine("""  <navMap>""")
                    navPoints.forEach { appendLine(it) }
                    appendLine("""  </navMap>""")
                    appendLine("""</ncx>""")
                }
            )
            documents.forEach { (label, file) ->
                entry(
                    "OEBPS/$file",
                    "<html><body><h1>${label ?: file}</h1><p>Text of $file.</p></body></html>"
                )
            }
        }
    }

    @Test
    @Config(application = android.app.Application::class)
    fun splitChapterUpgradePreservesResumeTextAndHighlightsAcrossRestart() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val epub = File(context.cacheDir, "upgrade-split.epub")
        createSplitChapterEpub(epub)
        val originalSentence = EpubParser.loadChapterForWebView(
            context, epub.absolutePath, true, 3, "OEBPS/ch2.xhtml", "Chapter 2 - Next"
        ).sentences.indexOfFirst { it.text == "Another chapter entirely." }
        assertTrue("fixture has the original sentence", originalSentence >= 0)
        val preferences = com.example.data.prefs.PreferencesRepository(context)
        val originalVersion = preferences.getChapterIndexVersion()
        val db = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java).build()
        try {
            preferences.setChapterIndexVersion(1)
            val bookId = db.bookDao().insertBooksIgnore(listOf(BookEntity(
                fileKey = epub.absolutePath, folderKey = "upgrade", isDirectPath = true,
                title = "Split Chapter Book", author = "A. Writer", chapterCount = 4,
                currentChapterIndex = 3, currentSentenceIndex = originalSentence, scrollOffset = 50, pagedRatio = 0.5f
            ))).single()
            val bookmarkId = db.bookmarkDao().insertBookmark(com.example.data.db.BookmarkEntity(
                bookId = bookId, chapterIndex = 2, sentenceIndex = 1,
                selectedText = "The second fragment begins here.", note = "Keep my note",
                startOffset = 0, endOffset = 8
            ))
            val repo = com.example.data.repo.AudiobookRepository(context, db.audiobookDao(), db.folderDao())
            fun migrator() = com.example.epub.ChapterIndexMigrator(context, db, preferences, repo)
            assertEquals(1, migrator().migrateIfNeeded().booksMigrated)
            val book = requireNotNull(db.bookDao().getBookById(bookId))
            val highlight = requireNotNull(db.bookmarkDao().getBookmarkById(bookmarkId))
            assertEquals(3, book.chapterCount)
            assertEquals(2, book.currentChapterIndex)
            assertEquals(0, book.scrollOffset)
            assertEquals(-1f, book.pagedRatio, 0f)
            assertEquals(1, highlight.chapterIndex)
            assertEquals("Keep my note", highlight.note)
            assertEquals(8, highlight.endOffset)
            val chapters = EpubParser.parseBookStructure(context, epub.absolutePath, true, book.title).chapters
            fun textAt(chapterIndex: Int, sentenceIndex: Int): String {
                val chapter = chapters[chapterIndex]
                return EpubParser.loadChapterForWebView(
                    context = context, fileKey = epub.absolutePath, isDirectPath = true,
                    chapterIndex = chapterIndex, chapterHref = chapter.href, chapterTitle = chapter.title,
                    continuationHrefs = chapter.continuationHrefs
                ).sentences[sentenceIndex].text
            }
            assertEquals("Another chapter entirely.", textAt(book.currentChapterIndex, book.currentSentenceIndex))
            assertEquals(highlight.selectedText, textAt(highlight.chapterIndex, highlight.sentenceIndex))
            assertEquals(0, migrator().migrateIfNeeded().booksMigrated)
            assertEquals(book, db.bookDao().getBookById(bookId))
            assertEquals(highlight, db.bookmarkDao().getBookmarkById(bookmarkId))
        } finally {
            preferences.setChapterIndexVersion(originalVersion)
            db.close()
            epub.delete()
        }
    }

    @Test
    @Config(application = android.app.Application::class)
    fun chapterUpgradeRetriesAfterAnUnavailableEpubReturns() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val epub = File(context.cacheDir, "upgrade-offline-split.epub")
        check(!epub.exists() || epub.delete())
        val preferences = com.example.data.prefs.PreferencesRepository(context)
        val originalVersion = preferences.getChapterIndexVersion()
        val db = Room.inMemoryDatabaseBuilder(context, LexiDatabase::class.java).build()
        try {
            preferences.setChapterIndexVersion(1)
            val id = db.bookDao().insertBooksIgnore(listOf(BookEntity(
                fileKey = epub.absolutePath, folderKey = "upgrade", isDirectPath = true,
                title = "Split Chapter Book", author = "A. Writer", chapterCount = 4,
                currentChapterIndex = 3
            ))).single()
            val repo = com.example.data.repo.AudiobookRepository(context, db.audiobookDao(), db.folderDao())
            fun migrator() = com.example.epub.ChapterIndexMigrator(context, db, preferences, repo)
            assertEquals(1, migrator().migrateIfNeeded().booksUnreadable)
            assertEquals(3, db.bookDao().getBookById(id)?.currentChapterIndex)

            createSplitChapterEpub(epub)
            assertEquals("restored storage must be retried", 1, migrator().migrateIfNeeded().booksMigrated)
            assertEquals(2, db.bookDao().getBookById(id)?.currentChapterIndex)
            assertEquals(0, migrator().migrateIfNeeded().booksMigrated)
        } finally {
            preferences.setChapterIndexVersion(originalVersion)
            db.close()
            epub.delete()
        }
    }

    private fun createSplitChapterEpub(dest: File) {
        ZipOutputStream(FileOutputStream(dest)).use { zip ->
            fun entry(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray())
                zip.closeEntry()
            }

            entry("mimetype", "application/epub+zip")
            entry(
                "META-INF/container.xml",
                """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent()
            )
            entry(
                "OEBPS/content.opf",
                """
                <?xml version="1.0" encoding="utf-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="BookId">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Split Chapter Book</dc:title>
                    <dc:creator>A. Writer</dc:creator>
                    <dc:language>en</dc:language>
                  </metadata>
                  <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="cover" href="cover.xhtml" media-type="application/xhtml+xml"/>
                    <item id="p1" href="ch1_part1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="p2" href="ch1_part2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="cover"/>
                    <itemref idref="p1"/>
                    <itemref idref="p2"/>
                    <itemref idref="c2"/>
                  </spine>
                </package>
                """.trimIndent()
            )
            entry(
                "OEBPS/toc.ncx",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <navMap>
                    <navPoint id="np1" playOrder="1">
                      <navLabel><text>Chapter 1 - Orientation</text></navLabel>
                      <content src="ch1_part1.xhtml"/>
                    </navPoint>
                    <navPoint id="np2" playOrder="2">
                      <navLabel><text>Chapter 2 - Next</text></navLabel>
                      <content src="ch2.xhtml"/>
                    </navPoint>
                  </navMap>
                </ncx>
                """.trimIndent()
            )
            entry(
                "OEBPS/cover.xhtml",
                """
                <html><body><h1>Cover</h1><p>Cover page text.</p></body></html>
                """.trimIndent()
            )
            entry(
                "OEBPS/ch1_part1.xhtml",
                """
                <html><head><title>Chapter 1 - Orientation</title></head><body>
                <h1>Chapter 1 - Orientation</h1>
                <p>The first fragment ends here.</p>
                </body></html>
                """.trimIndent()
            )
            entry(
                "OEBPS/ch1_part2.xhtml",
                """
                <html><head><title>Chapter 1 - Orientation</title></head><body>
                <h1>Chapter 1 - Orientation</h1>
                <p>The second fragment begins here.</p>
                </body></html>
                """.trimIndent()
            )
            entry(
                "OEBPS/ch2.xhtml",
                """
                <html><body><h1>Chapter 2 - Next</h1><p>Another chapter entirely.</p></body></html>
                """.trimIndent()
            )
        }
    }

    private fun createSampleEpub(dest: File) {
        ZipOutputStream(FileOutputStream(dest)).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/epub+zip".toByteArray())
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent().toByteArray()
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zip.write(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="BookId">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>The Time Machine</dc:title>
                    <dc:creator>H. G. Wells</dc:creator>
                    <dc:language>en</dc:language>
                  </metadata>
                  <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="css" href="styles.css" media-type="text/css"/>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="ch1"/>
                    <itemref idref="ch2"/>
                  </spine>
                </package>
                """.trimIndent().toByteArray()
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/styles.css"))
            zip.write("body { font-family: serif; }".toByteArray())
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/toc.ncx"))
            zip.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <navMap>
                    <navPoint id="np1" playOrder="1">
                      <navLabel><text>Chapter I: Introduction</text></navLabel>
                      <content src="ch1.xhtml"/>
                    </navPoint>
                    <navPoint id="np2" playOrder="2">
                      <navLabel><text>Chapter II: The Machine</text></navLabel>
                      <content src="ch2.xhtml"/>
                    </navPoint>
                  </navMap>
                </ncx>
                """.trimIndent().toByteArray()
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zip.write(
                """
                <html><head><link rel="stylesheet" href="styles.css"/></head><body>
                <h1>Chapter I</h1>
                <p>The Time Traveller was expounding a recondite matter to us. His grey eyes shone and twinkled.</p>
                <p>Wait a minute! Listen carefully to what happens next.</p>
                </body></html>
                """.trimIndent().toByteArray()
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/ch2.xhtml"))
            zip.write(
                """
                <html><body>
                <h1>Chapter II</h1>
                <p>The lever moved smoothly forward into the future.</p>
                </body></html>
                """.trimIndent().toByteArray()
            )
            zip.closeEntry()
        }
    }
}
