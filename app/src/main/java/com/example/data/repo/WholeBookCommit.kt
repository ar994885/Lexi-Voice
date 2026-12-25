package com.example.data.repo

import com.example.attribution.CastNarrativeConfig
import com.example.attribution.CastReconciliation
import com.example.attribution.CastScanRecord
import com.example.attribution.ChapterScriptSupport
import com.example.attribution.Gender
import com.example.attribution.NameLexicon
import com.example.attribution.SavedCastUpgrade
import com.example.data.db.BookCharacterEntity
import com.example.data.db.ChapterSpeakerScriptEntity
import com.example.tts.CharacterVoiceCatalog
import com.example.tts.TtsVoiceOption
import org.json.JSONArray
import java.util.Locale

/**
 * The storage a whole-book save needs, narrowed to what it actually does.
 *
 * Narrow on purpose: the save is the one place that can damage a working book, so the set
 * of writes it may perform is small enough to read, and small enough to fake in a test.
 */
interface CastCommitStore {
    suspend fun getCharacters(bookId: Long): List<BookCharacterEntity>
    suspend fun deleteCharacter(id: Long)
    suspend fun updateCharacter(character: BookCharacterEntity)
    suspend fun insertCharacter(character: BookCharacterEntity): Long
    suspend fun getChapterScript(bookId: Long, chapterIndex: Int): ChapterSpeakerScriptEntity?
    suspend fun getAllChapterScripts(bookId: Long): List<ChapterSpeakerScriptEntity> = emptyList()
    suspend fun upsertChapterScript(script: ChapterSpeakerScriptEntity)
    suspend fun deleteChapterScript(bookId: Long, chapterIndex: Int)
    fun parseAliases(aliasesJson: String): List<String>

    /**
     * Rewrites the `character_cast.json` snapshot from the rows just written.
     *
     * Must throw on failure. It runs inside the save's transaction precisely so that a
     * snapshot that could not be written rolls the database back instead of leaving the
     * mirror and the rows disagreeing.
     */
    suspend fun syncCastSnapshot(bookId: Long)

    /** Writes the authoritative "this book is analysed" record. Must throw on failure. */
    fun saveScanRecord(bookId: Long, record: CastScanRecord)
}

/**
 * Writes one finished whole-book scan.
 *
 * Two guarantees, both of which used to be missing:
 *
 *  - **All or nothing.** Every database write — the characters dropped, the cast upserted,
 *    the chapter scripts replaced or cleared, the JSON snapshot — runs inside the caller's
 *    transaction. A failure anywhere rolls the lot back, so export keeps reading the
 *    previous book rather than a half-written one.
 *  - **Never a silent gap.** If a readable chapter has no result to write, the save refuses
 *    to run at all. Marking a book complete while one chapter kept its old script is the
 *    exact failure this guard exists to prevent.
 *
 * The completion record and the `character_cast.json` snapshot are written **inside** the
 * same transaction as the cast and the chapter scripts, and their failures propagate. They
 * used to be best-effort writes after the commit, which meant a full disk could leave export
 * reading the new scripts while the UI still showed the old cast, or a record claiming a
 * result that had been rolled back. Now either everything lands or nothing does.
 */
object WholeBookCommit {

    /**
     * One chapter's finished script, ready to be written.
     *
     * The hash and the serialised assignments are computed by the caller, which owns the
     * sentence model; this class only decides what reaches the database.
     */
    data class ChapterResult(
        val chapterIndex: Int,
        val contentHash: String,
        val assignmentsJson: String
    )

    class IncompleteScanException(message: String) : IllegalStateException(message)

    /**
     * @param transactional runs [block] atomically; the caller supplies the database's own
     *   transaction, or a plain pass-through when there is none.
     * @param readableChapters every chapter that had text to analyse
     * @param clearScriptChapters readable chapters with nothing to script, whose old script
     *   must be removed rather than left behind
     */
    suspend fun commit(
        transactional: suspend (suspend () -> Unit) -> Unit,
        store: CastCommitStore,
        bookId: Long,
        results: List<ChapterResult>,
        readableChapters: Set<Int>,
        clearScriptChapters: Set<Int>,
        reconciliation: CastReconciliation,
        availableLocalVoices: List<TtsVoiceOption>,
        localeTag: String,
        record: CastScanRecord,
        narrativeConfig: CastNarrativeConfig = CastNarrativeConfig()
    ) {
        val covered = results.map { it.chapterIndex }.toSet() + clearScriptChapters
        val missing = (readableChapters - covered).sorted()
        if (missing.isNotEmpty()) {
            throw IncompleteScanException(
                "Chapter ${missing.first() + 1} could not be analysed, so nothing was saved. " +
                    "The previous cast and scripts are unchanged."
            )
        }

        transactional {
            writeCast(
                store = store,
                bookId = bookId,
                reconciliation = reconciliation,
                availableLocalVoices = availableLocalVoices,
                localeTag = localeTag,
                narrativeConfig = narrativeConfig
            )
            writeScripts(
                store = store,
                bookId = bookId,
                results = results,
                clearScriptChapters = clearScriptChapters
            )
            // Both file writes belong to the same transaction as the rows they describe.
            // Snapshot first, record last: the record is the claim "this book is analysed",
            // and it must only exist if everything before it succeeded. A failure in either
            // throws, and the database rolls back with them.
            store.syncCastSnapshot(bookId)
            store.saveScanRecord(bookId, record)
        }
    }

