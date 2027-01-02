package com.example.data.prefs

import org.json.JSONObject

const val FEATURE_TOUR_SCHEMA_VERSION = 2

/**
 * Shared first-use walkthrough identifiers.
 * Each feature owns a single persistent completion state shared across every entry point
 * (Reader, Library, Book Info, Studio, or Settings).
 */
enum class FeatureTourId(val key: String, val title: String) {
    EXPORT_AUDIO("export_audio", "Export audio"),
    EXPORT_EPUB("export_epub", "Export edited EPUB"),
    EDIT_TERMS("edit_terms", "Edit book text"),
    PRONUNCIATION_RULES("pronunciation_rules", "Pronunciation rules");

    companion object {
        fun fromKey(raw: String?): FeatureTourId? =
            entries.firstOrNull { it.key == raw }
    }
}

/**
 * Persistent, versioned completion state for all interactive feature walkthroughs.
 * Unknown keys from newer schemas are preserved so downgrades/updates never wipe completion.
 */
data class FeatureTourState(
    val completedVersions: Map<FeatureTourId, Int> = emptyMap(),
    private val unknownEntries: Map<String, Int> = emptyMap()
) {
    fun isCompleted(
        id: FeatureTourId,
        currentVersion: Int = FEATURE_TOUR_SCHEMA_VERSION
    ): Boolean = (completedVersions[id] ?: 0) >= currentVersion

    fun shouldShowOnOpen(
        id: FeatureTourId,
        currentVersion: Int = FEATURE_TOUR_SCHEMA_VERSION
    ): Boolean = !isCompleted(id, currentVersion)

    fun markCompleted(
        id: FeatureTourId,
        version: Int = FEATURE_TOUR_SCHEMA_VERSION
    ): FeatureTourState {
        val nextVersion = maxOf(completedVersions[id] ?: 0, version)
        return copy(completedVersions = completedVersions + (id to nextVersion))
    }

    fun reset(id: FeatureTourId): FeatureTourState =
        copy(completedVersions = completedVersions - id)

    fun resetAll(): FeatureTourState =
        copy(completedVersions = emptyMap())

    fun encode(): String {
        val obj = JSONObject()
        completedVersions.forEach { (id, version) ->
            obj.put(id.key, version)
        }
        unknownEntries.forEach { (key, version) ->
            obj.put(key, version)
        }
        return obj.toString()
    }

    companion object {
        fun decode(raw: String?): FeatureTourState {
            if (raw.isNullOrBlank()) return FeatureTourState()
            return runCatching {
                val obj = JSONObject(raw)
                val known = mutableMapOf<FeatureTourId, Int>()
                val unknown = mutableMapOf<String, Int>()
                val iter = obj.keys()
                while (iter.hasNext()) {
                    val key = iter.next()
                    val value = obj.optInt(key, 0).coerceAtLeast(0)
                    val id = FeatureTourId.fromKey(key)
                    if (id != null) {
                        known[id] = value
                    } else if (key.isNotBlank()) {
                        unknown[key] = value
                    }
                }
                FeatureTourState(completedVersions = known, unknownEntries = unknown)
            }.getOrDefault(FeatureTourState())
        }
    }
}
