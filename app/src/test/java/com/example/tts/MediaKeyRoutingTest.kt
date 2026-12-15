package com.example.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Where one press goes when two players are open.
 *
 * The phone log for the reported bug: a Bluetooth Play reached `LexiVoiceTtsSession` and the
 * reader started, then the next `KEYCODE_MEDIA_PAUSE` presses went to `LexiVoiceM4bSession`
 * — the audiobook, which was paused — and the speech carried on. The press was not lost in
 * transit; it arrived, and the player that received it paused itself a second time.
 *
 * The same session callbacks are also called by Android's system media controls, which name
 * one player on purpose. So only hardware keys are routed (`onMediaButtonEvent`), and the
 * direct `onPlay()` / `onPause()` commands stay local — asserted here against the source,
 * because a `MediaSessionCompat.Callback` cannot be unit tested.
 */
class MediaKeyRoutingTest {

    private companion object {
        const val READER = "reader"
        const val AUDIOBOOK = "audiobook"
    }

    /** A hardware press that landed on one of the two players, given by name. */
    private fun pressedOn(
        key: KeyKind,
        pressedOnReader: Boolean,
        readerPlaying: Boolean,
        audiobookPlaying: Boolean,
        keysHeldBy: String
    ): PressRoute {
        val selfPlaying = if (pressedOnReader) readerPlaying else audiobookPlaying
        val otherPlaying = if (pressedOnReader) audiobookPlaying else readerPlaying
        val selfIsCurrent = keysHeldBy == if (pressedOnReader) READER else AUDIOBOOK
        return when (key) {
            KeyKind.PAUSE -> MediaKeyRouting.onPause(selfPlaying, otherPlaying)
            KeyKind.PLAY -> MediaKeyRouting.onPlay(selfPlaying, otherPlaying, selfIsCurrent)
            KeyKind.TOGGLE -> MediaKeyRouting.onToggle(selfPlaying, otherPlaying, selfIsCurrent)
        }
    }

    private enum class KeyKind { PLAY, PAUSE, TOGGLE }

    // ---- the logged sequence ---------------------------------------------------------------

    @Test
    fun `a pause on the paused audiobook goes to the reader that is speaking`() {
        // Both mini-players open, audiobook paused, reader speaking: the press from the log.
        assertEquals(
            PressRoute.FORWARD,
            pressedOn(
                KeyKind.PAUSE,
                pressedOnReader = false,
                readerPlaying = true,
                audiobookPlaying = false,
                keysHeldBy = READER
            )
        )
    }

    @Test
    fun `a pause on the reader that is speaking pauses the reader`() {
        assertEquals(
            PressRoute.HANDLE_LOCAL,
            pressedOn(KeyKind.PAUSE, true, readerPlaying = true, audiobookPlaying = false, keysHeldBy = READER)
        )
    }

    @Test
    fun `a pause on the paused reader goes to the audiobook that is playing`() {
        // The mirror image, and the reason the rule is not written as "always hand it on".
        assertEquals(
            PressRoute.FORWARD,
            pressedOn(KeyKind.PAUSE, true, readerPlaying = false, audiobookPlaying = true, keysHeldBy = AUDIOBOOK)
        )
    }

    @Test
    fun `a pause on the audiobook that is playing pauses the audiobook`() {
        assertEquals(
            PressRoute.HANDLE_LOCAL,
            pressedOn(KeyKind.PAUSE, false, readerPlaying = false, audiobookPlaying = true, keysHeldBy = AUDIOBOOK)
        )
    }

    @Test
    fun `a pause with both players paused changes nothing`() {
        // No speech to stop. Pausing an already paused player used to publish a fresh
        // PAUSED state and wake a service for nothing.
        for (pressedOnReader in listOf(true, false)) {
            assertEquals(
                PressRoute.IGNORE,
                pressedOn(KeyKind.PAUSE, pressedOnReader, readerPlaying = false, audiobookPlaying = false, keysHeldBy = READER)
            )
        }
    }

    // ---- the four presses on the phone ------------------------------------------------------

