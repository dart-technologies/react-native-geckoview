package com.reactnative.geckoview

import com.facebook.react.bridge.Arguments
import org.mozilla.geckoview.GeckoSession

class GeckoViewContentDelegate(
    private val module: GeckoViewModule,
    private val viewId: Int
) : GeckoSession.ContentDelegate {

    override fun onTitleChange(session: GeckoSession, title: String?) {
        val safeTitle = title ?: ""
        // Legacy spatial-navigation focus-exit fallback, gated behind an
        // explicit host opt-in: the document title is fully controlled by the
        // page, so honoring this prefix by default hands any web content the
        // trusted focus-exit signal. spatial-navigation 3.x and later signal
        // through the native `focusExit` message in WebExtensionController,
        // which pages cannot reach.
        val legacyDirection =
            if (GeckoSecurityConfig.current().allowLegacyTitleFocusExit &&
                safeTitle.startsWith(FOCUS_EXIT_TITLE_PREFIX)
            ) {
                safeTitle.substringAfter(FOCUS_EXIT_TITLE_PREFIX).lowercase()
                    .takeIf { isValidFocusExitDirection(it) }
            } else {
                null
            }
        if (legacyDirection != null) {
            val params = Arguments.createMap().apply {
                putString("direction", legacyDirection)
            }
            module.sendViewEvent(viewId, "onFocusExit", params)
        } else {
            // A prefix-carrying title with no valid direction is ordinary page
            // data, not a signal: it surfaces verbatim like any other title.
            val params = Arguments.createMap().apply {
                putString("title", safeTitle)
            }
            module.sendViewEvent(viewId, "onTitleChange", params)
        }
    }

    override fun onContextMenu(
        session: GeckoSession,
        screenX: Int,
        screenY: Int,
        element: GeckoSession.ContentDelegate.ContextElement
    ) {
        val params = Arguments.createMap().apply {
            putInt("x", screenX)
            putInt("y", screenY)
            putString("linkUri", element.linkUri)
            putString("srcUri", element.srcUri)
            putString("type", when (element.type) {
                GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE -> "image"
                GeckoSession.ContentDelegate.ContextElement.TYPE_VIDEO -> "video"
                GeckoSession.ContentDelegate.ContextElement.TYPE_AUDIO -> "audio"
                else -> "none"
            })
        }
        module.sendViewEvent(viewId, "onContextMenu", params)
    }

    /**
     * The page moved an element into or out of fullscreen presentation —
     * the compositor state changed, and nothing visible did: in an RN
     * hierarchy only the host can expand the view and hide chrome. This is
     * the cooperation contract's state channel (see
     * docs/DESIGN-fullscreen-cooperation.md): emission is a state pair, not
     * an edge, so a host mounting mid-fullscreen learns the truth with its
     * next event instead of never knowing.
     */
    override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
        val params = Arguments.createMap().apply {
            putBoolean("fullscreen", fullScreen)
        }
        module.sendViewEvent(viewId, "onFullScreen", params)
    }

    override fun onCrash(session: GeckoSession) = onContentProcessGone(session, "crash")

    override fun onKill(session: GeckoSession) = onContentProcessGone(session, "kill")

    /**
     * GeckoView has closed [session] because its content process died, so the
     * view is blank and its media has stopped, and no pause or stop is
     * guaranteed to follow. Give up the focus held for that media first, then
     * tell JS, so the host can show an error and remount the view.
     */
    private fun onContentProcessGone(session: GeckoSession, reason: String) {
        MediaDelegate.releaseFor(session)
        val params = Arguments.createMap().apply {
            putString("reason", reason)
        }
        module.sendViewEvent(viewId, "onContentProcessGone", params)
    }

    companion object {
        internal const val FOCUS_EXIT_TITLE_PREFIX = "__FOCUS_EXIT__:"

        private val FOCUS_EXIT_DIRECTIONS = setOf("up", "down", "left", "right")

        /**
         * The only directions the focus-exit signal may carry, matching the
         * codegen spec's `'up' | 'down' | 'left' | 'right'` union. Shared by
         * the legacy title path and the native messaging path so neither
         * forwards attacker-chosen values the JS type claims cannot occur.
         */
        internal fun isValidFocusExitDirection(direction: String): Boolean =
            direction in FOCUS_EXIT_DIRECTIONS
    }
}
