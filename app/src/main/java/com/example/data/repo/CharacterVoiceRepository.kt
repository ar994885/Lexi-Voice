package com.example.data.repo

import android.content.Context
import com.example.attribution.CastCandidate
import com.example.attribution.CastNarrativeConfig
import com.example.attribution.CastReconciliation
import com.example.attribution.CastScanRecord
import com.example.attribution.CastVerificationPack
import com.example.attribution.ChapterCastEvidence
import com.example.attribution.ChapterScriptSharePack
import com.example.attribution.ChapterScriptSupport
import com.example.attribution.CharacterCast
import com.example.attribution.SavedCastUpgrade
import com.example.attribution.CharacterCastJsonStore
import com.example.attribution.CharacterProfile
import com.example.attribution.Gender
import com.example.attribution.NameLexicon
import com.example.attribution.SpeakerAttributionEngine
import com.example.attribution.WholeBookScanSession
import com.example.epub.EpubParser
import com.example.epub.allHrefs
import com.example.epub.continuationHrefs
import com.example.data.db.BookCharacterEntity
import androidx.room.withTransaction
import com.example.data.db.ChapterSpeakerScriptEntity
import com.example.data.db.LexiDatabase
import com.example.data.db.CharacterVoiceDao
import com.example.epub.ReaderSentence
import com.example.tts.CharacterVoiceCatalog
import com.example.tts.SentenceSpeakerAssignment
import com.example.tts.TtsVoiceOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

sealed interface ChapterCastResult {
    data class Ready(
        val cast: List<BookCharacterEntity>,
        val assignments: Map<Int, SentenceSpeakerAssignment>,
        val fromCache: Boolean,
        /** Names found but not promoted, with the line that triggered them. */
        val candidates: List<CastCandidate> = emptyList()
    ) : ChapterCastResult

    data class Error(val message: String) : ChapterCastResult
}

/**
 * Coordinates persistent per-book character rosters, chapter speaker scripts,
 * the deterministic 5-pass offline [SpeakerAttributionEngine], per-book `character_cast.json`
 * persistence, and gender-matched voice allocation across all installed Android TTS engines/locales
 * Every voice comes from an engine installed on the phone. Automatic assignment prefers
 * an offline voice and only falls back to a network one when nothing offline exists; the
 * picker lists network voices with a "Needs internet" label instead of hiding them.
 */
