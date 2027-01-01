package com.example.export

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.example.data.db.PronunciationRuleEntity
import com.example.epub.EpubParser
import java.io.File
import kotlin.math.abs

enum class RetryTargetMode {
    FAILED_ONLY,
    REMAINING_ONLY,
    FAILED_AND_REMAINING,
    FULL_RESTART
}

data class RetryActionDescriptor(
    val mode: RetryTargetMode,
    val label: String,
    val targetChapterCount: Int,
    val isPrimary: Boolean
)

sealed class RetryPlanEvaluation {
    data class Ready(
        val config: ExportBatchConfig,
        val targetChaptersCount: Int
    ) : RetryPlanEvaluation()

    data class NeedsDestinationReselect(
        val reason: String,
        val pendingConfig: ExportBatchConfig
    ) : RetryPlanEvaluation()

    data class NeedsDriftConfirmation(
        val warnings: List<String>,
        val useOriginalSettingsConfig: ExportBatchConfig,
        val useCurrentSettingsConfig: ExportBatchConfig
    ) : RetryPlanEvaluation()

    data class Blocked(
        val reason: String
    ) : RetryPlanEvaluation()
}

/** The plan was rejected before any new chapter write. Use a fresh ledger. */
class StaleRetryPlanException(message: String) : IllegalStateException(message)

/**
 * Pure planner & preflight evaluator for targeted failed-chapter and remaining-chapter retries (E6).
 */
object ExportRetryPlanner {

    private const val REFRESH_RETRY = "Previous export recovery changed the retry selection. Open Recent exports and retry the updated failed chapters."

    /**
     * Historical attempts stay in Recent exports for accounting, but a later attempt for
     * the same lineage and destination is authoritative for actionable failures.
     * Do not suppress a separate export or a retry that went to another destination.
     */
    fun isSuperseded(ledger: ExportRunLedger, history: List<ExportRunLedger>): Boolean {
        val root = ledger.rootRunId.ifBlank { ledger.runId }
        return history.any { newer ->
            newer.runId != ledger.runId &&
                newer.rootRunId.ifBlank { newer.runId } == root &&
                sameRetryDestination(ledger, newer) &&
                (newer.retryAttemptNumber > ledger.retryAttemptNumber ||
                    (newer.retryAttemptNumber == ledger.retryAttemptNumber &&
                        newer.createdAtMs > ledger.createdAtMs))
        }
    }

    private fun sameRetryDestination(first: ExportRunLedger, second: ExportRunLedger): Boolean {
        if (!first.actualFolderUri.isNullOrBlank() && !second.actualFolderUri.isNullOrBlank()) {
            return first.actualFolderUri == second.actualFolderUri
        }
        return first.outputTreeUri == second.outputTreeUri &&
            first.outputFolderName == second.outputFolderName
    }

    /** Revalidate delayed plans before export, and again after destination recovery. */
    fun staleContextReason(
        context: ExportRetryContext,
        history: List<ExportRunLedger>,
        excludedRunId: String? = null
    ): String? {
        val existing = history.filterNot { it.runId == excludedRunId }
        val parent = existing.firstOrNull { it.runId == context.parentRunId } ?: return REFRESH_RETRY
        if (parent.isActive || isSuperseded(parent, existing) ||
            parent.rootRunId.ifBlank { parent.runId } != context.rootRunId ||
            !parent.failedAndRemainingIndices.containsAll(context.targetChapterIndices)) {
            return REFRESH_RETRY
        }
        // Transactions may also have committed a previously unselected chapter while a
        // dialog was open. Never silently lose these verified results in the new ledger.
        val carried = parent.chapterResults.filter {
            it.status.isTerminalSuccessOrSkipped && it.chapterIndex !in context.targetChapterIndices
        }.associateBy { it.chapterIndex }
        if (carried != context.priorResultsByIndex) return REFRESH_RETRY
        return null
    }

