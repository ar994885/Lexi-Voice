package com.example.audiobook

import java.util.Locale

/**
 * One audio file, however the app happened to reach it.
 *
 * The same `.m4b` has at least three names: an absolute path from the directory scan
 * (`/storage/0000-0000/Audiobooks/Book/Volume 1/Vol 1.m4b`), a SAF document uri from the folder
 * picker (`content://…/document/0000-0000%3AAudiobooks%2FBook%2FVolume 1%2FVol 1.m4b`), and a
 * MediaStore id (`content://media/external/audio/media/1234`). Comparing those strings says
 * "different files" about the same file, so a refresh could add a standalone row beside a
 * folder audiobook that already plays it, and the count of leftover rows came out short.
 *
 * The identity is the storage volume plus the path inside it, which all three routes can name:
 *
 * | route | volume | path |
 * |---|---|---|
 * | absolute path | `0000-0000` | `Audiobooks/Book/Volume 1/Vol 1.m4b` |
 * | SAF document id | `0000-0000` | `Audiobooks/Book/Volume 1/Vol 1.m4b` |
 * | MediaStore | `0000-0000` | `Audiobooks/Book/Volume 1/` + display name |
 *
 * Deliberately not the file name alone: two volumes of one series are both called
 * `Vol 1.m4b`, and matching on the name would make one book's rows stand in for another's.
 * Case-insensitive, because the volumes these live on are.
 *
 * Pure Kotlin — no `android.net.Uri` — so it runs in the JVM unit tests like
 * [MapIndexConversion].
 */
object AudioFileIdentity {

    /** The route-independent key, or null when the uri names nothing this can resolve. */
    fun of(uri: String): String? {
        val raw = uri.trim()
        if (raw.isEmpty()) return null
        return when {
            raw.startsWith("/") -> fromPath(raw)
            raw.startsWith("content://") -> fromDocumentUri(raw)
            else -> null
        }
    }

    /**
     * `/storage/0000-0000/A/B.m4b` → `0000-0000:a/b.m4b`, and the internal-storage spellings
     * (`/storage/emulated/0/…`, `/sdcard/…`) → `primary:a/b.m4b`, which is what the SAF
     * document id uses for the same file.
     */
    fun fromPath(path: String): String? {
        val parts = path.trim().replace('\\', '/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        if (parts[0] == "sdcard") return build("primary", parts.drop(1))
        if (parts[0] == "storage" && parts.size > 2) {
            if (parts[1] == "emulated" && parts[2] == "0") return build("primary", parts.drop(3))
            return build(parts[1], parts.drop(2))
        }
        if (parts[0] == "mnt" && parts.size > 2) return build(parts[1], parts.drop(2))
        return null
    }

    /** `content://…/document/0000-0000%3AAudiobooks%2F…%2FVol 1.m4b` → the same key as the path. */
    fun fromDocumentUri(uri: String): String? {
        val marker = "/document/"
        val at = uri.lastIndexOf(marker)
        if (at < 0) return null
        val id = percentDecode(uri.substring(at + marker.length).substringBefore('?'))
        val colon = id.indexOf(':')
        if (colon <= 0 || colon >= id.lastIndex) return null
        val volume = normaliseVolume(id.substring(0, colon))
        val path = id.substring(colon + 1)
        if (path.startsWith("raw:")) {
            // `raw:/storage/…` is an absolute path wearing a document id: resolve it as one, or
            // the volume would be counted twice ("0000-0000:storage/0000-0000/…").
            val raw = path.removePrefix("raw:")
            return if (raw.startsWith("/")) fromPath(raw) else build(volume, raw.split('/'))
        }
        return build(volume, path.split('/'))
    }

    /**
     * A MediaStore row, which has no path of its own: the volume name and the relative
     * directory it sits in are what identify the file.
     */
    fun fromMediaStore(volumeName: String?, relativePath: String?, displayName: String): String? {
        if (displayName.isBlank()) return null
        // Both halves are required. Defaulting a missing volume to internal storage, or a
        // missing path to the root of it, invents a location: the key then matches a file
        // nobody said this was, and the caller cannot tell it was a guess.
        if (volumeName.isNullOrBlank()) return null
        if (relativePath.isNullOrBlank()) return null
        val volume = normaliseVolume(volumeName)
        val dirs = relativePath.split('/').filter { it.isNotEmpty() }
        return build(volume, dirs + displayName)
    }

    /**
     * The key MediaStore results are grouped by before anything is created or removed.
     *
     * An unknown identity never groups: it falls back to the uri, so two files that merely
     * share a name and a size stay two entries instead of collapsing into one and having one
     * of them deleted as the other's duplicate.
     */
    fun groupingKey(identity: String?, uri: String): String = identity ?: "uri:$uri"

    /** True when two uris, from any two routes, name the same file. */
    fun sameFile(first: String, second: String): Boolean {
        val a = of(first) ?: return false
        val b = of(second) ?: return false
        return a == b
    }

    private fun normaliseVolume(raw: String): String =
        when (val volume = raw.trim().lowercase(Locale.ROOT)) {
            // MediaStore's name for internal storage, and the two path spellings of it.
            "external_primary", "emulated", "sdcard" -> "primary"
            else -> volume
        }

    private fun build(volume: String, parts: List<String>): String? {
        val path = parts.filter { it.isNotEmpty() }.joinToString("/")
        if (path.isBlank()) return null
        return "$volume:$path".lowercase(Locale.ROOT)
    }

    /**
     * Decodes `%20` and friends.
     *
     * Hand-rolled rather than `URLDecoder`: that turns `+` into a space, which is wrong for a
     * uri path and would make `Vol 1+2.m4b` collide with `Vol 1 2.m4b`.
     */
    private fun percentDecode(raw: String): String {
        if (!raw.contains('%')) return raw
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '%' && i + 2 < raw.length) {
                val value = raw.substring(i + 1, i + 3).toIntOrNull(16)
                if (value != null) {
                    out.append(value.toChar())
                    i += 3
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }
}