    private suspend fun writeCast(
        store: CastCommitStore,
        bookId: Long,
        reconciliation: CastReconciliation,
        availableLocalVoices: List<TtsVoiceOption>,
        localeTag: String,
        narrativeConfig: CastNarrativeConfig
    ) {
        val existingRows = store.getCharacters(bookId)
        val byKey = linkedMapOf<String, BookCharacterEntity>()
        existingRows.forEach { row -> byKey[row.canonicalName.lowercase(Locale.ROOT)] = row }
        existingRows.forEach { row ->
            store.parseAliases(row.aliasesJson).forEach { alias ->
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

        // 1. Drop what the book no longer supports. Never delete a manual character OR a
        //    character referenced by any verified line (re-read inside the transaction).
        val allCurrentScripts = store.getAllChapterScripts(bookId)
        val approvedSpeakerKeys = ChapterScriptSupport.collectVerifiedSpeakerKeys(
            allCurrentScripts.map { it.assignmentsJson }
        )
        val droppedKeys = reconciliation.droppedNames
            .map { it.lowercase(Locale.ROOT) }
            .toSet()
        val deletedIds = mutableSetOf<Long>()
        if (droppedKeys.isNotEmpty()) {
            existingRows
                .filter { row ->
                    val nameKey = NameLexicon.key(row.canonicalName)
                    !row.isUserCustomized &&
                        row.canonicalName.lowercase(Locale.ROOT) in droppedKeys &&
                        nameKey !in approvedSpeakerKeys &&
                        store.parseAliases(row.aliasesJson).none { NameLexicon.key(it) in approvedSpeakerKeys }
                }
                .forEach { row ->
                    if (deletedIds.add(row.id)) store.deleteCharacter(row.id)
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
                val mergedAliases = (store.parseAliases(existing.aliasesJson) + profile.aliases + existing.canonicalName)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.equals(existing.canonicalName, ignoreCase = true) }
                    .distinctBy { it.lowercase(Locale.ROOT) }

                val needsVoice = !existing.isUserCustomized && existing.localVoiceName.isBlank()
                val allocated = if (needsVoice) {
                    CharacterVoiceCatalog.pickLocalVoiceForConfig(
                        gender = refinedGender,
                        config = narrativeConfig,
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
                    // The fresh analysis wins the numbers; the reader keeps the voice. Keeping
                    // the larger of the two meant a count an earlier version inflated could never
                    // be corrected by re-analysing the book.
                    confidence = SavedCastUpgrade.confidence(
                        existing.confidence,
                        profile.confidence,
                        existing.isUserCustomized
                    ),
                    mentionCount = SavedCastUpgrade.mentionCount(profile.mentionCount)
                )
                store.updateCharacter(updated)
                byKey[key] = updated
                if (updated.localVoiceName.isNotBlank()) {
                    val vKey = CharacterVoiceCatalog.voiceKey(updated.localEnginePackage, updated.localVoiceName)
                    usedVoiceKeys[vKey] = (usedVoiceKeys[vKey] ?: 0) + 1
                }
                if (updated.localEnginePackage.isNotBlank()) {
                    usedEngines[updated.localEnginePackage] =
                        (usedEngines[updated.localEnginePackage] ?: 0) + 1
                }
            } else {
                val allocated = CharacterVoiceCatalog.pickLocalVoiceForConfig(
                    gender = detectedGender,
                    config = narrativeConfig,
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
                val insertedId = store.insertCharacter(entity)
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
    }

    private suspend fun writeScripts(
        store: CastCommitStore,
        bookId: Long,
        results: List<ChapterResult>,
        clearScriptChapters: Set<Int>
    ) {
        for (chapter in results) {
            // Re-read inside the final transaction so any AI_VERIFIED or USER_APPROVED lines
            // imported while the scan was running are preserved instead of overwritten.
            val existingScript = store.getChapterScript(bookId, chapter.chapterIndex)
            val mergedJson = if (existingScript != null) {
                val merged = ChapterScriptSupport.mergeAssignmentsPreservingProvenance(
                    existing = ChapterScriptSupport.parseAssignmentsJson(existingScript.assignmentsJson),
                    existingContentHash = existingScript.contentHash,
                    incoming = ChapterScriptSupport.parseAssignmentsJson(chapter.assignmentsJson),
                    incomingContentHash = chapter.contentHash
                )
                ChapterScriptSupport.serializeAssignmentsJson(merged)
            } else {
                chapter.assignmentsJson
            }
            store.upsertChapterScript(
                ChapterSpeakerScriptEntity(
                    id = existingScript?.id ?: 0L,
                    bookId = bookId,
                    chapterIndex = chapter.chapterIndex,
                    contentHash = chapter.contentHash,
                    assignmentsJson = mergedJson,
                    analyzedAt = System.currentTimeMillis()
                )
            )
        }
        // A chapter that still exists but now has nothing to say must not keep a stale AUTO script,
        // but never delete a script holding USER_APPROVED or AI_VERIFIED entries.
        for (chapterIndex in clearScriptChapters) {
            val existing = store.getChapterScript(bookId, chapterIndex)
            if (existing != null && ChapterScriptSupport.hasVerifiedAssignments(existing.assignmentsJson)) {
                continue
            }
            store.deleteChapterScript(bookId, chapterIndex)
        }
    }
}
