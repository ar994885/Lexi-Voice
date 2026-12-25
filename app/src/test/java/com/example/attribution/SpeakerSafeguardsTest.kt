package com.example.attribution

import com.example.data.db.BookCharacterEntity
import com.example.data.db.ChapterSpeakerScriptEntity
import com.example.data.repo.CastCommitStore
import com.example.data.repo.WholeBookCommit
import com.example.epub.EpubParser
import com.example.epub.ReaderSentence
import com.example.tts.AssignmentSource
import com.example.tts.CharacterVoiceCatalog
import com.example.tts.SentenceSpeakerAssignment
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Targeted safeguard tests for:
 *  - Exact character-offset alignment ("1234. 567. 890" multi-sentence quotes)
 *  - Mixed narration+dialogue and 2-speaker single-sentence flagging
 *  - Scene breaks (`<hr>`, blank separators) preserving real reader paragraphIndex
 *  - Tightened non-speech rules and strict 2-person alternation
 *  - Separated pure content fingerprint vs pipeline version
 *  - Provenance precedence (`USER_APPROVED > AI_VERIFIED > AUTO`) & legacy JSON compatibility
 *  - Flexible Cast JSON parsing & alias resolution
 *  - Chapter Share-for-AI strict validation (hash mismatch, duplicate conflict, ambiguous alias, partial reply)
 *  - Race-safe concurrent whole-book commit over newly imported verified scripts
 *  - Real `EpubParser.buildWebChapterPayload` -> `SpeakerAttributionEngine.analyzeChapter` with repeated quotes,
 *    inline formatting, and zero-width characters
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SpeakerSafeguardsTest {

    private val engine = SpeakerAttributionEngine()

    @Test
    fun exactOffsets_keepMultiSentenceQuoteLockedToSpeaker() {
        val text = "\"1234. 567. 890.\" Elena said."
        val sentences = listOf(
            ReaderSentence(0, paragraphIndex = 0, startInParagraph = 0, endInParagraph = 6, text = "\"1234."),
            ReaderSentence(1, paragraphIndex = 0, startInParagraph = 7, endInParagraph = 11, text = "567."),
            ReaderSentence(2, paragraphIndex = 0, startInParagraph = 12, endInParagraph = 17, text = "890.\""),
            ReaderSentence(3, paragraphIndex = 0, startInParagraph = 18, endInParagraph = 29, text = "Elena said.")
        )
        val cast = listOf(CharacterProfile(canonicalName = "Elena", gender = Gender.FEMALE, mentionCount = 5))
        val result = engine.analyzeChapter(
            rawXhtml = "<p>$text</p>",
            sentences = sentences,
            existingCast = cast
        )

        assertEquals("Elena", result.sentenceSpeakers[0]?.speakerName)
        assertEquals("Elena", result.sentenceSpeakers[1]?.speakerName)
        assertEquals("Elena", result.sentenceSpeakers[2]?.speakerName)
        assertFalse(result.sentenceSpeakers[0]?.isMixed == true)
        assertFalse(result.sentenceSpeakers[1]?.isMixed == true)
        assertFalse(result.sentenceSpeakers[2]?.isMixed == true)
        assertEquals(CharacterVoiceCatalog.NARRATOR_NAME, result.sentenceSpeakers[3]?.speakerName)
    }

    @Test
    fun mixedSentence_flagsIsMixedAndFallsBackSafelyToNarrator() {
        val p1 = "\"Wait,\" Elena said."
        val p2 = "\"Hi.\" \"Bye.\""
        val sentences = listOf(
            ReaderSentence(10, paragraphIndex = 0, startInParagraph = 0, endInParagraph = p1.length, text = p1),
            ReaderSentence(11, paragraphIndex = 1, startInParagraph = 0, endInParagraph = p2.length, text = p2)
        )
        val cast = listOf(
            CharacterProfile(canonicalName = "Elena", gender = Gender.FEMALE, mentionCount = 5),
            CharacterProfile(canonicalName = "Marcus", gender = Gender.MALE, mentionCount = 5)
        )
        val result = engine.analyzeChapter(
            rawXhtml = "<p>$p1</p><p>$p2</p>",
            sentences = sentences,
            existingCast = cast
        )

        // Sentence IDs preserved strictly
        assertTrue(result.sentenceSpeakers.containsKey(10))
        assertTrue(result.sentenceSpeakers.containsKey(11))

        val s10 = result.sentenceSpeakers.getValue(10)
        assertTrue("Narration + dialogue in one sentence must be flagged mixed", s10.isMixed)
        assertEquals(CharacterVoiceCatalog.NARRATOR_NAME, s10.speakerName)

        val s11 = result.sentenceSpeakers.getValue(11)
        assertTrue("Two distinct quote spans in one sentence must be flagged mixed", s11.isMixed)
        assertEquals(CharacterVoiceCatalog.NARRATOR_NAME, s11.speakerName)
    }

    @Test
    fun sceneBreaks_doNotRenumberRealReaderParagraphIndices() {
        val sentences = listOf(
            ReaderSentence(0, paragraphIndex = 0, startInParagraph = 0, endInParagraph = 20, text = "\"Hello,\" Alice said."),
            ReaderSentence(1, paragraphIndex = 1, startInParagraph = 0, endInParagraph = 14, text = "\"Hi,\" Bob said."),
            ReaderSentence(2, paragraphIndex = 2, startInParagraph = 0, endInParagraph = 15, text = "\"Strange wind.\"")
        )
        val rawXhtml = """
            <p>"Hello," Alice said.</p>
            <p>"Hi," Bob said.</p>
            <hr/>
            <p>"Strange wind."</p>
        """.trimIndent()

        val aligned = XhtmlParagraphPreprocessor.fromReaderSentencesWithSceneBreaks(sentences, rawXhtml)
        val realParas = aligned.paragraphs.filter { it.index >= 0 }
        assertEquals(listOf(0, 1, 2), realParas.map { it.index })
        assertTrue(
            "Expected synthetic scene-break separator between p1 and p2",
            aligned.paragraphs.any { it.isSceneBreak && it.index == -1 }
        )

        // Scene break resets alternation so the unanchored quote after <hr/> does NOT guess Alice.
        val result = engine.analyzeChapter(
            rawXhtml = rawXhtml,
            sentences = sentences,
            existingCast = listOf(
                CharacterProfile(canonicalName = "Alice", gender = Gender.FEMALE, mentionCount = 4),
                CharacterProfile(canonicalName = "Bob", gender = Gender.MALE, mentionCount = 4)
            )
        )
        assertEquals(CharacterVoiceCatalog.NARRATOR_NAME, result.sentenceSpeakers[2]?.speakerName)
    }

    @Test
    fun tightenedNonSpeech_keepsSpokenDialogueAfterFormerlyBroadWords() {
        assertNull(
            NonSpeechClassifier.classifyNonSpeech(
                "Drop the sword!",
                "The guard called",
                "The guard called \"Drop the sword!\""
            )
        )
        assertNull(
            NonSpeechClassifier.classifyNonSpeech(
                "Wait, that is mine!",
                "He said,",
                "He said, \"Wait, that is mine!\""
            )
        )
        assertNull(
            NonSpeechClassifier.classifyNonSpeech(
                "Listen to my words carefully.",
                "Elena whispered,",
                "Elena whispered, \"Listen to my words carefully.\""
            )
        )
        // Genuine system panel / placeholder still suppressed
        assertEquals("panel_system", NonSpeechClassifier.classifyNonSpeech("Level: 5/10", "", "\"Level: 5/10\""))
        assertEquals("empty_or_placeholder", NonSpeechClassifier.classifyNonSpeech("...", "", "\"...\""))
    }

    @Test
    fun viterbi_singleAnchorNeverInventsThirdSpeaker() {
        val decoder = ViterbiSpeakerDecoder()
        val candidates = listOf("Alice", "Bob", "Carol")
        val turns = listOf(
            ViterbiSpeakerDecoder.Turn(paragraphIndex = 0, lockedSpeaker = "Alice", lockedConfidence = 1.0f),
            ViterbiSpeakerDecoder.Turn(paragraphIndex = 1),
            ViterbiSpeakerDecoder.Turn(paragraphIndex = 2)
        )
        val decoded = decoder.decode(candidates, turns) { Gender.UNKNOWN }
        assertEquals("Alice", decoded.speakers[0])
        assertNull("Turn 1 must abstain rather than invent a 3rd speaker", decoded.speakers[1])
        assertNull("Turn 2 must abstain rather than invent a 3rd speaker", decoded.speakers[2])
    }

    @Test
    fun fingerprint_separatesContentHashFromPipelineVersion_andProtectsPrecedence() {
        val sV1 = listOf(ReaderSentence(0, 0, 0, 8, "\"Hello.\""))
        val sV2 = listOf(ReaderSentence(0, 0, 0, 10, "\"Goodbye.\""))
        val h1 = ChapterScriptSupport.computeChapterContentFingerprint(sV1)
        val h2 = ChapterScriptSupport.computeChapterContentFingerprint(sV2)
        assertNotEquals(h1, h2)
        assertFalse(h1.contains(ChapterScriptSupport.ATTRIBUTION_PIPELINE_VERSION))

        // Backward-compatible legacy JSON without "src" or "m" parses as AUTO, isMixed = false.
        val legacyParsed = ChapterScriptSupport.parseAssignmentsJson(
            """[{"i":0,"s":"Elena","c":0.9}]"""
        )
        assertEquals(AssignmentSource.AUTO, legacyParsed[0]?.source)
        assertFalse(legacyParsed[0]?.isMixed == true)

        // USER_APPROVED > AI_VERIFIED > AUTO when hashes match.
        val existing = mapOf(
            0 to SentenceSpeakerAssignment(0, "Elena", source = AssignmentSource.USER_APPROVED),
            1 to SentenceSpeakerAssignment(1, "Marcus", source = AssignmentSource.AI_VERIFIED),
            2 to SentenceSpeakerAssignment(2, "Elena", source = AssignmentSource.AUTO)
        )
        val incoming = mapOf(
            0 to SentenceSpeakerAssignment(0, "Marcus", source = AssignmentSource.AI_VERIFIED),
            1 to SentenceSpeakerAssignment(1, "Elena", source = AssignmentSource.AUTO),
            2 to SentenceSpeakerAssignment(2, "Marcus", source = AssignmentSource.AUTO)
        )
        val merged = ChapterScriptSupport.mergeAssignmentsPreservingProvenance(
            existing = existing,
            existingContentHash = h1,
            incoming = incoming,
            incomingContentHash = h1
        )
        assertEquals("Elena", merged[0]?.speakerName)
        assertEquals(AssignmentSource.USER_APPROVED, merged[0]?.source)
        assertEquals("Marcus", merged[1]?.speakerName)
        assertEquals(AssignmentSource.AI_VERIFIED, merged[1]?.source)
        assertEquals("Marcus", merged[2]?.speakerName)
        assertEquals(AssignmentSource.AUTO, merged[2]?.source)

        // Hash mismatch MUST discard stale verified lines instead of reusing by sentence index.
        val afterTextEdit = ChapterScriptSupport.mergeAssignmentsPreservingProvenance(
            existing = existing,
            existingContentHash = h1,
            incoming = incoming,
            incomingContentHash = h2
        )
        assertEquals("Marcus", afterTextEdit[0]?.speakerName)
        assertEquals(AssignmentSource.AI_VERIFIED, afterTextEdit[0]?.source)
        assertEquals("Elena", afterTextEdit[1]?.speakerName)
        assertEquals(AssignmentSource.AUTO, afterTextEdit[1]?.source)
    }

    @Test
    fun flexibleCastJsonAndAliasResolution_workEndToEnd() {
        val externalJson = """
            [
              { "canonical_name": "Li Shiming", "aka": "Master Li, Junior Brother Li", "gender": "M" },
              { "name": "Elena Vance", "alternateNames": ["Lady Vance"], "gender": "woman" }
            ]
        """.trimIndent()
        val current = listOf(
            CharacterProfile(canonicalName = "Li Shiming", gender = Gender.UNKNOWN, mentionCount = 10)
        )
        val diff = CastVerificationPack.parseAndDiff(
            rawText = externalJson,
            currentCast = current,
            userOwnedNames = emptySet()
        )
        assertTrue(diff is CastVerificationPack.DiffResult.Ready)
        diff as CastVerificationPack.DiffResult.Ready
        assertEquals(1, diff.genderUpdates.size)
        assertEquals(Gender.MALE, diff.genderUpdates.first().toGender)
        assertEquals(1, diff.aliasAdditions.size)
        assertTrue(diff.aliasAdditions.first().newAliases.contains("Master Li"))
        assertEquals(1, diff.newAdditions.size)
        assertEquals(Gender.FEMALE, diff.newAdditions.first().gender)

        // Explicit alias resolves to canonical character inside SpeakerAttributionEngine.
        val sentences = listOf(
            ReaderSentence(0, 0, 0, 29, "\"Stand back,\" Master Li said.")
        )
        val analyzed = engine.analyzeChapter(
            rawXhtml = "<p>\"Stand back,\" Master Li said.</p>",
            sentences = sentences,
            existingCast = listOf(
                CharacterProfile(
                    canonicalName = "Li Shiming",
                    aliases = listOf("Master Li"),
                    gender = Gender.MALE,
                    mentionCount = 10
                )
            )
        )
        assertEquals("Li Shiming", analyzed.quotes.firstOrNull()?.speaker)
    }

    @Test
    fun chapterSharePack_rejectsMismatchedHash_flagsConflictsAndAmbiguity_appliesPartial() {
        val cast = listOf(
            CharacterProfile("Elena", aliases = listOf("Shadow"), gender = Gender.FEMALE, mentionCount = 5),
            CharacterProfile("Marcus", aliases = listOf("Shadow"), gender = Gender.MALE, mentionCount = 5)
        )
        val quotes = listOf(
            QuoteExportEntry(0, 0, "Hello.", "", "", "Narrator", sentenceIndices = listOf(0), isMixed = false),
            QuoteExportEntry(1, 1, "Wait.", "", "", "Narrator", sentenceIndices = listOf(1), isMixed = false),
            QuoteExportEntry(2, 2, "Run!", "", "", "Elena", sentenceIndices = listOf(2), isMixed = false),
            QuoteExportEntry(3, 3, "Okay.", "", "", "Narrator", sentenceIndices = listOf(3), isMixed = false)
        )
        val current = mapOf(
            0 to SentenceSpeakerAssignment(0, "Narrator", source = AssignmentSource.AUTO),
            1 to SentenceSpeakerAssignment(1, "Narrator", source = AssignmentSource.AUTO),
            2 to SentenceSpeakerAssignment(2, "Elena", source = AssignmentSource.USER_APPROVED),
            3 to SentenceSpeakerAssignment(3, "Narrator", source = AssignmentSource.AUTO)
        )

        // Wrong hash -> rejected outright
        val wrongHash = ChapterScriptSharePack.parseAndValidate(
            rawText = """{"chapterIndex":0,"chapterContentHash":"deadbeef","lines":[{"quoteId":0,"speaker":"Elena"}]}""",
            expectedChapterIndex = 0,
            expectedContentHash = "goodhash",
            currentCast = cast,
            chapterQuotes = quotes,
            currentAssignments = current
        )
        assertTrue(wrongHash is ChapterScriptSharePack.ImportResult.Invalid)

        // Valid hash with: valid q0, duplicate conflict q1, USER_APPROVED conflict q2, ambiguous alias "Shadow" on q3
        val mixedReply = """
            {
              "chapterIndex": 0,
              "chapterContentHash": "goodhash",
              "lines": [
                { "quoteId": 0, "speaker": "Elena" },
                { "quoteId": 1, "speaker": "Elena" },
                { "quoteId": 1, "speaker": "Marcus" },
                { "quoteId": 2, "speaker": "Marcus" },
                { "quoteId": 3, "speaker": "Shadow" }
              ]
            }
        """.trimIndent()
        val parsed = ChapterScriptSharePack.parseAndValidate(
            rawText = mixedReply,
            expectedChapterIndex = 0,
            expectedContentHash = "goodhash",
            currentCast = cast,
            chapterQuotes = quotes,
            currentAssignments = current
        )
        assertTrue(parsed is ChapterScriptSharePack.ImportResult.Ready)
        parsed as ChapterScriptSharePack.ImportResult.Ready
        assertEquals(listOf(1), parsed.duplicateConflicts)
        assertTrue(parsed.ambiguousAliases.contains("Shadow"))
        assertEquals(1, parsed.userApprovedConflictsCount)

        // Without replaceUserApproved -> q0 becomes AI_VERIFIED Elena, q2 stays USER_APPROVED Elena.
        val appliedSafe = ChapterScriptSharePack.applyUpdates(current, parsed, replaceUserApproved = false)
        assertEquals("Elena", appliedSafe[0]?.speakerName)
        assertEquals(AssignmentSource.AI_VERIFIED, appliedSafe[0]?.source)
        assertEquals("Elena", appliedSafe[2]?.speakerName)
        assertEquals(AssignmentSource.USER_APPROVED, appliedSafe[2]?.source)

        // With explicit replaceUserApproved -> q2 updates to AI_VERIFIED Marcus.
        val appliedConfirmed = ChapterScriptSharePack.applyUpdates(current, parsed, replaceUserApproved = true)
        assertEquals("Marcus", appliedConfirmed[2]?.speakerName)
        assertEquals(AssignmentSource.AI_VERIFIED, appliedConfirmed[2]?.source)
    }

    @Test
    fun concurrentWholeBookCommit_preservesApprovedScriptAndCharacterInsertedMidScan() = runBlocking {
        val fakeStore = FakeCastCommitStore(
            characters = mutableListOf(
                BookCharacterEntity(
                    id = 1L,
                    bookId = 7L,
                    canonicalName = "Minor Guard",
                    gender = CharacterVoiceCatalog.GENDER_MALE,
                    colorHex = "#112233",
                    isUserCustomized = false
                )
            ),
            scripts = mutableMapOf(
                0 to ChapterSpeakerScriptEntity(
                    id = 1L,
                    bookId = 7L,
                    chapterIndex = 0,
                    contentHash = "hash-ch0",
                    assignmentsJson = ChapterScriptSupport.serializeAssignmentsJson(
                        mapOf(0 to SentenceSpeakerAssignment(0, "Narrator", source = AssignmentSource.AUTO))
                    )
                )
            )
        )

        val staleScanResult = WholeBookCommit.ChapterResult(
            chapterIndex = 0,
            contentHash = "hash-ch0",
            assignmentsJson = ChapterScriptSupport.serializeAssignmentsJson(
                mapOf(
                    0 to SentenceSpeakerAssignment(0, "Narrator", source = AssignmentSource.AUTO),
                    1 to SentenceSpeakerAssignment(1, "Narrator", source = AssignmentSource.AUTO)
                )
            )
        )
        val staleReconciliation = CastReconciliation(
            profiles = emptyList(),
            droppedNames = listOf("Minor Guard"),
            candidates = emptyList()
        )

        WholeBookCommit.commit(
            transactional = { block ->
                // Simulate a user import landing RIGHT BEFORE the whole-book scan commits:
                // approves line 0 spoken by "Minor Guard" and line 1 as AI_VERIFIED "Elena".
                fakeStore.scripts[0] = ChapterSpeakerScriptEntity(
                    id = 1L,
                    bookId = 7L,
                    chapterIndex = 0,
                    contentHash = "hash-ch0",
                    assignmentsJson = ChapterScriptSupport.serializeAssignmentsJson(
                        mapOf(
                            0 to SentenceSpeakerAssignment(0, "Minor Guard", source = AssignmentSource.USER_APPROVED),
                            1 to SentenceSpeakerAssignment(1, "Elena", source = AssignmentSource.AI_VERIFIED)
                        )
                    )
                )
                block()
            },
            store = fakeStore,
            bookId = 7L,
            results = listOf(staleScanResult),
            readableChapters = setOf(0),
            clearScriptChapters = emptySet(),
            reconciliation = staleReconciliation,
            availableLocalVoices = emptyList(),
            localeTag = "",
            record = CastScanRecord(completedAt = 1L, chapterCount = 1, characterCount = 0, contentSignature = "sig")
        )

        // Character referenced by USER_APPROVED line must NOT have been deleted by stale scan.
        assertTrue(
            "USER_APPROVED speaker must survive stale whole-book drop",
            fakeStore.characters.any { it.canonicalName == "Minor Guard" }
        )
        val merged = ChapterScriptSupport.parseAssignmentsJson(fakeStore.scripts.getValue(0).assignmentsJson)
        assertEquals("Minor Guard", merged[0]?.speakerName)
        assertEquals(AssignmentSource.USER_APPROVED, merged[0]?.source)
        assertEquals("Elena", merged[1]?.speakerName)
        assertEquals(AssignmentSource.AI_VERIFIED, merged[1]?.source)
    }

    @Test
    fun realParserToAttribution_handlesRepeatedQuotesInlineFormattingAndZeroWidthChars() {
        val rawHtml = """
            <html><body>
              <p>&ldquo;<em>Yes</em>.&rdquo; \u200BAlice\uFEFF said.</p>
              <p>&ldquo;<b>Yes</b>.&rdquo; Bob replied.</p>
              <p>&ldquo;Yes.&rdquo;</p>
              <p>&ldquo;1234. 567. 890.&rdquo; Alice added.</p>
            </body></html>
        """.trimIndent()
            .replace("\\u200B", "\u200B")
            .replace("\\uFEFF", "\uFEFF")

        val payload = EpubParser.buildWebChapterPayload(
            chapterIndex = 0,
            chapterTitle = "Test Chapter",
            chapterHref = "chapter1.xhtml",
            rawHtml = rawHtml
        )
        assertTrue("Parser must emit sentences", payload.sentences.isNotEmpty())

        val cast = listOf(
            CharacterProfile(canonicalName = "Alice", gender = Gender.FEMALE, mentionCount = 5),
            CharacterProfile(canonicalName = "Bob", gender = Gender.MALE, mentionCount = 5)
        )
        val result = engine.analyzeChapter(
            rawXhtml = rawHtml,
            sentences = payload.sentences,
            existingCast = cast
        )

        // Every sentence emitted by EpubParser has a matching assignment entry (IDs preserved).
        payload.sentences.forEach { sentence ->
            assertTrue(
                "Missing assignment for sentence ${sentence.globalIndex}: ${sentence.text}",
                result.sentenceSpeakers.containsKey(sentence.globalIndex)
            )
        }

        // First repeated "Yes." belongs to Alice; second belongs to Bob; third alternates back to Alice.
        val yesQuotes = result.quotes.filter { it.quoteText.trim().equals("Yes.", ignoreCase = true) }
        assertEquals(3, yesQuotes.size)
        assertEquals("Alice", yesQuotes[0].speaker)
        assertEquals("Bob", yesQuotes[1].speaker)
        assertEquals("Alice", yesQuotes[2].speaker)

        // All numeric sentences inside "1234. 567. 890." stay assigned to Alice despite inline HTML/ZWC earlier.
        val numericSentences = payload.sentences.filter {
            it.text.contains("1234") || it.text.contains("567") || it.text.contains("890")
        }
        assertTrue("Parser must emit numeric quote sentence(s)", numericSentences.isNotEmpty())
        numericSentences.forEach { s ->
            assertEquals(
                "Numeric chunk '${s.text}' must stay assigned to Alice",
                "Alice",
                result.sentenceSpeakers[s.globalIndex]?.speakerName
            )
        }
    }

    private class FakeCastCommitStore(
        val characters: MutableList<BookCharacterEntity> = mutableListOf(),
        val scripts: MutableMap<Int, ChapterSpeakerScriptEntity> = mutableMapOf()
    ) : CastCommitStore {
        private var nextId = 100L
        var savedRecord: CastScanRecord? = null

        override suspend fun getCharacters(bookId: Long): List<BookCharacterEntity> = characters.toList()
        override suspend fun deleteCharacter(id: Long) {
            characters.removeAll { it.id == id }
        }
        override suspend fun updateCharacter(character: BookCharacterEntity) {
            val idx = characters.indexOfFirst { it.id == character.id }
            if (idx >= 0) characters[idx] = character
        }
        override suspend fun insertCharacter(character: BookCharacterEntity): Long {
            val id = nextId++
            characters.add(character.copy(id = id))
            return id
        }
        override suspend fun getChapterScript(bookId: Long, chapterIndex: Int): ChapterSpeakerScriptEntity? =
            scripts[chapterIndex]
        override suspend fun getAllChapterScripts(bookId: Long): List<ChapterSpeakerScriptEntity> =
            scripts.values.toList()
        override suspend fun upsertChapterScript(script: ChapterSpeakerScriptEntity) {
            scripts[script.chapterIndex] = script
        }
        override suspend fun deleteChapterScript(bookId: Long, chapterIndex: Int) {
            scripts.remove(chapterIndex)
        }
        override fun parseAliases(aliasesJson: String): List<String> = emptyList()
        override suspend fun syncCastSnapshot(bookId: Long) = Unit
        override fun saveScanRecord(bookId: Long, record: CastScanRecord) {
            savedRecord = record
        }
    }
}
