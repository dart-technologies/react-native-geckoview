package com.reactnative.geckoview

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import com.facebook.react.uimanager.ThemedReactContext
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession

class GeckoViewNavigationDelegate(
    private val context: ThemedReactContext,
    private val module: GeckoViewModule,
    private val viewId: Int
) : GeckoSession.NavigationDelegate {

    override fun onLocationChange(
        session: GeckoSession,
        url: String?,
        perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
        hasUserGesture: Boolean
    ) {
        GeckoLog.d(TAG, "onLocationChange")
        if (url == null) return

        val params = com.facebook.react.bridge.Arguments.createMap().apply {
            putString("url", url)
        }
        module.sendViewEvent(viewId, "onGeckoLocationChange", params)

        // Post-commit deep-link prompts (a committed https navigation to the
        // Play Store or Maps) fire only on an active user gesture. Scripted
        // redirects used to be able to loop these into an endless queue of
        // system dialogs. Hosts that want gesture-less deep-linking implement
        // it themselves from the onGeckoLocationChange event above.
        if (!hasUserGesture) {
            return
        }
        handleExternalNavigation(url)
    }

    // Navigation-capability state for the combined event. GeckoView reports
    // the two capabilities in separate callbacks, but hosts rendering nav
    // chrome consume them as a pair — delivered separately they can be
    // momentarily inconsistent across a fast navigate-back, so the view
    // event carries both values atomically, re-emitted from either callback.
    // Both start false: a fresh session has empty history by definition.
    private var canGoBack = false
    private var canGoForward = false

    override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
        if (this.canGoBack == canGoBack) return
        this.canGoBack = canGoBack
        emitNavigationCapability()
    }

    override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
        if (this.canGoForward == canGoForward) return
        this.canGoForward = canGoForward
        emitNavigationCapability()
    }

    private fun emitNavigationCapability() {
        val params = com.facebook.react.bridge.Arguments.createMap().apply {
            putBoolean("canGoBack", canGoBack)
            putBoolean("canGoForward", canGoForward)
        }
        module.sendViewEvent(viewId, "onGeckoNavigationCapabilityChange", params)
    }

    override fun onNewSession(
        session: GeckoSession,
        uri: String
    ): GeckoResult<GeckoSession>? {
        GeckoLog.d(TAG, "onNewSession")

        // Reject popups that carry a dangerous scheme. A popup URL feeds back
        // into host-app JS — a page calling `window.open("javascript:...")`
        // must not be handed that URL for the app to re-load in a new session.
        if (!isSafePopupUri(uri)) {
            GeckoLog.d(TAG, "Dropping onNewSession with disallowed scheme")
            return null
        }

        // Informational only: unlike the onPopupPrompt path, this result type
        // (GeckoResult<GeckoSession>) cannot be deferred for a host decision —
        // answering it would mean materializing a new window, which is host
        // product scope. So no promptId is emitted: a host must never be shown
        // an "Allow" button that silently resolves nothing. The targetUri is
        // included so the host can offer to open it in the current view.
        //
        // The denial above is unconditional; only the notification is
        // rate-limited. A page looping window.open would otherwise mint an
        // unbounded stream of non-coalescable view events (and, in hosts that
        // surface each one, a stacked-dialog takeover — the same abuse class
        // as the external-launch funnel).
        if (claimPopupBlockedNotifySlot(viewId)) {
            val params = com.facebook.react.bridge.Arguments.createMap().apply {
                putString("targetUri", uri)
            }
            module.sendViewEvent(viewId, "onGeckoPopupBlocked", params)
        }

        return null
    }

    /**
     * Gate top-frame loads. Navigations carrying dangerous schemes —
     * `javascript:`, `data:`, `file:`, `content:`, `blob:` — are denied
     * outright; `intent:` is intercepted and routed through
     * [handleIntentScheme] (which pops a confirmation dialog), returning DENY
     * so Gecko itself doesn't try to render the `intent://` URL.
     *
     * Without this override, every scheme silently loads. A page that
     * redirects to `javascript:alert(document.cookie)` would execute script
     * in the prior origin's context (effective XSS); a redirect to
     * `file:///data/data/...` would let the page probe app-sandbox paths.
     */
    override fun onLoadRequest(
        session: GeckoSession,
        request: GeckoSession.NavigationDelegate.LoadRequest
    ): GeckoResult<AllowOrDeny>? {
        val decision = decideNavigation(
            request.uri,
            isTopFrame = true,
            hasUserGesture = request.hasUserGesture,
            isDirectNavigation = request.isDirectNavigation,
        )
        return GeckoResult.fromValue(decision)
    }

    /**
     * Gate subframe loads. Subframes are riskier than top-frame because
     * parent-frame JS typically ignores subframe load failures, so a page can
     * silently probe many URLs looking for exploitable handlers. External-app
     * navigation (intent://, market://) is NEVER routed from a subframe —
     * attackers frequently use iframes to launch `intent://` without user
     * awareness.
     */
    override fun onSubframeLoadRequest(
        session: GeckoSession,
        request: GeckoSession.NavigationDelegate.LoadRequest
    ): GeckoResult<AllowOrDeny>? = GeckoResult.fromValue(decideSubframeNavigation(request.uri))

    internal fun decideSubframeNavigation(uri: String): AllowOrDeny {
        val scheme = uri.substringBefore(':', missingDelimiterValue = "").lowercase()
        return when {
            scheme in ALLOWED_NAVIGATION_SCHEMES -> AllowOrDeny.ALLOW
            // A proof-level gate fails closed: LoadRequest.uri is documented
            // @NonNull absolute, so a scheme-less URI is outside the contract
            // and is denied rather than waved through.
            else -> {
                GeckoLog.d(TAG, "Denying subframe load with disallowed scheme")
                AllowOrDeny.DENY
            }
        }
    }

    internal fun decideNavigation(
        uri: String,
        isTopFrame: Boolean,
        hasUserGesture: Boolean = false,
        isDirectNavigation: Boolean = false,
    ): AllowOrDeny {
        val scheme = uri.substringBefore(':', missingDelimiterValue = "").lowercase()
        return when {
            scheme in ALLOWED_NAVIGATION_SCHEMES -> AllowOrDeny.ALLOW
            scheme.isEmpty() -> {
                // Proof-level gates fail closed; see decideSubframeNavigation.
                GeckoLog.d(TAG, "Denying top-frame load with scheme-less URI")
                AllowOrDeny.DENY
            }
            scheme == "intent" && isTopFrame -> {
                if (mayPromptForExternalLaunch(hasUserGesture, isDirectNavigation)) {
                    handleIntentScheme(uri)
                } else {
                    GeckoLog.d(TAG, "Dropping gestureless intent navigation without prompting")
                }
                AllowOrDeny.DENY
            }
            scheme == "market" || scheme == "geo" -> {
                if (mayPromptForExternalLaunch(hasUserGesture, isDirectNavigation)) {
                    handleExternalNavigation(uri)
                } else {
                    GeckoLog.d(TAG, "Dropping gestureless external navigation without prompting")
                }
                AllowOrDeny.DENY
            }
            scheme in DENIED_NAVIGATION_SCHEMES -> {
                GeckoLog.d(TAG, "Denying top-frame load with disallowed scheme")
                AllowOrDeny.DENY
            }
            else -> {
                GeckoLog.d(TAG, "Denying top-frame load with unknown scheme")
                AllowOrDeny.DENY
            }
        }
    }

    /**
     * Page-initiated launches of other apps prompt the user only when the
     * navigation carries an active user gesture or came straight from the host
     * app. A redirect or scripted navigation loops otherwise: each denied load
     * used to pop a system dialog, so a page could hold the UI hostage behind
     * an endless queue of confirmations.
     */
    private fun mayPromptForExternalLaunch(hasUserGesture: Boolean, isDirectNavigation: Boolean): Boolean =
        hasUserGesture || isDirectNavigation


    private fun handleExternalNavigation(url: String) {
        val parsed = try { Uri.parse(url) } catch (_: Throwable) { return }
        when {
            parsed.scheme?.lowercase() == "intent" -> handleIntentScheme(url)
            isPlayStoreUri(parsed) -> handlePlayStore(parsed)
            isMapsUri(parsed) -> handleMapsIntent(parsed)
        }
    }

    /**
     * Sanitize and resolve an `intent://` URI produced by web content.
     *
     * `Intent.parseUri(url, URI_INTENT_SCHEME)` yields a mutable Intent with
     * attacker-controlled action, data, categories, selector, component, and
     * flags. Launching it as-is is a known CVE pattern (Android "intent scheme
     * hijacking"). Strip the fields that carry authority:
     *   - `selector` / `component` — let the attacker pin a specific receiver.
     *   - `CATEGORY_DEFAULT` — the page can't claim privileged routing.
     *   - `FLAG_GRANT_*_URI_PERMISSION` — prevent attacker-initiated URI grants.
     * Only allow launching if the resulting `data` scheme is `null`, `http`,
     * or `https`.
     *
     * SECURITY: the `S.browser_fallback_url=...` parameter embedded in
     * intent URIs is deliberately **not** followed. If that ever changes,
     * validate `fallbackUri.scheme ∈ {"http", "https"}` before loading.
     */
    private fun handleIntentScheme(url: String) {
        try {
            val raw = Intent.parseUri(url, Intent.URI_INTENT_SCHEME) ?: return
            val intent = sanitizeParsedIntent(raw) ?: return

            val dataScheme = intent.data?.scheme?.lowercase()
            if (dataScheme != null && dataScheme !in ALLOWED_INTENT_DATA_SCHEMES) {
                GeckoLog.d(TAG, "Rejecting intent with disallowed data scheme")
                return
            }
            if (context.packageManager.queryIntentActivities(intent, 0).isEmpty()) return

            confirmExternalLaunch(
                title = "Open External App?",
                message = "Allow opening ${intent.`package` ?: "external app"}?",
                intent = intent,
            )
        } catch (e: Exception) {
            GeckoLog.e(TAG, "Error handling intent scheme", e)
        }
    }

    /**
     * Visible for testing. Returns the sanitized `intent` in-place, or null
     * if the intent fails basic safety checks (e.g. selector targeting the
     * app itself).
     */
    internal fun sanitizeParsedIntent(intent: Intent): Intent? {
        // Rebuild rather than mutate. Everything parseUri can carry — extras,
        // flags, package, component, selector, categories, even the action —
        // is attacker-controlled, and mutation-based stripping can never prove
        // it removed everything: one forgotten extra type (a URI-grant flag
        // added in a future API level, a parcelable the target trusts) and the
        // sanitizer is a validation-evasion pattern. What survives is only the
        // validated http(s) data URI as a plain VIEW intent, which is the web's
        // semantic for intent:// links.
        val data = intent.data ?: return null
        return Intent(Intent.ACTION_VIEW).apply {
            this.data = data
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
    }

    /**
     * Parse a Play Store app ID out of the URL. Validates against Android's
     * package-ID regex — an un-validated `appId` can feed attacker-controlled
     * characters into the `market://details?id=` URI, which downstream
     * consumers (logging, deeplink routers) may trust.
     */
    private fun handlePlayStore(uri: Uri) {
        val appId = uri.getQueryParameter("id") ?: ""
        if (!APP_ID_REGEX.matches(appId)) {
            GeckoLog.d(TAG, "Rejecting Play Store URL with invalid appId")
            return
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$appId"))
        confirmExternalLaunch(
            title = "Open Play Store?",
            message = "Open $appId in Play Store?",
            intent = intent,
        )
    }

    /**
     * `geo:` navigations and maps-host URLs go through the same confirmation as
     * `intent:` and `market:`. They used to start the maps app directly, so a
     * page could launch it with no user gesture and no prompt.
     */
    private fun handleMapsIntent(uri: Uri) {
        confirmExternalLaunch(
            title = "Open Maps?",
            message = "Open this location in a maps app?",
            intent = Intent(Intent.ACTION_VIEW, uri),
        )
    }

    /**
     * Every page-initiated launch of another app waits for the user to confirm,
     * and prompts at most once per [EXTERNAL_LAUNCH_PROMPT_MIN_INTERVAL_MS] per
     * view: one user gesture can trigger several navigations inside its
     * activation window, and each would otherwise stack another system dialog.
     * Keyed by view because the dialog is per-screen UX; suppression is shared
     * across all external-launch types (Class C5 — per-type limits compose).
     */
    private fun confirmExternalLaunch(title: String, message: String, intent: Intent) {
        // The activity check comes first: a slot claimed for a prompt that can
        // never appear would suppress the next legitimate one for nothing.
        val activity = context.currentActivity ?: return
        if (!claimExternalLaunchPromptSlot(viewId)) {
            GeckoLog.d(TAG, "Suppressing external-launch prompt inside the rate-limit window")
            return
        }
        activity.runOnUiThread {
            try {
                AlertDialog.Builder(activity)
                    .setTitle(title)
                    .setMessage(message)
                    .setPositiveButton("Open") { _, _ ->
                        // The dialog can outlive what spawned it. The launch
                        // is user-consented at tap time, so session close or
                        // navigation since the prompt deliberately does not
                        // revoke it. Under pause-preserve semantics playback
                        // restriction reaches media only — a consented
                        // external launch is not playback.
                        try {
                            activity.startActivity(intent)
                        } catch (e: Throwable) {
                            GeckoLog.e(TAG, "Failed to start external app", e)
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            } catch (e: Throwable) {
                GeckoLog.e(TAG, "Failed to show external app dialog", e)
            }
        }
    }

    override fun onLoadError(
        session: GeckoSession,
        uri: String?,
        error: org.mozilla.geckoview.WebRequestError
    ): org.mozilla.geckoview.GeckoResult<String>? {
        val params = com.facebook.react.bridge.Arguments.createMap().apply {
            putString("uri", uri)
            putInt("errorCode", error.code)
            putString("errorCategory", getErrorCategory(error.category))
            putString("errorMessage", getErrorMessage(error))
        }
        module.sendViewEvent(viewId, "onPageError", params)

        return null
    }

    internal fun getErrorCategory(category: Int): String {
        return when (category) {
            org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_UNKNOWN -> "unknown"
            org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_SECURITY -> "security"
            org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_NETWORK -> "network"
            org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_CONTENT -> "content"
            org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_URI -> "uri"
            org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_PROXY -> "proxy"
            org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_SAFEBROWSING -> "safebrowsing"
            else -> "unknown"
        }
    }

    internal fun getErrorMessage(error: org.mozilla.geckoview.WebRequestError): String {
        return when (error.code) {
            org.mozilla.geckoview.WebRequestError.ERROR_UNKNOWN -> "Unknown error"
            org.mozilla.geckoview.WebRequestError.ERROR_SECURITY_SSL -> "SSL certificate error"
            org.mozilla.geckoview.WebRequestError.ERROR_SECURITY_BAD_CERT -> "Invalid certificate"
            org.mozilla.geckoview.WebRequestError.ERROR_NET_RESET -> "Connection reset"
            org.mozilla.geckoview.WebRequestError.ERROR_NET_TIMEOUT -> "Connection timeout"
            org.mozilla.geckoview.WebRequestError.ERROR_CONNECTION_REFUSED -> "Connection refused"
            org.mozilla.geckoview.WebRequestError.ERROR_UNKNOWN_PROTOCOL -> "Unknown protocol"
            org.mozilla.geckoview.WebRequestError.ERROR_UNKNOWN_HOST -> "Unknown host"
            org.mozilla.geckoview.WebRequestError.ERROR_MALFORMED_URI -> "Malformed URI"
            org.mozilla.geckoview.WebRequestError.ERROR_FILE_NOT_FOUND -> "File not found"
            org.mozilla.geckoview.WebRequestError.ERROR_FILE_ACCESS_DENIED -> "File access denied"
            org.mozilla.geckoview.WebRequestError.ERROR_UNKNOWN_PROXY_HOST -> "Unknown proxy host"
            org.mozilla.geckoview.WebRequestError.ERROR_SAFEBROWSING_MALWARE_URI -> "Malware detected"
            org.mozilla.geckoview.WebRequestError.ERROR_SAFEBROWSING_UNWANTED_URI -> "Unwanted software detected"
            org.mozilla.geckoview.WebRequestError.ERROR_SAFEBROWSING_HARMFUL_URI -> "Harmful site detected"
            org.mozilla.geckoview.WebRequestError.ERROR_SAFEBROWSING_PHISHING_URI -> "Phishing site detected"
            else -> "Error code: ${error.code}"
        }
    }

    companion object {
        private const val TAG = "GeckoNavDelegate"

        /** Minimum interval between external-launch confirmation prompts per view. */
        internal const val EXTERNAL_LAUNCH_PROMPT_MIN_INTERVAL_MS = 5_000L

        private val lastExternalLaunchPromptAtByView =
            java.util.Collections.synchronizedMap(mutableMapOf<Int, Long>())

        /**
         * Atomically claim the view's prompt slot: true if at least the minimum
         * interval passed since the last claimed slot, in which case the clock
         * restarts now. The timestamp advances only on a granted slot, so a
         * continuous spam stream can never produce more than one prompt per
         * interval — and a quiet interval always re-arms the next genuine one.
         */
        internal fun claimExternalLaunchPromptSlot(viewId: Int, now: Long = System.currentTimeMillis()): Boolean {
            synchronized(lastExternalLaunchPromptAtByView) {
                val last = lastExternalLaunchPromptAtByView[viewId]
                if (last != null && now - last < EXTERNAL_LAUNCH_PROMPT_MIN_INTERVAL_MS) {
                    return false
                }
                lastExternalLaunchPromptAtByView[viewId] = now
                return true
            }
        }

        /** Test hook: forget claimed slots so cases don't depend on execution order. */
        internal fun resetExternalLaunchPromptSlotsForTest() {
            synchronized(lastExternalLaunchPromptAtByView) {
                lastExternalLaunchPromptAtByView.clear()
            }
        }

        /** Minimum interval between blocked-popup notifications per view. */
        internal const val POPUP_BLOCKED_NOTIFY_MIN_INTERVAL_MS = 5_000L

        private val lastPopupBlockedNotifyAtByView =
            java.util.Collections.synchronizedMap(mutableMapOf<Int, Long>())

        /**
         * Same claim discipline as the external-launch slot: the denial itself
         * is unconditional — this gates only the JS notification, so a page
         * looping window.open mints at most one event (and, in the example,
         * one dialog) per interval instead of an unbounded stream.
         */
        internal fun claimPopupBlockedNotifySlot(viewId: Int, now: Long = System.currentTimeMillis()): Boolean {
            synchronized(lastPopupBlockedNotifyAtByView) {
                val last = lastPopupBlockedNotifyAtByView[viewId]
                if (last != null && now - last < POPUP_BLOCKED_NOTIFY_MIN_INTERVAL_MS) {
                    return false
                }
                lastPopupBlockedNotifyAtByView[viewId] = now
                return true
            }
        }

        /** Test hook: forget claimed slots so cases don't depend on execution order. */
        internal fun resetPopupBlockedNotifySlotsForTest() {
            synchronized(lastPopupBlockedNotifyAtByView) {
                lastPopupBlockedNotifyAtByView.clear()
            }
        }

        /** Schemes that may navigate a top frame (`about:` covers blank/error pages). */
        internal val ALLOWED_NAVIGATION_SCHEMES = setOf("http", "https", "about")

        /** Schemes explicitly denied for web-initiated navigations. */
        internal val DENIED_NAVIGATION_SCHEMES = setOf(
            "javascript", "data", "file", "content", "blob",
        )

        /**
         * Schemes explicitly denied when they appear as the `data:` portion
         * of an intent launched via `intent://`. Only web URLs are allowed;
         * custom schemes must be added as a narrow native allowlist if a host
         * app has a concrete need for them.
         */
        internal val ALLOWED_INTENT_DATA_SCHEMES = setOf("http", "https")

        /** Schemes allowed for popup (`window.open`) destinations. */
        internal val ALLOWED_POPUP_SCHEMES = setOf("http", "https", "about")

        /**
         * The single scheme gate for popup targets, applied symmetrically to
         * both popup paths (Class G4 — asymmetric twins): `onNewSession` here
         * and the `onPopupPrompt` prompt path in GeckoViewPromptDelegate. A
         * null target is `window.open()` without a URL: there is no scheme to
         * filter, and the host decides on the popup itself.
         */
        internal fun isSafePopupUri(uri: String?): Boolean {
            if (uri == null) return true
            val scheme = uri.substringBefore(':', missingDelimiterValue = "").lowercase()
            return scheme in ALLOWED_POPUP_SCHEMES
        }

        /** Android package IDs: 1+ dot-separated identifiers, conservative charset. */
        internal val APP_ID_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

        internal fun isPlayStoreUri(uri: Uri): Boolean {
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase()
            return when (scheme) {
                "market" -> host == "details"
                "https" -> host == "play.google.com" && uri.path == "/store/apps/details"
                else -> false
            }
        }

        internal fun isMapsUri(uri: Uri): Boolean {
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase()
            return scheme == "geo" ||
                ((scheme == "https" || scheme == "http") &&
                    host in setOf("maps.google.com", "maps.app.goo.gl"))
        }
    }
}

/**
 * Navigation gate for a pooled session whose view was dropped. The page keeps
 * running while invisible — timers, meta refresh, in-flight redirects — and a
 * null delegate hands every scheme to the engine default, which loads. This
 * gate re-applies the scheme policy with everything interactive stripped:
 * external launches (`intent:`/`market:`/`geo:`) are denied outright because
 * no view exists to host the confirmation funnel, popups get no session
 * (the engine default), and no events are emitted — the view id is dead.
 *
 * Host-driven `loadUrl()` into a pooled viewless session still works:
 * http/https/about pass, exactly as when attached.
 */
internal object DetachedNavigationDelegate : GeckoSession.NavigationDelegate {
    override fun onLoadRequest(
        session: GeckoSession,
        request: GeckoSession.NavigationDelegate.LoadRequest
    ): GeckoResult<AllowOrDeny> = GeckoResult.fromValue(decideDetached(request.uri))

    override fun onSubframeLoadRequest(
        session: GeckoSession,
        request: GeckoSession.NavigationDelegate.LoadRequest
    ): GeckoResult<AllowOrDeny> = GeckoResult.fromValue(decideDetached(request.uri))

    internal fun decideDetached(uri: String): AllowOrDeny {
        val scheme = uri.substringBefore(':', missingDelimiterValue = "").lowercase()
        return if (scheme in GeckoViewNavigationDelegate.ALLOWED_NAVIGATION_SCHEMES) {
            AllowOrDeny.ALLOW
        } else {
            GeckoLog.d("GeckoNavDelegate", "Denying detached-session load with disallowed scheme")
            AllowOrDeny.DENY
        }
    }
}
