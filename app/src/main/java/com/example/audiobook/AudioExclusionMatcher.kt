package com.example.audiobook

import com.example.data.db.AudiobookEntity
import com.example.data.db.FolderScopeEntity

/**
 * Pure Kotlin canonical recursive matcher for B4 user-controlled excluded audio folders.
 *
 * Matching rules:
 * - Proven canonical keys are matched strictly by [CanonicalMediaIdentity.isWithinFolderBoundary]
 *   (volume-aware, root-safe, case-preserved on unverified volumes, `"music"` never matches
 *   `"musicology"`).
 * - Unprovable/opaque URIs fall back only to exact URI match or strict slash-delimited child
 *   prefix against rules that also lack a canonical key — never loose folder-name matching.
 * - Cross-volume or distinct provable canonical paths never fall back to raw string matching.
 */
object AudioExclusionMatcher {

    data class ExclusionRule(
        val canonicalFolderKey: String?,
        val rawUriOrPath: String
    ) {
        val normalizedRaw: String = normalizeRawForBoundary(rawUriOrPath)
    }

    fun fromScope(entity: FolderScopeEntity): ExclusionRule = ExclusionRule(
        canonicalFolderKey = entity.canonicalFolderKey
            ?: CanonicalMediaIdentity.folderIdentityOf(entity.rawUriOrPath),
        rawUriOrPath = entity.rawUriOrPath
    )

    fun fromScopes(entities: List<FolderScopeEntity>): List<ExclusionRule> =
        entities.map(::fromScope)

    fun isExcluded(
        candidateCanonicalKey: String?,
        candidateRawUriOrPath: String,
        rules: List<ExclusionRule>
    ): Boolean {
        if (rules.isEmpty()) return false
        val effectiveCanonical = candidateCanonicalKey
            ?.takeIf { it.isNotBlank() }
            ?: resolveBestCanonicalKey(candidateRawUriOrPath)
        val normalizedCandidateRaw = normalizeRawForBoundary(candidateRawUriOrPath)

        return rules.any { rule ->
            matchesSingleRule(
                candidateCanonical = effectiveCanonical,
                normalizedCandidateRaw = normalizedCandidateRaw,
                rule = rule
            )
        }
    }

    /**
     * Checks whether an existing [AudiobookEntity] falls inside any rule in [rules].
     * For single-file rows checks file key first, then containing folder key.
     * For grouped MP3 folder rows checks folder key first, then stripped `folder://` raw URI.
     */
    fun isAudiobookExcluded(
        entity: AudiobookEntity,
        rules: List<ExclusionRule>
    ): Boolean {
        if (rules.isEmpty()) return false
        val rawTarget = if (entity.isFolderAudiobook) {
            entity.folderUri ?: entity.fileUri.removePrefix("folder://")
        } else {
            entity.fileUri
        }
        val canonical = if (entity.isFolderAudiobook) {
            entity.canonicalFolderKey ?: CanonicalMediaIdentity.folderIdentityOf(rawTarget)
        } else {
            entity.canonicalFileKey
                ?: CanonicalMediaIdentity.fileIdentityOf(entity.fileUri)
                ?: entity.canonicalFolderKey
                ?: entity.folderUri?.let { CanonicalMediaIdentity.folderIdentityOf(it) }
        }
        return isExcluded(canonical, rawTarget, rules)
    }

    /**
     * True when an existing row may be soft-hidden upon excluding its folder via the explicit
     * "hide automatic entries" option. Never hides manual rows, exports, legacy-unknown rows,
     * linked rows, explicitly unlinked rows, map-bearing rows, played rows, or finished rows.
     */
    fun canHideExistingRowOnExclusion(entity: AudiobookEntity): Boolean {
        if (entity.isAliasHidden) return false
        if (entity.provenance != MediaProvenance.AUTO_SCAN.name) return false
        if (entity.isIntentionalDuplicate) return false
        if (entity.lastPositionMs > 0L) return false
        if (entity.isFinished) return false
        if (!entity.sourceEpubKey.isNullOrBlank()) return false
        if (!entity.syncJsonPath.isNullOrBlank()) return false
        if (entity.epubLinkState == EpubLinkState.EXPLICIT_UNLINKED.name ||
            entity.epubLinkState == EpubLinkState.LINKED_LOCAL.name
        ) return false
        return true
    }

    private fun matchesSingleRule(
        candidateCanonical: String?,
        normalizedCandidateRaw: String,
        rule: ExclusionRule
    ): Boolean {
        val ruleCanonical = rule.canonicalFolderKey?.takeIf { it.isNotBlank() }
        // When both sides have provable canonical identities, trust ONLY volume/path boundary.
        if (candidateCanonical != null && ruleCanonical != null) {
            return CanonicalMediaIdentity.isWithinFolderBoundary(candidateCanonical, ruleCanonical)
        }
        // If either side is unprovable (e.g., opaque third-party provider), allow only exact URI
        // or strict slash-delimited child path on the same raw URI scheme/authority.
        if (normalizedCandidateRaw.isEmpty() || rule.normalizedRaw.isEmpty()) return false
        if (ruleCanonical == null || candidateCanonical == null) {
            if (rule.rawUriOrPath.startsWith("content://") !=
                normalizedCandidateRaw.startsWith("content://")
            ) {
                return false
            }
            return normalizedCandidateRaw == rule.normalizedRaw ||
                normalizedCandidateRaw.startsWith("${rule.normalizedRaw}/")
        }
        return false
    }

    private fun resolveBestCanonicalKey(rawUriOrPath: String): String? {
        val cleaned = rawUriOrPath.trim().removePrefix("folder://")
        if (cleaned.isEmpty()) return null
        return CanonicalMediaIdentity.fileIdentityOf(cleaned)
            ?: CanonicalMediaIdentity.folderIdentityOf(cleaned)
    }

    private fun normalizeRawForBoundary(rawUriOrPath: String): String {
        val trimmed = rawUriOrPath.trim().removePrefix("folder://")
        if (trimmed.isEmpty()) return ""
        val decoded = when {
            trimmed.startsWith("content://") ->
                trimmed.substringBefore('?').substringBefore('#')
            trimmed.startsWith("file://") ->
                CanonicalMediaIdentity.percentDecode(
                    trimmed.removePrefix("file://").substringBefore('?').substringBefore('#')
                ).replace('\\', '/')
            else ->
                trimmed.replace('\\', '/')
        }
        return decoded.trimEnd('/')
    }
}
