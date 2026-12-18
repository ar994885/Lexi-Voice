package com.example.data.repo

import com.example.attribution.CastReconciliation
import com.example.attribution.CastScanRecord
import com.example.attribution.CharacterProfile
import com.example.attribution.Gender
import com.example.data.db.BookCharacterEntity
import com.example.data.db.ChapterSpeakerScriptEntity
import com.example.tts.TtsVoiceOption
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The whole-book save, tested against a fake database.
 *
 * The previous round only proved that a cancelled *scan* produced no plan. That said
 * nothing about the write itself, which is the part that can damage a working book. These
 * tests drive [WholeBookCommit] with a store that can fail on demand and a transaction
 * runner that rolls back the way Room does, so the two guarantees are checked where they
 * actually live:
 *
 *  - a failure during Saving leaves the previous cast and scripts exactly as they were;
 *  - a scan that could not produce a script for a readable chapter refuses to save at all.
 */
class WholeBookCommitTest {

    // -----------------------------------------------------------------------------------
    // Fakes
    // -----------------------------------------------------------------------------------

    private class FakeStore(
        var characters: MutableList<BookCharacterEntity>,
        var scripts: MutableMap<Int, ChapterSpeakerScriptEntity>
    ) : CastCommitStore {

        var record: CastScanRecord? = null
        var recordWrittenInsideTransaction = false
        var writes = 0
        /** Write number (1-based) that throws, to simulate a failure part-way through. */
        var failOnWrite = -1
        /** Simulates the snapshot file being unwritable. */
        var failOnSnapshot = false
        private var committed = false

        fun markCommitted() {
            committed = true
        }

        private fun write() {
            writes++
            if (writes == failOnWrite) error("disk full")
        }

        override suspend fun getCharacters(bookId: Long): List<BookCharacterEntity> = characters.toList()

        override suspend fun deleteCharacter(id: Long) {
            write()
            characters.removeAll { it.id == id }
        }

        override suspend fun updateCharacter(character: BookCharacterEntity) {
            write()
            val index = characters.indexOfFirst { it.id == character.id }
            if (index >= 0) characters[index] = character
        }

        override suspend fun insertCharacter(character: BookCharacterEntity): Long {
            write()
            val id = (characters.maxOfOrNull { it.id } ?: 0L) + 1
            characters.add(character.copy(id = id))
            return id
        }

        override suspend fun getChapterScript(bookId: Long, chapterIndex: Int): ChapterSpeakerScriptEntity? =
            scripts[chapterIndex]

        override suspend fun upsertChapterScript(script: ChapterSpeakerScriptEntity) {
            write()
            scripts[script.chapterIndex] = script
        }

        override suspend fun deleteChapterScript(bookId: Long, chapterIndex: Int) {
            write()
            scripts.remove(chapterIndex)
        }

        override fun parseAliases(aliasesJson: String): List<String> = emptyList()

        override suspend fun syncCastSnapshot(bookId: Long) {
            write()
            if (failOnSnapshot) error("cannot write character_cast.json")
        }

        override fun saveScanRecord(bookId: Long, record: CastScanRecord) {
            write()
            this.record = record
            recordWrittenInsideTransaction = !committed
        }
    }

    /** Mirrors `RoomDatabase.withTransaction`: the body runs atomically, or not at all. */
    private class FakeTransaction(private val store: FakeStore) {
        var started = 0

        suspend fun run(block: suspend () -> Unit) {
            started++
            val charactersBefore = store.characters.toList()
            val scriptsBefore = store.scripts.toMap()
            try {
                block()
                store.markCommitted()
            } catch (failure: Throwable) {
                store.characters = charactersBefore.toMutableList()
                store.scripts = scriptsBefore.toMutableMap()
                throw failure
            }
        }
    }

    private fun reconciliation(vararg profiles: CharacterProfile, dropped: List<String> = emptyList()) =
        CastReconciliation(profiles = profiles.toList(), droppedNames = dropped, candidates = emptyList())

    private fun record() = CastScanRecord(
        completedAt = 1L,
        chapterCount = 2,
        characterCount = 1,
        contentSignature = "sig",
        candidates = emptyList()
    )

    private fun oldCast() = mutableListOf(
        BookCharacterEntity(
            id = 1L,
            bookId = 1L,
            canonicalName = "Chaos",
            mentionCount = 4,
            isUserCustomized = false
        ),
        BookCharacterEntity(
            id = 2L,
            bookId = 1L,
            canonicalName = "Chen Yuan",
            gender = "FEMALE",
            localVoiceName = "voice-7",
            localEnginePackage = "com.example.tts",
            localLocaleTag = "en-IN",
            isUserCustomized = true,
            mentionCount = 9
        )
    )

    private fun oldScripts() = mutableMapOf(
        0 to ChapterSpeakerScriptEntity(
            id = 11L,
            bookId = 1L,
            chapterIndex = 0,
            contentHash = "old",
            assignmentsJson = "[]"
        ),
        1 to ChapterSpeakerScriptEntity(
            id = 12L,
            bookId = 1L,
            chapterIndex = 1,
            contentHash = "old",
            assignmentsJson = "[]"
        )
    )

