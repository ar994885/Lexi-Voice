package com.example.attribution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Unit tests for CastVerificationPack prompt/JSON generation, markdown-fence parsing,
 * safe diff categorization, locked-row protection, and CharacterCastJsonStore backward compatibility.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CastVerificationPackTest {

    private val currentCast = listOf(
        CharacterProfile(canonicalName = "Narrator", gender = Gender.NEUTRAL, mentionCount = 100),
        CharacterProfile(canonicalName = "Lin Qingyi", gender = Gender.MALE, mentionCount = 24, evidenceSnippets = listOf("She adjusted her cloak.")),
        CharacterProfile(canonicalName = "General Shen", gender = Gender.MALE, mentionCount = 12),
        CharacterProfile(canonicalName = "Shen Xiao", gender = Gender.MALE, mentionCount = 30),
        CharacterProfile(canonicalName = "Imperial Guard", gender = Gender.MALE, mentionCount = 5),
        CharacterProfile(canonicalName = "Locked Hero", gender = Gender.FEMALE, mentionCount = 18)
    )

    @Test
    fun `buildShareText includes prompt instructions and character evidence without narrator`() {
        val text = CastVerificationPack.buildShareText(
            bookTitle = "Sample Novel",
            characters = currentCast,
            candidates = listOf(CastCandidate("Old Steward", mentionCount = 3, triggerLine = "The Old Steward bowed."))
        )

        assertTrue(text.contains("Sample Novel"))
        assertTrue(text.contains("Lin Qingyi"))
        assertTrue(text.contains("She adjusted her cloak."))
        assertTrue(text.contains("Old Steward"))
        assertTrue(text.contains("lexivoice_verification_pack_v1"))
        assertTrue("Narrator must be omitted from character payload", !text.contains("\"canonicalName\": \"Narrator\""))
    }

    @Test
    fun `parseAndDiff strips markdown fences, locks narrator and user-owned rows, and separates additions`() {
        val aiReply = """
            Sure! Here is the refined cast JSON:
            ```json
            {
              "characters": [
                { "canonicalName": "Narrator", "gender": "FEMALE" },
                { "canonicalName": "Lin Qingyi", "gender": "FEMALE", "reason": "Uses she/her pronouns" },
                { "canonicalName": "Locked Hero", "gender": "MALE", "reason": "Should be skipped" },
                { "canonicalName": "Mystery Guest", "gender": "FEMALE", "reason": "Appeared late" }
              ],
              "merges": [
                { "duplicateName": "General Shen", "targetCanonical": "Shen Xiao", "reason": "Same person" },
                { "duplicateName": "Locked Hero", "targetCanonical": "Shen Xiao", "reason": "Must skip" }
              ],
              "removeNames": [
                { "name": "Imperial Guard", "reason": "Generic role" },
                { "name": "Locked Hero", "reason": "Must skip" }
              ],
              "additions": [
                { "canonicalName": "Uncle Mo", "aliases": ["Old Mo"], "gender": "MALE", "reason": "Named speaker" }
              ]
            }
            ```
        """.trimIndent()

        val result = CastVerificationPack.parseAndDiff(
            rawText = aiReply,
            currentCast = currentCast,
            userOwnedNames = setOf("Locked Hero")
        )

        assertTrue(result is CastVerificationPack.DiffResult.Ready)
        val diff = result as CastVerificationPack.DiffResult.Ready

        assertEquals(1, diff.genderUpdates.size)
        assertEquals("Lin Qingyi", diff.genderUpdates.first().canonicalName)
        assertEquals(Gender.FEMALE, diff.genderUpdates.first().toGender)

        assertEquals(1, diff.aliasMerges.size)
        assertEquals("General Shen", diff.aliasMerges.first().duplicateName)
        assertEquals("Shen Xiao", diff.aliasMerges.first().targetCanonical)

        assertEquals(1, diff.proposedRemovals.size)
        assertEquals("Imperial Guard", diff.proposedRemovals.first().canonicalName)

        assertEquals(2, diff.newAdditions.size)
        assertTrue(diff.newAdditions.any { it.canonicalName == "Mystery Guest" })
        assertTrue(diff.newAdditions.any { it.canonicalName == "Uncle Mo" })
        assertTrue("Expected Narrator and Locked Hero counted as skipped", diff.lockedSkippedCount >= 3)
    }

    @Test
    fun `parseAndDiff rejects empty, non-json, and missing-array payloads`() {
        assertTrue(CastVerificationPack.parseAndDiff("", currentCast) is CastVerificationPack.DiffResult.Invalid)
        assertTrue(CastVerificationPack.parseAndDiff("plain text reply", currentCast) is CastVerificationPack.DiffResult.Invalid)
        assertTrue(CastVerificationPack.parseAndDiff("{ broken json", currentCast) is CastVerificationPack.DiffResult.Invalid)
        assertTrue(CastVerificationPack.parseAndDiff("""{"foo": "bar"}""", currentCast) is CastVerificationPack.DiffResult.Invalid)
    }

    @Test
    fun `CharacterCastJsonStore round-trips new config fields and defaults older snapshots`() {
        val tempDir: File = createTempDirectory("cast_store_test").toFile()
        try {
            val store = CharacterCastJsonStore(tempDir)
            val saved = CharacterCast(
                bookId = 42L,
                narrativeConfig = CastNarrativeConfig(
                    narratorGender = Gender.MALE,
                    firstPersonProtagonistName = "Shen Xiao",
                    firstPersonProtagonistGender = Gender.MALE,
                    unifyMaleVoices = true,
                    selectedMaleVoiceKeys = listOf("com.kokoro::am_adam"),
                    unifyFemaleVoices = false,
                    selectedFemaleVoiceKeys = listOf("com.kokoro::af_bella", "com.kokoro::bf_alice")
                ),
                characters = listOf(
                    CharacterProfile(
                        canonicalName = "Shen Xiao",
                        gender = Gender.MALE,
                        mentionCount = 12,
                        speechTagHits = 4,
                        evidenceSnippets = listOf("He drew his sword.")
                    )
                )
            )
            store.save(saved)
            val loaded = store.load(42L)
            assertEquals(true, loaded.narrativeConfig.unifyMaleVoices)
            assertEquals(listOf("com.kokoro::am_adam"), loaded.narrativeConfig.selectedMaleVoiceKeys)
            assertEquals(2, loaded.narrativeConfig.selectedFemaleVoiceKeys.size)
            assertEquals(4, loaded.characters.first().speechTagHits)
            assertEquals(listOf("He drew his sword."), loaded.characters.first().evidenceSnippets)

            // Backward compatibility: older snapshot missing new fields parses cleanly with defaults.
            val legacyJson = """
                {
                  "bookId": 99,
                  "narrativeConfig": { "narratorGender": "FEMALE" },
                  "characters": [
                    { "canonicalName": "Elena", "gender": "FEMALE", "mentionCount": 3 }
                  ]
                }
            """.trimIndent()
            val parsedLegacy = store.parseSnapshot(legacyJson, 99L)
            assertEquals(false, parsedLegacy.narrativeConfig.unifyMaleVoices)
            assertTrue(parsedLegacy.narrativeConfig.selectedMaleVoiceKeys.isEmpty())
            assertEquals(0, parsedLegacy.characters.first().speechTagHits)
            assertTrue(parsedLegacy.characters.first().evidenceSnippets.isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
