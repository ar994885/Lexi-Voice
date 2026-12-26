package com.example.export

import java.util.Locale

/** Result of preparing speakable text from the first selected chapter for Step 2 Preview. */
sealed class PreviewSampleResult {
    data class Ready(
        val text: String,
        val sentenceCount: Int,
        val wasTruncated: Boolean
    ) : PreviewSampleResult()

    data class Empty(val reason: String) : PreviewSampleResult()
}

/** UI state for Step 2 voice preview loading/error feedback. */
data class ExportPreviewUiState(
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val previewChapterTitle: String? = null,
    val previewText: String? = null,
    val wasTruncated: Boolean = false,
    val sourceChapterIdentity: ExportChapterIdentity? = null
)

/** Compact, truthful voice labels resolved from the live TTS catalog when available. */
data class ExportVoiceDisplayLabels(
    val engineLabel: String,
    val languageLabel: String,
    val voiceLabel: String
)

/** One row in the expandable selected-chapters review list. */
data class ExportReviewChapterItem(
    val displayNumber: Int,
    val originalTitle: String,
    val exportTitle: String,
    val estimatedMinutes: Int,
    val fragmentCount: Int
) {
    val isRenamed: Boolean
        get() = exportTitle != originalTitle
}

/**
 * Pure, single-source snapshot derived directly from the validated [ExportBatchConfig]
 * so Step 4 (Review & create) displays exactly what [AudioExportService.startExport] receives.
 */
data class ExportReviewSnapshot(
    val config: ExportBatchConfig,
    val totalAvailableChapters: Int,
    val estimatedMinutes: Int,
    val compactRangesLabel: String,
    val chapterItems: List<ExportReviewChapterItem>,
    val renamedCount: Int,
    val formatLabel: String,
    val keepMp3Label: String,
    val syncLabel: String,
    val engineLabel: String,
    val languageLabel: String,
    val voiceLabel: String,
    val speedLabel: String,
    val pitchLabel: String,
    val characterVoicesLabel: String,
    val baseFolderLabel: String,
    val plannedOutputLabel: String,
    val coverMode: ExportCoverMode,
    val coverLabel: String,
    val coverPreviewModel: String?,
    val sizeEstimateLabel: String,
    val sizeNote: String
)

/** Extracts the first 1–2 nonblank speakable sentences with an explicit length cap. */
object ExportPreviewHelper {
    const val MAX_PREVIEW_CHARS = 500
    const val MAX_PREVIEW_SENTENCES = 2

    fun buildPreviewSample(
        rawSentences: List<String>,
        maxChars: Int = MAX_PREVIEW_CHARS,
        maxSentences: Int = MAX_PREVIEW_SENTENCES
    ): PreviewSampleResult {
        val chosen = rawSentences
            .asSequence()
            .map { it.trim().replace(Regex("\\s+"), " ") }
            .filter { it.isNotBlank() }
            .take(maxSentences)
            .toList()

        if (chosen.isEmpty()) {
            return PreviewSampleResult.Empty(
                "The first selected chapter has no readable text to preview."
            )
        }

        val combined = chosen.joinToString(" ")
        if (combined.length <= maxChars) {
            return PreviewSampleResult.Ready(
                text = combined,
                sentenceCount = chosen.size,
                wasTruncated = false
            )
        }

        val budget = (maxChars - 1).coerceAtLeast(1)
        val rawSlice = combined.substring(0, budget)
        val lastSpace = rawSlice.lastIndexOf(' ')
        val trimmed = if (lastSpace >= budget / 2) {
            rawSlice.substring(0, lastSpace).trimEnd()
        } else {
            rawSlice.trimEnd()
        }
        return PreviewSampleResult.Ready(
            text = "$trimmed…",
            sentenceCount = chosen.size,
            wasTruncated = true
        )
    }
}

