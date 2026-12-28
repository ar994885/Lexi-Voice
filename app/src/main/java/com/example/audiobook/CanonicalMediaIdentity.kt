package com.example.audiobook

import java.util.Locale

enum class MediaProvenance {
    LEGACY_UNKNOWN,
    AUTO_SCAN,
    MANUAL_FILE,
    MANUAL_FOLDER,
    MANUAL_IMPORT,
    EXPORT
}

enum class EpubLinkState {
    UNSET,
    LINKED_LOCAL,
    EXPLICIT_UNLINKED,
    FOREIGN_HINT_ONLY
}

enum class MediaAvailabilityState {
    AVAILABLE,
    PERMISSION_LOST,
    MISSING_UNVERIFIED
}

enum class FolderScopeType {
    EPUB_WATCH,
    AUDIO_WATCH,
    AUDIO_EXPORT,
    AUDIO_EXCLUDED
}

enum class MediaAliasType {
    EPUB,
    AUDIO_FILE,
    AUDIO_FOLDER
}

enum class AliasRouteType {
    MEDIASTORE_AUDIO,
    MEDIASTORE_FILES,
    SAF_TREE,
    SAF_DOC,
    DIRECT_PATH,
    UNKNOWN
}

enum class GrantOwnerType {
    FOLDER_SCOPE,
    BOOK_ROW,
    AUDIOBOOK_ROW,
    EXPORT_DEST
}

/**
 * Shared pure-Kotlin canonical identity and boundary rules for both audio (B1) and EPUB (B2)
 * libraries, plus root-safe folder boundary matching for B4/B5 prerequisites.
 *
 * Rules:
 * - Only provable routes resolve to a canonical key:
 *   1. Absolute filesystem paths (`/storage/...`, `/sdcard/...`, `/mnt/...`) and `file:///...`.
 *   2. ExternalStorageProvider SAF document/tree URIs (`com.android.externalstorage.documents`).
 *   3. MediaStore rows with explicit non-blank `VOLUME_NAME` and `RELATIVE_PATH`.
 * - Opaque/third-party content URIs, missing volumes, missing relative paths, and traversal
 *   segments (`.` / `..`) return `null` — never guessed from title, size, duration, or basename.
 * - Case sensitivity: path casing is lowercased ONLY for verified case-insensitive volumes
 *   (`primary` and standard FAT/exFAT hex UUIDs `XXXX-XXXX`). All other volumes preserve exact
 *   path case.
 * - Percent-decoding never turns `+` into a space.
 */
object CanonicalMediaIdentity {

    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    private val HEX_VOLUME_UUID = Regex("^[0-9a-f]{4}-[0-9a-f]{4}$")

    /** Canonical identity for a file, or `null` if unprovable. */
    fun fileIdentityOf(uriOrPath: String): String? = resolve(uriOrPath, allowRoot = false)

    /** Canonical identity for a folder (including volume root like `"primary:"`), or `null`. */
    fun folderIdentityOf(uriOrPath: String): String? {
        val raw = uriOrPath.trim().removePrefix("folder://")
        if (raw.isEmpty()) return null
        return resolve(raw, allowRoot = true)
    }

    /** Extracts the containing canonical folder key from a canonical file key. */
    fun parentFolderIdentityOfFile(fileIdentity: String?): String? {
        if (fileIdentity.isNullOrBlank()) return null
        val colon = fileIdentity.indexOf(':')
        if (colon <= 0) return null
        val vol = fileIdentity.substring(0, colon)
        val path = fileIdentity.substring(colon + 1)
        if (path.isEmpty()) return null
        val lastSlash = path.lastIndexOf('/')
        return if (lastSlash < 0) "$vol:" else "$vol:${path.substring(0, lastSlash)}"
    }

