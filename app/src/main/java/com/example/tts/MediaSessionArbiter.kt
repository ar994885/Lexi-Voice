package com.example.tts

import android.support.v4.media.session.MediaSessionCompat
import android.util.Log

/**
 * One phone, one set of media keys.
 *
 * Android delivers a headset or Bluetooth button to exactly one MediaSession — the
 * highest ranked active one — and does not fan it out. LexiVoice has two players, each
 * with its own session, so when both are active the loser goes silent while the winner
 * keeps playing. That is the "the earphone button does nothing and speech keeps going"
 * bug, and it comes back every time a feature leaves a second session active.
 *
 * Every player therefore takes ownership through here before it starts: acquiring
 * deactivates the other player's session first. Nothing else may activate a session.
 */
object MediaSessionArbiter {

    const val OWNER_TTS = "tts"
    const val OWNER_AUDIOBOOK = "audiobook"

    /**
     * One log tag for everything about the media keys, so a single
     * `adb logcat -s LexiMediaKeys` shows the whole handoff: who took the keys, which
     * session is active, and which player a press actually reached.
     *
     * Deliberately low volume — one line per key press or ownership change, never per
     * sentence — because this is the one part of the app that cannot be tested without a
     * device in hand.
     */
    const val LOG_TAG = "LexiMediaKeys"

    private val providers = LinkedHashMap<String, () -> MediaSessionCompat?>()

    @Volatile
    private var owner: String = ""

    /** Registers a player's session supplier. Called once, from the service's onCreate. */
    fun register(ownerName: String, provider: () -> MediaSessionCompat?) {
        synchronized(providers) { providers[ownerName] = provider }
    }

    /**
     * Takes the media keys for [ownerName], deactivating every other registered player
     * first. Call before `setActive(true)` and before publishing STATE_PLAYING.
     */
    fun acquire(ownerName: String) {
        synchronized(providers) {
            val previous = owner
            providers.forEach { (name, provider) ->
                if (name != ownerName) {
                    runCatching { provider()?.isActive = false }
                        .onFailure { Log.w(TAG, "could not deactivate $name session", it) }
                }
            }
            owner = ownerName
            if (previous != ownerName) {
                Log.i(LOG_TAG, "keys: $ownerName acquired (was '${previous.ifEmpty { "none" }}')")
            }
        }
    }

    /** Gives the keys back when a player stops, without touching the other player. */
    fun release(ownerName: String) {
        synchronized(providers) {
            if (owner == ownerName) {
                owner = ""
                Log.i(LOG_TAG, "keys: $ownerName released")
            }
        }
    }

    fun currentOwner(): String = owner

    /**
     * True when [ownerName] may make its own session active.
     *
     * Only the current owner — or a player when nothing owns the keys — may activate. Both
     * players acquire before they activate, so in practice this only refuses a *late*
     * activation: a callback in the player that just lost the keys, arriving after the other
     * player has taken them, must not silently take the button stack back. That is the
     * "a later callback changes ownership" case behind a handoff that only fails one way.
     */
    fun mayActivate(ownerName: String): Boolean {
        val current = owner
        val allowed = current.isEmpty() || current == ownerName
        if (!allowed) {
            Log.i(LOG_TAG, "keys: $ownerName refused activation, '$current' owns them")
        }
        return allowed
    }

    fun unregister(ownerName: String) {
        synchronized(providers) {
            providers.remove(ownerName)
            if (owner == ownerName) owner = ""
        }
    }

    private const val TAG = "MediaSessionArbiter"
}

/**
 * Swallows the second copy of one physical button press.
 *
 * A press can reach a service twice: once through `MediaButtonReceiver.handleIntent`
 * into the session callback, and once as a raw ACTION_MEDIA_BUTTON intent. It can also
 * arrive from two sources (headset and AVRCP) for a single click. Both copies carry the
 * same `(keyCode, eventTime)`, so ignoring a repeat inside [windowMs] collapses them to
 * one action without needing to know which route delivered them.
 */
class MediaKeyDebouncer(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    /**
     * When a press was seen, in milliseconds. Injected so the tests can drive it; it must
     * be a monotonic clock the app controls, never the event's own timestamp.
     */
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {

    private var lastKeyCode: Int = Int.MIN_VALUE
    private var lastSeenAtMs: Long = Long.MIN_VALUE

    /**
     * True when this is the second copy of a press already handled.
     *
     * The window is measured on ARRIVAL, not on [KeyEvent.getEventTime]. That field used
     * to be the key, and it is not trustworthy: a Bluetooth AVRCP or OEM headset can report
     * `eventTime = 0` for every press. The old test was `eventTime - lastEventTime <=
     * windowMs`, so the first press recorded 0 and every press after it looked like a
     * duplicate of the first — one press worked and the button then stayed dead for the
     * life of the service, because nothing ever calls [reset].
     *
     * Arrival time separates the two cases the event timestamp cannot: two deliveries of one
     * press land within a few milliseconds, two real presses never do.
     */
    fun shouldIgnore(keyCode: Int): Boolean {
        val now = clockMs()
        val repeated = keyCode == lastKeyCode &&
            lastSeenAtMs != Long.MIN_VALUE &&
            now - lastSeenAtMs <= windowMs
        if (!repeated) {
            lastKeyCode = keyCode
            lastSeenAtMs = now
        }
        return repeated
    }

    fun reset() {
        lastKeyCode = Int.MIN_VALUE
        lastSeenAtMs = Long.MIN_VALUE
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 200L
    }
}