    fun availableActions(
        ledger: ExportRunLedger,
        history: List<ExportRunLedger> = emptyList()
    ): List<RetryActionDescriptor> {
        if (isSuperseded(ledger, history)) return emptyList()
        val failedCount = ledger.failedChapters.size
        val remainingCount = ledger.remainingChapters.size
        val actions = mutableListOf<RetryActionDescriptor>()

        when {
            failedCount > 0 && remainingCount > 0 -> {
                actions.add(
                    RetryActionDescriptor(
                        mode = RetryTargetMode.FAILED_AND_REMAINING,
                        label = "Retry failed & remaining (${failedCount + remainingCount})",
                        targetChapterCount = failedCount + remainingCount,
                        isPrimary = true
                    )
                )
                actions.add(
                    RetryActionDescriptor(
                        mode = RetryTargetMode.FAILED_ONLY,
                        label = "Retry failed chapters ($failedCount)",
                        targetChapterCount = failedCount,
                        isPrimary = false
                    )
                )
                actions.add(
                    RetryActionDescriptor(
                        mode = RetryTargetMode.REMAINING_ONLY,
                        label = "Export remaining chapters ($remainingCount)",
                        targetChapterCount = remainingCount,
                        isPrimary = false
                    )
                )
            }
            failedCount > 0 -> {
                actions.add(
                    RetryActionDescriptor(
                        mode = RetryTargetMode.FAILED_ONLY,
                        label = "Retry failed chapters ($failedCount)",
                        targetChapterCount = failedCount,
                        isPrimary = true
                    )
                )
            }
            remainingCount > 0 -> {
                actions.add(
                    RetryActionDescriptor(
                        mode = RetryTargetMode.REMAINING_ONLY,
                        label = "Export remaining chapters ($remainingCount)",
                        targetChapterCount = remainingCount,
                        isPrimary = true
                    )
                )
            }
        }

        if (ledger.hasAnyFailedOrRemaining && ledger.selectedChapters.isNotEmpty()) {
            actions.add(
                RetryActionDescriptor(
                    mode = RetryTargetMode.FULL_RESTART,
                    label = "Retry from start (${ledger.selectedChapters.size})",
                    targetChapterCount = ledger.selectedChapters.size,
                    isPrimary = false
                )
            )
        }
        return actions
    }

    /**
     * Builds an immutable targeted [ExportBatchConfig] carrying lineage and prior verified chapter results.
     * Never silently widens selection or discards prior verified chapters when targeted mode is chosen.
     */
    fun buildConfigForMode(
        ledger: ExportRunLedger,
        mode: RetryTargetMode,
        overrideVoice: ExportVoiceParams? = null,
        overrideFolderTreeUri: String? = null,
        overrideFolderName: String? = null
    ): ExportBatchConfig? {
        val fullSelection = ledger.selectedChapters
        if (fullSelection.isEmpty()) return null

        val priorByIndex = ledger.chapterResults.associateBy { it.chapterIndex }
        val targetIndices: List<Int> = when (mode) {
            RetryTargetMode.FAILED_ONLY -> ledger.retryableFailedIndices
            RetryTargetMode.REMAINING_ONLY -> ledger.remainingChapterIndices
            RetryTargetMode.FAILED_AND_REMAINING -> ledger.failedAndRemainingIndices
            RetryTargetMode.FULL_RESTART -> fullSelection.map { it.index }
        }
        if (targetIndices.isEmpty()) return null

        val targetIndexSet = targetIndices.toSet()
        val targetChapters = fullSelection.filter { it.index in targetIndexSet }
        if (targetChapters.isEmpty()) return null

        val prov = ledger.provenance
        val retryContext = if (mode == RetryTargetMode.FULL_RESTART) {
            null
        } else {
            val retainedVerified = priorByIndex.filterValues { result ->
                result.status.isTerminalSuccessOrSkipped && result.chapterIndex !in targetIndexSet
            }
            ExportRetryContext(
                rootRunId = ledger.rootRunId.ifBlank { ledger.runId },
                parentRunId = ledger.runId,
                retryAttemptNumber = ledger.retryAttemptNumber + 1,
                fullSelectedChapters = fullSelection,
                targetChapterIndices = targetChapters.map { it.index },
                priorResultsByIndex = retainedVerified
            )
        }

        val voice = overrideVoice ?: ExportVoiceParams(
            enginePackage = prov.enginePackage,
            voiceName = prov.voiceName,
            localeTag = prov.localeTag,
            speechRate = prov.speechRate,
            pitch = prov.pitch,
            multiVoiceEnabled = prov.multiVoiceEnabled
        )

        return ExportBatchConfig(
            sourceTitle = ledger.sourceTitle,
            bookFileKey = ledger.bookFileKey,
            isDirectPath = ledger.isDirectPath,
            coverPath = ledger.coverPath,
            outputTreeUri = overrideFolderTreeUri ?: ledger.outputTreeUri,
            outputFolderName = overrideFolderName ?: ledger.outputFolderName.substringBefore('/'),
            chapters = targetChapters,
            m4aMetadata = M4aMetadataConfig(
                enabled = false,
                keepMp3Files = true,
                syncWithEpub = prov.syncWithEpub,
                title = prov.bookTitle,
                author = prov.bookAuthor,
                album = prov.album,
                narrator = prov.narrator,
                year = prov.year,
                genre = prov.genre,
                includeCover = prov.includeCover,
                coverOverrideUri = prov.coverOverrideUri
            ),
            enginePackage = voice.enginePackage,
            voiceName = voice.voiceName,
            localeTag = voice.localeTag,
            speechRate = voice.speechRate,
            pitch = voice.pitch,
            multiVoiceEnabled = voice.multiVoiceEnabled,
            runId = "",
            sourceKey = ledger.sourceKey,
            retryContext = retryContext
        )
    }