class CharacterVoiceRepository(
    private val dao: CharacterVoiceDao,
    // A property, not a bare constructor parameter: the whole-book scan reads it from
    // inside a method, and a non-`val` parameter is only in scope in initializers.
    private val context: Context? = null,
    /**
     * The database, for one reason: a whole-book save has to be one transaction. Null only
     * in a harness that has no database, where the save still runs in order but without
     * the rollback guarantee.
     */
    private val database: LexiDatabase? = null,
    private val attributionEngine: SpeakerAttributionEngine = SpeakerAttributionEngine(),
    private val jsonStore: CharacterCastJsonStore? = context?.filesDir?.let { CharacterCastJsonStore(it) }
        ?: runCatching { CharacterCastJsonStore(File(System.getProperty("java.io.tmpdir") ?: ".")) }.getOrNull()
) {

    fun observeCharactersForBook(bookId: Long): Flow<List<BookCharacterEntity>> =
        dao.observeCharactersForBook(bookId)

    fun observeHasChapterScript(bookId: Long, chapterIndex: Int): Flow<Boolean> =
        dao.observeHasChapterScript(bookId, chapterIndex)

    suspend fun getCharactersForBook(bookId: Long): List<BookCharacterEntity> =
        withContext(Dispatchers.IO) { dao.getCharactersForBook(bookId) }

    suspend fun getNarrativeConfig(bookId: Long): CastNarrativeConfig = withContext(Dispatchers.IO) {
        if (bookId <= 0L) return@withContext CastNarrativeConfig()
        jsonStore?.load(bookId)?.narrativeConfig ?: CastNarrativeConfig()
    }

    suspend fun saveNarrativeConfig(
        bookId: Long,
        config: CastNarrativeConfig,
        availableLocalVoices: List<TtsVoiceOption> = emptyList(),
        localeTag: String = ""
    ) = withContext(Dispatchers.IO) {
        if (bookId <= 0L) return@withContext
        val currentSnapshot = jsonStore?.load(bookId) ?: CharacterCast(bookId = bookId)
        jsonStore?.save(currentSnapshot.copy(narrativeConfig = config))

        // Sync Narrator gender with config.narratorGender if Narrator was not manually customized
        val narrator = dao.getCharacterByName(bookId, CharacterVoiceCatalog.NARRATOR_NAME)
        val targetGenderStr = when (config.narratorGender) {
            Gender.MALE -> CharacterVoiceCatalog.GENDER_MALE
            Gender.FEMALE -> CharacterVoiceCatalog.GENDER_FEMALE
            else -> CharacterVoiceCatalog.GENDER_NEUTRAL
        }
        if (narrator != null && narrator.gender != targetGenderStr) {
            val allocated = CharacterVoiceCatalog.pickMultiEngineLocalVoice(
                gender = targetGenderStr,
                availableVoices = availableLocalVoices,
                preferredLocaleTag = localeTag,
                alreadyUsedVoiceKeys = emptyMap(),
                alreadyUsedEngines = emptyMap(),
                characterOrdinal = 0,
                isNarrator = true
            )
            dao.updateCharacter(
                narrator.copy(
                    gender = targetGenderStr,
                    localVoiceName = if (narrator.isUserCustomized && narrator.localVoiceName.isNotBlank()) narrator.localVoiceName else allocated.voiceName,
                    localEnginePackage = if (narrator.isUserCustomized && narrator.localEnginePackage.isNotBlank()) narrator.localEnginePackage else allocated.enginePackage,
                    localLocaleTag = if (narrator.isUserCustomized && narrator.localLocaleTag.isNotBlank()) narrator.localLocaleTag else allocated.localeTag,
                    pitchOffset = if (narrator.isUserCustomized) narrator.pitchOffset else allocated.pitchOffset
                )
            )
        }
        syncJsonSnapshotFromRoom(bookId)
    }

    suspend fun ensureNarratorExists(
        bookId: Long,
        availableLocalVoices: List<TtsVoiceOption> = emptyList(),
        localeTag: String = ""
    ): BookCharacterEntity = withContext(Dispatchers.IO) {
        val existing = dao.getCharacterByName(bookId, CharacterVoiceCatalog.NARRATOR_NAME)
        if (existing != null) {
            // Backfill voice if empty and voices are now available
            if (existing.localVoiceName.isBlank() && availableLocalVoices.isNotEmpty()) {
                val allocated = CharacterVoiceCatalog.pickMultiEngineLocalVoice(
                    gender = existing.gender,
                    availableVoices = availableLocalVoices,
                    preferredLocaleTag = localeTag,
                    alreadyUsedVoiceKeys = emptyMap(),
                    alreadyUsedEngines = emptyMap(),
                    characterOrdinal = 0,
                    isNarrator = true
                )
                val updated = existing.copy(
                    localVoiceName = allocated.voiceName,
                    localEnginePackage = allocated.enginePackage,
                    localLocaleTag = allocated.localeTag
                )
                dao.updateCharacter(updated)
                return@withContext updated
            }
            return@withContext existing
        }

        val config = getNarrativeConfig(bookId)
        val narratorGender = when (config.narratorGender) {
            Gender.MALE -> CharacterVoiceCatalog.GENDER_MALE
            Gender.FEMALE -> CharacterVoiceCatalog.GENDER_FEMALE
            else -> CharacterVoiceCatalog.GENDER_NEUTRAL
        }

        val allocated = CharacterVoiceCatalog.pickMultiEngineLocalVoice(
            gender = narratorGender,
            availableVoices = availableLocalVoices,
            preferredLocaleTag = localeTag,
            alreadyUsedVoiceKeys = emptyMap(),
            alreadyUsedEngines = emptyMap(),
            characterOrdinal = 0,
            isNarrator = true
        )
        val narrator = BookCharacterEntity(
            bookId = bookId,
            canonicalName = CharacterVoiceCatalog.NARRATOR_NAME,
            aliasesJson = "[]",
            gender = narratorGender,
            archetype = "Primary storyteller",
            colorHex = CharacterVoiceCatalog.pickColorHex(0, isNarrator = true),
            localVoiceName = allocated.voiceName,
            localEnginePackage = allocated.enginePackage,
            localLocaleTag = allocated.localeTag,
            confidence = 1.0f,
            mentionCount = 1,
            pitchOffset = allocated.pitchOffset,
            rateOffset = 1.0f,
            isUserCustomized = false,
            firstSeenChapter = 0
        )
        val id = dao.upsertCharacter(narrator)
        narrator.copy(id = id)
    }

    /** Monotonically bumped on every cast/script write so live TTS and export caches stay fresh. */
    private val scriptCacheVersionCounter = AtomicLong(1L)
    val scriptCacheVersion: Long get() = scriptCacheVersionCounter.get()
    private fun bumpScriptCacheVersion() {
        scriptCacheVersionCounter.incrementAndGet()
    }

    /**
     * Read-only lookup used during live TTS playback and audio export.
     * NEVER triggers chapter analysis automatically; returns null if missing or if
     * [expectedContentHash] is supplied and does not match the stored pure content fingerprint.
     */
    suspend fun getSavedChapterScriptOrNull(
        bookId: Long,
        chapterIndex: Int,
        expectedContentHash: String? = null,
        expectedLegacyContentHash: String? = null
    ): ChapterCastResult.Ready? = withContext(Dispatchers.IO) {
        if (bookId <= 0L) return@withContext null
        val cachedScript = dao.getChapterScript(bookId, chapterIndex) ?: return@withContext null
        if (!expectedContentHash.isNullOrBlank() && !ChapterScriptSupport.matchesStoredContent(
                cachedScript.contentHash, expectedContentHash, expectedLegacyContentHash,
                cachedScript.assignmentsJson
            )) {
            return@withContext null
        }
        val cast = dao.getCharactersForBook(bookId)
        ChapterCastResult.Ready(
            cast = cast,
            assignments = parseAssignmentsJson(cachedScript.assignmentsJson),
            fromCache = true
        )
    }

    /**
     * Manual offline chapter analysis triggered strictly when the user taps "Analyze Chapter".
     * Runs the 5-pass pure-Kotlin [SpeakerAttributionEngine] and synchronizes Room + `character_cast.json`.
     */
    suspend fun analyzeChapterManually(
        bookId: Long,
        chapterIndex: Int,
        rawXhtml: String?,
        sentences: List<ReaderSentence>,
        availableLocalVoices: List<TtsVoiceOption> = emptyList(),
        localeTag: String = "",
        forceReanalyze: Boolean = true
    ): ChapterCastResult = withContext(Dispatchers.IO) {
        if (bookId <= 0L) {
            return@withContext ChapterCastResult.Error("Multi-voice casting requires an imported EPUB book.")
        }
        if (sentences.isEmpty() && rawXhtml.isNullOrBlank()) {
            return@withContext ChapterCastResult.Error("Chapter has no readable sentences to analyze.")
        }

        ensureNarratorExists(bookId, availableLocalVoices, localeTag)

        val contentHash = computeChapterHash(sentences)
        if (!forceReanalyze) {
            val cachedScript = dao.getChapterScript(bookId, chapterIndex)
            if (cachedScript != null && ChapterScriptSupport.matchesStoredContent(
                    cachedScript.contentHash, contentHash,
                    ChapterScriptSupport.computeLegacyChapterFingerprint(sentences), cachedScript.assignmentsJson
                )) {
                val cast = dao.getCharactersForBook(bookId)
                return@withContext ChapterCastResult.Ready(
                    cast = cast,
                    assignments = parseAssignmentsJson(cachedScript.assignmentsJson),
                    fromCache = true
                )
            }
        }

        val currentCastEntities = dao.getCharactersForBook(bookId)
        val jsonSnapshot = jsonStore?.load(bookId) ?: CharacterCast(bookId = bookId)
        val existingProfiles = mergeRoomAndJsonProfiles(currentCastEntities, jsonSnapshot.characters)

        val result = attributionEngine.analyzeChapter(
            rawXhtml = rawXhtml,
            sentences = sentences,
            existingCast = existingProfiles,
            narrativeConfig = jsonSnapshot.narrativeConfig,
            ignoredNames = jsonSnapshot.ignoredNames.toSet()
        )

        // The cloud column is not used in this build, so nothing tracks it.
        val usedVoiceKeys = mutableMapOf<String, Int>()
        val usedEngines = mutableMapOf<String, Int>()
        currentCastEntities.forEach { c ->
            if (c.localVoiceName.isNotBlank()) {
                val key = CharacterVoiceCatalog.voiceKey(c.localEnginePackage, c.localVoiceName)
                usedVoiceKeys[key] = (usedVoiceKeys[key] ?: 0) + 1
            }
            if (c.localEnginePackage.isNotBlank()) {
                usedEngines[c.localEnginePackage] = (usedEngines[c.localEnginePackage] ?: 0) + 1
            }
        }

        val existingByName = currentCastEntities.associateBy { it.canonicalName.lowercase(Locale.ROOT) }.toMutableMap()
        // Also index by existing aliases so newly merged canonical names update existing rows cleanly
        currentCastEntities.forEach { entity ->
            parseAliasesJson(entity.aliasesJson).forEach { alias ->
                val k = alias.lowercase(Locale.ROOT)
                if (k !in existingByName) existingByName[k] = entity
            }
        }

        var nonNarratorCount = currentCastEntities.count {
            !it.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)
        }

        for (profile in result.characters) {
            val key = profile.canonicalName.lowercase(Locale.ROOT)
            if (key == CharacterVoiceCatalog.NARRATOR_NAME.lowercase(Locale.ROOT)) continue

            val existing = existingByName[key]
                ?: profile.aliases.firstNotNullOfOrNull { existingByName[it.lowercase(Locale.ROOT)] }

            val detectedGenderStr = when (profile.gender) {
                Gender.MALE -> CharacterVoiceCatalog.GENDER_MALE
                Gender.FEMALE -> CharacterVoiceCatalog.GENDER_FEMALE
                else -> CharacterVoiceCatalog.GENDER_NEUTRAL
            }

            if (existing != null) {
                val mergedAliases = (parseAliasesJson(existing.aliasesJson) + profile.aliases + existing.canonicalName)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.equals(profile.canonicalName, ignoreCase = true) }
                    .distinctBy { it.lowercase(Locale.ROOT) }

                val refinedGender = if (!existing.isUserCustomized &&
                    (existing.gender == CharacterVoiceCatalog.GENDER_NEUTRAL || profile.confidence > existing.confidence) &&
                    detectedGenderStr != CharacterVoiceCatalog.GENDER_NEUTRAL
                ) {
                    detectedGenderStr
                } else {
                    existing.gender
                }

                val needsRevoice = !existing.isUserCustomized &&
                    (refinedGender != existing.gender || existing.localVoiceName.isBlank())

                val allocatedLocal = if (needsRevoice) {
                    CharacterVoiceCatalog.pickLocalVoiceForConfig(
                        gender = refinedGender,
                        config = jsonSnapshot.narrativeConfig,
                        availableVoices = availableLocalVoices,
                        preferredLocaleTag = localeTag,
                        alreadyUsedVoiceKeys = usedVoiceKeys,
                        alreadyUsedEngines = usedEngines,
                        characterOrdinal = nonNarratorCount
                    )
                } else null

                val updated = existing.copy(
                    canonicalName = if (existing.isUserCustomized) existing.canonicalName else profile.canonicalName,
                    aliasesJson = JSONArray(mergedAliases).toString(),
                    gender = refinedGender,
                    archetype = existing.archetype.ifBlank { profile.archetype.ifBlank { "Speaking character" } },
                    localVoiceName = allocatedLocal?.voiceName ?: existing.localVoiceName,
                    localEnginePackage = allocatedLocal?.enginePackage ?: existing.localEnginePackage,
                    localLocaleTag = allocatedLocal?.localeTag ?: existing.localLocaleTag,
                    // Re-analysing has to be able to repair an inflated count: the fresh number
                    // replaces the saved one instead of losing to it. Everything the reader set
                    // by hand — voice, engine, locale, pitch — is copied through untouched.
                    confidence = SavedCastUpgrade.confidence(
                        existing.confidence,
                        profile.confidence,
                        existing.isUserCustomized
                    ),
                    mentionCount = SavedCastUpgrade.mentionCount(profile.mentionCount),
                    pitchOffset = allocatedLocal?.pitchOffset ?: existing.pitchOffset
                )
                dao.updateCharacter(updated)
                existingByName[key] = updated
                // no cloud voice to record
                if (updated.localVoiceName.isNotBlank()) {
                    val vKey = CharacterVoiceCatalog.voiceKey(updated.localEnginePackage, updated.localVoiceName)
                    usedVoiceKeys[vKey] = (usedVoiceKeys[vKey] ?: 0) + 1
                }
                if (updated.localEnginePackage.isNotBlank()) {
                    usedEngines[updated.localEnginePackage] = (usedEngines[updated.localEnginePackage] ?: 0) + 1
                }
            } else {
                val allocatedLocal = CharacterVoiceCatalog.pickLocalVoiceForConfig(
                    gender = detectedGenderStr,
                    config = jsonSnapshot.narrativeConfig,
                    availableVoices = availableLocalVoices,
                    preferredLocaleTag = localeTag,
                    alreadyUsedVoiceKeys = usedVoiceKeys,
                    alreadyUsedEngines = usedEngines,
                    characterOrdinal = nonNarratorCount
                )
                val entity = BookCharacterEntity(
                    bookId = bookId,
                    canonicalName = profile.canonicalName,
                    aliasesJson = JSONArray(profile.aliases).toString(),
                    gender = detectedGenderStr,
                    archetype = profile.archetype.ifBlank { "Speaking character" },
                    colorHex = CharacterVoiceCatalog.pickColorHex(nonNarratorCount, isNarrator = false),
                    localVoiceName = allocatedLocal.voiceName,
                    localEnginePackage = allocatedLocal.enginePackage,
                    localLocaleTag = allocatedLocal.localeTag,
                    confidence = profile.confidence,
                    mentionCount = profile.mentionCount,
                    pitchOffset = allocatedLocal.pitchOffset,
                    rateOffset = 1.0f,
                    isUserCustomized = false,
                    firstSeenChapter = chapterIndex
                )
                val insertedId = dao.upsertCharacter(entity)
                existingByName[key] = entity.copy(id = insertedId)
                // no cloud voice to record
                if (allocatedLocal.voiceName.isNotBlank()) {
                    val vKey = CharacterVoiceCatalog.voiceKey(allocatedLocal.enginePackage, allocatedLocal.voiceName)
                    usedVoiceKeys[vKey] = (usedVoiceKeys[vKey] ?: 0) + 1
                }
                if (allocatedLocal.enginePackage.isNotBlank()) {
                    usedEngines[allocatedLocal.enginePackage] = (usedEngines[allocatedLocal.enginePackage] ?: 0) + 1
                }
                nonNarratorCount++
            }
        }

        val existingScript = dao.getChapterScript(bookId, chapterIndex)
        val mergedAssignments = if (existingScript != null) {
            ChapterScriptSupport.mergeAssignmentsPreservingProvenance(
                existing = parseAssignmentsJson(existingScript.assignmentsJson),
                existingContentHash = existingScript.contentHash,
                incoming = result.sentenceSpeakers,
                incomingContentHash = contentHash
            )
        } else {
            result.sentenceSpeakers
        }
        val assignmentsJson = serializeAssignmentsJson(mergedAssignments)
        dao.upsertChapterScript(
            ChapterSpeakerScriptEntity(
                id = existingScript?.id ?: 0L,
                bookId = bookId,
                chapterIndex = chapterIndex,
                contentHash = contentHash,
                assignmentsJson = assignmentsJson,
                analyzedAt = System.currentTimeMillis()
            )
        )

        syncJsonSnapshotFromRoom(bookId)
        bumpScriptCacheVersion()

        val updatedCast = dao.getCharactersForBook(bookId)
        ChapterCastResult.Ready(
            cast = updatedCast,
            assignments = mergedAssignments,
            fromCache = false,
            candidates = result.candidates
        )
    }

    /**
     * "Ignore in this book": drops a false positive from the cast and from every future
     * analysis of this book. The name is persisted in the cast snapshot, so it stays gone
     * across chapters and cold starts, and any character row it had is removed.
     */
    suspend fun ignoreCastCandidate(bookId: Long, name: String) = withContext(Dispatchers.IO) {
        val clean = name.trim()
        if (bookId <= 0L || clean.isEmpty()) return@withContext
        val snapshot = jsonStore?.load(bookId) ?: CharacterCast(bookId = bookId)
        val next = (snapshot.ignoredNames + clean).distinctBy { it.lowercase(Locale.ROOT) }
        jsonStore?.save(snapshot.copy(ignoredNames = next))

        dao.getCharactersForBook(bookId)
            .filter { it.canonicalName.equals(clean, ignoreCase = true) && !it.isUserCustomized }
            .forEach { dao.deleteCharacter(it.id) }

        // Cached scripts still name it; they are re-derived on the next analysis, and
        // until then the row simply no longer exists.
        syncJsonSnapshotFromRoom(bookId)
    }

    /**
     * Removes auto-detected characters that have never spoken in any analyzed chapter.
     *
     * Deliberately conservative: a manual character is never touched, the narrator is
     * never touched, and a kept character's voice, pitch and rate are left exactly as
     * they are — cleanup deletes dead entries, it does not re-cast the book.
     */
    suspend fun pruneWeakCharacters(bookId: Long): Int = withContext(Dispatchers.IO) {
        if (bookId <= 0L) return@withContext 0
        val characters = dao.getCharactersForBook(bookId)
        if (characters.isEmpty()) return@withContext 0

        val speakers = runCatching {
            dao.getAllChapterScripts(bookId)
                .flatMap { script -> parseAssignmentsJson(script.assignmentsJson).values }
                .map { it.speakerName.trim().lowercase(Locale.ROOT) }
                .toSet()
        }.getOrDefault(emptySet())

        var removed = 0
        for (character in characters) {
            if (character.isUserCustomized) continue
            if (character.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)) continue
            if (character.canonicalName.trim().lowercase(Locale.ROOT) in speakers) continue
            dao.deleteCharacter(character.id)
            removed++
        }
        if (removed > 0) syncJsonSnapshotFromRoom(bookId)
        removed
    }

    /** One chapter, read once and reused by both analysis passes. */
    private data class LoadedChapter(
        val index: Int,
        /**
         * Every document of the chapter, `|`-joined, not just the first.
         *
         * The book signature hashes this: when a converter splits a chapter differently, the
         * grouping changes while no chapter's text does, and the saved scan has to be re-run.
         */
        val href: String,
        val title: String,
        val rawXhtml: String?,
        val sentences: List<ReaderSentence>,
        val contentHash: String,
        /** True when the chapter could not be read at all, which makes absence of evidence meaningless. */
        val unreadable: Boolean
    )

    /**
     * Analyses every chapter of a book and decides the cast from all of them at once.
     *
     * Three passes, then one save:
     *
     *  1. **Read.** Every chapter is read and hashed by its actual text, so the "already
     *     analysed" check notices an edit that happens to keep the file the same size.
     *  2. **Evidence.** Each chapter is analysed on its own, with only the reader's own
     *     gender decisions as a prior. Nothing is written.
     *  3. **Reconcile, then assign.** [CastReconciler] decides the book's cast from the
     *     union of that evidence, and then every chapter is analysed *again* against the
     *     final cast — which is what lets chapter 12 correct an assignment chapter 1 made
     *     before it knew who anybody was.
     *
     * Only then does anything reach the database, in one block: cast rows, every chapter
     * script, the JSON snapshot and the scan record. Cancelling anywhere before that leaves
     * the previous cast and the previous scripts exactly as they were, so export can never
     * read a half-updated book.
     */
    suspend fun analyzeWholeBook(
        bookId: Long,
        fileKey: String,
        isDirectPath: Boolean,
        bookTitle: String,
        availableLocalVoices: List<TtsVoiceOption> = emptyList(),
        localeTag: String = "",
        forceReanalyze: Boolean = false
    ): WholeBookCastOutcome = withContext(Dispatchers.IO) {
        val ctx = context
            ?: return@withContext WholeBookCastOutcome.Failed("This build cannot open the book file.")
        if (bookId <= 0L || fileKey.isBlank()) {
            return@withContext WholeBookCastOutcome.Failed("Open a book before analysing it.")
        }

        val structure = runCatching {
            EpubParser.parseBookStructure(ctx, fileKey, isDirectPath, bookTitle)
        }.getOrNull()
            ?: return@withContext WholeBookCastOutcome.Failed("Could not read this book's chapters.")
        val chapters = structure.chapters
        if (chapters.isEmpty()) {
            return@withContext WholeBookCastOutcome.Failed("This book has no chapters to analyse.")
        }

        val snapshot = jsonStore?.load(bookId) ?: CharacterCast(bookId = bookId)
        val narrativeConfig = snapshot.narrativeConfig
        val ignoredNames = snapshot.ignoredNames.toSet()

        val savedRows = dao.getCharactersForBook(bookId)
        val userOwnedNames = savedRows
            .filter { it.isUserCustomized }
            .map { it.canonicalName }
            .toSet()
        val savedProfiles = mergeRoomAndJsonProfiles(savedRows, snapshot.characters)

        WholeBookCastStateHolder.start(bookId, bookTitle)
        WholeBookCastStateHolder.phase("Reading chapters", chapters.size)

        try {
            // ---- Pass 1: read and hash every chapter by its real content ----
            // Read once: nothing is written until the single save at the end, so the cast does not
            // change while the scan runs. This used to be a full cast query per chapter, twice.
            val castAtStart = countCast(bookId)
            // Every word this book also writes in lowercase. A name whose head word is in here is
            // a common noun wearing capitals, which is what "Divine Sense" and "Reincarnation Law"
            // are. Collected once, over the whole book, so the test needs no word list.
            val lowercaseCounts = HashMap<String, Int>()
            val loaded = ArrayList<LoadedChapter>(chapters.size)
            for ((index, summary) in chapters.withIndex()) {
                coroutineContext.ensureActive()
                val rawXhtml = runCatching {
                    EpubParser.loadChapterXhtmlRaw(
                        context = ctx,
                        fileKey = fileKey,
                        isDirectPath = isDirectPath,
                        chapterHref = summary.href,
                        // A split chapter is one chapter: its later fragments carry dialogue the
                        // first fragment never sees, and the hash below must cover all of them.
                        continuationHrefs = summary.continuationHrefs
                    )
                }.getOrNull()
                // Built from the markup just read, rather than opening the archive a second time
                // for the same entry: one read and one parse per chapter instead of two.
                val sentences = runCatching {
                    if (!rawXhtml.isNullOrBlank()) {
                        EpubParser.buildWebChapterPayload(
                            chapterIndex = index,
                            chapterTitle = summary.title,
                            chapterHref = summary.href,
                            rawHtml = rawXhtml,
                            visualRules = emptyList(),
                            bookId = bookId
                        ).sentences
                    } else {
                        EpubParser.loadChapterForWebView(
                            context = ctx,
                            fileKey = fileKey,
                            isDirectPath = isDirectPath,
                            chapterIndex = index,
                            chapterHref = summary.href,
                            chapterTitle = summary.title,
                            visualRules = emptyList(),
                            bookId = bookId,
                            continuationHrefs = summary.continuationHrefs
                        ).sentences
                    }
                }.getOrDefault(emptyList())

                if (!rawXhtml.isNullOrBlank()) {
                    for (match in LOWERCASE_WORD.findAll(rawXhtml)) {
                        val word = match.value
                        lowercaseCounts[word] = (lowercaseCounts[word] ?: 0) + 1
                    }
                }

                loaded.add(
                    LoadedChapter(
                        index = index,
                        href = summary.allHrefs.joinToString("|"),
                        title = summary.title,
                        rawXhtml = rawXhtml,
                        sentences = sentences,
                        contentHash = chapterContentHash(rawXhtml, sentences),
                        unreadable = rawXhtml.isNullOrBlank() && sentences.isEmpty()
                    )
                )
                WholeBookCastStateHolder.progress(index + 1, chapters.size, castAtStart, 0)
            }

            val signature = bookSignature(bookId, loaded)
            val previous = jsonStore?.loadScanRecord(bookId)
            if (!forceReanalyze && previous != null && previous.contentSignature == signature) {
                WholeBookCastStateHolder.upToDate(bookId, bookTitle, previous)
                return@withContext WholeBookCastOutcome.Completed(
                    characters = previous.characterCount,
                    candidates = previous.candidates.size,
                    chapters = previous.chapterCount,
                    upToDate = true
                )
            }

            val commonWords = lowercaseCounts
                .filterValues { it >= COMMON_WORD_FLOOR }
                .keys

            // ---- Pass 2: evidence only. Nothing is written. ----
            WholeBookCastStateHolder.phase("Finding characters", chapters.size)
            // The reader's own decisions are the only prior: a stale auto entry must not be
            // able to argue for its own survival.
            val pinnedPrior = savedProfiles.filter { profile ->
                userOwnedNames.any { it.equals(profile.canonicalName, ignoreCase = true) }
            }
            val session = WholeBookScanSession(chapters.size)
            for ((position, chapter) in loaded.withIndex()) {
                coroutineContext.ensureActive()
                if (!chapter.unreadable) {
                    val result = runCatching {
                        attributionEngine.analyzeChapter(
                            rawXhtml = chapter.rawXhtml,
                            sentences = chapter.sentences,
                            existingCast = pinnedPrior,
                            narrativeConfig = narrativeConfig,
                            ignoredNames = ignoredNames,
                            commonWords = commonWords
                        )
                    }.getOrNull()
                    if (result != null) {
                        session.record(
                            ChapterCastEvidence(
                                chapterIndex = chapter.index,
                                characters = result.characters,
                                candidates = result.candidates,
                                speakingNames = result.segments
                                    .filter { segment ->
                                        segment.isDialogue &&
                                            segment.speaker.isNotBlank() &&
                                            !segment.speaker.equals(
                                                CharacterVoiceCatalog.NARRATOR_NAME,
                                                ignoreCase = true
                                            )
                                    }
                                    .map { it.speaker }
                                    .toSet()
                            )
                        )
                    }
                }
                WholeBookCastStateHolder.progress(position + 1, chapters.size, castAtStart, 0)
            }

            val readableEveryChapter = loaded.none { it.unreadable }
            // Null means the scan was cancelled or never finished: nothing is written.
            val reconciliation = session.plan(
                savedCast = savedProfiles,
                userOwnedNames = userOwnedNames,
                ignoredNames = ignoredNames,
                trustChapterCoverage = readableEveryChapter
            ) ?: return@withContext WholeBookCastOutcome.Cancelled

            // ---- Pass 3: assign against the final cast, so a late chapter can correct an early one ----
            WholeBookCastStateHolder.phase("Assigning speakers", chapters.size)
            val readableChapters = loaded.filterNot { it.unreadable }.map { it.index }.toSet()
            val clearScriptChapters = loaded
                .filterNot { it.unreadable }
                .filter { it.sentences.isEmpty() }
                .map { it.index }
                .toSet()
            val finalResults = ArrayList<WholeBookCommit.ChapterResult>(loaded.size)
            for ((position, chapter) in loaded.withIndex()) {
                coroutineContext.ensureActive()
                if (!chapter.unreadable && chapter.sentences.isNotEmpty()) {
                    // Deliberately not swallowed. A chapter that cannot be re-assigned must
                    // abort the scan: skipping it would leave its old script in export while
                    // the book is marked complete.
                    val result = attributionEngine.analyzeChapter(
                        rawXhtml = chapter.rawXhtml,
                        sentences = chapter.sentences,
                        existingCast = reconciliation.profiles,
                        narrativeConfig = narrativeConfig,
                        ignoredNames = ignoredNames,
                        commonWords = commonWords
                    )
                    finalResults.add(
                        WholeBookCommit.ChapterResult(
                            chapterIndex = chapter.index,
                            contentHash = computeChapterHash(chapter.sentences),
                            assignmentsJson = serializeAssignmentsJson(result.sentenceSpeakers)
                        )
                    )
                }
                WholeBookCastStateHolder.progress(
                    position + 1,
                    chapters.size,
                    reconciliation.profiles.size,
                    reconciliation.candidates.size
                )
            }

            // ---- One save, after every pass has succeeded ----
            WholeBookCastStateHolder.phase("Saving", chapters.size)
            val record = CastScanRecord(
                completedAt = System.currentTimeMillis(),
                chapterCount = chapters.size,
                characterCount = reconciliation.profiles.size,
                contentSignature = signature,
                candidates = reconciliation.candidates
            )
            WholeBookCommit.commit(
                // Every database write goes through here, so a failure part-way leaves the
                // previous book untouched instead of half-updated.
                transactional = { block ->
                    val db = database
                    if (db != null) db.withTransaction { block() } else block()
                },
                store = castCommitStore(),
                bookId = bookId,
                results = finalResults,
                readableChapters = readableChapters,
                clearScriptChapters = clearScriptChapters,
                reconciliation = reconciliation,
                availableLocalVoices = availableLocalVoices,
                localeTag = localeTag,
                record = record,
                narrativeConfig = narrativeConfig
            )
            WholeBookCastStateHolder.completed(bookId, bookTitle, record)
            bumpScriptCacheVersion()

            WholeBookCastOutcome.Completed(
                characters = reconciliation.profiles.size,
                candidates = reconciliation.candidates.size,
                chapters = chapters.size,
                upToDate = false
            )
        } catch (cancelled: CancellationException) {
            // Nothing was written: the previous cast, the previous scripts and the previous
            // record are all still exactly as they were.
            WholeBookCastStateHolder.cancel()
            throw cancelled
        } catch (error: Exception) {
            val message = error.message?.takeIf { it.isNotBlank() }
                ?: "The scan stopped unexpectedly. Nothing was changed."
            WholeBookCastStateHolder.failed(bookId, bookTitle, message)
            WholeBookCastOutcome.Failed(message)
        }
    }

    /** The database, narrowed to the writes a whole-book save is allowed to make. */
    private fun castCommitStore(): CastCommitStore = object : CastCommitStore {
        override suspend fun getCharacters(bookId: Long): List<BookCharacterEntity> =
            dao.getCharactersForBook(bookId)

        override suspend fun deleteCharacter(id: Long) = dao.deleteCharacter(id)

        override suspend fun updateCharacter(character: BookCharacterEntity) =
            dao.updateCharacter(character)

        override suspend fun insertCharacter(character: BookCharacterEntity): Long =
            dao.upsertCharacter(character)

        override suspend fun getChapterScript(
            bookId: Long,
            chapterIndex: Int
        ): ChapterSpeakerScriptEntity? = dao.getChapterScript(bookId, chapterIndex)

        override suspend fun getAllChapterScripts(bookId: Long): List<ChapterSpeakerScriptEntity> =
            dao.getAllChapterScripts(bookId)

        override suspend fun upsertChapterScript(script: ChapterSpeakerScriptEntity) {
            dao.upsertChapterScript(script)
        }

        override suspend fun deleteChapterScript(bookId: Long, chapterIndex: Int) =
            dao.deleteChapterScript(bookId, chapterIndex)

        override fun parseAliases(aliasesJson: String): List<String> =
            parseAliasesJson(aliasesJson)

        // Strict on purpose: these run inside the save's transaction, so a write that
        // cannot be completed must roll the database back rather than be swallowed.
        override suspend fun syncCastSnapshot(bookId: Long) =
            syncJsonSnapshotFromRoom(bookId, strict = true)

        override fun saveScanRecord(bookId: Long, record: CastScanRecord) {
            jsonStore?.saveScanRecordStrict(bookId, record)
        }
    }

    private companion object {
        /** The review list is a shortlist, not a dump: the tail is never the interesting part. */
        const val MAX_SAVED_CANDIDATES = 60
    }

    /** Words already lowercase in the source: the book telling us what its common nouns are. */
    private val LOWERCASE_WORD = Regex("""\b[a-z][a-z'\u2019-]{2,}\b""")

    /** Lowercase occurrences before a word counts as ordinary vocabulary rather than a name. */
    private val COMMON_WORD_FLOOR = 3

    /** Characters in the saved cast, narrator excluded. */
    private suspend fun countCast(bookId: Long): Int = dao.getCharactersForBook(bookId)
        .count { !it.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true) }

    /**
     * A hash of the chapter's actual text.
     *
     * Sizes were a guess: an edit that keeps the file the same length — a name changed for
     * one of equal length, a line replaced — slipped through and the book looked unchanged.
     */
    private fun chapterContentHash(rawXhtml: String?, sentences: List<ReaderSentence>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        if (!rawXhtml.isNullOrBlank()) {
            digest.update(rawXhtml.toByteArray(Charsets.UTF_8))
        } else {
            sentences.forEach { sentence ->
                digest.update(sentence.globalIndex.toString().toByteArray(Charsets.UTF_8))
                digest.update(':'.code.toByte())
                digest.update(sentence.text.toByteArray(Charsets.UTF_8))
                digest.update('\n'.code.toByte())
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.take(32)
    }

    /** The book's signature: pipeline version + every chapter's pure content fingerprint. */
    private fun bookSignature(bookId: Long, chapters: List<LoadedChapter>): String {
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update(ChapterScriptSupport.ATTRIBUTION_PIPELINE_VERSION.toByteArray(Charsets.UTF_8))
        digest.update('|'.code.toByte())
        digest.update(bookId.toString().toByteArray(Charsets.UTF_8))
        chapters.forEach { chapter ->
            digest.update('|'.code.toByte())
            digest.update(chapter.href.toByteArray(Charsets.UTF_8))
            digest.update(':'.code.toByte())
            digest.update(chapter.contentHash.toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** The saved whole-book result for a book, if it finished. */
    fun loadWholeBookScan(bookId: Long): CastScanRecord? = jsonStore?.loadScanRecord(bookId)

    suspend fun getOrAnalyzeChapterScript(
        bookId: Long,
        chapterIndex: Int,
        sentences: List<ReaderSentence>,
        availableLocalVoices: List<TtsVoiceOption> = emptyList(),
        localeTag: String = "",
        forceReanalyze: Boolean = false,
        rawXhtml: String? = null
    ): ChapterCastResult = analyzeChapterManually(
        bookId = bookId,
        chapterIndex = chapterIndex,
        rawXhtml = rawXhtml,
        sentences = sentences,
        availableLocalVoices = availableLocalVoices,
        localeTag = localeTag,
        forceReanalyze = forceReanalyze
    )

    suspend fun updateCharacter(character: BookCharacterEntity) = withContext(Dispatchers.IO) {
        dao.updateCharacter(character.copy(isUserCustomized = true))
        syncJsonSnapshotFromRoom(character.bookId)
    }

    suspend fun addManualCharacter(
        bookId: Long,
        name: String,
        gender: String,
        archetype: String,
        availableLocalVoices: List<TtsVoiceOption> = emptyList(),
        localeTag: String = ""
    ): BookCharacterEntity = withContext(Dispatchers.IO) {
        val cleanName = name.trim()
        val normGender = CharacterVoiceCatalog.normalizeGender(gender)
        val existingCast = dao.getCharactersForBook(bookId)
        val usedVoiceKeys = existingCast.filter { it.localVoiceName.isNotBlank() }
            .groupingBy { CharacterVoiceCatalog.voiceKey(it.localEnginePackage, it.localVoiceName) }
            .eachCount()
        val usedEngines = existingCast.filter { it.localEnginePackage.isNotBlank() }
            .groupingBy { it.localEnginePackage }
            .eachCount()
        val ordinal = existingCast.size

        val config = getNarrativeConfig(bookId)
        val allocatedLocal = CharacterVoiceCatalog.pickLocalVoiceForConfig(
            gender = normGender,
            config = config,
            availableVoices = availableLocalVoices,
            preferredLocaleTag = localeTag,
            alreadyUsedVoiceKeys = usedVoiceKeys,
            alreadyUsedEngines = usedEngines,
            characterOrdinal = ordinal
        )
        val entity = BookCharacterEntity(
            bookId = bookId,
            canonicalName = cleanName,
            gender = normGender,
            archetype = archetype.trim().ifBlank { "Custom character" },
            colorHex = CharacterVoiceCatalog.pickColorHex(ordinal, isNarrator = false),
            localVoiceName = allocatedLocal.voiceName,
            localEnginePackage = allocatedLocal.enginePackage,
            localLocaleTag = allocatedLocal.localeTag,
            confidence = 1.0f,
            mentionCount = 1,
            pitchOffset = allocatedLocal.pitchOffset,
            rateOffset = 1.0f,
            isUserCustomized = true,
            firstSeenChapter = 0
        )
        val id = dao.upsertCharacter(entity)
        syncJsonSnapshotFromRoom(bookId)
        entity.copy(id = id)
    }

    /**
     * Merges a `character_cast.json` snapshot into this book's cast.
     *
     * Additive and non-destructive on purpose: a row the reader edited by hand
     * ([BookCharacterEntity.isUserCustomized]) is never touched, an existing row keeps the aliases
     * it already had, and a voice that was allocated on another device is kept only when that
     * engine is installed here — otherwise the row is left for auto-assign to fill.
     */
    suspend fun importCastSnapshot(bookId: Long, json: String): CastImportResult =
        withContext(Dispatchers.IO) {
            val store = jsonStore
                ?: return@withContext CastImportResult(0, 0, 0, "Cast storage is unavailable")
            val parsed = runCatching { store.parseSnapshot(json, bookId) }.getOrNull()
                ?: return@withContext CastImportResult(0, 0, 0, "That file is not a cast snapshot")

            val existing = dao.getCharactersForBook(bookId)
                .associateBy { it.canonicalName.trim().lowercase(Locale.ROOT) }
            val installed = runCatching {
                context?.packageManager?.getInstalledPackages(0)
                    ?.map { it.packageName }
                    ?.toSet()
                    .orEmpty()
            }.getOrDefault(emptySet())

            var added = 0
            var updated = 0
            var skipped = 0
            for (profile in parsed.characters) {
                val name = profile.canonicalName.trim()
                if (name.isEmpty()) continue
                if (name.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)) {
                    skipped++
                    continue
                }
                val engineInstalled = profile.assignedEnginePackage.isNotEmpty() &&
                    profile.assignedEnginePackage in installed
                val row = existing[name.lowercase(Locale.ROOT)]
                if (row == null) {
                    dao.upsertCharacter(
                        BookCharacterEntity(
                            bookId = bookId,
                            canonicalName = name,
                            aliasesJson = JSONArray(profile.aliases).toString(),
                            gender = profile.gender.name,
                            archetype = profile.archetype,
                            colorHex = profile.colorHex.ifBlank {
                                CharacterVoiceCatalog.pickColorHex(added, isNarrator = false)
                            },
                            localVoiceName = if (engineInstalled) profile.assignedVoiceId else "",
                            localEnginePackage = if (engineInstalled) profile.assignedEnginePackage else "",
                            localLocaleTag = if (engineInstalled) profile.assignedLocaleTag else "",
                            confidence = profile.confidence,
                            mentionCount = profile.mentionCount,
                            isUserCustomized = true
                        )
                    )
                    added++
                } else {
                    val mergedAliases = (parseAliasesJson(row.aliasesJson) + profile.aliases)
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.equals(row.canonicalName, ignoreCase = true) }
                        .distinctBy { it.lowercase(Locale.ROOT) }
                    if (row.isUserCustomized && mergedAliases.size == parseAliasesJson(row.aliasesJson).size) {
                        skipped++
                        continue
                    }
                    dao.upsertCharacter(
                        row.copy(
                            aliasesJson = JSONArray(mergedAliases).toString(),
                            gender = if (!row.isUserCustomized && profile.gender != Gender.NEUTRAL) profile.gender.name else row.gender,
                            archetype = profile.archetype.ifBlank { row.archetype },
                            colorHex = profile.colorHex.ifBlank { row.colorHex },
                            confidence = maxOf(row.confidence, profile.confidence),
                            mentionCount = maxOf(row.mentionCount, profile.mentionCount),
                            localVoiceName = if (!row.isUserCustomized && engineInstalled) profile.assignedVoiceId else row.localVoiceName,
                            localEnginePackage = if (!row.isUserCustomized && engineInstalled) profile.assignedEnginePackage else row.localEnginePackage,
                            localLocaleTag = if (!row.isUserCustomized && engineInstalled) profile.assignedLocaleTag else row.localLocaleTag,
                            isUserCustomized = true
                        )
                    )
                    updated++
                }
            }
            if (added + updated > 0) {
                // Never wipe chapter scripts on cast import; bump version so live playback reloads.
                syncJsonSnapshotFromRoom(bookId)
                jsonStore?.clearScanRecord(bookId)
                bumpScriptCacheVersion()
            }
            CastImportResult(added, updated, skipped, "")
        }

    /**
     * Removes every character, every chapter script and both JSON snapshots for one book.
     *
     * All of it goes, in one transaction: a cast without its scripts would leave export pointing at
     * speakers that no longer exist, and a scan record left behind would make the next whole-book
     * scan answer "already analysed" over an empty cast. The narrator is put back afterwards, since
     * it is not a character the reader chose.
     */
    suspend fun clearCast(bookId: Long) = withContext(Dispatchers.IO) {
        if (bookId <= 0L) return@withContext
        suspend fun wipe() {
            for (character in dao.getCharactersForBook(bookId)) {
                dao.deleteCharacter(character.id)
            }
            for (script in dao.getAllChapterScripts(bookId)) {
                dao.deleteChapterScript(bookId, script.chapterIndex)
            }
            jsonStore?.clear(bookId)
            jsonStore?.clearScanRecord(bookId)
        }
        val db = database
        if (db != null) db.withTransaction { wipe() } else wipe()
        ensureNarratorExists(bookId)
        bumpScriptCacheVersion()
    }

    suspend fun deleteCharacter(character: BookCharacterEntity) = withContext(Dispatchers.IO) {
        if (character.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)) return@withContext
        dao.deleteCharacter(character.id)
        syncJsonSnapshotFromRoom(character.bookId)
    }

    /** Builds the compact Share-for-AI verification prompt + JSON payload with real text snippets. */
    suspend fun buildAiVerificationText(bookId: Long, bookTitle: String): String = withContext(Dispatchers.IO) {
        val roomRows = dao.getCharactersForBook(bookId)
        val snapshot = jsonStore?.load(bookId) ?: CharacterCast(bookId = bookId)
        val profiles = mergeRoomAndJsonProfiles(roomRows, snapshot.characters)
        val candidates = jsonStore?.loadScanRecord(bookId)?.candidates.orEmpty()
        CastVerificationPack.buildShareText(
            bookTitle = bookTitle,
            characters = profiles,
            candidates = candidates
        )
    }

    /** Parses an AI reply or cast snapshot into a safe categorized diff without writing anything. */
    suspend fun parseVerificationDiff(bookId: Long, rawText: String): CastVerificationPack.DiffResult =
        withContext(Dispatchers.IO) {
            val roomRows = dao.getCharactersForBook(bookId)
            val snapshot = jsonStore?.load(bookId) ?: CharacterCast(bookId = bookId)
            val profiles = mergeRoomAndJsonProfiles(roomRows, snapshot.characters)
            val userOwned = roomRows.filter { it.isUserCustomized }.map { it.canonicalName }.toSet()
            CastVerificationPack.parseAndDiff(
                rawText = rawText,
                currentCast = profiles,
                userOwnedNames = userOwned
            )
        }

    /**
     * Applies only the categories/entries the reader explicitly approved from an AI verification
     * diff or flexible Cast JSON import.
     *
     * Safeguards:
     *  - Imported aliases and merged rows are saved with `isUserCustomized = true`.
     *  - Never wipes chapter scripts; only remaps merged aliases while preserving provenance.
     *  - Never silently removes a character referenced by `USER_APPROVED` lines unless
     *    [allowRemovingApprovedCharacters] is explicitly true.
     */
    suspend fun applyVerificationDiff(
        bookId: Long,
        diff: CastVerificationPack.DiffResult.Ready,
        applyGenderUpdates: Boolean,
        applyMerges: Boolean,
        applyRemovals: Boolean,
        approvedAdditionKeys: Set<String>,
        availableLocalVoices: List<TtsVoiceOption> = emptyList(),
        localeTag: String = "",
        applyAliasAdditions: Boolean = true,
        allowRemovingApprovedCharacters: Boolean = false
    ): CastImportResult = withContext(Dispatchers.IO) {
        if (bookId <= 0L) return@withContext CastImportResult(0, 0, 0, "No book open.")
        val config = getNarrativeConfig(bookId)
        var added = 0
        var updated = 0
        var skipped = 0
        val aliasRemap = linkedMapOf<String, String>()

        suspend fun runApply() {
            val byKey = dao.getCharactersForBook(bookId)
                .associateBy { it.canonicalName.trim().lowercase(Locale.ROOT) }
                .toMutableMap()
            val allScripts = dao.getAllChapterScripts(bookId)
            val approvedSpeakerKeys = ChapterScriptSupport.collectVerifiedSpeakerKeys(
                allScripts.map { it.assignmentsJson }
            )

            if (applyGenderUpdates) {
                for (change in diff.genderUpdates) {
                    val key = change.canonicalName.trim().lowercase(Locale.ROOT)
                    val row = byKey[key] ?: continue
                    if (row.isUserCustomized || row.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)) {
                        skipped++
                        continue
                    }
                    val nextGender = change.toGender.name
                    val allocated = CharacterVoiceCatalog.pickLocalVoiceForConfig(
                        gender = nextGender,
                        config = config,
                        availableVoices = availableLocalVoices,
                        preferredLocaleTag = localeTag,
                        alreadyUsedVoiceKeys = emptyMap(),
                        alreadyUsedEngines = emptyMap(),
                        characterOrdinal = 0
                    )
                    val next = row.copy(
                        gender = nextGender,
                        localVoiceName = if (allocated.voiceName.isNotBlank()) allocated.voiceName else row.localVoiceName,
                        localEnginePackage = if (allocated.enginePackage.isNotBlank()) allocated.enginePackage else row.localEnginePackage,
                        localLocaleTag = if (allocated.localeTag.isNotBlank()) allocated.localeTag else row.localLocaleTag,
                        pitchOffset = 1.0f,
                        isUserCustomized = true
                    )
                    dao.updateCharacter(next)
                    byKey[key] = next
                    updated++
                }
            }

            if (applyAliasAdditions) {
                for (aliasAdd in diff.aliasAdditions) {
                    val key = aliasAdd.canonicalName.trim().lowercase(Locale.ROOT)
                    val row = byKey[key] ?: continue
                    if (row.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)) {
                        skipped++
                        continue
                    }
                    val mergedAliases = (parseAliasesJson(row.aliasesJson) + aliasAdd.newAliases)
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.equals(row.canonicalName, ignoreCase = true) }
                        .distinctBy { it.lowercase(Locale.ROOT) }
                    val next = row.copy(
                        aliasesJson = JSONArray(mergedAliases).toString(),
                        isUserCustomized = true
                    )
                    dao.updateCharacter(next)
                    byKey[key] = next
                    aliasAdd.newAliases.forEach { a ->
                        aliasRemap[NameLexicon.key(a)] = row.canonicalName
                    }
                    updated++
                }
            }

            if (applyMerges) {
                for (merge in diff.aliasMerges) {
                    val dupKey = merge.duplicateName.trim().lowercase(Locale.ROOT)
                    val targetKey = merge.targetCanonical.trim().lowercase(Locale.ROOT)
                    val dup = byKey[dupKey] ?: continue
                    val target = byKey[targetKey] ?: continue
                    if (dup.isUserCustomized || dup.id == target.id ||
                        dup.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)
                    ) {
                        skipped++
                        continue
                    }
                    val mergedAliases = (parseAliasesJson(target.aliasesJson) + parseAliasesJson(dup.aliasesJson) + dup.canonicalName)
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.equals(target.canonicalName, ignoreCase = true) }
                        .distinctBy { it.lowercase(Locale.ROOT) }
                    val updatedTarget = target.copy(
                        aliasesJson = JSONArray(mergedAliases).toString(),
                        mentionCount = target.mentionCount + dup.mentionCount,
                        isUserCustomized = true
                    )
                    dao.updateCharacter(updatedTarget)
                    dao.deleteCharacter(dup.id)
                    aliasRemap[NameLexicon.key(dup.canonicalName)] = updatedTarget.canonicalName
                    parseAliasesJson(dup.aliasesJson).forEach { a ->
                        aliasRemap[NameLexicon.key(a)] = updatedTarget.canonicalName
                    }
                    byKey[targetKey] = updatedTarget
                    byKey.remove(dupKey)
                    updated++
                }
            }

            if (applyRemovals) {
                val snapshot = jsonStore?.load(bookId) ?: CharacterCast(bookId = bookId)
                val nextIgnored = snapshot.ignoredNames.toMutableList()
                for (removal in diff.proposedRemovals) {
                    val key = removal.canonicalName.trim().lowercase(Locale.ROOT)
                    val row = byKey[key] ?: continue
                    val protectedByApprovedLines = NameLexicon.key(row.canonicalName) in approvedSpeakerKeys ||
                        parseAliasesJson(row.aliasesJson).any { NameLexicon.key(it) in approvedSpeakerKeys }
                    if (row.isUserCustomized ||
                        row.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true) ||
                        (protectedByApprovedLines && !allowRemovingApprovedCharacters)
                    ) {
                        skipped++
                        continue
                    }
                    dao.deleteCharacter(row.id)
                    byKey.remove(key)
                    if (nextIgnored.none { it.equals(row.canonicalName, ignoreCase = true) }) {
                        nextIgnored.add(row.canonicalName)
                    }
                    updated++
                }
                jsonStore?.save(snapshot.copy(ignoredNames = nextIgnored))
            }

            for (addition in diff.newAdditions) {
                val key = addition.canonicalName.trim().lowercase(Locale.ROOT)
                if (key !in approvedAdditionKeys || key in byKey) continue
                val normGender = CharacterVoiceCatalog.normalizeGender(addition.gender.name)
                val allocated = CharacterVoiceCatalog.pickLocalVoiceForConfig(
                    gender = normGender,
                    config = config,
                    availableVoices = availableLocalVoices,
                    preferredLocaleTag = localeTag,
                    alreadyUsedVoiceKeys = emptyMap(),
                    alreadyUsedEngines = emptyMap(),
                    characterOrdinal = byKey.size
                )
                val entity = BookCharacterEntity(
                    bookId = bookId,
                    canonicalName = addition.canonicalName.trim(),
                    aliasesJson = JSONArray(addition.aliases).toString(),
                    gender = normGender,
                    archetype = addition.reason.ifBlank { "Verified character" },
                    colorHex = CharacterVoiceCatalog.pickColorHex(byKey.size, isNarrator = false),
                    localVoiceName = allocated.voiceName,
                    localEnginePackage = allocated.enginePackage,
                    localLocaleTag = allocated.localeTag,
                    confidence = 0.85f,
                    mentionCount = 1,
                    pitchOffset = 1.0f,
                    rateOffset = 1.0f,
                    isUserCustomized = true,
                    firstSeenChapter = 0
                )
                val id = dao.upsertCharacter(entity)
                byKey[key] = entity.copy(id = id)
                added++
            }

            // Remap merged aliases in existing scripts while keeping every verified line intact.
            if (aliasRemap.isNotEmpty()) {
                for (script in allScripts) {
                    val parsed = parseAssignmentsJson(script.assignmentsJson)
                    val remapped = ChapterScriptSupport.mergeAssignmentsPreservingProvenance(
                        existing = parsed,
                        existingContentHash = script.contentHash,
                        incoming = parsed,
                        incomingContentHash = script.contentHash,
                        aliasRemap = aliasRemap
                    )
                    val nextJson = serializeAssignmentsJson(remapped)
                    if (nextJson != script.assignmentsJson) {
                        dao.upsertChapterScript(script.copy(assignmentsJson = nextJson))
                    }
                }
            }
            syncJsonSnapshotFromRoom(bookId)
        }

        val db = database
        if (db != null) db.withTransaction { runApply() } else runApply()
        if (added + updated > 0) {
            jsonStore?.clearScanRecord(bookId)
            bumpScriptCacheVersion()
        }
        CastImportResult(added = added, updated = updated, skipped = skipped)
    }

    /** Builds a hash-bound Share-for-AI verification prompt for a single chapter's quotes. */
    suspend fun buildChapterAiShareText(
        bookId: Long,
        bookTitle: String,
        chapterIndex: Int,
        chapterTitle: String,
        rawXhtml: String?,
        sentences: List<ReaderSentence>
    ): String = withContext(Dispatchers.IO) {
        val roomRows = dao.getCharactersForBook(bookId)
        val snapshot = jsonStore?.load(bookId) ?: CharacterCast(bookId = bookId)
        val profiles = mergeRoomAndJsonProfiles(roomRows, snapshot.characters)
        val contentHash = ChapterScriptSupport.computeChapterContentFingerprint(sentences)
        val result = attributionEngine.analyzeChapter(
            rawXhtml = rawXhtml,
            sentences = sentences,
            existingCast = profiles,
            narrativeConfig = snapshot.narrativeConfig,
            ignoredNames = snapshot.ignoredNames.toSet()
        )
        ChapterScriptSharePack.buildShareText(
            bookTitle = bookTitle,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            contentHash = contentHash,
            characters = profiles,
            quotes = result.quotes
        )
    }

    /** Parses and strictly validates an AI chapter script reply without modifying storage. */
    suspend fun parseChapterAiImport(
        bookId: Long,
        chapterIndex: Int,
        rawXhtml: String?,
        sentences: List<ReaderSentence>,
        rawText: String
    ): ChapterScriptSharePack.ImportResult = withContext(Dispatchers.IO) {
        val roomRows = dao.getCharactersForBook(bookId)
        val snapshot = jsonStore?.load(bookId) ?: CharacterCast(bookId = bookId)
        val profiles = mergeRoomAndJsonProfiles(roomRows, snapshot.characters)
        val contentHash = ChapterScriptSupport.computeChapterContentFingerprint(sentences)
        val savedScript = dao.getChapterScript(bookId, chapterIndex)
        val existingAssignments = if (savedScript != null && ChapterScriptSupport.matchesStoredContent(
                savedScript.contentHash, contentHash,
                ChapterScriptSupport.computeLegacyChapterFingerprint(sentences), savedScript.assignmentsJson
            )) {
            parseAssignmentsJson(savedScript.assignmentsJson)
        } else {
            emptyMap()
        }
        val analyzed = attributionEngine.analyzeChapter(
            rawXhtml = rawXhtml,
            sentences = sentences,
            existingCast = profiles,
            narrativeConfig = snapshot.narrativeConfig,
            ignoredNames = snapshot.ignoredNames.toSet()
        )
        val preview = ChapterScriptSharePack.parseAndValidate(
            rawText = rawText,
            expectedChapterIndex = chapterIndex,
            expectedContentHash = contentHash,
            currentCast = profiles,
            chapterQuotes = analyzed.quotes,
            currentAssignments = existingAssignments.ifEmpty { analyzed.sentenceSpeakers }
        )
        if (preview is ChapterScriptSharePack.ImportResult.Ready) {
            preview.copy(
                previewBookId = bookId,
                previewStoredHash = savedScript?.contentHash,
                previewStoredJson = savedScript?.assignmentsJson
            )
        } else preview
    }

    /** Applies validated AI chapter line updates as `AI_VERIFIED`, honoring `USER_APPROVED` precedence. */
    suspend fun applyChapterAiImport(
        bookId: Long,
        chapterIndex: Int,
        result: ChapterScriptSharePack.ImportResult.Ready,
        replaceUserApproved: Boolean = false
    ): Int = withContext(Dispatchers.IO) {
        if (result.previewBookId != bookId || result.chapterIndex != chapterIndex) {
            return@withContext -1
        }
        suspend fun commitPreview(): Int {
            val existingScript = dao.getChapterScript(bookId, chapterIndex)
            // A whole-book scan or edit after preview invalidates the preview. Never
            // replace a newly saved script with a stale baseline.
            if (existingScript?.contentHash != result.previewStoredHash ||
                existingScript?.assignmentsJson != result.previewStoredJson
            ) return -1
            val allowed = dao.getCharactersForBook(bookId)
                .mapTo(hashSetOf()) { NameLexicon.key(it.canonicalName) }
            allowed.add(NameLexicon.key(CharacterVoiceCatalog.NARRATOR_NAME))
            if (result.validUpdates.any { NameLexicon.key(it.speakerName) !in allowed }) return -1
            val current = result.baselineAssignments
            val next = ChapterScriptSharePack.applyUpdates(
                currentAssignments = current,
                result = result,
                replaceUserApproved = replaceUserApproved
            )
            if (next == current) return 0
            dao.upsertChapterScript(
                ChapterSpeakerScriptEntity(
                    id = existingScript?.id ?: 0L,
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    contentHash = result.contentHash,
                    assignmentsJson = serializeAssignmentsJson(next),
                    analyzedAt = System.currentTimeMillis()
                )
            )
            return result.validUpdates.count { update ->
                update.sentenceIndices.any { next[it] != current[it] }
            }
        }
        val db = database
        val applied = if (db != null) db.withTransaction { commitPreview() } else commitPreview()
        if (applied > 0) bumpScriptCacheVersion()
        applied
    }

    suspend fun autoReassignVoices(
        bookId: Long,
        availableLocalVoices: List<TtsVoiceOption> = emptyList(),
        localeTag: String = ""
    ) = withContext(Dispatchers.IO) {
        val config = getNarrativeConfig(bookId)
        val cast = dao.getCharactersForBook(bookId)
        val usedVoiceKeys = mutableMapOf<String, Int>()
        val usedEngines = mutableMapOf<String, Int>()
        var ordinal = 0

        for (ch in cast) {
            val isNarrator = ch.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)
            val allocatedLocal = CharacterVoiceCatalog.pickLocalVoiceForConfig(
                gender = ch.gender,
                config = config,
                availableVoices = availableLocalVoices,
                preferredLocaleTag = localeTag,
                alreadyUsedVoiceKeys = usedVoiceKeys,
                alreadyUsedEngines = usedEngines,
                characterOrdinal = ordinal,
                isNarrator = isNarrator
            )
            // Keep Narrator's manually picked voice if already customized; update pool voices cleanly.
            if (isNarrator && ch.isUserCustomized && ch.localVoiceName.isNotBlank()) continue
            dao.updateCharacter(
                ch.copy(
                    localVoiceName = allocatedLocal.voiceName,
                    localEnginePackage = allocatedLocal.enginePackage,
                    localLocaleTag = allocatedLocal.localeTag,
                    pitchOffset = 1.0f,
                    rateOffset = 1.0f,
                    isUserCustomized = false
                )
            )
            if (allocatedLocal.voiceName.isNotBlank()) {
                val vKey = CharacterVoiceCatalog.voiceKey(allocatedLocal.enginePackage, allocatedLocal.voiceName)
                usedVoiceKeys[vKey] = (usedVoiceKeys[vKey] ?: 0) + 1
            }
            if (allocatedLocal.enginePackage.isNotBlank()) {
                usedEngines[allocatedLocal.enginePackage] = (usedEngines[allocatedLocal.enginePackage] ?: 0) + 1
            }
            if (!isNarrator) ordinal++
        }
        syncJsonSnapshotFromRoom(bookId)
    }

    private suspend fun syncJsonSnapshotFromRoom(bookId: Long, strict: Boolean = false) {
        if (bookId <= 0L || jsonStore == null) return
        val existingSnapshot = jsonStore.load(bookId)
        val prevByName = existingSnapshot.characters.associateBy { it.canonicalName.trim().lowercase(Locale.ROOT) }
        val roomRows = dao.getCharactersForBook(bookId)
        val profiles = roomRows.map { row ->
            val prev = prevByName[row.canonicalName.trim().lowercase(Locale.ROOT)]
            CharacterProfile(
                canonicalName = row.canonicalName,
                aliases = parseAliasesJson(row.aliasesJson),
                gender = when (row.gender.uppercase(Locale.ROOT)) {
                    "MALE" -> Gender.MALE
                    "FEMALE" -> Gender.FEMALE
                    else -> Gender.NEUTRAL
                },
                confidence = row.confidence,
                mentionCount = row.mentionCount,
                speechTagHits = prev?.speechTagHits ?: 0,
                archetype = row.archetype,
                assignedVoiceId = row.localVoiceName,
                assignedEnginePackage = row.localEnginePackage,
                assignedLocaleTag = row.localLocaleTag,
                colorHex = row.colorHex,
                evidenceSnippets = prev?.evidenceSnippets.orEmpty()
            )
        }
        val snapshot = CharacterCast(
            bookId = bookId,
            narrativeConfig = existingSnapshot.narrativeConfig,
            characters = profiles,
            ignoredNames = existingSnapshot.ignoredNames
        )
        if (strict) {
            jsonStore.saveStrict(snapshot)
        } else {
            jsonStore.save(snapshot)
        }
    }

    private fun mergeRoomAndJsonProfiles(
        roomEntities: List<BookCharacterEntity>,
        jsonProfiles: List<CharacterProfile>
    ): List<CharacterProfile> {
        val byName = linkedMapOf<String, CharacterProfile>()
        jsonProfiles.forEach { p ->
            byName[p.canonicalName.lowercase(Locale.ROOT)] = p
        }
        roomEntities.forEach { row ->
            val key = row.canonicalName.lowercase(Locale.ROOT)
            val prev = byName[key]
            val aliases = (prev?.aliases.orEmpty() + parseAliasesJson(row.aliasesJson))
                .distinctBy { it.lowercase(Locale.ROOT) }
            byName[key] = CharacterProfile(
                canonicalName = row.canonicalName,
                aliases = aliases,
                gender = when (row.gender.uppercase(Locale.ROOT)) {
                    "MALE" -> Gender.MALE
                    "FEMALE" -> Gender.FEMALE
                    else -> Gender.NEUTRAL
                },
                confidence = maxOf(row.confidence, prev?.confidence ?: 0.5f),
                mentionCount = maxOf(row.mentionCount, prev?.mentionCount ?: 1),
                archetype = row.archetype,
                assignedVoiceId = row.localVoiceName,
                assignedEnginePackage = row.localEnginePackage,
                assignedLocaleTag = row.localLocaleTag,
                colorHex = row.colorHex
            )
        }
        return byName.values.toList()
    }

    fun parseAliasesJson(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { idx ->
                arr.optString(idx, "").trim().takeIf { it.isNotEmpty() }
            }
        }.getOrDefault(emptyList())
    }

    fun parseAssignmentsJson(raw: String): Map<Int, SentenceSpeakerAssignment> =
        ChapterScriptSupport.parseAssignmentsJson(raw)

    private fun serializeAssignmentsJson(assignments: Map<Int, SentenceSpeakerAssignment>): String =
        ChapterScriptSupport.serializeAssignmentsJson(assignments)

    /** Pure chapter-text fingerprint independent of [ChapterScriptSupport.ATTRIBUTION_PIPELINE_VERSION]. */
    private fun computeChapterHash(sentences: List<ReaderSentence>): String =
        ChapterScriptSupport.computeChapterContentFingerprint(sentences)
}

/** What one cast import did, and the sentence to show the reader when it went wrong. */
data class CastImportResult(
    val added: Int,
    val updated: Int,
    val skipped: Int,
    val error: String = ""
) {
    fun describe(): String = when {
        error.isNotBlank() -> error
        added == 0 && updated == 0 -> "Nothing to import: every character was already here or kept by hand."
        else -> "Imported $added new, updated $updated" + if (skipped > 0) ", skipped $skipped." else "."
    }
}
