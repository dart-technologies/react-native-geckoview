package com.reactnative.geckoview

import android.content.Context
import android.view.KeyEvent
import org.mozilla.geckoview.GeckoView

/**
 * GeckoView subclass implementing focus-independent D-pad/rotary media
 * transport (docs/DESIGN-dpad-transport.md — B1, the v0.4 thesis).
 *
 * The contract in one paragraph: keys named in [transportKeyMap] are
 * consumed before page dispatch — the page never sees them — but only
 * while a media session is active in the bound session. Without active
 * media every key passes through untouched, because transport commands
 * would no-op anyway and the keys (center especially) are the page's
 * activation affordances. This gating is what makes pre-dispatch
 * interception honest: the user loses page keys exactly when media
 * transport is the surface's primary function.
 *
 * Intercepted commands ride [MediaDelegate.dispatchTransportCommand] —
 * the identical path platform media keys travel, so the playback-
 * restriction gate, host event emission, and command interception apply
 * unchanged. A D-pad press while driving is a media key press while
 * driving.
 */
class GeckoTransportView(context: Context) : GeckoView(context) {

    /**
     * Keycode → transport verb, applied by the view manager from the
     * `transportKeyMap` prop. Empty/null disables interception entirely.
     * Mutated only on the UI thread (prop application); read only on the
     * UI thread (input dispatch).
     */
    internal var transportKeyCodes: Map<Int, String>? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            // Key-repeat is deliberately not filtered: direction keys repeat
            // when held, and each repeat dispatching another seek-step is the
            // natural TV hold-to-seek behavior — while center/enter are action
            // keys Android does not repeat, so toggles are safe by construction.
            val verb = transportKeyMapLookup(event.keyCode)
            if (verb != null && dispatchTransportVerb(verb)) {
                return true
            }
        } else if (event.action == KeyEvent.ACTION_UP) {
            // Consume the release for any key whose press would intercept:
            // a stray keyup reaching the page without its keydown is worse
            // input hygiene than symmetric consumption, and the residual
            // mismatch windows (activation changing mid-gesture) are rare
            // and benign in both directions.
            val verb = transportKeyMapLookup(event.keyCode)
            if (verb != null) {
                val delegate = session?.mediaSessionDelegate as? MediaDelegate
                if (delegate != null && delegate.hasActivatedMedia()) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun transportKeyMapLookup(keyCode: Int): String? = transportKeyCodes?.get(keyCode)

    /**
     * Resolve and dispatch a mapped verb against the bound session's media
     * delegate. Returns false — letting the key fall through to the page —
     * when no media is active (the gating rule) or nothing can execute.
     */
    private fun dispatchTransportVerb(verb: String): Boolean {
        val delegate = session?.mediaSessionDelegate as? MediaDelegate ?: return false
        if (!delegate.hasActivatedMedia()) return false
        val command = when (verb) {
            "togglePlayPause" ->
                if (delegate.isAnythingPlaying()) TransportCommand.PAUSE else TransportCommand.PLAY
            "play" -> TransportCommand.PLAY
            "pause" -> TransportCommand.PAUSE
            "stop" -> TransportCommand.STOP
            "seekForward" -> TransportCommand.SEEK_FORWARD
            "seekBack" -> TransportCommand.SEEK_BACK
            "nextTrack" -> TransportCommand.NEXT_TRACK
            "previousTrack" -> TransportCommand.PREVIOUS_TRACK
            else -> return false
        }
        delegate.dispatchTransportCommand(command)
        return true
    }

    companion object {
        /**
         * Semantic key name → Android keycode. The JS contract uses the
         * names; keycodes never cross the bridge. Rotary entries are
         * AOSP-grounded: rotation arrives as NAVIGATE_NEXT/PREVIOUS and
         * nudges as SYSTEM_NAVIGATION_* (CarInputService.java), NOT as
         * nonexistent KEYCODE_ROTATE_* constants.
         */
        internal val SEMANTIC_KEYCODES: Map<String, Int> = mapOf(
            "dpadCenter" to KeyEvent.KEYCODE_DPAD_CENTER,
            "dpadUp" to KeyEvent.KEYCODE_DPAD_UP,
            "dpadDown" to KeyEvent.KEYCODE_DPAD_DOWN,
            "dpadLeft" to KeyEvent.KEYCODE_DPAD_LEFT,
            "dpadRight" to KeyEvent.KEYCODE_DPAD_RIGHT,
            "enter" to KeyEvent.KEYCODE_ENTER,
            "navigateNext" to KeyEvent.KEYCODE_NAVIGATE_NEXT,
            "navigatePrevious" to KeyEvent.KEYCODE_NAVIGATE_PREVIOUS,
            "nudgeUp" to KeyEvent.KEYCODE_SYSTEM_NAVIGATION_UP,
            "nudgeDown" to KeyEvent.KEYCODE_SYSTEM_NAVIGATION_DOWN,
            "nudgeLeft" to KeyEvent.KEYCODE_SYSTEM_NAVIGATION_LEFT,
            "nudgeRight" to KeyEvent.KEYCODE_SYSTEM_NAVIGATION_RIGHT
        )

        internal val VALID_VERBS = setOf(
            "togglePlayPause", "play", "pause", "stop",
            "seekForward", "seekBack", "nextTrack", "previousTrack"
        )
    }
}