    // -----------------------------------------------------------------------------------
    // The save
    // -----------------------------------------------------------------------------------

    @Test
    fun `a failure during saving rolls the whole save back`() = runBlocking {
        val store = FakeStore(oldCast(), oldScripts())
        val tx = FakeTransaction(store)
        // Fails after the delete and the first update: exactly the half-written state the
        // reviewer was worried about.
        store.failOnWrite = 3

        val failure = runCatching {
            WholeBookCommit.commit(
                transactional = { block -> tx.run(block) },
                store = store,
                bookId = 1L,
                results = listOf(WholeBookCommit.ChapterResult(0, "new-hash", "[{\"i\":0}]")),
                readableChapters = setOf(0, 1),
                clearScriptChapters = emptySet(),
                reconciliation = reconciliation(
                    CharacterProfile("Chen Yuan", gender = Gender.MALE, confidence = 0.9f, mentionCount = 4),
                    dropped = listOf("Chaos")
                ),
                availableLocalVoices = emptyList(),
                localeTag = "en-IN",
                record = record()
            )
        }.exceptionOrNull()

        assertNotNull("the save must report the failure", failure)
        // The old book, intact: the dropped character is back, the old scripts untouched.
        assertEquals(listOf("Chaos", "Chen Yuan"), store.characters.map { it.canonicalName })
        assertEquals("old", store.scripts[0]?.contentHash)
        assertEquals("old", store.scripts[1]?.contentHash)
        assertNull("no completion record after a failed save", store.record)
    }

    @Test
    fun `a successful save writes the cast the scripts and then the record`() = runBlocking {
        val store = FakeStore(oldCast(), oldScripts())
        val tx = FakeTransaction(store)

        WholeBookCommit.commit(
            transactional = { block -> tx.run(block) },
            store = store,
            bookId = 1L,
            results = listOf(WholeBookCommit.ChapterResult(0, "new-hash", "[{\"i\":0}]")),
            // Chapter 1 is readable but now has nothing to script: its old script must go.
            readableChapters = setOf(0, 1),
            clearScriptChapters = setOf(1),
            reconciliation = reconciliation(
                CharacterProfile("Chen Yuan", gender = Gender.MALE, confidence = 0.9f, mentionCount = 4),
                dropped = listOf("Chaos")
            ),
            availableLocalVoices = emptyList(),
            localeTag = "en-IN",
            record = record()
        )

        assertEquals("the stale entry is gone", listOf("Chen Yuan"), store.characters.map { it.canonicalName })
        val chen = store.characters.single()
        assertEquals("the reader's gender survives", "FEMALE", chen.gender)
        assertEquals("voice-7", chen.localVoiceName)
        assertEquals("com.example.tts", chen.localEnginePackage)

        assertEquals("new-hash", store.scripts[0]?.contentHash)
        assertNull("a chapter with nothing to say loses its old script", store.scripts[1])

        assertNotNull("the record is written", store.record)
        assertTrue(
            "the record is written inside the transaction, with the rows it describes",
            store.recordWrittenInsideTransaction
        )
        assertEquals(1, tx.started)
    }

    @Test
    fun `re-analysing repairs an inflated count and leaves the reader's voice alone`() = runBlocking {
        // The saved row carries the count an earlier version inflated, and a voice the reader
        // chose by hand. The count is a fact about the text and is replaced; the voice is a
        // decision and is not.
        val stale = mutableListOf(
            BookCharacterEntity(
                id = 2L,
                bookId = 1L,
                canonicalName = "Chen Yuan",
                gender = "FEMALE",
                localVoiceName = "voice-7",
                localEnginePackage = "com.example.tts",
                localLocaleTag = "en-IN",
                pitchOffset = 1.2f,
                rateOffset = 1.1f,
                isUserCustomized = true,
                confidence = 0.99f,
                mentionCount = 3639
            )
        )
        val store = FakeStore(stale, oldScripts())
        val tx = FakeTransaction(store)

        WholeBookCommit.commit(
            transactional = { block -> tx.run(block) },
            store = store,
            bookId = 1L,
            results = listOf(WholeBookCommit.ChapterResult(0, "new-hash", "[]")),
            readableChapters = setOf(0, 1),
            clearScriptChapters = setOf(1),
            reconciliation = reconciliation(
                CharacterProfile("Chen Yuan", gender = Gender.FEMALE, confidence = 0.8f, mentionCount = 5)
            ),
            availableLocalVoices = emptyList(),
            localeTag = "en-IN",
            record = record()
        )

        val chen = store.characters.single()
        assertEquals("the inflated count is repaired, not kept", 5, chen.mentionCount)
        assertEquals("the reader's voice survives", "voice-7", chen.localVoiceName)
        assertEquals("the reader's engine survives", "com.example.tts", chen.localEnginePackage)
        assertEquals("the reader's pitch survives", 1.2f, chen.pitchOffset, 0.0001f)
        assertEquals("the reader's rate survives", 1.1f, chen.rateOffset, 0.0001f)
        assertEquals("a hand-edited row keeps its own confidence", 0.99f, chen.confidence, 0.0001f)
        assertTrue("the row is still the reader's", chen.isUserCustomized)
    }

