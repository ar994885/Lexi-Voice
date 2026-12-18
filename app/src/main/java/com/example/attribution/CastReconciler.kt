package com.example.attribution

/**
 * What one chapter contributed to the book-wide decision.
 *
 * This is deliberately not a cast: it is evidence. The final cast is decided once, from
 * every chapter at once, by [CastReconciler].
 */
data class ChapterCastEvidence(
    val chapterIndex: Int,
    val characters: List<CharacterProfile> = emptyList(),
    val candidates: List<CastCandidate> = emptyList(),
    /** Names this chapter proved speak (they were given a line). */
    val speakingNames: Set<String> = emptySet()
)

/** The outcome of reconciling a whole book: the cast it deserves, and what it lost. */
data class CastReconciliation(
    val profiles: List<CharacterProfile>,
    /** Saved characters with no speaking evidence anywhere in the book. */
    val droppedNames: List<String>,
    /** Names found but not promoted, across every chapter. */
    val candidates: List<CastCandidate>
)

/**
 * Decides a book's cast from every chapter at once.
 *
 * The per-chapter engine answers "who speaks in this chapter". This answers the different
 * question a whole-book scan has to answer: "who is in this book at all". A name that was
 * once promoted by an earlier, weaker rule has to be able to lose its place, which is what
 * carrying a cast forward can never do — a character already in the cast used to qualify
 * itself for the next chapter forever.
 *
 * The rules, in order:
 *  1. A character the reader owns (manually added, or edited by hand) is always kept, with
 *     their gender, voice, pitch and rate exactly as they set them.
 *  2. A character who speaks in at least one chapter is kept.
 *  3. Everything else that is only in the saved cast is dropped — it was a name, not a
 *     character — unless the scan could not read every chapter, in which case absence of
 *     evidence is not evidence and the saved cast is left alone.
 *  4. Names the reader ignored are never kept, never offered, and never resurrected.
 */
object CastReconciler {

