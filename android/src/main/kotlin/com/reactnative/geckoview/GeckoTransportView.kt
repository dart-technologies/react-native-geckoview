package com.reactnative.geckoview

import android.content.Context
import android.view.KeyEvent
import android.widget.EditText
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        registerForForwarding()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        synchronized(activeViews) {
            activeViews.removeAll { it.get() == null || it.get() === this }
        }
    }

    /** The real registration logic behind the attach trigger, internal so
     *  tests can exercise it — Robolectric does not propagate window attach
     *  to content views, so the trigger itself is untestable thin plumbing. */
    internal fun registerForForwarding() {
        synchronized(activeViews) {
            if (activeViews.none { it.get() === this }) {
                activeViews.add(java.lang.ref.WeakReference(this))
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (dispatchTransportKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    /**
     * The interception half of key dispatch, factored out so activity-level
     * forwarding evaluates exactly this and nothing more: a forward must
     * never become a second path into page content for unconsumed keys.
     * Returns true only when the key was consumed as transport (or its
     * paired release), false otherwise — callers then proceed with normal
     * dispatch exactly as if interception did not exist.
     */
    internal fun dispatchTransportKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val verb = transportKeyMapLookup(event.keyCode)
            if (verb != null) {
                // Repeat policy, scan round 1: DPAD keys DO auto-repeat when
                // held — the design's assumption that center/enter are exempt
                // was wrong. Repeats are honored only for the seek verbs,
                // where each repeat stepping again is the natural TV
                // hold-to-seek behavior; for every other verb a repeat is
                // consumed but not dispatched — a held toggle must not
                // oscillate playback, and repeated action verbs are at best
                // pointless. Consumed-not-dispatched rather than fall-through:
                // the initial press was intercepted, so its repeats leaking
                // into the page mid-gesture would be the worse inconsistency.
                if (event.repeatCount > 0 && verb !in REPEATABLE_VERBS) {
                    val delegate = session?.mediaSessionDelegate as? MediaDelegate
                    if (delegate != null && delegate.hasActivatedMedia()) return true
                } else if (dispatchTransportVerb(verb)) {
                    return true
                }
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
        return false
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

        /** Verbs whose key-repeat is meaningful: hold-to-seek. Everything
         *  else treats a held key as one press. */
        private val REPEATABLE_VERBS = setOf("seekForward", "seekBack")

        /**
         * Live instances, weakest-link bookkeeping: registered on attach,
         * removed on detach, nulls pruned on every interaction. UI-thread
         * confined in practice but guarded since input dispatch correctness
         * matters more than the cost of a monitor.
         */
        private val activeViews = mutableListOf<java.lang.ref.WeakReference<GeckoTransportView>>()

        /**
         * Activity-level forwarding entry point — the documented answer for
         * hosts whose chrome layout keeps Android focus off the browser
         * surface (docs/DESIGN-dpad-transport.md §2). In the dominant TV/AAOS
         * embedding the view holds focus and keys arrive naturally; hosts
         * with complex layouts forward instead:
         *
         *     override fun dispatchKeyEvent(event: KeyEvent): Boolean {
         *         if (GeckoTransportView.dispatchKeyEventToActiveView(event)) return true
         *         return super.dispatchKeyEvent(event)
         *     }
         *
         * Ordering honesty: an unconsumed forward (no active media, unmapped
         * key, feature disabled) falls through to normal dispatch unchanged,
         * so page keys are never eaten a second time. A key the view would
         * also see through the natural focus chain is evaluated twice only
         * when both evaluations are already no-ops.
         */
        /** Test-only registry reset — static state must not leak across
         *  test methods, and detach timing is not test-controlled. */
        internal fun clearActiveViewsForTesting() {
            synchronized(activeViews) { activeViews.clear() }
        }

        /**
         * Whether a focused view owns keys ahead of transport. Only editable
         * text fields qualify: their keys — submit keys above all — are the
         * editing interaction in progress, and no embedding treats transport
         * as primary mid-typing. Page inputs inside the gecko surface do NOT
         * qualify: gecko renders them without native editables, so the focus
         * owner is the GeckoView itself and the documented page-keys contract
         * (keys lost exactly while media is active) applies unchanged.
         */
        internal fun isEditingFocus(focused: android.view.View?): Boolean =
            focused is EditText

        @JvmStatic
        fun dispatchKeyEventToActiveView(event: KeyEvent): Boolean {
            val views = synchronized(activeViews) {
                activeViews.removeAll { it.get() == null }
                activeViews.mapNotNull { it.get() }
            }
            for (view in views) {
                if (view.transportKeyCodes.isNullOrEmpty()) continue
                // Editing-focus yield (ordering contract, scan-independent
                // defect class): a forward evaluates ahead of the window's
                // normal dispatch, so without this rule a focused text field
                // never receives its own keys while media plays — enter
                // becomes a play/pause toggle instead of the field's submit,
                // which is exactly the failure a host with chrome search
                // ships to every user. While any editable field in the
                // window holds focus, every key belongs to the editor/IME:
                // typing is never the moment media transport is primary.
                // The natural focus chain needs no such guard — keys arrive
                // at this view only after the focused view declined them.
                if (isEditingFocus(view.rootView?.findFocus())) continue
                // Interception only — never the view's full dispatch, or
                // unconsumed keys would gain a second path into page content
                // through the forward. Unconsumed means untouched, always.
                if (view.dispatchTransportKeyEvent(event)) return true
            }
            return false
        }
    }
}