    /**
     * Four headset presses after the MP3 → reader handoff, replayed against the rules. The
     * presses land on the paused audiobook, which is the case that started the MP3 before.
     */
    private fun fourPresses(pressedOnReader: Boolean): List<Boolean> {
        var audiobookPlaying = false
        var readerPlaying = false
        // The handoff left the reader holding the keys.
        val keysHeldBy = READER
        val readerStates = mutableListOf<Boolean>()
        repeat(4) {
            val route = pressedOn(
                KeyKind.TOGGLE,
                pressedOnReader = pressedOnReader,
                readerPlaying = readerPlaying,
                audiobookPlaying = audiobookPlaying,
                keysHeldBy = keysHeldBy
            )
            when (route) {
                // A toggle acts on the player it belongs to: pause while playing, play while paused.
                PressRoute.HANDLE_LOCAL ->
                    if (pressedOnReader) readerPlaying = !readerPlaying else audiobookPlaying = !audiobookPlaying
                // A forwarded toggle arrives as the resolved command, never as another toggle.
                PressRoute.FORWARD -> {
                    val otherPlaying = if (pressedOnReader) audiobookPlaying else readerPlaying
                    val resolved = MediaKeyRouting.forwardedToggle(otherPlaying) == ForwardedCommand.PAUSE
                    if (pressedOnReader) audiobookPlaying = !resolved else readerPlaying = !resolved
                }
                PressRoute.IGNORE -> Unit
            }
            assertFalse("the MP3 must stay paused, press ${it + 1}", audiobookPlaying)
            readerStates += readerPlaying
        }
        return readerStates
    }

    @Test
    fun `four presses on the paused audiobook resume, pause, resume and pause the reader`() {
        assertEquals(listOf(true, false, true, false), fourPresses(pressedOnReader = false))
    }

    @Test
    fun `four presses on the reader do the same and still never start the MP3`() {
        assertEquals(listOf(true, false, true, false), fourPresses(pressedOnReader = true))
    }

    // ---- what a forwarded toggle becomes ----------------------------------------------------

    @Test
    fun `a forwarded toggle pauses the player that is speaking`() {
        assertEquals(ForwardedCommand.PAUSE, MediaKeyRouting.forwardedToggle(otherPlaying = true))
    }

    @Test
    fun `a forwarded toggle resumes a player that is not`() {
        // Nothing is playing, so the press belongs to the player holding the keys: it is
        // resumed, not toggled — the receiving player decides a toggle from ExoPlayer, which
        // reports not-playing while it buffers, so a toggle could come back as Play.
        assertEquals(ForwardedCommand.RESUME, MediaKeyRouting.forwardedToggle(otherPlaying = false))
    }

    // ---- the toggle that used to start the MP3 ---------------------------------------------

    @Test
    fun `a toggle on the paused audiobook goes to the player holding the keys`() {
        assertEquals(
            PressRoute.FORWARD,
            pressedOn(KeyKind.TOGGLE, false, readerPlaying = false, audiobookPlaying = false, keysHeldBy = READER)
        )
    }

    @Test
    fun `a toggle on the paused audiobook starts it when it is the player holding the keys`() {
        assertEquals(
            PressRoute.HANDLE_LOCAL,
            pressedOn(KeyKind.TOGGLE, false, readerPlaying = false, audiobookPlaying = false, keysHeldBy = AUDIOBOOK)
        )
    }

    @Test
    fun `a toggle pauses the player that is speaking`() {
        assertEquals(
            PressRoute.HANDLE_LOCAL,
            pressedOn(KeyKind.TOGGLE, true, readerPlaying = true, audiobookPlaying = false, keysHeldBy = READER)
        )
    }

    // ---- Play, which must keep working in both directions ----------------------------------

    @Test
    fun `a play on the paused audiobook still starts the audiobook`() {
        // The handoff that already worked: the audiobook's own Play, with the reader
        // speaking, must still switch to the audiobook.
        assertEquals(
            PressRoute.HANDLE_LOCAL,
            pressedOn(KeyKind.PLAY, false, readerPlaying = true, audiobookPlaying = false, keysHeldBy = READER)
        )
    }

    @Test
    fun `a play on a paused player that does not hold the keys goes to the one that does`() {
        assertEquals(
            PressRoute.FORWARD,
            pressedOn(KeyKind.PLAY, false, readerPlaying = false, audiobookPlaying = false, keysHeldBy = READER)
        )
    }

    @Test
    fun `a play on a player that is already playing changes nothing`() {
        // One press, one action: a second Play must not restart the chapter.
        assertEquals(
            PressRoute.IGNORE,
            pressedOn(KeyKind.PLAY, true, readerPlaying = true, audiobookPlaying = false, keysHeldBy = READER)
        )
    }

