package com.example.data.repo

import android.content.Context
import com.example.attribution.CastNarrativeConfig
import com.example.attribution.CharacterCast
import com.example.attribution.CastCandidate
import com.example.attribution.CastReconciliation
import com.example.attribution.CastScanRecord
import com.example.attribution.ChapterAttributionResult
import com.example.attribution.ChapterCastEvidence
import com.example.attribution.WholeBookScanSession
import com.example.attribution.CharacterCastJsonStore
import com.example.epub.EpubParser
import com.example.attribution.CharacterProfile
import com.example.attribution.Gender
import com.example.attribution.SpeakerAttributionEngine
import com.example.data.db.BookCharacterEntity
import com.example.data.db.ChapterSpeakerScriptEntity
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

    /**
     * Read-only lookup used during live TTS playback and audio export.
     * NEVER triggers chapter analysis automatically; returns null if the user has not
     * tapped "Analyze Chapter" for this chapter yet.
     */
    suspend fun getSavedChapterScriptOrNull(
        bookId: Long,
        chapterIndex: Int
    ): ChapterCastResult.Ready? = withContext(Dispatchers.IO) {
        if (bookId <= 0L) return@withContext null
        val cachedScript = dao.getChapterScript(bookId, chapterIndex) ?: return@withContext null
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
            if (cachedScript != null && cachedScript.contentHash == contentHash) {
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
                    CharacterVoiceCatalog.pickMultiEngineLocalVoice(
                        gender = refinedGender,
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
                    confidence = maxOf(existing.confidence, profile.confidence),
                    mentionCount = maxOf(existing.mentionCount, profile.mentionCount),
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
                val allocatedLocal = CharacterVoiceCatalog.pickMultiEngineLocalVoice(
                    gender = detectedGenderStr,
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

        val assignmentsJson = serializeAssignmentsJson(result.sentenceSpeakers)
        val existingScript = dao.getChapterScript(bookId, chapterIndex)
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

        val updatedCast = dao.getCharactersForBook(bookId)
        ChapterCastResult.Ready(
            cast = updatedCast,
            assignments = result.sentenceSpeakers,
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
            val loaded = ArrayList<LoadedChapter>(chapters.size)
            for ((index, summary) in chapters.withIndex()) {
                coroutineContext.ensureActive()
                val rawXhtml = runCatching {
                    EpubParser.loadChapterXhtmlRaw(
                        context = ctx,
                        fileKey = fileKey,
                        isDirectPath = isDirectPath,
                        chapterHref = summary.href
                    )
                }.getOrNull()
                val sentences = runCatching {
                    EpubParser.loadChapterForWebView(
                        context = ctx,
                        fileKey = fileKey,
                        isDirectPath = isDirectPath,
                        chapterIndex = index,
                        chapterHref = summary.href,
                        chapterTitle = summary.title,
                        visualRules = emptyList(),
                        bookId = bookId
                    ).sentences
                }.getOrDefault(emptyList())

                loaded.add(
                    LoadedChapter(
                        index = index,
                        href = summary.href,
                        title = summary.title,
                        rawXhtml = rawXhtml,
                        sentences = sentences,
                        contentHash = chapterContentHash(rawXhtml, sentences),
                        unreadable = rawXhtml.isNullOrBlank() && sentences.isEmpty()
                    )
                )
                WholeBookCastStateHolder.progress(index + 1, chapters.size, countCast(bookId), 0)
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
                            ignoredNames = ignoredNames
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
                WholeBookCastStateHolder.progress(position + 1, chapters.size, countCast(bookId), 0)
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
            val finalResults = ArrayList<Pair<LoadedChapter, ChapterAttributionResult>>(loaded.size)
            for ((position, chapter) in loaded.withIndex()) {
                coroutineContext.ensureActive()
                if (!chapter.unreadable) {
                    val result = runCatching {
                        attributionEngine.analyzeChapter(
                            rawXhtml = chapter.rawXhtml,
                            sentences = chapter.sentences,
                            existingCast = reconciliation.profiles,
                            narrativeConfig = narrativeConfig,
                            ignoredNames = ignoredNames
                        )
                    }.getOrNull()
                    if (result != null) finalResults.add(chapter to result)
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
            commitWholeBook(
                bookId = bookId,
                results = finalResults,
                reconciliation = reconciliation,
                availableLocalVoices = availableLocalVoices,
                localeTag = localeTag
            )

            val record = CastScanRecord(
                completedAt = System.currentTimeMillis(),
                chapterCount = chapters.size,
                characterCount = reconciliation.profiles.size,
                contentSignature = signature,
                candidates = reconciliation.candidates
            )
            jsonStore?.saveScanRecord(bookId, record)
            WholeBookCastStateHolder.completed(bookId, bookTitle, record)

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

    /**
     * The only place a whole-book scan writes.
     *
     * Called once, after every pass succeeded, so a cancelled run cannot leave export with a
     * mix of old and new chapter scripts.
     */
    private suspend fun commitWholeBook(
        bookId: Long,
        results: List<Pair<LoadedChapter, ChapterAttributionResult>>,
        reconciliation: CastReconciliation,
        availableLocalVoices: List<TtsVoiceOption>,
        localeTag: String
    ) {
        val existingRows = dao.getCharactersForBook(bookId)
        val byKey = linkedMapOf<String, BookCharacterEntity>()
        existingRows.forEach { row -> byKey[row.canonicalName.lowercase(Locale.ROOT)] = row }
        existingRows.forEach { row ->
            parseAliasesJson(row.aliasesJson).forEach { alias ->
                byKey.putIfAbsent(alias.lowercase(Locale.ROOT), row)
            }
        }

        val usedVoiceKeys = mutableMapOf<String, Int>()
        val usedEngines = mutableMapOf<String, Int>()
        existingRows.forEach { row ->
            if (row.localVoiceName.isNotBlank()) {
                val key = CharacterVoiceCatalog.voiceKey(row.localEnginePackage, row.localVoiceName)
                usedVoiceKeys[key] = (usedVoiceKeys[key] ?: 0) + 1
            }
            if (row.localEnginePackage.isNotBlank()) {
                usedEngines[row.localEnginePackage] = (usedEngines[row.localEnginePackage] ?: 0) + 1
            }
        }

        // 1. Drop what the book no longer supports. A manual character is never dropped,
        //    which the reconciler has already guaranteed; this is the belt to that braces.
        val droppedKeys = reconciliation.droppedNames
            .map { it.lowercase(Locale.ROOT) }
            .toSet()
        val deletedIds = mutableSetOf<Long>()
        if (droppedKeys.isNotEmpty()) {
            existingRows
                .filter { !it.isUserCustomized && it.canonicalName.lowercase(Locale.ROOT) in droppedKeys }
                .forEach { row ->
                    if (deletedIds.add(row.id)) dao.deleteCharacter(row.id)
                }
        }

        // 2. Upsert the reconciled cast, keeping every field the reader owns.
        var ordinal = existingRows.count {
            !it.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)
        }
        for (profile in reconciliation.profiles) {
            val key = profile.canonicalName.lowercase(Locale.ROOT)
            val existing = byKey[key]
                ?: profile.aliases.firstNotNullOfOrNull { byKey[it.lowercase(Locale.ROOT)] }

            val detectedGender = when (profile.gender) {
                Gender.MALE -> CharacterVoiceCatalog.GENDER_MALE
                Gender.FEMALE -> CharacterVoiceCatalog.GENDER_FEMALE
                else -> CharacterVoiceCatalog.GENDER_NEUTRAL
            }

            if (existing != null) {
                if (existing.id in deletedIds) continue
                val refinedGender = if (!existing.isUserCustomized &&
                    detectedGender != CharacterVoiceCatalog.GENDER_NEUTRAL
                ) {
                    detectedGender
                } else {
                    existing.gender
                }
                val mergedAliases = (parseAliasesJson(existing.aliasesJson) + profile.aliases + existing.canonicalName)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.equals(existing.canonicalName, ignoreCase = true) }
                    .distinctBy { it.lowercase(Locale.ROOT) }

                val needsVoice = !existing.isUserCustomized && existing.localVoiceName.isBlank()
                val allocated = if (needsVoice) {
                    CharacterVoiceCatalog.pickMultiEngineLocalVoice(
                        gender = refinedGender,
                        availableVoices = availableLocalVoices,
                        preferredLocaleTag = localeTag,
                        alreadyUsedVoiceKeys = usedVoiceKeys,
                        alreadyUsedEngines = usedEngines,
                        characterOrdinal = ordinal
                    )
                } else {
                    null
                }

                val updated = existing.copy(
                    canonicalName = if (existing.isUserCustomized) existing.canonicalName else profile.canonicalName,
                    aliasesJson = JSONArray(mergedAliases).toString(),
                    gender = refinedGender,
                    archetype = existing.archetype.ifBlank {
                        profile.archetype.ifBlank { "Speaking character" }
                    },
                    localVoiceName = allocated?.voiceName ?: existing.localVoiceName,
                    localEnginePackage = allocated?.enginePackage ?: existing.localEnginePackage,
                    localLocaleTag = allocated?.localeTag ?: existing.localLocaleTag,
                    pitchOffset = allocated?.pitchOffset ?: existing.pitchOffset,
                    confidence = maxOf(existing.confidence, profile.confidence),
                    mentionCount = maxOf(existing.mentionCount, profile.mentionCount)
                )
                dao.updateCharacter(updated)
                if (updated.localVoiceName.isNotBlank()) {
                    val vKey = CharacterVoiceCatalog.voiceKey(updated.localEnginePackage, updated.localVoiceName)
                    usedVoiceKeys[vKey] = (usedVoiceKeys[vKey] ?: 0) + 1
                }
                if (updated.localEnginePackage.isNotBlank()) {
                    usedEngines[updated.localEnginePackage] =
                        (usedEngines[updated.localEnginePackage] ?: 0) + 1
                }
            } else {
                val allocated = CharacterVoiceCatalog.pickMultiEngineLocalVoice(
                    gender = detectedGender,
                    availableVoices = availableLocalVoices,
                    preferredLocaleTag = localeTag,
                    alreadyUsedVoiceKeys = usedVoiceKeys,
                    alreadyUsedEngines = usedEngines,
                    characterOrdinal = ordinal
                )
                val entity = BookCharacterEntity(
                    bookId = bookId,
                    canonicalName = profile.canonicalName,
                    aliasesJson = JSONArray(profile.aliases).toString(),
                    gender = detectedGender,
                    archetype = profile.archetype.ifBlank { "Speaking character" },
                    colorHex = CharacterVoiceCatalog.pickColorHex(ordinal, isNarrator = false),
                    localVoiceName = allocated.voiceName,
                    localEnginePackage = allocated.enginePackage,
                    localLocaleTag = allocated.localeTag,
                    confidence = profile.confidence,
                    mentionCount = profile.mentionCount,
                    pitchOffset = allocated.pitchOffset,
                    rateOffset = 1.0f,
                    isUserCustomized = false,
                    firstSeenChapter = 0
                )
                val insertedId = dao.upsertCharacter(entity)
                byKey[key] = entity.copy(id = insertedId)
                if (allocated.voiceName.isNotBlank()) {
                    val vKey = CharacterVoiceCatalog.voiceKey(allocated.enginePackage, allocated.voiceName)
                    usedVoiceKeys[vKey] = (usedVoiceKeys[vKey] ?: 0) + 1
                }
                if (allocated.enginePackage.isNotBlank()) {
                    usedEngines[allocated.enginePackage] = (usedEngines[allocated.enginePackage] ?: 0) + 1
                }
                ordinal++
            }
        }

        // 3. Every chapter script, written together with the cast it was decided against.
        for ((chapter, result) in results) {
            val existingScript = dao.getChapterScript(bookId, chapter.index)
            dao.upsertChapterScript(
                ChapterSpeakerScriptEntity(
                    id = existingScript?.id ?: 0L,
                    bookId = bookId,
                    chapterIndex = chapter.index,
                    contentHash = computeChapterHash(chapter.sentences),
                    assignmentsJson = serializeAssignmentsJson(result.sentenceSpeakers),
                    analyzedAt = System.currentTimeMillis()
                )
            )
        }

        syncJsonSnapshotFromRoom(bookId)
    }

    private companion object {
        /** The review list is a shortlist, not a dump: the tail is never the interesting part. */
        const val MAX_SAVED_CANDIDATES = 60
    }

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

    /** The book's signature: every chapter, in order, by content hash. */
    private fun bookSignature(bookId: Long, chapters: List<LoadedChapter>): String {
        val digest = MessageDigest.getInstance("SHA-1")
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

        val allocatedLocal = CharacterVoiceCatalog.pickMultiEngineLocalVoice(
            gender = normGender,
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

    suspend fun deleteCharacter(character: BookCharacterEntity) = withContext(Dispatchers.IO) {
        if (character.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)) return@withContext
        dao.deleteCharacter(character.id)
        syncJsonSnapshotFromRoom(character.bookId)
    }

    suspend fun autoReassignVoices(
        bookId: Long,
        availableLocalVoices: List<TtsVoiceOption> = emptyList(),
        localeTag: String = ""
    ) = withContext(Dispatchers.IO) {
        val cast = dao.getCharactersForBook(bookId)
        val usedVoiceKeys = mutableMapOf<String, Int>()
        val usedEngines = mutableMapOf<String, Int>()
        var ordinal = 0

        for (ch in cast) {
            val isNarrator = ch.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)
            val allocatedLocal = CharacterVoiceCatalog.pickMultiEngineLocalVoice(
                gender = ch.gender,
                availableVoices = availableLocalVoices,
                preferredLocaleTag = localeTag,
                alreadyUsedVoiceKeys = usedVoiceKeys,
                alreadyUsedEngines = usedEngines,
                characterOrdinal = ordinal,
                isNarrator = isNarrator
            )
            dao.updateCharacter(
                ch.copy(
                    localVoiceName = allocatedLocal.voiceName,
                    localEnginePackage = allocatedLocal.enginePackage,
                    localLocaleTag = allocatedLocal.localeTag,
                    pitchOffset = allocatedLocal.pitchOffset,
                    isUserCustomized = false
                )
            )
            // no cloud voice to record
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

    private suspend fun syncJsonSnapshotFromRoom(bookId: Long) {
        if (bookId <= 0L || jsonStore == null) return
        val currentConfig = jsonStore.load(bookId).narrativeConfig
        val roomRows = dao.getCharactersForBook(bookId)
        val profiles = roomRows.map { row ->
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
                archetype = row.archetype,
                assignedVoiceId = row.localVoiceName,
                assignedEnginePackage = row.localEnginePackage,
                assignedLocaleTag = row.localLocaleTag,
                colorHex = row.colorHex
            )
        }
        jsonStore.save(
            CharacterCast(
                bookId = bookId,
                narrativeConfig = currentConfig,
                characters = profiles
            )
        )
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

    fun parseAssignmentsJson(raw: String): Map<Int, SentenceSpeakerAssignment> {
        if (raw.isBlank()) return emptyList<SentenceSpeakerAssignment>().associateBy { it.sentenceIndex }
        return runCatching {
            val arr = JSONArray(raw)
            val out = linkedMapOf<Int, SentenceSpeakerAssignment>()
            for (idx in 0 until arr.length()) {
                val obj = arr.optJSONObject(idx) ?: continue
                val i = obj.optInt("i", -1)
                val s = obj.optString("s", "").trim()
                val c = obj.optString("c", "").trim()
                if (i >= 0 && s.isNotBlank()) {
                    out[i] = SentenceSpeakerAssignment(sentenceIndex = i, speakerName = s, deliveryCue = c)
                }
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun serializeAssignmentsJson(assignments: Map<Int, SentenceSpeakerAssignment>): String {
        val arr = JSONArray()
        assignments.values.sortedBy { it.sentenceIndex }.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("i", item.sentenceIndex)
                    put("s", item.speakerName)
                    if (item.deliveryCue.isNotBlank()) put("c", item.deliveryCue)
                }
            )
        }
        return arr.toString()
    }

    private fun computeChapterHash(sentences: List<ReaderSentence>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        sentences.forEach { s ->
            digest.update(s.globalIndex.toString().toByteArray(Charsets.UTF_8))
            digest.update(':'.code.toByte())
            digest.update(s.text.toByteArray(Charsets.UTF_8))
            digest.update('\n'.code.toByte())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.take(32)
    }
}
