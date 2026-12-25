package com.example.attribution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for whole-book CastReconciler aggregation, global alias uniqueness,
 * generic-role candidate filtering, and boundary conditions.
 */
class CastReconcilerTest {

    @Test
    fun `empty chapters and empty saved cast return empty result safely`() {
        val result = CastReconciler.reconcile(
            chapters = emptyList(),
            savedCast = emptyList(),
            userOwnedNames = emptySet(),
            ignoredNames = emptySet()
        )
        assertTrue(result.profiles.isEmpty())
        assertTrue(result.candidates.isEmpty())
        assertTrue(result.droppedNames.isEmpty())
    }

    @Test
    fun `single noisy chapter cannot override consistent raw pronoun totals across book`() {
        val chapters = (0..4).map { idx ->
            ChapterCastEvidence(
                chapterIndex = idx,
                characters = listOf(
                    CharacterProfile(
                        canonicalName = "Su Wan",
                        gender = Gender.FEMALE,
                        confidence = 0.88f,
                        mentionCount = 6,
                        speechTagHits = 2,
                        femalePronounWeight = 4.0,
                        femalePronounHits = 3
                    )
                ),
                speakingNames = setOf("Su Wan")
            )
        } + ChapterCastEvidence(
            chapterIndex = 5,
            characters = listOf(
                CharacterProfile(
                    canonicalName = "Su Wan",
                    gender = Gender.MALE,
                    confidence = 0.99f,
                    mentionCount = 2,
                    speechTagHits = 1,
                    malePronounWeight = 1.5,
                    malePronounHits = 1
                )
            ),
            speakingNames = setOf("Su Wan")
        )

        val result = CastReconciler.reconcile(chapters = chapters, savedCast = emptyList())
        val suWan = result.profiles.single { it.canonicalName == "Su Wan" }
        assertEquals(Gender.FEMALE, suWan.gender)
        assertTrue("Confidence should be damped below 1.0", suWan.confidence <= 0.98f)
    }

    @Test
    fun `colliding alias claimed by two distinct characters is stripped from both`() {
        val chapters = listOf(
            ChapterCastEvidence(
                chapterIndex = 0,
                characters = listOf(
                    CharacterProfile(
                        canonicalName = "Lin Chen",
                        aliases = listOf("Lin", "Elder Chen"),
                        gender = Gender.MALE,
                        confidence = 0.9f,
                        mentionCount = 5
                    ),
                    CharacterProfile(
                        canonicalName = "Lin Yue",
                        aliases = listOf("Lin", "Miss Yue"),
                        gender = Gender.FEMALE,
                        confidence = 0.9f,
                        mentionCount = 5
                    )
                ),
                speakingNames = setOf("Lin Chen", "Lin Yue")
            )
        )

        val result = CastReconciler.reconcile(chapters = chapters, savedCast = emptyList())
        val linChen = result.profiles.single { it.canonicalName == "Lin Chen" }
        val linYue = result.profiles.single { it.canonicalName == "Lin Yue" }

        assertFalse("Colliding alias 'Lin' must be stripped from Lin Chen", linChen.aliases.any { it.equals("Lin", ignoreCase = true) })
        assertFalse("Colliding alias 'Lin' must be stripped from Lin Yue", linYue.aliases.any { it.equals("Lin", ignoreCase = true) })
        assertTrue(linChen.aliases.contains("Elder Chen"))
        assertTrue(linYue.aliases.contains("Miss Yue"))
    }

    @Test
    fun `tied neutral pronoun evidence abstains as NEUTRAL`() {
        val chapters = listOf(
            ChapterCastEvidence(
                chapterIndex = 0,
                characters = listOf(
                    CharacterProfile(
                        canonicalName = "Wei Lan",
                        gender = Gender.NEUTRAL,
                        confidence = 0.5f,
                        mentionCount = 4,
                        malePronounWeight = 2.0,
                        femalePronounWeight = 2.0,
                        malePronounHits = 2,
                        femalePronounHits = 2
                    )
                ),
                speakingNames = setOf("Wei Lan")
            )
        )
        val result = CastReconciler.reconcile(chapters = chapters, savedCast = emptyList())
        assertEquals(Gender.NEUTRAL, result.profiles.single { it.canonicalName == "Wei Lan" }.gender)
    }

    @Test
    fun `generic role names are excluded from auto-promoted cast and kept as candidates`() {
        val chapters = listOf(
            ChapterCastEvidence(
                chapterIndex = 0,
                characters = listOf(
                    CharacterProfile(
                        canonicalName = "Imperial Guard",
                        gender = Gender.MALE,
                        confidence = 0.8f,
                        mentionCount = 4
                    ),
                    CharacterProfile(
                        canonicalName = "Shen Xiao",
                        gender = Gender.MALE,
                        confidence = 0.9f,
                        mentionCount = 6
                    )
                ),
                speakingNames = setOf("Imperial Guard", "Shen Xiao")
            )
        )

        val result = CastReconciler.reconcile(chapters = chapters, savedCast = emptyList())
        assertTrue(result.profiles.none { it.canonicalName.equals("Imperial Guard", ignoreCase = true) })
        assertTrue(result.profiles.any { it.canonicalName == "Shen Xiao" })
        assertTrue(result.candidates.any { it.canonicalName.equals("Imperial Guard", ignoreCase = true) })
    }
}
