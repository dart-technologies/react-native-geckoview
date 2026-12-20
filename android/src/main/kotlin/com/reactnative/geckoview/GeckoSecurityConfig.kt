package com.reactnative.geckoview

/**
 * Runtime security knobs that must be configured before GeckoRuntime starts.
 *
 * Defaults are intentionally conservative. Host apps can opt in before the
 * first GeckoView mount via `configureGeckoViewSecurity(...)`.
 */
object GeckoSecurityConfig {
    data class Options(
        val allowDrm: Boolean = false,
        val allowAutoplay: Boolean = false,
        val enableConsoleOutput: Boolean = false,
        /**
         * GeckoView `ContentBlocking.CookieBehavior` constant applied at runtime
         * init. Defaults to `ACCEPT_NON_TRACKERS`; host apps can override before
         * the first GeckoView mount.
         */
        val cookieBehavior: Int =
            org.mozilla.geckoview.ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS,
        /**
         * Max captured snapshot size in pixels before `captureSnapshot` rejects
         * with `SNAPSHOT_TOO_LARGE`. Defaults to 16,777,216 (4096×4096).
         */
        val maxSnapshotPixels: Long = 4096L * 4096L,
        /**
         * Honor the legacy `__FOCUS_EXIT__:<direction>` document.title prefix as
         * a focus-exit signal. Defaults to false: the title is fully controlled
         * by the page, so any web content could otherwise forge the trusted
         * spatial-navigation signal and yank host focus at will. Enable only
         * for hosts pinned to a spatial-navigation extension older than 3.x
         * (whose injected-script path cannot use native messaging); 3.x and
         * later use the trusted message channel and are unaffected.
         */
        val allowLegacyTitleFocusExit: Boolean = false,
    )

    @Volatile
    private var options: Options = Options()

    fun current(): Options = options

    @Synchronized
    fun set(next: Options) {
        options = next
        GeckoViewPermissionDelegate.autoGrantDrm = next.allowDrm
        GeckoViewPermissionDelegate.autoGrantAutoplay = next.allowAutoplay
    }

    @Synchronized
    internal fun resetForTests() {
        set(Options())
    }
}
