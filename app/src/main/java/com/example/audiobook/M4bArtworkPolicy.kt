package com.example.audiobook

import java.io.File

/**
 * Pure policy helpers for C1 (clearing stale artwork on audiobook source changes).
 *
 * Guarantees:
 * - Never falls back to a previously played audiobook's cover path when the new entity has
 *   a null, blank, or missing/empty cover file.
 * - Artwork cache keys are fenced by both `audiobookId` and `sessionGeneration`.
 */
object M4bArtworkPolicy {

    fun validateCoverPath(
        coverPath: String?,
        existsAndNonEmpty: (String) -> Boolean = { path ->
            val f = File(path)
            f.exists() && f.length() > 0L
        }
    ): String? {
        val trimmed = coverPath?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: return null
        return if (existsAndNonEmpty(trimmed)) trimmed else null
    }

    /**
     * Checks whether a decoded artwork bitmap still belongs to the currently loaded session.
     */
    fun shouldApplyDecodedArtwork(
        requestedGeneration: Long,
        currentGeneration: Long,
        requestedBookId: Long,
        currentBookId: Long
    ): Boolean = requestedGeneration == currentGeneration &&
        requestedBookId == currentBookId &&
        currentBookId > 0L
}
