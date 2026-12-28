package com.example.audiobook

/**
 * Compatibility facade over [CanonicalMediaIdentity] so all existing audio callers and tests
 * share a single identity model with zero duplicate deduping logic.
 */
object AudioFileIdentity {

    /** The route-independent canonical file key, or null when the uri cannot be proven. */
    fun of(uri: String): String? = CanonicalMediaIdentity.fileIdentityOf(uri)

    /** Canonical folder key (supports volume root like `"primary:"`), or null when unprovable. */
    fun folderOf(uriOrPath: String): String? = CanonicalMediaIdentity.folderIdentityOf(uriOrPath)

    /** `/storage/0000-0000/A/B.m4b` → `0000-0000:a/b.m4b`, preserving case on unverified volumes. */
    fun fromPath(path: String): String? = CanonicalMediaIdentity.fileIdentityOf(path)

    /** ExternalStorageProvider SAF document URI → canonical file key. */
    fun fromDocumentUri(uri: String): String? =
        if (uri.trim().startsWith("content://")) CanonicalMediaIdentity.fileIdentityOf(uri) else null

    /** MediaStore row identity requiring both non-blank volume name and relative path. */
    fun fromMediaStore(volumeName: String?, relativePath: String?, displayName: String): String? =
        CanonicalMediaIdentity.fromMediaStore(volumeName, relativePath, displayName)

    /** Grouping key falling back to exact URI when identity is unknown. */
    fun groupingKey(identity: String?, uri: String): String =
        CanonicalMediaIdentity.groupingKey(identity, uri)

    /** True when two URIs from any provable routes name the exact same file. */
    fun sameFile(first: String, second: String): Boolean {
        val a = of(first) ?: return false
        val b = of(second) ?: return false
        return a == b
    }
}
