package com.example.tts

import android.content.Context

/**
 * The two switches the live TTS changes ship behind.
 *
 * Both default to on, and either can be turned off independently: with gapless queueing
 * off the player runs the single-utterance path exactly as before, and with word paint
 * off the reader keeps its sentence highlight and nothing else. With both off the app
 * behaves as it did before this work.
 *
 * They are read from a small preferences file rather than compiled in, so a build can
 * be flipped on a device with `adb shell run-as ... ` or from a settings surface later,
 * without a new APK. [gaplessQueueOverride] / [wordPaintOverride] exist for tests.
 */
object TtsFeatureFlags {

    const val PREFS_NAME = "lexivoice_tts_flags"
    const val PREF_GAPLESS_QUEUE = "tts_gapless_queue"
    const val PREF_WORD_PAINT = "tts_word_paint"

    @Volatile
    var gaplessQueueOverride: Boolean? = null

    @Volatile
    var wordPaintOverride: Boolean? = null

    fun gaplessQueueEnabled(context: Context?): Boolean =
        gaplessQueueOverride ?: read(context, PREF_GAPLESS_QUEUE, default = true)

    fun wordPaintEnabled(context: Context?): Boolean =
        wordPaintOverride ?: read(context, PREF_WORD_PAINT, default = true)

    /** Back to "both on", for tests. */
    fun resetOverrides() {
        gaplessQueueOverride = null
        wordPaintOverride = null
    }

    private fun read(context: Context?, key: String, default: Boolean): Boolean {
        if (context == null) return default
        return runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(key, default)
        }.getOrDefault(default)
    }
}
