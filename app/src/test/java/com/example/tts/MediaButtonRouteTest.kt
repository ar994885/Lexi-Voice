package com.example.tts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The manifest is the crash.
 *
 * Both recorded crashes in `app.lexivoice.reader` were
 * `Unable to start receiver androidx.media.session.MediaButtonReceiver`, caused by
 * `IllegalStateException: Could not find any Service that handles
 * android.intent.action.MEDIA_BUTTON or implements a media browser service.` That receiver
 * only works when the app also declares a *service* with a MEDIA_BUTTON intent-filter, and
 * LexiVoice deliberately has none — its two playback services are internal.
 *
 * These assertions are the regression guard: no MEDIA_BUTTON receiver, no exported
 * playback service (the tempting, wrong "fix"), and no
 * `buildMediaButtonPendingIntent` call, which can only ever aim a PendingIntent at that
 * receiver.
 *
 * Scope: this checks the declared wiring, not Android's routing. Where a physical button
 * actually lands is a phone check — `adb shell dumpsys media_session` before and after the
 * handoff.
 */
class MediaButtonRouteTest {

    private fun file(vararg candidates: String): File? =
        candidates.map { File(it) }.firstOrNull { it.exists() }

    private fun manifest(): String {
        val file = file("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml")
        assertTrue(
            "AndroidManifest.xml not found from ${File(".").absolutePath}",
            file != null
        )
        // Comments explain why the receiver is gone; they are not declarations.
        return file!!.readText().replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
    }

    /** Source with its comments removed: a comment about a call is not a call. */
    private fun stripComments(source: String): String = source
        .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        .replace(Regex("//[^\\n]*"), "")

    @Test
    fun `no media button receiver is declared`() {
        val xml = manifest()
        assertFalse(
            "A MEDIA_BUTTON broadcast receiver is declared again. It cannot resolve a " +
                "handler service in this app and throws on every press.",
            xml.contains("androidx.media.session.MediaButtonReceiver")
        )
        assertFalse(
            "Something declares an android.intent.action.MEDIA_BUTTON intent-filter.",
            xml.contains("android.intent.action.MEDIA_BUTTON")
        )
    }

    @Test
    fun `playback services stay internal`() {
        val xml = manifest()
        for (name in listOf(".tts.TtsPlaybackService", ".audiobook.M4bPlaybackService")) {
            val start = xml.indexOf("android:name=\"$name\"")
            assertTrue("$name is missing from the manifest", start >= 0)
            val end = xml.indexOf('>', start)
            val tag = xml.substring(start, end)
            assertTrue(
                "$name must not be exported: exporting it to satisfy a media-button " +
                    "receiver would let other apps drive playback.",
                tag.contains("android:exported=\"false\"")
            )
        }
    }

    @Test
    fun `the broken pending intent helper is not used`() {
        val source = file(
            "src/main/java/com/example/tts/TtsPlaybackService.kt",
            "app/src/main/java/com/example/tts/TtsPlaybackService.kt"
        )
        assertTrue("TtsPlaybackService.kt not found", source != null)
        val text = stripComments(source!!.readText())
        assertFalse(
            "buildMediaButtonPendingIntent() aims its PendingIntent at the manifest " +
                "MediaButtonReceiver, so any press it produces crashes. Keys reach the " +
                "player through the session callback instead.",
            text.contains("buildMediaButtonPendingIntent")
        )
    }
}
