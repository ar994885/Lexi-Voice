package com.example.tts

/**
 * What a player does with one transport press that reached its session.
 */
enum class PressRoute {
    /** The press is this player's to act on. */
    HANDLE_LOCAL,

    /** The press belongs to the other player: hand it on as the same explicit command. */
    FORWARD,

    /** Nothing changes. */
    IGNORE
}

/**
 * The three transport presses, decided from what a player can check at the moment the press
 * lands: whether it is playing, whether the other player is, and whether it is the player
 * holding the media keys.
 *
 * Android delivers a headset or Bluetooth press to exactly one session, and which one it
 * picks is not something the app controls: it can be the player that is speaking, and it can
 * be the other player that paused a moment ago. The reported failure was the second case — a
 * `KEYCODE_MEDIA_PAUSE` landed on the paused audiobook while the reader was speaking, and the
 * press died there: the audiobook paused itself a second time and the speech carried on.
 *
 * Only hardware keys come through here. `onPlay()` / `onPause()` are also called by Android's
 * system media controls — the lock screen, the media output switcher — and those name one
 * player on purpose, so a direct command stays local and is never handed to the other one.
 *
 * A forwarded press is sent as an explicit action (`ACTION_PAUSE`, `ACTION_RESUME`,
 * `ACTION_TOGGLE_PLAY_PAUSE`), never re-dispatched as a key event, so one physical press
 * still runs exactly one action and cannot bounce between the two players.
 *
 * Plain functions over booleans, because a `MediaSessionCompat.Callback` cannot be unit
 * tested and this is the part that keeps going wrong.
 */
/** What a forwarded toggle becomes on the other player. */
enum class ForwardedCommand { PAUSE, RESUME }

object MediaKeyRouting {

    /**
     * A toggle is resolved before it is handed on: the player that receives it would decide
     * a toggle from its own transport, and ExoPlayer reports `isPlaying == false` while it
     * buffers — so a forwarded toggle could come back as Play. Pausing the player that is
     * speaking, and resuming the one that is not, cannot be reinterpreted.
     */
    fun forwardedToggle(otherPlaying: Boolean): ForwardedCommand =
        if (otherPlaying) ForwardedCommand.PAUSE else ForwardedCommand.RESUME

    /**
     * A hardware Play press.
     *
     * With the other player speaking, this player is asking to take over — the handoff that
     * already worked and must keep working. With nothing playing, the press belongs to
     * whoever holds the keys, so it goes there rather than starting a paused player the user
     * was not using.
     */
    fun onPlay(selfPlaying: Boolean, otherPlaying: Boolean, selfIsCurrent: Boolean): PressRoute =
        when {
            selfPlaying -> PressRoute.IGNORE
            otherPlaying -> PressRoute.HANDLE_LOCAL
            selfIsCurrent -> PressRoute.HANDLE_LOCAL
            else -> PressRoute.FORWARD
        }

    /**
     * A hardware Pause press: pause this player when it is the one playing, hand the press to
     * the other player when that is the one playing, and do nothing when neither is.
     *
     * The last case matters: with both players paused there is no speech to stop, and pausing
     * an already paused player used to publish a fresh PAUSED state and wake a service for
     * nothing.
     */
    fun onPause(selfPlaying: Boolean, otherPlaying: Boolean): PressRoute = when {
        selfPlaying -> PressRoute.HANDLE_LOCAL
        otherPlaying -> PressRoute.FORWARD
        else -> PressRoute.IGNORE
    }

    /**
     * The single button on a one-button headset. It means "stop what I am hearing, or start
     * what I was last using" — so with the other player speaking it pauses that player, and
     * with nothing playing it goes to the player that holds the keys. A local toggle would
     * instead start this player, which is how a headset button over the top of the reader
     * started the paused audiobook.
     */
    fun onToggle(selfPlaying: Boolean, otherPlaying: Boolean, selfIsCurrent: Boolean): PressRoute =
        when {
            selfPlaying -> PressRoute.HANDLE_LOCAL
            otherPlaying -> PressRoute.FORWARD
            selfIsCurrent -> PressRoute.HANDLE_LOCAL
            else -> PressRoute.FORWARD
        }
}