/** Losslessly compacts 0-based chapter indices into 1-based range notation (e.g. "2, 7–9, 50"). */
object ExportChapterRangeFormatter {
    fun formatOneBasedRanges(zeroBasedIndices: List<Int>): String {
        if (zeroBasedIndices.isEmpty()) return "None"
        val sorted = zeroBasedIndices.distinct().sorted()
        val parts = mutableListOf<String>()
        var rangeStart = sorted[0]
        var rangeEnd = sorted[0]
        for (i in 1 until sorted.size) {
            val current = sorted[i]
            if (current == rangeEnd + 1) {
                rangeEnd = current
            } else {
                parts.add(formatSpan(rangeStart + 1, rangeEnd + 1))
                rangeStart = current
                rangeEnd = current
            }
        }
        parts.add(formatSpan(rangeStart + 1, rangeEnd + 1))
        return parts.joinToString(", ")
    }

    private fun formatSpan(startOneBased: Int, endOneBased: Int): String =
        if (startOneBased == endOneBased) "$startOneBased" else "$startOneBased–$endOneBased"
}

/**
 * Decimal payload estimator matching the existing fixed encoder constants:
 * - MP3: 96 kbps (`AudioExportService.kt` lines 424, 522) = 0.72 decimal MB/min
 * - AAC/M4B: 64 kbps (`M4aAudiobookBuilder.kt` line 310) = 0.48 decimal MB/min
 * Uses strict decimal SI units (1 GB = 1,000 MB).
 */
object ExportSizeEstimator {
    const val MP3_KBPS = 96
    const val AAC_KBPS = 64

    const val MP3_DECIMAL_MB_PER_MIN: Double = (MP3_KBPS * 1000.0 / 8.0) * 60.0 / 1_000_000.0
    const val AAC_DECIMAL_MB_PER_MIN: Double = (AAC_KBPS * 1000.0 / 8.0) * 60.0 / 1_000_000.0

    fun estimateAudioPayloadMb(
        minutes: Int,
        combineM4b: Boolean,
        keepMp3s: Boolean
    ): Double {
        if (minutes <= 0) return 0.0
        val ratePerMin = when {
            combineM4b && keepMp3s -> MP3_DECIMAL_MB_PER_MIN + AAC_DECIMAL_MB_PER_MIN
            combineM4b -> AAC_DECIMAL_MB_PER_MIN
            else -> MP3_DECIMAL_MB_PER_MIN
        }
        return minutes * ratePerMin
    }

    fun formatDecimalSize(mb: Double): String {
        val safeMb = mb.coerceAtLeast(0.0)
        return if (safeMb >= 1000.0) {
            String.format(Locale.US, "%.2f GB", safeMb / 1000.0)
        } else {
            String.format(Locale.US, "%.0f MB", safeMb)
        }
    }

    fun formatPayloadNote(combineM4b: Boolean, keepMp3s: Boolean): String {
        val rates = when {
            combineM4b && keepMp3s -> "MP3 $MP3_KBPS kbps + AAC $AAC_KBPS kbps"
            combineM4b -> "AAC $AAC_KBPS kbps"
            else -> "MP3 $MP3_KBPS kbps"
        }
        return "Estimated audio payload ($rates, decimal). Cover, tags, container overhead, and temporary files are extra."
    }
}

/**
 * Mirrors `AudioExportService.sanitizeFileName` strictly for previewing the planned
 * subfolder name without modifying `AudioExportService.kt`.
 */
fun sanitizePlannedExportName(raw: String): String =
    raw.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(80)
        .ifBlank { "Chapter" }

/**
 * Maps the validated [ExportBatchConfig] and live voice labels into [ExportReviewSnapshot].
 * Returns null if the draft cannot legally produce a valid config.
 */
object ExportReviewSnapshotBuilder {

