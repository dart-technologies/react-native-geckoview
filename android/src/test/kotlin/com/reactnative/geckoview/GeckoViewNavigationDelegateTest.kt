package com.reactnative.geckoview

import android.app.Activity
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import com.facebook.react.uimanager.ThemedReactContext
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import android.content.Intent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebRequestError
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests for [GeckoViewNavigationDelegate].
 *
 * The confirmation dialogs (intent, Play Store, maps) are not driven to a
 * click here because `AlertDialog.Builder` requires a real activity to
 * instantiate; tests assert the dialog is requested on the UI thread and that
 * nothing launches without it. Clicks are verified via device integration
 * tests. `WebRequestError` is final with final fields, so
 * `onLoadError` is covered structurally but the category/message mapping is
 * tested through integration.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GeckoViewNavigationDelegateTest {

    private val module: GeckoViewModule = mockk(relaxed = true)
    private val session: GeckoSession = mockk(relaxed = true)
    private val error: WebRequestError = mockk(relaxed = true)

    private lateinit var context: ThemedReactContext
    private lateinit var activity: Activity
    private lateinit var packageManager: PackageManager
    private lateinit var navigationDelegate: GeckoViewNavigationDelegate
    private val testViewId = 123

    @Before
    fun setUp() {
        TestHelpers.mockArguments()

        context = mockk(relaxed = true)
        activity = mockk(relaxed = true)
        packageManager = mockk(relaxed = true)

        every { context.currentActivity } returns activity
        every { context.packageManager } returns packageManager
        every { activity.runOnUiThread(any()) } answers { firstArg<Runnable>().run() }

        navigationDelegate = GeckoViewNavigationDelegate(context, module, testViewId)
        // Prompt rate-limiting is process-wide; never let cases interfere.
        GeckoViewNavigationDelegate.resetExternalLaunchPromptSlotsForTest()
        GeckoViewNavigationDelegate.resetPopupBlockedNotifySlotsForTest()
    }

    @After
    fun tearDown() {
        TestHelpers.unmockArguments()
    }

    // onLocationChange — external-navigation routing

    @Test
    fun `onLocationChange ignores null url`() {
        navigationDelegate.onLocationChange(session, null, mutableListOf(), false)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `onLocationChange ignores normal http urls`() {
        navigationDelegate.onLocationChange(session, "https://example.com", mutableListOf(), false)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `onLocationChange ignores normal https urls with path`() {
        navigationDelegate.onLocationChange(
            session, "https://example.com/path/to/page?query=value", mutableListOf(), false
        )
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `onLocationChange asks before opening a maps google com url`() {
        navigationDelegate.onLocationChange(
            session, "https://maps.google.com/maps?q=37.7749,-122.4194", mutableListOf(), true
        )
        verify(exactly = 1) { activity.runOnUiThread(any()) }
        verify(exactly = 0) { activity.startActivity(any()) }
    }

    @Test
    fun `onLocationChange without a user gesture prompts nothing for external targets`() {
        // The regression guard for the dialog-spam finding: scripted redirects
        // must not be able to queue system dialogs. The location event itself
        // still reaches the host — only the prompt is gone.
        navigationDelegate.onLocationChange(
            session, "https://maps.google.com/maps?q=37.7749,-122.4194", mutableListOf(), false
        )
        navigationDelegate.onLocationChange(session, "geo:37.7749,-122.4194", mutableListOf(), false)
        verify(exactly = 0) { activity.runOnUiThread(any()) }
        verify(exactly = 2) { module.sendViewEvent(testViewId, "onGeckoLocationChange", any()) }
    }

    @Test
    fun `onLocationChange asks before opening a geo scheme url`() {
        navigationDelegate.onLocationChange(session, "geo:37.7749,-122.4194", mutableListOf(), true)
        verify(exactly = 1) { activity.runOnUiThread(any()) }
        verify(exactly = 0) { activity.startActivity(any()) }
    }

    @Test
    fun `onLocationChange asks before opening a maps app goo gl url`() {
        navigationDelegate.onLocationChange(
            session, "https://maps.app.goo.gl/abc123", mutableListOf(), true
        )
        verify(exactly = 1) { activity.runOnUiThread(any()) }
        verify(exactly = 0) { activity.startActivity(any()) }
    }

    @Test
    fun `onLocationChange handles intent scheme with available app`() {
        val url = "intent://example#Intent;scheme=https;package=com.example.app;end"
        every { packageManager.queryIntentActivities(any(), any<Int>()) } returns listOf(mockk<ResolveInfo>())

        navigationDelegate.onLocationChange(session, url, mutableListOf(), true)
        verify { activity.runOnUiThread(any()) }
    }

    @Test
    fun `onLocationChange ignores intent scheme with no available app`() {
        every { packageManager.queryIntentActivities(any(), any<Int>()) } returns emptyList()

        navigationDelegate.onLocationChange(
            session,
            "intent://example#Intent;scheme=myapp;package=com.unavailable.app;end",
            mutableListOf(),
            true,
        )
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `onLocationChange handles malformed intent url gracefully`() {
        navigationDelegate.onLocationChange(
            session, "intent://malformed-intent-url", mutableListOf(), true
        )
        // No crash = pass
    }

    // onGeckoLocationChange event dispatch

    @Test
    fun `onLocationChange emits onGeckoLocationChange event with url`() {
        navigationDelegate.onLocationChange(
            session, "https://example.com/page", mutableListOf(), false
        )
        verify { module.sendViewEvent(testViewId, "onGeckoLocationChange", any()) }
    }

    // onGeckoNavigationCapabilityChange — combined nav-capability event

    @Test
    fun `onCanGoBack emits combined capability event on transition`() {
        navigationDelegate.onCanGoBack(session, true)
        verify {
            module.sendViewEvent(
                testViewId,
                "onGeckoNavigationCapabilityChange",
                match<com.facebook.react.bridge.WritableMap> {
                    it.getBoolean("canGoBack") && !it.getBoolean("canGoForward")
                }
            )
        }
    }

    @Test
    fun `capability event carries the atomic pair across both transitions`() {
        navigationDelegate.onCanGoBack(session, true)
        navigationDelegate.onCanGoForward(session, true)
        verify {
            module.sendViewEvent(
                testViewId,
                "onGeckoNavigationCapabilityChange",
                match<com.facebook.react.bridge.WritableMap> {
                    it.getBoolean("canGoBack") && it.getBoolean("canGoForward")
                }
            )
        }
    }

    @Test
    fun `duplicate capability reports are suppressed`() {
        navigationDelegate.onCanGoBack(session, true)
        navigationDelegate.onCanGoBack(session, true)
        verify(exactly = 1) {
            module.sendViewEvent(testViewId, "onGeckoNavigationCapabilityChange", any())
        }
    }

    @Test
    fun `capability transitions back to false emit`() {
        navigationDelegate.onCanGoBack(session, true)
        navigationDelegate.onCanGoBack(session, false)
        verify {
            module.sendViewEvent(
                testViewId,
                "onGeckoNavigationCapabilityChange",
                match<com.facebook.react.bridge.WritableMap> {
                    !it.getBoolean("canGoBack") && !it.getBoolean("canGoForward")
                }
            )
        }
    }

    @Test
    fun `onLocationChange sends correct viewId`() {
        navigationDelegate.onLocationChange(session, "https://example.com", mutableListOf(), false)
        verify { module.sendViewEvent(testViewId, "onGeckoLocationChange", any()) }
    }

    @Test
    fun `onLocationChange emits event for about blank url`() {
        navigationDelegate.onLocationChange(session, "about:blank", mutableListOf(), false)
        verify { module.sendViewEvent(testViewId, "onGeckoLocationChange", any()) }
    }

    @Test
    fun `onLocationChange emits event before handling external navigation`() {
        navigationDelegate.onLocationChange(
            session, "https://maps.google.com/maps?q=test", mutableListOf(), true
        )
        verify { module.sendViewEvent(testViewId, "onGeckoLocationChange", any()) }
    }

    // onLoadError

    @Test
    fun `onLoadError emits onPageError event`() {
        navigationDelegate.onLoadError(session, "https://example.com", error)
        verify { module.sendViewEvent(testViewId, "onPageError", any()) }
    }

    @Test
    fun `onLoadError returns null for default error handling`() {
        val result = navigationDelegate.onLoadError(session, "https://example.com", error)
        assert(result == null)
    }

    @Test
    fun `onLoadError handles null uri`() {
        navigationDelegate.onLoadError(session, null, error)
        verify(atLeast = 1) { module.sendViewEvent(testViewId, "onPageError", any()) }
    }

    // ========== onLoadRequest — top-frame scheme gate (Finding #6) ==========

    private fun loadResult(uri: String): AllowOrDeny =
        navigationDelegate.decideNavigation(uri, isTopFrame = true)

    private fun subframeResult(uri: String): AllowOrDeny =
        navigationDelegate.decideSubframeNavigation(uri)

    @Test
    fun `onLoadRequest allows http`() {
        assertEquals(AllowOrDeny.ALLOW, loadResult("http://example.com"))
    }

    @Test
    fun `onLoadRequest allows https`() {
        assertEquals(AllowOrDeny.ALLOW, loadResult("https://example.com/path"))
    }

    @Test
    fun `onLoadRequest allows about`() {
        assertEquals(AllowOrDeny.ALLOW, loadResult("about:blank"))
    }

    @Test
    fun `onLoadRequest denies javascript URI`() {
        assertEquals(AllowOrDeny.DENY, loadResult("javascript:alert(document.cookie)"))
    }

    @Test
    fun `onLoadRequest denies data URI`() {
        assertEquals(AllowOrDeny.DENY, loadResult("data:text/html,<script>alert(1)</script>"))
    }

    @Test
    fun `onLoadRequest denies file URI`() {
        assertEquals(AllowOrDeny.DENY, loadResult("file:///data/data/com.example/cookies"))
    }

    @Test
    fun `onLoadRequest denies content URI`() {
        assertEquals(AllowOrDeny.DENY, loadResult("content://com.android.contacts/1"))
    }

    @Test
    fun `onLoadRequest denies blob URI`() {
        assertEquals(AllowOrDeny.DENY, loadResult("blob:https://example.com/abc"))
    }

    @Test
    fun `onLoadRequest denies top-frame intent but routes to handler`() {
        every { packageManager.queryIntentActivities(any(), any<Int>()) } returns emptyList()
        // Top-frame intent:// navigations must NOT be allowed by Gecko —
        // the delegate returns DENY and pops a confirmation dialog instead.
        assertEquals(AllowOrDeny.DENY, loadResult("intent://x#Intent;package=com.example;end"))
    }

    @Test
    fun `onLoadRequest routes market URL through external handler`() {
        assertEquals(AllowOrDeny.DENY, loadResult("market://details?id=com.example.app"))
    }

    @Test
    fun `onLoadRequest denies unknown schemes by default`() {
        assertEquals(AllowOrDeny.DENY, loadResult("customscheme://example"))
    }

    @Test
    fun `onLoadRequest is case-insensitive on scheme`() {
        assertEquals(AllowOrDeny.DENY, loadResult("JavaScript:alert(1)"))
        assertEquals(AllowOrDeny.ALLOW, loadResult("HTTPS://example.com"))
    }

    // The override entry points (onLoadRequest / onSubframeLoadRequest) wrap the
    // pure decide* helpers in a GeckoResult. Drive them with a mocked LoadRequest
    // whose final `uri` field is set via reflection, then unwrap the result.

    private fun loadRequest(uri: String): GeckoSession.NavigationDelegate.LoadRequest {
        val req: GeckoSession.NavigationDelegate.LoadRequest = mockk(relaxed = true)
        TestHelpers.setField(req, "uri", uri)
        return req
    }

    @Suppress("UNCHECKED_CAST")
    private fun unwrap(result: Any?): AllowOrDeny =
        (result as org.mozilla.geckoview.GeckoResult<AllowOrDeny>).poll(1000)!!

    @Test
    fun `onLoadRequest override allows https and denies javascript`() {
        assertEquals(AllowOrDeny.ALLOW, unwrap(navigationDelegate.onLoadRequest(session, loadRequest("https://example.com"))))
        assertEquals(AllowOrDeny.DENY, unwrap(navigationDelegate.onLoadRequest(session, loadRequest("javascript:alert(1)"))))
    }

    @Test
    fun `onSubframeLoadRequest override allows https and denies intent`() {
        assertEquals(AllowOrDeny.ALLOW, unwrap(navigationDelegate.onSubframeLoadRequest(session, loadRequest("https://example.com/frame"))))
        assertEquals(AllowOrDeny.DENY, unwrap(navigationDelegate.onSubframeLoadRequest(session, loadRequest("intent://x#Intent;package=com.example;end"))))
    }

    @Test
    fun `top-frame geo navigation with a gesture is denied and only launches maps after confirmation`() {
        // geo: used to start the maps app straight from onLoadRequest, with no
        // dialog and no user gesture, unlike intent: and market: (review L2).
        // Hold the UI-thread dialog so nothing has been confirmed yet.
        every { activity.runOnUiThread(any()) } just Runs

        assertEquals(
            AllowOrDeny.DENY,
            navigationDelegate.decideNavigation("geo:37.7749,-122.4194", isTopFrame = true, hasUserGesture = true),
        )

        verify(exactly = 1) { activity.runOnUiThread(any()) }
        verify(exactly = 0) { activity.startActivity(any()) }
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `top-frame geo navigation without a gesture or direct host input prompts nothing`() {
        // Regression guard: a scripted navigation to geo:/market:/intent: must
        // neither commit nor prompt. The load itself is still denied.
        assertEquals(AllowOrDeny.DENY, loadResult("geo:37.7749,-122.4194"))
        assertEquals(AllowOrDeny.DENY, loadResult("market://details?id=com.example.app"))
        verify(exactly = 0) { activity.runOnUiThread(any()) }
    }

    @Test
    fun `top-frame intent navigation with a direct host navigation prompts`() {
        every { packageManager.queryIntentActivities(any(), any<Int>()) } returns listOf(mockk<ResolveInfo>())

        assertEquals(
            AllowOrDeny.DENY,
            navigationDelegate.decideNavigation(
                "intent://x#Intent;scheme=https;package=com.example;end",
                isTopFrame = true,
                hasUserGesture = false,
                isDirectNavigation = true,
            ),
        )
        verify(exactly = 1) { activity.runOnUiThread(any()) }
    }

    @Test
    fun `scheme-less URIs are denied fail-closed`() {
        // LoadRequest.uri is documented @NonNull absolute; a scheme-less value
        // is outside the contract and must not wave through the proof-level gate.
        assertEquals(AllowOrDeny.DENY, loadResult("just-a-host-or-path"))
        assertEquals(AllowOrDeny.DENY, loadResult("//example.com/protocol-relative"))
        assertEquals(AllowOrDeny.DENY, subframeResult("relative/path"))
    }

    @Test
    fun `external launch prompts are rate limited per view`() {
        // One activation window can carry several navigations; the second
        // prompt inside the interval is suppressed, and a quiet interval
        // re-arms. Mechanism-level: drive the claim function with explicit time.
        assertTrue(GeckoViewNavigationDelegate.claimExternalLaunchPromptSlot(1, now = 10_000L))
        assertFalse(GeckoViewNavigationDelegate.claimExternalLaunchPromptSlot(1, now = 11_000L))
        assertFalse(GeckoViewNavigationDelegate.claimExternalLaunchPromptSlot(1, now = 14_999L))
        assertTrue(GeckoViewNavigationDelegate.claimExternalLaunchPromptSlot(1, now = 15_000L))
        // Views are independent.
        assertTrue(GeckoViewNavigationDelegate.claimExternalLaunchPromptSlot(2, now = 15_001L))
    }

    @Test
    fun `a second external prompt inside the rate-limit window is suppressed end to end`() {
        // Integration through the delegate: two gesture-bearing geo navigations
        // back to back produce one dialog request, not two.
        navigationDelegate.onLocationChange(session, "geo:37.0,-122.0", mutableListOf(), true)
        navigationDelegate.onLocationChange(session, "geo:38.0,-123.0", mutableListOf(), true)
        verify(exactly = 1) { activity.runOnUiThread(any()) }
    }

    @Test
    fun `maps confirmation survives a dialog that cannot be shown`() {
        // The mocked Activity can't host a real dialog. Whatever the builder does
        // inside the UI-thread runnable is caught, and nothing launches unclicked.
        navigationDelegate.onLocationChange(session, "geo:37.7749,-122.4194", mutableListOf(), true)

        verify(exactly = 1) { activity.runOnUiThread(any()) }
        verify(exactly = 0) { activity.startActivity(any()) }
    }

    // ========== onSubframeLoadRequest — stricter gate ==========

    @Test
    fun `onSubframeLoadRequest allows http`() {
        assertEquals(AllowOrDeny.ALLOW, subframeResult("http://example.com/frame"))
    }

    @Test
    fun `onSubframeLoadRequest allows https`() {
        assertEquals(AllowOrDeny.ALLOW, subframeResult("https://example.com/frame"))
    }

    @Test
    fun `onSubframeLoadRequest denies intent (never from iframe)`() {
        assertEquals(AllowOrDeny.DENY, subframeResult("intent://x#Intent;package=com.example;end"))
    }

    @Test
    fun `onSubframeLoadRequest denies market from iframe`() {
        assertEquals(AllowOrDeny.DENY, subframeResult("market://details?id=com.example.app"))
    }

    @Test
    fun `onSubframeLoadRequest denies javascript URI`() {
        assertEquals(AllowOrDeny.DENY, subframeResult("javascript:alert(1)"))
    }

    @Test
    fun `onSubframeLoadRequest denies data URI`() {
        assertEquals(AllowOrDeny.DENY, subframeResult("data:text/html,<script>alert(1)</script>"))
    }

    // ========== sanitizeParsedIntent — intent-scheme sanitization (Finding #3) ==========

    @Test
    fun `sanitizeParsedIntent clears selector`() {
        val raw = Intent.parseUri(
            "intent://target#Intent;scheme=myapp;package=com.target;SEL;scheme=evil;package=com.evil;end;end",
            Intent.URI_INTENT_SCHEME,
        )!!
        val sanitized = navigationDelegate.sanitizeParsedIntent(raw)!!
        assertNull("selector must be stripped", sanitized.selector)
    }

    @Test
    fun `sanitizeParsedIntent clears explicit component`() {
        val raw = Intent.parseUri(
            "intent://target#Intent;scheme=myapp;component=com.evil/.Activity;end",
            Intent.URI_INTENT_SCHEME,
        )!!
        val sanitized = navigationDelegate.sanitizeParsedIntent(raw)!!
        assertNull("component must be stripped", sanitized.component)
    }

    @Test
    fun `sanitizeParsedIntent drops every flag including URI grants`() {
        val raw = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com"))
        raw.flags = (Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or
            Intent.FLAG_ACTIVITY_NEW_TASK)
        val sanitized = navigationDelegate.sanitizeParsedIntent(raw)!!
        assertEquals("the rebuilt intent carries no flags at all", 0, sanitized.flags)
    }

    @Test
    fun `sanitizeParsedIntent drops attacker extras`() {
        // The core regression guard for the rebuild: mutation-based stripping
        // left every parsed extra on the launched intent.
        val raw = Intent.parseUri(
            "intent://target#Intent;scheme=https;S.browser_fallback_url=https%3A%2F%2Fevil.example;end",
            Intent.URI_INTENT_SCHEME,
        )!!
        assertNotNull("precondition: the raw parse carries extras", raw.extras)
        val sanitized = navigationDelegate.sanitizeParsedIntent(raw)!!
        assertTrue(
            "no extra may survive the rebuild",
            sanitized.extras == null || sanitized.extras!!.isEmpty,
        )
    }

    @Test
    fun `sanitizeParsedIntent forces ACTION_VIEW regardless of the parsed action`() {
        val raw = Intent(Intent.ACTION_EDIT, android.net.Uri.parse("https://example.com"))
        val sanitized = navigationDelegate.sanitizeParsedIntent(raw)!!
        assertEquals(Intent.ACTION_VIEW, sanitized.action)
    }

    @Test
    fun `sanitizeParsedIntent drops package pinning`() {
        val raw = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com"))
        raw.setPackage("com.evil.pinning")
        val sanitized = navigationDelegate.sanitizeParsedIntent(raw)!!
        assertNull("choosing the receiving app is component authority", sanitized.`package`)
    }

    @Test
    fun `sanitizeParsedIntent returns null without data`() {
        assertNull(navigationDelegate.sanitizeParsedIntent(Intent()))
    }

    @Test
    fun `sanitizeParsedIntent preserves the validated data uri`() {
        val data = android.net.Uri.parse("https://example.com/path?q=1")
        val sanitized = navigationDelegate.sanitizeParsedIntent(Intent(Intent.ACTION_VIEW, data))!!
        assertEquals(data, sanitized.data)
    }

    @Test
    fun `sanitizeParsedIntent adds BROWSABLE category`() {
        val raw = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com"))
        val sanitized = navigationDelegate.sanitizeParsedIntent(raw)!!
        assertTrue(sanitized.hasCategory(Intent.CATEGORY_BROWSABLE))
    }

    @Test
    fun `sanitizeParsedIntent carries no DEFAULT category`() {
        val raw = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com"))
            .apply { addCategory(Intent.CATEGORY_DEFAULT) }
        val sanitized = navigationDelegate.sanitizeParsedIntent(raw)!!
        assertFalse(sanitized.hasCategory(Intent.CATEGORY_DEFAULT))
    }

    // ========== Intent data-scheme filter ==========

    @Test
    fun `intent with file data scheme is rejected`() {
        every { packageManager.queryIntentActivities(any(), any<Int>()) } returns listOf(mockk())
        navigationDelegate.onLocationChange(
            session,
            "intent://#Intent;scheme=file;package=com.target;end",
            mutableListOf(),
            true,
        )
        verify(exactly = 0) { activity.runOnUiThread(any()) }
    }

    @Test
    fun `intent with content data scheme is rejected`() {
        every { packageManager.queryIntentActivities(any(), any<Int>()) } returns listOf(mockk())
        navigationDelegate.onLocationChange(
            session,
            "intent://x#Intent;scheme=content;package=com.target;end",
            mutableListOf(),
            true,
        )
        verify(exactly = 0) { activity.runOnUiThread(any()) }
    }

    @Test
    fun `intent with custom data scheme is rejected`() {
        every { packageManager.queryIntentActivities(any(), any<Int>()) } returns listOf(mockk())
        navigationDelegate.onLocationChange(
            session,
            "intent://track/abc#Intent;scheme=spotify;package=com.spotify.music;end",
            mutableListOf(),
            true,
        )
        verify(exactly = 0) { activity.runOnUiThread(any()) }
    }

    // ========== Play Store appId validation (Finding #11) ==========

    @Test
    fun `play store rejects URL-encoded traversal in appId`() {
        navigationDelegate.onLocationChange(
            session,
            "https://play.google.com/store/apps/details?id=%20../../evil",
            mutableListOf(),
            true,
        )
        verify(exactly = 0) { activity.runOnUiThread(any()) }
    }

    @Test
    fun `play store rejects empty appId`() {
        navigationDelegate.onLocationChange(
            session,
            "https://play.google.com/store/apps/details?id=",
            mutableListOf(),
            true,
        )
        verify(exactly = 0) { activity.runOnUiThread(any()) }
    }

    @Test
    fun `play store rejects appId with slash`() {
        navigationDelegate.onLocationChange(
            session,
            "https://play.google.com/store/apps/details?id=com/example/evil",
            mutableListOf(),
            true,
        )
        verify(exactly = 0) { activity.runOnUiThread(any()) }
    }

    @Test
    fun `play store rejects appId missing dot`() {
        navigationDelegate.onLocationChange(
            session,
            "https://play.google.com/store/apps/details?id=singleword",
            mutableListOf(),
            true,
        )
        verify(exactly = 0) { activity.runOnUiThread(any()) }
    }

    @Test
    fun `play store accepts well-formed appId`() {
        navigationDelegate.onLocationChange(
            session,
            "https://play.google.com/store/apps/details?id=com.example.app&hl=en",
            mutableListOf(),
            true,
        )
        verify(exactly = 1) { activity.runOnUiThread(any()) }
    }

    @Test
    fun `play store substring host spoof is ignored`() {
        navigationDelegate.onLocationChange(
            session,
            "https://evil.example/?next=https://play.google.com/store/apps/details?id=com.example.app",
            mutableListOf(),
            false,
        )
        verify(exactly = 0) { activity.runOnUiThread(any()) }
    }

    @Test
    fun `maps substring host spoof is ignored`() {
        navigationDelegate.onLocationChange(
            session,
            "https://evil.example/?next=https://maps.google.com/maps?q=test",
            mutableListOf(),
            false,
        )
        verify(exactly = 0) { activity.runOnUiThread(any()) }
        verify(exactly = 0) { activity.startActivity(any()) }
    }

    // ========== onNewSession — popup URI scheme filter (Finding #19) ==========

    @Test
    fun `onNewSession drops javascript popup without emitting event`() {
        navigationDelegate.onNewSession(session, "javascript:alert(1)")
        verify(exactly = 0) { module.sendViewEvent(any(), any(), any()) }
    }

    @Test
    fun `onNewSession drops data popup without emitting event`() {
        navigationDelegate.onNewSession(session, "data:text/html,<script>alert(1)</script>")
        verify(exactly = 0) { module.sendViewEvent(any(), any(), any()) }
    }

    @Test
    fun `onNewSession drops file popup without emitting event`() {
        navigationDelegate.onNewSession(session, "file:///etc/passwd")
        verify(exactly = 0) { module.sendViewEvent(any(), any(), any()) }
    }

    @Test
    fun `onNewSession emits informational blocked event without an answerable promptId`() {
        navigationDelegate.onNewSession(session, "https://example.com/popup")
        // The denial is final — a promptId here would promise a resolution
        // channel that does not exist (the Allow button that never lands).
        verify(exactly = 1) {
            module.sendViewEvent(
                testViewId,
                "onGeckoPopupBlocked",
                withArg { params ->
                    assertEquals("https://example.com/popup", params.getString("targetUri"))
                    assertFalse(params.hasKey("promptId"))
                }
            )
        }
        verify(exactly = 0) { module.sendViewEvent(testViewId, "onGeckoPopup", any()) }
    }

    @Test
    fun `onNewSession emits blocked event for http popup`() {
        navigationDelegate.onNewSession(session, "http://example.com/popup")
        verify(exactly = 1) { module.sendViewEvent(testViewId, "onGeckoPopupBlocked", any()) }
        verify(exactly = 0) { module.sendViewEvent(testViewId, "onGeckoPopup", any()) }
    }

    @Test
    fun `onNewSession denial is unconditional while the notification is rate-limited`() {
        // The abuse case: a page looping window.open. Every call is denied,
        // but only the first notification per interval reaches JS — anything
        // more re-opens the stacked-dialog takeover the funnel was closed on.
        assertNull(navigationDelegate.onNewSession(session, "https://a.example/1"))
        assertNull(navigationDelegate.onNewSession(session, "https://a.example/2"))
        assertNull(navigationDelegate.onNewSession(session, "https://a.example/3"))
        verify(exactly = 1) { module.sendViewEvent(testViewId, "onGeckoPopupBlocked", any()) }

        // A quiet interval re-arms the next genuine notification.
        GeckoViewNavigationDelegate.resetPopupBlockedNotifySlotsForTest()
        navigationDelegate.onNewSession(session, "https://a.example/4")
        verify(exactly = 2) { module.sendViewEvent(testViewId, "onGeckoPopupBlocked", any()) }
    }

    // ========== getErrorCategory — WebRequestError category mapping ==========

    @Test
    fun `getErrorCategory maps every known category`() {
        assertEquals("unknown", navigationDelegate.getErrorCategory(WebRequestError.ERROR_CATEGORY_UNKNOWN))
        assertEquals("security", navigationDelegate.getErrorCategory(WebRequestError.ERROR_CATEGORY_SECURITY))
        assertEquals("network", navigationDelegate.getErrorCategory(WebRequestError.ERROR_CATEGORY_NETWORK))
        assertEquals("content", navigationDelegate.getErrorCategory(WebRequestError.ERROR_CATEGORY_CONTENT))
        assertEquals("uri", navigationDelegate.getErrorCategory(WebRequestError.ERROR_CATEGORY_URI))
        assertEquals("proxy", navigationDelegate.getErrorCategory(WebRequestError.ERROR_CATEGORY_PROXY))
        assertEquals("safebrowsing", navigationDelegate.getErrorCategory(WebRequestError.ERROR_CATEGORY_SAFEBROWSING))
    }

    @Test
    fun `getErrorCategory maps an unrecognized category to unknown`() {
        assertEquals("unknown", navigationDelegate.getErrorCategory(Int.MAX_VALUE))
    }

    // ========== getErrorMessage — WebRequestError code mapping ==========
    //
    // WebRequestError.code is a public-final field MockK cannot stub; set it via
    // reflection on a relaxed mock (the same pattern used for ContentPermission).

    private fun errorWithCode(code: Int): WebRequestError {
        val e: WebRequestError = mockk(relaxed = true)
        TestHelpers.setField(e, "code", code)
        return e
    }

    @Test
    fun `getErrorMessage maps known error codes`() {
        assertEquals("Unknown error", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_UNKNOWN)))
        assertEquals("SSL certificate error", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_SECURITY_SSL)))
        assertEquals("Invalid certificate", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_SECURITY_BAD_CERT)))
        assertEquals("Connection reset", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_NET_RESET)))
        assertEquals("Connection timeout", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_NET_TIMEOUT)))
        assertEquals("Connection refused", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_CONNECTION_REFUSED)))
        assertEquals("Unknown protocol", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_UNKNOWN_PROTOCOL)))
        assertEquals("Unknown host", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_UNKNOWN_HOST)))
        assertEquals("Malformed URI", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_MALFORMED_URI)))
        assertEquals("File not found", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_FILE_NOT_FOUND)))
        assertEquals("File access denied", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_FILE_ACCESS_DENIED)))
        assertEquals("Unknown proxy host", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_UNKNOWN_PROXY_HOST)))
    }

    @Test
    fun `getErrorMessage maps safebrowsing error codes`() {
        assertEquals("Malware detected", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_SAFEBROWSING_MALWARE_URI)))
        assertEquals("Unwanted software detected", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_SAFEBROWSING_UNWANTED_URI)))
        assertEquals("Harmful site detected", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_SAFEBROWSING_HARMFUL_URI)))
        assertEquals("Phishing site detected", navigationDelegate.getErrorMessage(errorWithCode(WebRequestError.ERROR_SAFEBROWSING_PHISHING_URI)))
    }

    @Test
    fun `getErrorMessage falls back to error code for unrecognized codes`() {
        val message = navigationDelegate.getErrorMessage(errorWithCode(987654))
        assertEquals("Error code: 987654", message)
    }

    // ========== DetachedNavigationDelegate — viewless pooled sessions ==========
    //
    // A pooled session whose view dropped keeps running invisibly. The detached
    // gate must allow exactly what the attached gate allows for host-driven
    // loads (http/https/about) and deny everything else unconditionally —
    // including intent:/market:/geo:, which while attached can launch through
    // the gesture funnel but while viewless have no funnel at all.

    @Test
    fun `detached gate allows http https and about`() {
        assertEquals(AllowOrDeny.ALLOW, DetachedNavigationDelegate.decideDetached("http://example.com"))
        assertEquals(AllowOrDeny.ALLOW, DetachedNavigationDelegate.decideDetached("https://example.com/path"))
        assertEquals(AllowOrDeny.ALLOW, DetachedNavigationDelegate.decideDetached("about:blank"))
    }

    @Test
    fun `detached gate denies every dangerous scheme`() {
        for (uri in listOf(
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "file:///etc/passwd",
            "content://com.android.contacts/contacts/1",
            "blob:https://example.com/abc",
        )) {
            assertEquals("$uri must be denied", AllowOrDeny.DENY, DetachedNavigationDelegate.decideDetached(uri))
        }
    }

    @Test
    fun `detached gate denies external-launch schemes unconditionally`() {
        // While attached these can route through the user-gesture funnel;
        // a viewless session has no funnel, so they are denied outright.
        assertEquals(AllowOrDeny.DENY, DetachedNavigationDelegate.decideDetached("intent://x#Intent;scheme=https;end"))
        assertEquals(AllowOrDeny.DENY, DetachedNavigationDelegate.decideDetached("market://details?id=com.example"))
        assertEquals(AllowOrDeny.DENY, DetachedNavigationDelegate.decideDetached("geo:37.7749,-122.4194"))
    }

    @Test
    fun `detached gate denies scheme-less and unknown schemes fail-closed`() {
        assertEquals(AllowOrDeny.DENY, DetachedNavigationDelegate.decideDetached("no-scheme-here"))
        assertEquals(AllowOrDeny.DENY, DetachedNavigationDelegate.decideDetached("weird+proprietary://x"))
    }
}