    /**
     * Checks source readability, EPUB chapter structure signature, destination SAF permission,
     * and voice/pronunciation rule drift before launching a targeted retry.
     */
    fun evaluateRetry(
        ledger: ExportRunLedger,
        mode: RetryTargetMode,
        currentVoice: ExportVoiceParams,
        currentRules: List<PronunciationRuleEntity>,
        currentSourceChapters: List<ExportChapterRequest>? = null,
        isDestinationWritable: (String) -> Boolean,
        isSourceReadable: () -> Boolean
    ): RetryPlanEvaluation {
        val originalConfig = buildConfigForMode(ledger, mode)
            ?: return RetryPlanEvaluation.Blocked("No failed or remaining chapters are available to retry.")

        if (!isSourceReadable()) {
            return RetryPlanEvaluation.Blocked(
                "Original source file is missing or no longer readable. Re-open or re-import the book before retrying."
            )
        }

        if (!isDestinationWritable(originalConfig.outputTreeUri)) {
            return RetryPlanEvaluation.NeedsDestinationReselect(
                reason = "Destination folder access is missing or revoked. Re-select the export folder to continue.",
                pendingConfig = originalConfig
            )
        }

        val warnings = mutableListOf<String>()
        val prov = ledger.provenance

        if (currentSourceChapters != null && currentSourceChapters.isNotEmpty()) {
            val currentSig = ExportProvenanceHasher.computeChapterSignature(currentSourceChapters)
            // Compare only if caller passed same selected subset or compute against matching subset.
            val matchingSubset = currentSourceChapters.filter { c ->
                ledger.selectedChapters.any { it.index == c.index }
            }
            val subsetSig = ExportProvenanceHasher.computeChapterSignature(matchingSubset)
            if (prov.chapterSignatureHash.isNotBlank() &&
                subsetSig != prov.chapterSignatureHash &&
                currentSig != prov.chapterSignatureHash
            ) {
                warnings.add("Book chapters or edits changed since the original run.")
            }
        }

        val currentRulesHash = ExportProvenanceHasher.computeRulesHash(currentRules)
        if (prov.rulesHash.isNotBlank() && currentRulesHash != prov.rulesHash) {
            warnings.add("Pronunciation rules changed since the original run.")
        }

        if (prov.enginePackage != currentVoice.enginePackage ||
            prov.voiceName != currentVoice.voiceName ||
            prov.localeTag != currentVoice.localeTag ||
            abs(prov.speechRate - currentVoice.speechRate) > 0.01f ||
            abs(prov.pitch - currentVoice.pitch) > 0.01f ||
            prov.multiVoiceEnabled != currentVoice.multiVoiceEnabled
        ) {
            warnings.add("Voice, speed, pitch, or character-voice settings changed since the original run.")
        }

        if (warnings.isNotEmpty() && mode != RetryTargetMode.FULL_RESTART) {
            val currentSettingsConfig = buildConfigForMode(ledger, mode, overrideVoice = currentVoice)
                ?: originalConfig
            return RetryPlanEvaluation.NeedsDriftConfirmation(
                warnings = warnings,
                useOriginalSettingsConfig = originalConfig,
                useCurrentSettingsConfig = currentSettingsConfig
            )
        }

        return RetryPlanEvaluation.Ready(
            config = originalConfig,
            targetChaptersCount = originalConfig.chapters.size
        )
    }

    fun isTreeUriWritable(context: Context, treeUriString: String): Boolean {
        if (treeUriString.isBlank()) return false
        val uri = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return false
        if (uri.scheme == "file") {
            val dir = uri.path?.let { File(it) } ?: return false
            return dir.exists() && dir.isDirectory && dir.canWrite()
        }
        val doc = runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull() ?: return false
        return doc.exists() && doc.canWrite()
    }

    fun isBookSourceReadable(context: Context, ledger: ExportRunLedger): Boolean {
        if (ledger.bookFileKey.isBlank()) {
            // Scratchpad text export carries plainTextOverride inside selectedChapters.
            return ledger.selectedChapters.any { !it.plainTextOverride.isNullOrBlank() }
        }
        if (ledger.isDirectPath) {
            val f = File(ledger.bookFileKey)
            return f.exists() && f.isFile && f.canRead()
        }
        val sessionResult = EpubParser.openExportZipSession(context, ledger.bookFileKey, isDirectPath = false)
        return when (sessionResult) {
            is EpubParser.OpenExportSessionResult.Opened -> {
                sessionResult.session.close()
                true
            }
            is EpubParser.OpenExportSessionResult.Failed -> false
        }
    }
}