    /**
     * Resolves a file identity from MediaStore metadata.
     * Both [volumeName] and [relativePath] must be explicitly present (never defaulted).
     * `"/"` is accepted as an explicit root relative path.
     */
    fun fromMediaStore(volumeName: String?, relativePath: String?, displayName: String): String? {
        if (displayName.isBlank()) return null
        if (volumeName.isNullOrBlank() || relativePath.isNullOrBlank()) return null
        val volume = normaliseVolume(volumeName)
        if (volume.isBlank()) return null
        val dirParts = splitAndValidatePath(relativePath) ?: return null
        val nameParts = splitAndValidatePath(displayName) ?: return null
        if (nameParts.size != 1) return null
        return buildKey(volume, dirParts + nameParts, allowRoot = false)
    }

    /**
     * Resolves a folder identity from MediaStore metadata.
     * `"/"` resolves cleanly to `"<volume>:"`.
     */
    fun folderFromMediaStore(volumeName: String?, relativePath: String?): String? {
        if (volumeName.isNullOrBlank() || relativePath.isNullOrBlank()) return null
        val volume = normaliseVolume(volumeName)
        if (volume.isBlank()) return null
        val dirParts = splitAndValidatePath(relativePath) ?: return null
        return buildKey(volume, dirParts, allowRoot = true)
    }

    /**
     * Root-safe recursive folder boundary check.
     * - Volume prefix must match exactly.
     * - A volume root folder key (`"primary:"`) matches every path on that volume.
     * - A non-root folder key (`"primary:music"`) matches itself and `"primary:music/..."`,
     *   never siblings with the same prefix (`"primary:musicology/..."`).
     */
    fun isWithinFolderBoundary(candidateKey: String, folderKey: String): Boolean {
        val cColon = candidateKey.indexOf(':')
        val fColon = folderKey.indexOf(':')
        if (cColon <= 0 || fColon <= 0) return false
        val cVol = candidateKey.substring(0, cColon)
        val fVol = folderKey.substring(0, fColon)
        if (cVol != fVol) return false

        val cPath = candidateKey.substring(cColon + 1).trimEnd('/')
        val fPath = folderKey.substring(fColon + 1).trimEnd('/')
        if (fPath.isEmpty()) return true
        return cPath == fPath || cPath.startsWith("$fPath/")
    }

    /**
     * Unknown identities never group with each other; they fall back to the exact URI string.
     */
    fun groupingKey(canonicalKey: String?, exactUri: String): String =
        canonicalKey ?: "uri:$exactUri"

    /**
     * Classifies discovery route from a raw URI or path string for alias bookkeeping.
     */
    fun routeTypeOf(uriOrPath: String): AliasRouteType {
        val raw = uriOrPath.trim().removePrefix("folder://")
        return when {
            raw.startsWith("/") || raw.startsWith("file://") -> AliasRouteType.DIRECT_PATH
            raw.startsWith("content://media/") && raw.contains("/audio/") -> AliasRouteType.MEDIASTORE_AUDIO
            raw.startsWith("content://media/") && raw.contains("/file") -> AliasRouteType.MEDIASTORE_FILES
            raw.startsWith("content://") && raw.contains("/document/") -> AliasRouteType.SAF_DOC
            raw.startsWith("content://") && raw.contains("/tree/") -> AliasRouteType.SAF_TREE
            else -> AliasRouteType.UNKNOWN
        }
    }

    /**
     * True only for storage volumes whose case-insensitivity is standard/verified on Android.
     * Custom mount names and unverified providers preserve original case.
     */
    fun isVerifiedCaseInsensitiveVolume(volume: String): Boolean {
        val lower = volume.lowercase(Locale.ROOT)
        return lower == "primary" || HEX_VOLUME_UUID.matches(lower)
    }

    /**
     * Normalizes a volume identifier. Case-insensitive UUIDs and Android internal aliases
     * are lowercased; unknown/custom volume identifiers preserve exact casing.
     */
    fun normaliseVolume(raw: String): String {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        return when {
            lower == "external_primary" || lower == "emulated" || lower == "sdcard" || lower == "primary" ->
                "primary"
            HEX_VOLUME_UUID.matches(lower) -> lower
            else -> trimmed
        }
    }