    // ---- the wiring the functions above cannot reach ----------------------------------------

    private fun serviceSource(path: String): String {
        val file = listOf(File(path), File("app/$path")).firstOrNull { it.exists() }
        assertTrue("$path not found from ${File(".").absolutePath}", file != null)
        // A comment about a call is not a call.
        return file!!.readText()
            .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("//[^\\n]*"), "")
    }

    private val ttsPath = "src/main/java/com/example/tts/TtsPlaybackService.kt"
    private val audiobookPath = "src/main/java/com/example/audiobook/M4bPlaybackService.kt"

    /** The body of one `override fun` in a service, comments already stripped. */
    private fun body(source: String, signature: String): String {
        val start = source.indexOf(signature)
        assertTrue("$signature not found", start >= 0)
        val next = source.indexOf("override fun", start + signature.length)
        return source.substring(start, if (next > start) next else source.length)
    }

    @Test
    fun `both players handle the raw key event`() {
        // Without this the audiobook fell through to Android's default handling, which turns
        // a toggle into onPlay and started the paused MP3 over the reader.
        for ((name, path) in listOf("TtsPlaybackService" to ttsPath, "M4bPlaybackService" to audiobookPath)) {
            assertTrue(
                "$name must implement onMediaButtonEvent so a hardware key is routed " +
                    "instead of being translated against the published state.",
                serviceSource(path).contains("override fun onMediaButtonEvent(")
            )
        }
    }

    @Test
    fun `direct play and pause commands stay local`() {
        for ((name, path) in listOf("TtsPlaybackService" to ttsPath, "M4bPlaybackService" to audiobookPath)) {
            val source = serviceSource(path)
            val onPlay = body(source, "override fun onPlay()")
            val onPause = body(source, "override fun onPause()")
            assertTrue(
                "$name: onPlay() is a transport command from the system controls and must " +
                    "resume this player, not be handed to the other one.",
                onPlay.contains("resumePlayback()") && !onPlay.contains("MediaKeyRouting")
            )
            assertTrue(
                "$name: onPause() is a transport command from the system controls and must " +
                    "pause this player, not be handed to the other one.",
                onPause.contains("pausePlayback()") && !onPause.contains("MediaKeyRouting")
            )
        }
    }

    @Test
    fun `both players route a hardware press instead of obeying it`() {
        for ((name, path) in listOf("TtsPlaybackService" to ttsPath, "M4bPlaybackService" to audiobookPath)) {
            val source = serviceSource(path)
            assertTrue(
                "$name must decide a hardware press through MediaKeyRouting; calling " +
                    "pausePlayback() straight from the key handler is the bug that " +
                    "swallowed a press meant for the other player.",
                source.contains("MediaKeyRouting.onPause(") &&
                    source.contains("MediaKeyRouting.onPlay(") &&
                    source.contains("MediaKeyRouting.onToggle(")
            )
        }
    }

    @Test
    fun `no press is forwarded as a toggle`() {
        // The receiving player would decide the toggle from its own transport, and ExoPlayer
        // reports not-playing while it buffers — so a forwarded toggle could come back as
        // Play. Forwarding resolves it first (ACTION_PAUSE / ACTION_RESUME).
        val pairs = listOf(
            "TtsPlaybackService" to ttsPath,
            "M4bPlaybackService" to audiobookPath
        )
        for ((name, path) in pairs) {
            val source = serviceSource(path)
            val forwardsToggle = Regex(
                "sendAction\\(this, (M4bPlaybackService|TtsPlaybackService)\\.ACTION_TOGGLE_PLAY_PAUSE\\)"
            ).containsMatchIn(source)
            assertFalse(
                "$name must forward the resolved command (ACTION_PAUSE / ACTION_RESUME), " +
                    "not ACTION_TOGGLE_PLAY_PAUSE.",
                forwardsToggle
            )
        }
    }

    @Test
    fun `the audiobook session follows the transport, not the published state`() {
        assertTrue(
            "The audiobook must take the media keys only while its transport is playing. " +
                "The published isPlaying is set when a book loads, before ExoPlayer starts, " +
                "and taking the keys on that alone is how a paused audiobook kept the " +
                "button stack from the reader that was speaking.",
            serviceSource(audiobookPath).contains("val playing = isTransportPlaying()")
        )
    }
}