    fun reconcile(
        chapters: List<ChapterCastEvidence>,
        savedCast: List<CharacterProfile> = emptyList(),
        /** Canonical names of characters the reader added or edited by hand. */
        userOwnedNames: Set<String> = emptySet(),
        ignoredNames: Set<String> = emptySet(),
        /** False when a chapter could not be read, which makes absence of evidence meaningless. */
        trustChapterCoverage: Boolean = true
    ): CastReconciliation {
        // The thresholds are absolute on purpose — one speaking chapter in a 400-chapter book is
        // noise — but they cannot exceed what the book can offer: a two-chapter novella has no
        // character who speaks in two chapters and carries two speech tags, so applying the floor
        // unchanged kept nobody and the whole-book cast came back empty.
        val requiredSpeakingChapters = MIN_SPEAKING_CHAPTERS.coerceAtMost((chapters.size / 2).coerceAtLeast(1))
        val requiredSpeechTags = MIN_SPEECH_TAGS.coerceAtMost((chapters.size / 2).coerceAtLeast(1))

        val ignoredKeys = ignoredNames.map { NameLexicon.key(it) }.toSet()
        val speakingKeys = chapters
            .flatMap { it.speakingNames }
            .map { NameLexicon.key(it) }
            .toSet()
        val userKeys = userOwnedNames.map { NameLexicon.key(it) }.toSet()
        val savedByKey = savedCast.associateBy { NameLexicon.key(it.canonicalName) }

        // How many chapters each name actually speaks in. One speaking line across four hundred
        // chapters is a mis-attribution, not a character, and a chapter's worth of evidence is the
        // smallest unit that can tell the two apart.
        val speakingChapterCount = HashMap<String, Int>()
        for (chapter in chapters) {
            for (key in chapter.speakingNames.map { NameLexicon.key(it) }.toSet()) {
                speakingChapterCount[key] = (speakingChapterCount[key] ?: 0) + 1
            }
        }

        // How often each name sat directly beside a speech verb. This is the syntactic test: a
        // person is named in speech tags constantly, a cultivation term never is.
        val speechTagHits = HashMap<String, Int>()
        for (chapter in chapters) {
            for (profile in chapter.characters) {
                val key = NameLexicon.key(profile.canonicalName)
                if (profile.speechTagHits > 0) {
                    speechTagHits[key] = (speechTagHits[key] ?: 0) + profile.speechTagHits
                }
            }
        }

        // One merged view of each name, across all chapters.
        class Aggregate(
            var name: String,
            var gender: Gender,
            var confidence: Float,
            var mentionCount: Int,
            val aliases: MutableSet<String>,
            var archetype: String
        )

        val aggregates = linkedMapOf<String, Aggregate>()
        for (chapter in chapters) {
            for (profile in chapter.characters) {
                val key = NameLexicon.key(profile.canonicalName)
                if (key in ignoredKeys) continue
                val existing = aggregates[key]
                if (existing == null) {
                    aggregates[key] = Aggregate(
                        name = profile.canonicalName,
                        gender = profile.gender,
                        confidence = profile.confidence,
                        mentionCount = profile.mentionCount,
                        aliases = profile.aliases.toMutableSet(),
                        archetype = profile.archetype
                    )
                } else {
                    existing.mentionCount += profile.mentionCount
                    existing.aliases.addAll(profile.aliases)
                    if (profile.gender != Gender.NEUTRAL && profile.confidence > existing.confidence) {
                        existing.gender = profile.gender
                        existing.confidence = profile.confidence
                    }
                    if (existing.archetype.isBlank()) existing.archetype = profile.archetype
                }
            }
        }

        val profiles = mutableListOf<CharacterProfile>()
        val keptKeys = mutableSetOf<String>()

        fun keep(key: String, name: String) {
            val saved = savedByKey[key]
            val aggregate = aggregates[key]
            val userOwned = key in userKeys

            // A hand-set gender is a decision, not a guess: never overwrite it.
            val gender = when {
                userOwned && saved != null && saved.gender != Gender.NEUTRAL -> saved.gender
                aggregate != null && aggregate.gender != Gender.NEUTRAL -> aggregate.gender
                saved != null -> saved.gender
                else -> Gender.NEUTRAL
            }
            val confidence = CastConfidence.of(
                maxOf(aggregate?.confidence ?: 0f, saved?.confidence ?: 0f, 0.5f),
                aggregate?.mentionCount ?: saved?.mentionCount ?: 0,
                speechTagHits[key] ?: 0
            )
            val aliases = buildList {
                aggregate?.aliases?.forEach { add(it) }
                saved?.aliases?.forEach { add(it) }
            }
                .map { it.trim() }
                .filter { it.isNotEmpty() && !NameLexicon.key(it).equals(NameLexicon.key(name), ignoreCase = true) }
                .distinctBy { NameLexicon.key(it) }

            profiles.add(
                CharacterProfile(
                    canonicalName = saved?.canonicalName?.takeIf { it.isNotBlank() } ?: name,
                    aliases = aliases,
                    gender = gender,
                    confidence = confidence,
                    // The scan's own count when there is one: it is occurrences of the name in
                    // this book, computed once. A saved count is only the fallback for a
                    // character the scan could not read a chapter for, because an old number
                    // may be the inflated one that a previous version wrote.
                    mentionCount = (aggregate?.mentionCount ?: saved?.mentionCount ?: 0)
                        .coerceAtLeast(1),
                    archetype = saved?.archetype?.takeIf { it.isNotBlank() }
                        ?: aggregate?.archetype.orEmpty(),
                    // Everything below is the reader's, and is copied through untouched.
                    assignedVoiceId = saved?.assignedVoiceId.orEmpty(),
                    assignedEnginePackage = saved?.assignedEnginePackage.orEmpty(),
                    assignedLocaleTag = saved?.assignedLocaleTag.orEmpty(),
                    colorHex = saved?.colorHex.orEmpty()
                )
            )
            keptKeys.add(key)
        }

        // Saved characters first, so their spelling of the name wins.
        for ((key, saved) in savedByKey) {
            if (key in ignoredKeys) continue
            val userOwned = key in userKeys
            val keepBecauseUnreadable = !trustChapterCoverage
            val chaptersSpoken = speakingChapterCount[key] ?: 0
            val proven = chaptersSpoken >= requiredSpeakingChapters
            // An organisation or a place is never a character, however long it has been in the
            // cast: "Zhou Family" is a faction whether or not a bad attribution gave it a line.
            val kind = NameLexicon.classifyKind(saved.canonicalName, chaptersSpoken)
            val notACharacter = kind == NameKind.FACTION || kind == NameKind.PLACE
            // Grammar, not vocabulary: a person is named in speech tags, a thing is not. A title
            // ("Elder Xu") is accepted in place of the tag count, because titles are reliable.
            val behavesLikeASpeaker = (speechTagHits[key] ?: 0) >= requiredSpeechTags ||
                NameLexicon.hasTitleToken(saved.canonicalName)
            if (userOwned || keepBecauseUnreadable || (proven && !notACharacter && behavesLikeASpeaker)) {
                keep(key, saved.canonicalName)
            }
        }
        // Then characters the scan found that are not saved yet.
        for ((key, aggregate) in aggregates) {
            if (key in keptKeys) continue
            if (key !in speakingKeys) continue
            val chaptersSpoken = speakingChapterCount[key] ?: 0
            if (chaptersSpoken < requiredSpeakingChapters) continue
            val kind = NameLexicon.classifyKind(aggregate.name, chaptersSpoken)
            if (kind == NameKind.FACTION || kind == NameKind.PLACE) continue
            val behavesLikeASpeaker = (speechTagHits[key] ?: 0) >= requiredSpeechTags ||
                NameLexicon.hasTitleToken(aggregate.name)
            if (!behavesLikeASpeaker) continue
            keep(key, aggregate.name)
        }

        val dropped = savedCast
            .map { it.canonicalName }
            .filter { NameLexicon.key(it) !in keptKeys && NameLexicon.key(it) !in ignoredKeys }

        // The review list is the union across chapters, minus anyone who made the cast.
        val candidateMap = linkedMapOf<String, CastCandidate>()
        for (chapter in chapters) {
            for (candidate in chapter.candidates) {
                val key = NameLexicon.key(candidate.canonicalName)
                if (key in keptKeys || key in ignoredKeys) continue
                if (key in candidateMap) {
                    val existing = candidateMap.getValue(key)
                    candidateMap[key] = existing.copy(
                        mentionCount = existing.mentionCount + candidate.mentionCount,
                        triggerLine = existing.triggerLine.ifBlank { candidate.triggerLine }
                    )
                } else {
                    candidateMap[key] = candidate
                }
            }
        }

        // A name that spoke, but not in enough chapters to earn a place, is offered for review
        // with the reason rather than dropped without a trace.
        for ((key, aggregate) in aggregates) {
            if (key in keptKeys || key in ignoredKeys || key in candidateMap) continue
            if (key !in speakingKeys) continue
            val chaptersSpoken = speakingChapterCount[key] ?: 0
            candidateMap[key] = CastCandidate(
                canonicalName = aggregate.name,
                gender = aggregate.gender,
                confidence = aggregate.confidence,
                mentionCount = aggregate.mentionCount,
                triggerLine = "Spoke in $chaptersSpoken of ${chapters.size} chapters, " +
                    "${speechTagHits[key] ?: 0} beside a speech verb"
            )
        }

        return CastReconciliation(
            profiles = profiles.sortedWith(
                compareByDescending<CharacterProfile> { it.mentionCount }
                    .thenBy { NameLexicon.key(it.canonicalName) }
            ),
            droppedNames = dropped,
            candidates = candidateMap.values
                .sortedWith(
                    compareByDescending<CastCandidate> { it.mentionCount }
                        .thenBy { NameLexicon.key(it.canonicalName) }
                )
                .take(MAX_CANDIDATES)
        )
    }

    private const val MAX_CANDIDATES = 60

    /**
     * Chapters a name must speak in to be a character.
     *
     * One was the old rule, and it let every one-off mis-attribution in permanently: with four
     * hundred chapters, one mistake per chapter is four hundred characters. Two is the smallest
     * number that rules out a single slip without dropping the minor cast.
     */
    private const val MIN_SPEAKING_CHAPTERS = 2

    /**
     * Times a name must sit beside a speech verb to count as a speaker.
     *
     * This is the signal that separates a person from a cultivation term, and it is grammatical
     * rather than lexical: `"…," said Chen Yuan` happens constantly, `"…," said Divine Sense`
     * never does. Two is enough to rule out one stray match.
     */
    private const val MIN_SPEECH_TAGS = 2
}
