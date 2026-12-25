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

    private val classifier = BayesianGenderClassifier()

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

        val speakingChapterCount = HashMap<String, Int>()
        for (chapter in chapters) {
            for (key in chapter.speakingNames.map { NameLexicon.key(it) }.toSet()) {
                speakingChapterCount[key] = (speakingChapterCount[key] ?: 0) + 1
            }
        }

        val speechTagHits = HashMap<String, Int>()
        for (chapter in chapters) {
            for (profile in chapter.characters) {
                val key = NameLexicon.key(profile.canonicalName)
                if (profile.speechTagHits > 0) {
                    speechTagHits[key] = (speechTagHits[key] ?: 0) + profile.speechTagHits
                }
            }
        }

        class Aggregate(
            var name: String,
            var mentionCount: Int,
            val aliases: MutableSet<String>,
            val detectedTitles: MutableSet<String>,
            var archetype: String,
            var malePronounWeight: Double = 0.0,
            var femalePronounWeight: Double = 0.0,
            var neutralPronounWeight: Double = 0.0,
            var malePronounHits: Int = 0,
            var femalePronounHits: Int = 0,
            var legacyMaleVotes: Double = 0.0,
            var legacyFemaleVotes: Double = 0.0,
            var bestLegacyGender: Gender = Gender.NEUTRAL,
            var bestLegacyConfidence: Float = 0.5f,
            val evidenceSnippets: MutableList<String> = mutableListOf()
        ) {
            fun addSnippet(snippet: String) {
                val clean = snippet.trim().take(MAX_SNIPPET_CHARS)
                if (clean.length < 8) return
                if (evidenceSnippets.any { it.equals(clean, ignoreCase = true) }) return
                if (evidenceSnippets.size < MAX_SNIPPETS_PER_CHARACTER) {
                    evidenceSnippets.add(clean)
                }
            }

            fun resolveGenderAndConfidence(): Pair<Gender, Float> {
                val hasRawPronouns = (malePronounWeight + femalePronounWeight) > 0.0
                if (hasRawPronouns) {
                    val decision = classifier.classifyFromTotals(
                        canonicalName = name,
                        detectedTitles = detectedTitles,
                        femaleWeight = femalePronounWeight,
                        maleWeight = malePronounWeight,
                        neutralWeight = neutralPronounWeight,
                        prior = null
                    )
                    return decision.gender to decision.confidence
                }
                // Check strong honorific/lexicon prior first when raw pronoun totals are absent.
                val titleDecision = classifier.classifyFromTotals(
                    canonicalName = name,
                    detectedTitles = detectedTitles,
                    femaleWeight = 0.0,
                    maleWeight = 0.0,
                    neutralWeight = neutralPronounWeight,
                    prior = null
                )
                if (titleDecision.honorificLogOdds != 0.0) {
                    return titleDecision.gender to titleDecision.confidence
                }
                // Fallback for synthetic / legacy chapter entries carrying only per-chapter gender+confidence:
                // aggregate weighted chapter votes instead of letting one noisy 0.99 chapter win.
                val totalVotes = legacyMaleVotes + legacyFemaleVotes
                if (totalVotes > 0.0) {
                    val femaleShare = legacyFemaleVotes / totalVotes
                    return when {
                        femaleShare >= 0.62 -> Gender.FEMALE to femaleShare.toFloat().coerceIn(0.55f, 0.95f)
                        femaleShare <= 0.38 -> Gender.MALE to (1.0 - femaleShare).toFloat().coerceIn(0.55f, 0.95f)
                        else -> Gender.NEUTRAL to maxOf(femaleShare, 1.0 - femaleShare).toFloat().coerceIn(0.5f, 0.61f)
                    }
                }
                return bestLegacyGender to bestLegacyConfidence.coerceIn(0.5f, 0.95f)
            }
        }

        val aggregates = linkedMapOf<String, Aggregate>()
        for (chapter in chapters) {
            for (profile in chapter.characters) {
                val key = NameLexicon.key(profile.canonicalName)
                if (key in ignoredKeys) continue
                val agg = aggregates.getOrPut(key) {
                    Aggregate(
                        name = profile.canonicalName,
                        mentionCount = 0,
                        aliases = linkedSetOf(),
                        detectedTitles = linkedSetOf(),
                        archetype = profile.archetype
                    )
                }
                agg.mentionCount += profile.mentionCount
                agg.aliases.addAll(profile.aliases)
                NameLexicon.extractLeadingHonorific(profile.canonicalName)?.let { agg.detectedTitles.add(it) }
                agg.malePronounWeight += profile.malePronounWeight.coerceAtLeast(0.0)
                agg.femalePronounWeight += profile.femalePronounWeight.coerceAtLeast(0.0)
                agg.neutralPronounWeight += profile.neutralPronounWeight.coerceAtLeast(0.0)
                agg.malePronounHits += profile.malePronounHits.coerceAtLeast(0)
                agg.femalePronounHits += profile.femalePronounHits.coerceAtLeast(0)
                profile.evidenceSnippets.forEach { agg.addSnippet(it) }

                val voteWeight = profile.confidence.coerceIn(0.5f, 0.95f).toDouble()
                when (profile.gender) {
                    Gender.FEMALE -> agg.legacyFemaleVotes += voteWeight
                    Gender.MALE -> agg.legacyMaleVotes += voteWeight
                    else -> Unit
                }
                if (profile.gender != Gender.NEUTRAL && profile.confidence > agg.bestLegacyConfidence) {
                    agg.bestLegacyGender = profile.gender
                    agg.bestLegacyConfidence = profile.confidence.coerceIn(0.5f, 0.95f)
                }
                if (agg.archetype.isBlank()) agg.archetype = profile.archetype
            }
        }

        // Balanced cross-chapter consolidation: merge exact title-stripped duplicates
        // (e.g. `General Shen Xiao` + `Shen Xiao`) when neither is user-owned and genders agree.
        val canonicalRedirect = HashMap<String, String>()
        val bareByStripped = aggregates.entries
            .filter { (key, agg) ->
                val stripped = NameLexicon.stripLeadingHonorific(agg.name)
                stripped.equals(agg.name, ignoreCase = true) && !NameLexicon.isGenericRoleName(agg.name) && key !in ignoredKeys
            }
            .associateBy { (_, agg) -> NameLexicon.key(agg.name) }

        for ((key, agg) in aggregates.entries.toList()) {
            if (key in userKeys || key in ignoredKeys) continue
            val stripped = NameLexicon.stripLeadingHonorific(agg.name)
            if (stripped.equals(agg.name, ignoreCase = true)) continue
            val targetEntry = bareByStripped[NameLexicon.key(stripped)] ?: continue
            val targetKey = targetEntry.key
            if (targetKey == key) continue
            val gCand = agg.resolveGenderAndConfidence().first
            val gTarget = targetEntry.value.resolveGenderAndConfidence().first
            val conflict = (gCand == Gender.MALE && gTarget == Gender.FEMALE) ||
                (gCand == Gender.FEMALE && gTarget == Gender.MALE)
            if (conflict) continue

            val target = targetEntry.value
            target.mentionCount += agg.mentionCount
            target.aliases.add(agg.name)
            target.aliases.addAll(agg.aliases)
            target.detectedTitles.addAll(agg.detectedTitles)
            target.malePronounWeight += agg.malePronounWeight
            target.femalePronounWeight += agg.femalePronounWeight
            target.neutralPronounWeight += agg.neutralPronounWeight
            target.malePronounHits += agg.malePronounHits
            target.femalePronounHits += agg.femalePronounHits
            target.legacyMaleVotes += agg.legacyMaleVotes
            target.legacyFemaleVotes += agg.legacyFemaleVotes
            agg.evidenceSnippets.forEach { target.addSnippet(it) }
            speechTagHits[targetKey] = (speechTagHits[targetKey] ?: 0) + (speechTagHits[key] ?: 0)
            speakingChapterCount[targetKey] = maxOf(
                speakingChapterCount[targetKey] ?: 0,
                speakingChapterCount[key] ?: 0
            )
            canonicalRedirect[key] = targetKey
            aggregates.remove(key)
        }

        val effectiveSpeakingKeys = speakingKeys.map { canonicalRedirect[it] ?: it }.toSet()

        val profiles = mutableListOf<CharacterProfile>()
        val keptKeys = mutableSetOf<String>()

        fun keep(key: String, name: String) {
            val saved = savedByKey[key]
            val aggregate = aggregates[key]
            val userOwned = key in userKeys

            val resolvedPair = aggregate?.resolveGenderAndConfidence()
            // A hand-set gender is a decision, not a guess: never overwrite it.
            val gender = when {
                userOwned && saved != null && saved.gender != Gender.NEUTRAL -> saved.gender
                resolvedPair != null && resolvedPair.first != Gender.NEUTRAL -> resolvedPair.first
                saved != null -> saved.gender
                else -> Gender.NEUTRAL
            }
            val confidence = if (userOwned && saved != null) {
                saved.confidence.coerceIn(0.5f, 0.99f)
            } else {
                CastConfidence.of(
                    resolvedPair?.second ?: saved?.confidence ?: 0.5f,
                    aggregate?.mentionCount ?: saved?.mentionCount ?: 0,
                    speechTagHits[key] ?: 0
                ).coerceAtMost(0.98f)
            }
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
                    assignedVoiceId = saved?.assignedVoiceId.orEmpty(),
                    assignedEnginePackage = saved?.assignedEnginePackage.orEmpty(),
                    assignedLocaleTag = saved?.assignedLocaleTag.orEmpty(),
                    colorHex = saved?.colorHex.orEmpty(),
                    speechTagHits = speechTagHits[key] ?: saved?.speechTagHits ?: 0,
                    malePronounWeight = aggregate?.malePronounWeight ?: saved?.malePronounWeight ?: 0.0,
                    femalePronounWeight = aggregate?.femalePronounWeight ?: saved?.femalePronounWeight ?: 0.0,
                    neutralPronounWeight = aggregate?.neutralPronounWeight ?: saved?.neutralPronounWeight ?: 0.0,
                    malePronounHits = aggregate?.malePronounHits ?: saved?.malePronounHits ?: 0,
                    femalePronounHits = aggregate?.femalePronounHits ?: saved?.femalePronounHits ?: 0,
                    evidenceSnippets = (aggregate?.evidenceSnippets.orEmpty() + saved?.evidenceSnippets.orEmpty())
                        .distinctBy { it.lowercase(java.util.Locale.ROOT) }
                        .take(MAX_SNIPPETS_PER_CHARACTER)
                )
            )
            keptKeys.add(key)
        }

        // Saved characters first, so their spelling of the name wins.
        for ((key, saved) in savedByKey) {
            if (key in ignoredKeys) continue
            if (key in canonicalRedirect) continue
            val userOwned = key in userKeys
            val keepBecauseUnreadable = !trustChapterCoverage
            val chaptersSpoken = speakingChapterCount[key] ?: 0
            val proven = chaptersSpoken >= requiredSpeakingChapters
            // An organisation or a place is never a character, however long it has been in the
            // cast: "Zhou Family" is a faction whether or not a bad attribution gave it a line.
            val kind = NameLexicon.classifyKind(saved.canonicalName, chaptersSpoken)
            val notACharacter = kind == NameKind.FACTION || kind == NameKind.PLACE ||
                NameLexicon.isGenericRoleName(saved.canonicalName)
            // Grammar, not vocabulary: a person is named in speech tags, a thing is not. A title
            // ("Elder Xu") is accepted in place of the tag count, because titles are reliable.
            val behavesLikeASpeaker = (speechTagHits[key] ?: 0) >= requiredSpeechTags ||
                NameLexicon.hasTitleToken(saved.canonicalName) ||
                (chapters.size <= 2 && chaptersSpoken >= 1)
            if (userOwned || keepBecauseUnreadable || (proven && !notACharacter && behavesLikeASpeaker)) {
                keep(key, saved.canonicalName)
            }
        }
        // Then characters the scan found that are not saved yet.
        for ((key, aggregate) in aggregates) {
            if (key in keptKeys) continue
            if (key !in effectiveSpeakingKeys) continue
            val chaptersSpoken = speakingChapterCount[key] ?: 0
            if (chaptersSpoken < requiredSpeakingChapters) continue
            val kind = NameLexicon.classifyKind(aggregate.name, chaptersSpoken)
            if (kind == NameKind.FACTION || kind == NameKind.PLACE) continue
            if (NameLexicon.isGenericRoleName(aggregate.name)) continue
            val behavesLikeASpeaker = (speechTagHits[key] ?: 0) >= requiredSpeechTags ||
                NameLexicon.hasTitleToken(aggregate.name) ||
                (chapters.size <= 2 && chaptersSpoken >= 1)
            if (!behavesLikeASpeaker) continue
            keep(key, aggregate.name)
        }

        // Global alias uniqueness enforcement: any alias claimed by 2+ distinct canonical
        // characters (e.g. shared surname or title like `Emperor Ji` / `General Shen`) is
        // stripped from all of them so it cannot cross-contaminate voice or identity.
        val aliasOwners = HashMap<String, MutableSet<String>>()
        for (profile in profiles) {
            val ownerKey = NameLexicon.key(profile.canonicalName)
            for (alias in profile.aliases) {
                aliasOwners.getOrPut(NameLexicon.key(alias)) { mutableSetOf() }.add(ownerKey)
            }
        }
        val collidingAliasKeys = aliasOwners.filterValues { it.size > 1 }.keys
        val deduplicatedProfiles = if (collidingAliasKeys.isEmpty()) {
            profiles
        } else {
            profiles.map { profile ->
                val filteredAliases = profile.aliases.filterNot { alias ->
                    NameLexicon.key(alias) in collidingAliasKeys
                }
                if (filteredAliases.size == profile.aliases.size) profile else profile.copy(aliases = filteredAliases)
            }
        }

        val dropped = savedCast
            .map { it.canonicalName }
            .filter {
                val key = NameLexicon.key(it)
                key !in keptKeys && key !in ignoredKeys && key !in canonicalRedirect
            }

        val candidateMap = linkedMapOf<String, CastCandidate>()
        for (chapter in chapters) {
            for (candidate in chapter.candidates) {
                val key = NameLexicon.key(candidate.canonicalName)
                if (key in keptKeys || key in ignoredKeys || key in canonicalRedirect) continue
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

        // Names that spoke (or were generic roles) but were not auto-promoted are offered for review.
        for ((key, aggregate) in aggregates) {
            if (key in keptKeys || key in ignoredKeys || key in candidateMap) continue
            if (key !in effectiveSpeakingKeys) continue
            val chaptersSpoken = speakingChapterCount[key] ?: 0
            val (g, conf) = aggregate.resolveGenderAndConfidence()
            candidateMap[key] = CastCandidate(
                canonicalName = aggregate.name,
                gender = g,
                confidence = conf,
                mentionCount = aggregate.mentionCount,
                triggerLine = aggregate.evidenceSnippets.firstOrNull()
                    ?: "Spoke in $chaptersSpoken of ${chapters.size} chapters, " +
                    "${speechTagHits[key] ?: 0} beside a speech verb"
            )
        }

        return CastReconciliation(
            profiles = deduplicatedProfiles.sortedWith(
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
    private const val MAX_SNIPPET_CHARS = 220
    private const val MAX_SNIPPETS_PER_CHARACTER = 5
    private const val MIN_SPEAKING_CHAPTERS = 2
    private const val MIN_SPEECH_TAGS = 2
}
