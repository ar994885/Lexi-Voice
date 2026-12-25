package com.example.attribution

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min

/**
 * Pass 3: a scene-scoped sequence decoder over the dialogue turns of one scene.
 *
 * The turns of a scene form a Markov chain of speakers. Two things make this work:
 *
 *  - **Second-order transitions.** Whether "C" is plausible depends on the two speakers before it,
 *    not one: A→B→A is ordinary ping-pong, while A→B→C introduces somebody new. A first-order model
 *    cannot tell those apart, which is exactly the case where it hands a line to a third character.
 *  - **Forward-backward posteriors.** The path is decoded with Viterbi as the spec asks, but the
 *    confidence reported for each turn is its posterior probability under the same lattice. A turn
 *    with two equally likely candidates then gets ~0.5 instead of a made-up 0.68, and the UI can
 *    show an honest number.
 *
 * Everything is in log space; `NEG_INF` marks a candidate that is forbidden (a vocative addressee)
 * or contradicted by a locked anchor.
 */
internal class ViterbiSpeakerDecoder(
    /** P(speaker stays the same) across an unattributed turn boundary. */
    private val sameSpeakerProb: Double = 0.15,
    /** P(the next line is somebody other than the previous speaker) — A ↔ B ping-pong. */
    private val alternateProb: Double = 0.82,
    /** P(the next line introduces a third character who was not just speaking). */
    private val thirdPartyProb: Double = 0.03,
    /** Same, but that character was named in the narrative immediately before. */
    private val thirdPartyMentionedProb: Double = 0.45,
    /** Two quotes inside one paragraph are almost always the same utterance. */
    private val sameParagraphContinuationProb: Double = 0.88,
    /** Minimum posterior probability required before emitting an unanchored decoder guess. */
    private val abstentionThreshold: Double = 0.56
) {

    /** One dialogue turn, reduced to the facts the decoder is allowed to use. */
    internal data class Turn(
        val paragraphIndex: Int,
        /** Speaker locked by Pass 1 or Pass 2, if any. */
        val lockedSpeaker: String? = null,
        val lockedConfidence: Float = 0f,
        /** Characters addressed inside this quote; never its speaker. */
        val excluded: Set<String> = emptySet(),
        /** Characters named in this quote's own paragraph. */
        val mentionedNames: Set<String> = emptySet(),
        /** Decayed weight of nearby mentions, canonical name -> weight. */
        val mentionWeight: Map<String, Double> = emptyMap(),
        /** Gender demanded by a pronoun in the tag (`he said`), if there was one. */
        val requiredGender: Gender? = null,
        /** Characters addressed in the neighbouring turns — the likely reply partner. */
        val addressedInAdjacentTurn: Set<String> = emptySet(),
        /** True when the narrative right before this turn names the character. */
        val introducedInNarrative: Set<String> = emptySet()
    ) {
        /** True when this turn carries any direct cue beyond bare sequence position. */
        val hasLocalEvidence: Boolean
            get() = lockedSpeaker != null ||
                mentionedNames.isNotEmpty() ||
                mentionWeight.values.any { it > 0.0 } ||
                requiredGender != null ||
                addressedInAdjacentTurn.isNotEmpty() ||
                introducedInNarrative.isNotEmpty()
    }

    internal data class DecodedScene(
        val speakers: List<String?>,
        val confidences: List<Float>,
        val logProbability: Double
    )

    private val noneState = -1

    /**
     * Decodes one scene.
     *
     * @param candidates the active speaker pool for this scene
     * @param turns the scene's dialogue turns in reading order
     * @param genderOf resolved gender lookup, used to reject gender-incompatible candidates
     */
    fun decode(
        candidates: List<String>,
        turns: List<Turn>,
        genderOf: (String) -> Gender
    ): DecodedScene {
        if (candidates.isEmpty() || turns.isEmpty()) {
            return DecodedScene(List(turns.size) { null }, List(turns.size) { 0f }, 0.0)
        }
        val k = candidates.size
        val t = turns.size

        // Emission log-probabilities, normalised over the candidate pool.
        val emission = Array(t) { turn -> emissionRow(turns[turn], candidates, genderOf) }

        if (t == 1) {
            val best = emission[0].indices.maxByOrNull { emission[0][it] } ?: 0
            val posterior = exp(emission[0][best])
            val turn0 = turns[0]
            val shouldAbstain = turn0.lockedSpeaker == null &&
                (!turn0.hasLocalEvidence || posterior < abstentionThreshold)
            return if (shouldAbstain) {
                DecodedScene(listOf(null), listOf(posterior.toFloat().coerceIn(0f, 1f)), emission[0][best])
            } else {
                DecodedScene(listOf(candidates[best]), listOf(posterior.toFloat().coerceIn(0f, 1f)), emission[0][best])
            }
        }

        // dp over pairs (previous, current): (k + 1) * k states, index = a * k + b with a = noneState
        // represented as k.
        val pairCount = (k + 1) * k
        fun pairIndex(a: Int, b: Int): Int = (if (a == noneState) k else a) * k + b

        val alpha = Array(t) { DoubleArray(pairCount) { NEG_INF } }
        val backptr = Array(t) { IntArray(pairCount) { -1 } }

        for (b in 0 until k) {
            alpha[0][pairIndex(noneState, b)] = emission[0][b]
        }

        for (turn in 1 until t) {
            for (b in 0 until k) {
                val firstA = if (turn == 1) noneState else 0
                for (a in firstA until k) {
                    val prevScore = alpha[turn - 1][pairIndex(a, b)]
                    if (prevScore == NEG_INF) continue
                    val trans = transitionRow(turns, turn, a, b, candidates)
                    for (c in 0 until k) {
                        if (emission[turn][c] == NEG_INF) continue
                        val score = prevScore + trans[c] + emission[turn][c]
                        val idx = pairIndex(b, c)
                        if (score > alpha[turn][idx]) {
                            alpha[turn][idx] = score
                            backptr[turn][idx] = a
                        }
                    }
                }
            }
        }

        // Viterbi backtrack from the best final pair. A pair at turn n is
        // (speaker at n-1, speaker at n); its backpointer is the speaker at n-2.
        var bestPair = -1
        var bestScore = NEG_INF
        for (b in 0 until k) {
            for (a in 0 until k) {
                val idx = pairIndex(a, b)
                if (alpha[t - 1][idx] > bestScore) {
                    bestScore = alpha[t - 1][idx]
                    bestPair = idx
                }
            }
        }
        if (bestPair < 0) {
            // No reachable path at all: leave every turn to the sieves.
            return DecodedScene(List(t) { null }, List(t) { 0f }, 0.0)
        }
        val path = IntArray(t)
        var curA = bestPair / k
        var curB = bestPair % k
        if (curA == k) curA = noneState
        path[t - 1] = curB
        for (turn in t - 1 downTo 1) {
            // The pair at `turn` is (speaker at turn-1, speaker at turn), so its `a` is the
            // speaker at turn-1 and its backpointer is the speaker at turn-2.
            path[turn - 1] = curA
            val prevA = backptr[turn][pairIndex(curA, curB)]
            if (prevA < 0) {
                // Only reachable at the sentinel boundary; repeat the known speaker.
                for (i in turn - 2 downTo 0) path[i] = curA.coerceAtLeast(0)
                break
            }
            curB = curA
            curA = prevA
        }

        // Forward-backward over the same lattice for per-turn posteriors. beta does not depend on
        // alpha, so it is computed for every reachable pair shape, including turn 0's sentinel.
        val beta = Array(t) { DoubleArray(pairCount) { NEG_INF } }
        for (a in 0 until k) {
            for (b in 0 until k) {
                beta[t - 1][pairIndex(a, b)] = 0.0
            }
        }
        for (turn in t - 2 downTo 0) {
            val firstA = if (turn == 0) noneState else 0
            for (a in firstA until k) {
                for (b in 0 until k) {
                    val trans = transitionRow(turns, turn + 1, a, b, candidates)
                    var acc = NEG_INF
                    for (c in 0 until k) {
                        if (emission[turn + 1][c] == NEG_INF) continue
                        val nextBeta = beta[turn + 1][pairIndex(b, c)]
                        if (nextBeta == NEG_INF) continue
                        acc = logAddExp(acc, trans[c] + emission[turn + 1][c] + nextBeta)
                    }
                    beta[turn][pairIndex(a, b)] = acc
                }
            }
        }

        var logZ = NEG_INF
        for (b in 0 until k) {
            for (a in 0 until k) {
                logZ = logAddExp(logZ, alpha[t - 1][pairIndex(a, b)])
            }
        }

        val distinctLockedSpeakers = turns.mapNotNull { it.lockedSpeaker }
            .distinctBy { NameLexicon.key(it) }
        val isEstablishedTwoPersonExchange = distinctLockedSpeakers.size == 2 ||
            (distinctLockedSpeakers.size == 1 && candidates.size == 2 &&
                turns.any { it.addressedInAdjacentTurn.isNotEmpty() || it.mentionedNames.size == 2 })
        val hasAnyAnchor = distinctLockedSpeakers.isNotEmpty()
        val speakers = MutableList<String?>(t) { null }
        val confidences = MutableList(t) { 0f }
        for (turn in 0 until t) {
            val chosen = path[turn]
            var marginal = NEG_INF
            if (turn == 0) {
                val idx = pairIndex(noneState, chosen)
                if (alpha[0][idx] != NEG_INF && beta[0][idx] != NEG_INF) {
                    marginal = alpha[0][idx] + beta[0][idx]
                }
            } else {
                for (b in 0 until k) {
                    val idx = pairIndex(b, chosen)
                    if (alpha[turn][idx] == NEG_INF || beta[turn][idx] == NEG_INF) continue
                    marginal = logAddExp(marginal, alpha[turn][idx] + beta[turn][idx])
                }
            }
            val posterior = if (marginal == NEG_INF || logZ == NEG_INF) 0.0 else exp(marginal - logZ)
            val turnData = turns[turn]
            val allowAlternation = isEstablishedTwoPersonExchange
            // Enforce strict rule: a single anchor alone never invents a third speaker;
            // only an established two-person exchange may alternate without local cues.
            val chosenKey = NameLexicon.key(candidates[chosen])
            // A nearby named subject or direct address is local evidence, not blind
            // turn alternation. Permit it even without an explicit speech-tag anchor.
            val hasDirectLocalEvidence = (turnData.mentionedNames + turnData.introducedInNarrative +
                turnData.addressedInAdjacentTurn).any { NameLexicon.key(it) == chosenKey }
            val abstain = turnData.lockedSpeaker == null && (
                (!hasAnyAnchor && !hasDirectLocalEvidence) ||
                    (!allowAlternation && !turnData.hasLocalEvidence) ||
                    (!allowAlternation && posterior < abstentionThreshold) ||
                    (allowAlternation && posterior < 0.48 && !turnData.hasLocalEvidence)
                )
            if (abstain) {
                speakers[turn] = null
                confidences[turn] = posterior.toFloat().coerceIn(0f, 1f)
            } else {
                speakers[turn] = candidates[chosen]
                confidences[turn] = posterior.toFloat().coerceIn(0f, 0.95f)
            }
        }
        return DecodedScene(speakers, confidences, bestScore)
    }

    /**
     * Raw emission scores for one turn, turned into log-probabilities with a softmax so the
     * forward-backward pass produces real posteriors.
     */
    private fun emissionRow(
        turn: Turn,
        candidates: List<String>,
        genderOf: (String) -> Gender
    ): DoubleArray {
        val k = candidates.size
        val raw = DoubleArray(k) { NEG_INF }

        for (i in 0 until k) {
            val candidate = candidates[i]
            if (isExcluded(candidate, turn.excluded)) continue

            val locked = turn.lockedSpeaker
            if (locked != null) {
                raw[i] = if (candidate.equals(locked, ignoreCase = true)) {
                    if (turn.lockedConfidence >= 0.99f) 6.0 else 2.0 * turn.lockedConfidence + 1.0
                } else {
                    if (turn.lockedConfidence >= 0.99f) NEG_INF else -4.0
                }
                continue
            }

            var score = 0.0
            if (turn.mentionedNames.any { it.equals(candidate, ignoreCase = true) }) score += 0.9
            val candKey = NameLexicon.key(candidate)
            val weight = turn.mentionWeight.entries
                .firstOrNull { NameLexicon.key(it.key) == candKey }?.value ?: 0.0
            score += 0.6 * min(weight, 2.0)

            val required = turn.requiredGender
            if (required != null) {
                val g = genderOf(candidate)
                score += when {
                    g == required -> 0.8
                    g == Gender.UNKNOWN || g == Gender.NEUTRAL -> 0.0
                    else -> -2.5
                }
            }

            if (turn.addressedInAdjacentTurn.any { it.equals(candidate, ignoreCase = true) }) score += 1.4
            if (turn.introducedInNarrative.any { it.equals(candidate, ignoreCase = true) }) score += 0.5

            raw[i] = score
        }

        return softmaxToLog(raw)
    }

    /**
     * Transition log-probabilities from (a, b) — the speakers of the previous two turns — to every
     * possible next speaker, normalised over the candidate pool.
     */
    private fun transitionRow(
        turns: List<Turn>,
        turn: Int,
        a: Int,
        b: Int,
        candidates: List<String>
    ): DoubleArray {
        val k = candidates.size
        val current = turns[turn]
        val previous = turns[turn - 1]
        val weights = DoubleArray(k) { 0.0 }

        val sameParagraph = current.paragraphIndex == previous.paragraphIndex
        val paragraphGap = current.paragraphIndex - previous.paragraphIndex

        for (c in 0 until k) {
            val stays = c == b
            // With no history yet, "somebody other than the last speaker" is ordinary
            // alternation, not a third character walking into the scene.
            val returns = c == a || a == noneState
            weights[c] = when {
                stays -> if (sameParagraph) sameParagraphContinuationProb else sameSpeakerProb
                returns -> alternateProb
                else -> {
                    val mentioned = current.introducedInNarrative.any {
                        it.equals(candidates[c], ignoreCase = true)
                    }
                    if (mentioned) thirdPartyMentionedProb else thirdPartyProb
                }
            }
            // A long narrative gap weakens the alternation assumption and lets the same speaker
            // hold the floor again (a monologue broken by description).
            if (paragraphGap >= 3 && stays) weights[c] *= 2.0
        }

        // Nobody but the previous speaker left, or the pool is a single candidate: stay.
        val total = weights.sum()
        if (total <= 0.0) return DoubleArray(k) { if (it == b) 0.0 else NEG_INF }
        return DoubleArray(k) { if (weights[it] <= 0.0) NEG_INF else ln(weights[it] / total) }
    }

    private fun isExcluded(candidate: String, excluded: Set<String>): Boolean {
        if (excluded.isEmpty()) return false
        val key = NameLexicon.key(candidate)
        val stripped = NameLexicon.key(NameLexicon.stripLeadingHonorific(candidate))
        return excluded.any { ex ->
            val exKey = NameLexicon.key(ex)
            val exStripped = NameLexicon.key(NameLexicon.stripLeadingHonorific(ex))
            exKey == key ||
                (stripped.isNotEmpty() && exStripped == stripped) ||
                key.split(' ').contains(exStripped) ||
                exKey.split(' ').contains(stripped)
        }
    }

    private fun softmaxToLog(raw: DoubleArray): DoubleArray {
        var max = NEG_INF
        for (v in raw) if (v > max) max = v
        if (max == NEG_INF) {
            // Every candidate is forbidden. Fall back to uniform so the lattice stays connected;
            // the engine refuses to apply an excluded speaker afterwards.
            val uniform = -ln(raw.size.toDouble())
            return DoubleArray(raw.size) { uniform }
        }
        var sum = 0.0
        for (v in raw) if (v != NEG_INF) sum += exp(v - max)
        if (sum <= 0.0) {
            val uniform = -ln(raw.size.toDouble())
            return DoubleArray(raw.size) { uniform }
        }
        val logSum = max + ln(sum)
        return DoubleArray(raw.size) { if (raw[it] == NEG_INF) NEG_INF else raw[it] - logSum }
    }

    private fun logAddExp(a: Double, b: Double): Double {
        if (a == NEG_INF) return b
        if (b == NEG_INF) return a
        val max = if (a > b) a else b
        return max + ln(exp(a - max) + exp(b - max))
    }

    private companion object {
        val NEG_INF = Double.NEGATIVE_INFINITY
    }
}