    @Test
    fun `an untouched row takes the fresh confidence and count`() = runBlocking {
        val store = FakeStore(
            mutableListOf(
                BookCharacterEntity(
                    id = 1L,
                    bookId = 1L,
                    canonicalName = "Chaos",
                    isUserCustomized = false,
                    confidence = 0.97f,
                    mentionCount = 900
                )
            ),
            oldScripts()
        )
        val tx = FakeTransaction(store)

        WholeBookCommit.commit(
            transactional = { block -> tx.run(block) },
            store = store,
            bookId = 1L,
            results = listOf(WholeBookCommit.ChapterResult(0, "new-hash", "[]")),
            readableChapters = setOf(0, 1),
            clearScriptChapters = setOf(1),
            reconciliation = reconciliation(
                CharacterProfile("Chaos", gender = Gender.MALE, confidence = 0.7f, mentionCount = 3)
            ),
            availableLocalVoices = emptyList(),
            localeTag = "en-IN",
            record = record()
        )

        val chaos = store.characters.single()
        assertEquals(3, chaos.mentionCount)
        assertEquals(0.7f, chaos.confidence, 0.0001f)
    }

    @Test
    fun `a file write that fails inside the save rolls the rows back too`() = runBlocking {
        val store = FakeStore(oldCast(), oldScripts())
        val tx = FakeTransaction(store)
        // The snapshot is the last database-side write; make it fail and the record must
        // never be written, because a record without its rows is a lie.
        store.failOnSnapshot = true

        val failure = runCatching {
            WholeBookCommit.commit(
                transactional = { block -> tx.run(block) },
                store = store,
                bookId = 1L,
                results = listOf(WholeBookCommit.ChapterResult(0, "new-hash", "[]")),
                readableChapters = setOf(0, 1),
                clearScriptChapters = setOf(1),
                reconciliation = reconciliation(
                    CharacterProfile("Chen Yuan", gender = Gender.MALE, mentionCount = 3),
                    dropped = listOf("Chaos")
                ),
                availableLocalVoices = emptyList(),
                localeTag = "en-IN",
                record = record()
            )
        }.exceptionOrNull()

        assertNotNull(failure)
        assertNull("no record when its rows were rolled back", store.record)
        assertEquals(listOf("Chaos", "Chen Yuan"), store.characters.map { it.canonicalName })
        assertEquals("old", store.scripts[0]?.contentHash)
        assertEquals("old", store.scripts[1]?.contentHash)
    }

    @Test
    fun `a readable chapter with no result refuses to save anything`() = runBlocking {
        val store = FakeStore(oldCast(), oldScripts())
        val tx = FakeTransaction(store)

        val failure = runCatching {
            WholeBookCommit.commit(
                transactional = { block -> tx.run(block) },
                store = store,
                bookId = 1L,
                // Chapter 1 is readable but produced nothing: the scan would be marking the
                // book complete with chapter 1's old script still in export.
                results = listOf(WholeBookCommit.ChapterResult(0, "new-hash", "[]")),
                readableChapters = setOf(0, 1),
                clearScriptChapters = emptySet(),
                reconciliation = reconciliation(
                    CharacterProfile("Chen Yuan", gender = Gender.MALE, mentionCount = 2)
                ),
                availableLocalVoices = emptyList(),
                localeTag = "en-IN",
                record = record()
            )
        }.exceptionOrNull()

        assertTrue(failure is WholeBookCommit.IncompleteScanException)
        assertEquals("no transaction was even started", 0, tx.started)
        assertEquals(listOf("Chaos", "Chen Yuan"), store.characters.map { it.canonicalName })
        assertEquals("old", store.scripts[1]?.contentHash)
        assertNull(store.record)
    }

    @Test
    fun `a chapter that is unreadable is not counted as missing`() = runBlocking {
        val store = FakeStore(oldCast(), oldScripts())
        val tx = FakeTransaction(store)

        WholeBookCommit.commit(
            transactional = { block -> tx.run(block) },
            store = store,
            bookId = 1L,
            results = listOf(WholeBookCommit.ChapterResult(0, "new-hash", "[]")),
            // Chapter 1 failed to read, so it is not part of the contract at all.
            readableChapters = setOf(0),
            clearScriptChapters = emptySet(),
            reconciliation = reconciliation(
                CharacterProfile("Chen Yuan", gender = Gender.MALE, mentionCount = 2)
            ),
            availableLocalVoices = emptyList(),
            localeTag = "en-IN",
            record = record()
        )

        assertNotNull(store.record)
        assertFalse("nothing to clear", store.scripts.containsKey(-1))
    }
}
