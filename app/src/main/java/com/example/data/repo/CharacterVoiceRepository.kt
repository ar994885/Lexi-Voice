package com.example.data.repo

import android.content.Context
import com.example.attribution.CastNarrativeConfig
import com.example.attribution.CharacterCast
import com.example.attribution.CastCandidate
import com.example.attribution.CharacterCastJsonStore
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
    context: Context? = null,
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