    /**
     * Strictly decides whether a secondary row may be soft-hidden as an automatic alias of an
     * existing row. Never soft-hides `LEGACY_UNKNOWN`, manual rows, exports, intentional
     * duplicates, linked rows, played rows, or rows with edits/notes.
     */
    fun canSoftHideAutomaticAudiobookAlias(
        candidateProvenance: String,
        candidateIntentionalDuplicate: Boolean,
        candidateCanonicalKey: String?,
        candidateLastPositionMs: Long,
        candidateIsFinished: Boolean,
        candidateSourceEpubKey: String?,
        candidateSyncJsonPath: String?,
        candidateEpubLinkState: String,
        existingProvenance: String,
        existingCanonicalKey: String?
    ): Boolean {
        if (candidateCanonicalKey.isNullOrBlank() || existingCanonicalKey.isNullOrBlank()) return false
        if (candidateCanonicalKey != existingCanonicalKey) return false
        if (candidateProvenance != MediaProvenance.AUTO_SCAN.name) return false
        if (existingProvenance != MediaProvenance.AUTO_SCAN.name) return false
        if (candidateIntentionalDuplicate) return false
        if (candidateLastPositionMs > 0L) return false
        if (candidateIsFinished) return false
        if (!candidateSourceEpubKey.isNullOrBlank()) return false
        if (!candidateSyncJsonPath.isNullOrBlank()) return false
        if (candidateEpubLinkState == EpubLinkState.EXPLICIT_UNLINKED.name ||
            candidateEpubLinkState == EpubLinkState.LINKED_LOCAL.name
        ) return false
        return true
    }

    fun canSoftHideAutomaticBookAlias(
        candidateProvenance: String,
        candidateIntentionalDuplicate: Boolean,
        candidateCanonicalKey: String?,
        candidateProgressPercent: Float,
        candidateLastOpenedAt: Long,
        candidateIsFinished: Boolean,
        candidateHasAnnotationsOrRules: Boolean,
        existingProvenance: String,
        existingCanonicalKey: String?
    ): Boolean {
        if (candidateCanonicalKey.isNullOrBlank() || existingCanonicalKey.isNullOrBlank()) return false
        if (candidateCanonicalKey != existingCanonicalKey) return false
        if (candidateProvenance != MediaProvenance.AUTO_SCAN.name) return false
        if (existingProvenance != MediaProvenance.AUTO_SCAN.name) return false
        if (candidateIntentionalDuplicate) return false
        if (candidateProgressPercent > 0f) return false
        if (candidateLastOpenedAt > 0L) return false
        if (candidateIsFinished) return false
        if (candidateHasAnnotationsOrRules) return false
        return true
    }

    private fun resolve(uriOrPath: String, allowRoot: Boolean): String? {
        val raw = uriOrPath.trim()
        if (raw.isEmpty()) return null
        return when {
            raw.startsWith("file://") -> {
                val stripped = percentDecode(raw.removePrefix("file://").substringBefore('?').substringBefore('#'))
                if (stripped.startsWith("/")) fromPath(stripped, allowRoot) else null
            }
            raw.startsWith("/") -> fromPath(raw, allowRoot)
            raw.startsWith("content://") -> fromContentUri(raw, allowRoot)
            else -> null
        }
    }