    fun build(
        draft: ExportDraftState,
        voice: ExportVoiceParams,
        voiceLabels: ExportVoiceDisplayLabels
    ): ExportReviewSnapshot? {
        val config = ExportDraftReducer.buildBatchConfig(draft, voice) ?: return null
        val chapters = config.chapters
        val minutes = chapters.sumOf { it.estimatedMinutes }
        val meta = config.m4aMetadata
        val formatLabel = when {
            meta.enabled && meta.keepMp3Files -> "MP3 chapters + chaptered M4B"
            meta.enabled -> "Chaptered M4B"
            else -> "MP3 chapters"
        }
        val keepMp3Label = when {
            meta.enabled && meta.keepMp3Files -> "Yes (keep MP3 files alongside M4B)"
            meta.enabled -> "No (M4B only)"
            else -> "Yes (MP3 output format)"
        }
        val syncLabel = if (config.bookFileKey.isBlank()) {
            "Not available for Quick Read text"
        } else if (meta.syncWithEpub) {
            "On (writes sync_map.json)"
        } else {
            "Off"
        }
        val bookFolderTitle = meta.title.ifBlank { config.sourceTitle }
        val plannedSubfolder = sanitizePlannedExportName(bookFolderTitle)
        val baseFolder = config.outputFolderName.ifBlank { "Not chosen" }
        val plannedOutput = if (config.outputTreeUri.isBlank()) {
            "Not chosen"
        } else {
            "$baseFolder/$plannedSubfolder/ (falls back to base folder if subfolder cannot be created)"
        }

        val coverLabel = when (draft.coverMode) {
            ExportCoverMode.NONE -> "None"
            ExportCoverMode.CUSTOM_IMAGE -> when {
                draft.isCopyingCover -> "Preparing chosen image..."
                draft.customCoverError != null -> "Chosen image unavailable"
                else -> "Custom image"
            }
            ExportCoverMode.BOOK_COVER -> if (config.coverPath.isNullOrBlank()) {
                "Book cover (none bundled)"
            } else {
                "The book's cover"
            }
        }
        val coverPreviewModel = when (draft.coverMode) {
            ExportCoverMode.NONE -> null
            ExportCoverMode.CUSTOM_IMAGE -> meta.coverOverrideUri
            ExportCoverMode.BOOK_COVER -> config.coverPath
        }

        val payloadMb = ExportSizeEstimator.estimateAudioPayloadMb(
            minutes = minutes,
            combineM4b = meta.enabled,
            keepMp3s = meta.keepMp3Files
        )
        val items = chapters.map { req ->
            ExportReviewChapterItem(
                displayNumber = req.index + 1,
                originalTitle = req.originalTitle,
                exportTitle = req.exportTitle,
                estimatedMinutes = req.estimatedMinutes,
                fragmentCount = req.hrefs.size.coerceAtLeast(1)
            )
        }
        val characterVoicesLabel = if (config.multiVoiceEnabled) {
            if (config.bookFileKey.isBlank()) {
                "On (Quick Read uses base narrator voice)"
            } else {
                "On (saved scripts only; unanalyzed chapters use base voice)"
            }
        } else {
            "Off (single narrator voice)"
        }

        return ExportReviewSnapshot(
            config = config,
            totalAvailableChapters = draft.chapters.size,
            estimatedMinutes = minutes,
            compactRangesLabel = ExportChapterRangeFormatter.formatOneBasedRanges(chapters.map { it.index }),
            chapterItems = items,
            renamedCount = items.count { it.isRenamed },
            formatLabel = formatLabel,
            keepMp3Label = keepMp3Label,
            syncLabel = syncLabel,
            engineLabel = voiceLabels.engineLabel,
            languageLabel = voiceLabels.languageLabel,
            voiceLabel = voiceLabels.voiceLabel,
            speedLabel = String.format(Locale.US, "%.2f×", config.speechRate),
            pitchLabel = String.format(Locale.US, "%.2f", config.pitch),
            characterVoicesLabel = characterVoicesLabel,
            baseFolderLabel = baseFolder,
            plannedOutputLabel = plannedOutput,
            coverMode = draft.coverMode,
            coverLabel = coverLabel,
            coverPreviewModel = coverPreviewModel,
            sizeEstimateLabel = "~${ExportSizeEstimator.formatDecimalSize(payloadMb)} · ${chapters.size} ch · ~$minutes min",
            sizeNote = ExportSizeEstimator.formatPayloadNote(meta.enabled, meta.keepMp3Files)
        )
    }
}