    private fun fromPath(path: String, allowRoot: Boolean): String? {
        val clean = path.trim().replace('\\', '/')
        val rawParts = clean.split('/').filter { it.isNotEmpty() }
        if (rawParts.isEmpty()) return null
        if (rawParts.any { it == "." || it == ".." }) return null

        return when {
            rawParts[0] == "sdcard" -> {
                buildKey("primary", rawParts.drop(1), allowRoot)
            }
            rawParts[0] == "storage" && rawParts.size >= 2 -> {
                if (rawParts[1] == "emulated") {
                    if (rawParts.size >= 3 && rawParts[2] == "0") {
                        buildKey("primary", rawParts.drop(3), allowRoot)
                    } else {
                        null
                    }
                } else {
                    val vol = normaliseVolume(rawParts[1])
                    buildKey(vol, rawParts.drop(2), allowRoot)
                }
            }
            rawParts[0] == "mnt" && rawParts.size >= 2 -> {
                val vol = normaliseVolume(rawParts[1])
                buildKey(vol, rawParts.drop(2), allowRoot)
            }
            else -> null
        }
    }

    private fun fromContentUri(uri: String, allowRoot: Boolean): String? {
        val withoutScheme = uri.removePrefix("content://")
        val authority = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        // Only ExternalStorageProvider document/tree URIs have provable volume + relative path.
        // Opaque providers (MediaStore ids, Downloads, cloud storage) return null here.
        if (!authority.equals(EXTERNAL_STORAGE_AUTHORITY, ignoreCase = true)) {
            return null
        }
        val pathPart = withoutScheme.substringAfter('/', missingDelimiterValue = "")
            .substringBefore('?')
            .substringBefore('#')

        val rawDocId = when {
            pathPart.contains("document/") -> pathPart.substringAfterLast("document/")
            allowRoot && pathPart.contains("tree/") -> pathPart.substringAfterLast("tree/")
            else -> return null
        }
        val decoded = percentDecode(rawDocId)
        val colon = decoded.indexOf(':')
        if (colon <= 0) return null
        val volumeRaw = decoded.substring(0, colon)
        val relPathRaw = decoded.substring(colon + 1)

        if (relPathRaw.startsWith("raw:")) {
            val rawAbs = relPathRaw.removePrefix("raw:")
            return if (rawAbs.startsWith("/")) {
                fromPath(rawAbs, allowRoot)
            } else {
                val parts = splitAndValidatePath(rawAbs) ?: return null
                buildKey(normaliseVolume(volumeRaw), parts, allowRoot)
            }
        }

        val volume = normaliseVolume(volumeRaw)
        if (volume.isBlank()) return null
        val parts = if (relPathRaw.isEmpty()) emptyList() else (splitAndValidatePath(relPathRaw) ?: return null)
        return buildKey(volume, parts, allowRoot)
    }

    private fun splitAndValidatePath(raw: String): List<String>? {
        val parts = raw.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        if (parts.any { it == "." || it == ".." }) return null
        return parts
    }

    private fun buildKey(volume: String, parts: List<String>, allowRoot: Boolean): String? {
        if (volume.isBlank()) return null
        if (parts.isEmpty()) {
            return if (allowRoot) "$volume:" else null
        }
        val joined = parts.joinToString("/")
        val normalizedPath = if (isVerifiedCaseInsensitiveVolume(volume)) {
            joined.lowercase(Locale.ROOT)
        } else {
            joined
        }
        return "$volume:$normalizedPath"
    }

    /**
     * Single-pass UTF-8 percent-decoding for URI path segments without converting `+` to space.
     * Literal invalid `%` sequences stay intact.
     */
    fun percentDecode(raw: String): String {
        if (!raw.contains('%')) return raw
        val out = StringBuilder(raw.length)
        val byteBuf = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '%' && i + 2 < raw.length) {
                val value = raw.substring(i + 1, i + 3).toIntOrNull(16)
                if (value != null) {
                    byteBuf.write(value)
                    i += 3
                    continue
                }
            }
            if (byteBuf.size() > 0) {
                out.append(byteBuf.toByteArray().toString(java.nio.charset.StandardCharsets.UTF_8))
                byteBuf.reset()
            }
            out.append(c)
            i++
        }
        if (byteBuf.size() > 0) {
            out.append(byteBuf.toByteArray().toString(java.nio.charset.StandardCharsets.UTF_8))
        }
        return out.toString()
    }
}
