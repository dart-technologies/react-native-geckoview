package com.reactnative.geckoview

import com.facebook.react.bridge.Promise
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests for the production [WebExtensionController].
 *
 * These exercise the real class — its companion validators
 * ([WebExtensionController.isSafeAssetPath], [WebExtensionController.safeSerialize]),
 * the install single-completion contract, the eval single-settle guard via the
 * `internal *ForTest` hooks, and the incoming-message dispatch (`simulateClick`
 * trust gate, `focusExit`, `onWebExtensionMessage` field extraction) via
 * [WebExtensionController.handleMessageForTest].
 *
 * Note: full extension *installation* requires a live GeckoView runtime; that
 * path is covered by device integration tests. We never assert on the mocked
 * GeckoView SDK `org.mozilla.geckoview.WebExtensionController` here — that would
 * test the SDK, not this library.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WebExtensionTest {

    private val SPATIAL_NAV_EXTENSION_ID = "spatial-navigation@geckoview.dev"

    private lateinit var runtime: GeckoRuntime

    @Before
    fun setUp() {
        TestHelpers.mockArguments()
        runtime = mockk(relaxed = true)
        // evaluateJavaScript consults the process-wide UX gate; start open.
        GeckoSessionManager.setPlaybackAllowed(true)
    }

    @After
    fun tearDown() {
        TestHelpers.unmockArguments()
        unmockkAll()
    }

    // ========== isSafeAssetPath (F6 analog — MED) ==========

    @Test
    fun `isSafeAssetPath accepts bundled extension name`() {
        assert(WebExtensionController.isSafeAssetPath("spatial_navigation"))
        assert(WebExtensionController.isSafeAssetPath("ext/sub/file.xpi"))
    }

    @Test
    fun `isSafeAssetPath rejects parent-dir traversal`() {
        assert(!WebExtensionController.isSafeAssetPath("../evil"))
        assert(!WebExtensionController.isSafeAssetPath("ext/../../../etc/passwd"))
    }

    @Test
    fun `isSafeAssetPath rejects URL-encoded traversal`() {
        assert(!WebExtensionController.isSafeAssetPath("%2e%2e/evil"))
        assert(!WebExtensionController.isSafeAssetPath("%2E%2E/evil"))
    }

    @Test
    fun `isSafeAssetPath rejects null byte`() {
        assert(!WebExtensionController.isSafeAssetPath("ext\u0000.xpi"))
    }

    @Test
    fun `isSafeAssetPath rejects backslash separator`() {
        assert(!WebExtensionController.isSafeAssetPath("ext\\win\\evil"))
    }

    @Test
    fun `isSafeAssetPath rejects absolute paths`() {
        assert(!WebExtensionController.isSafeAssetPath("/data/data/evil"))
    }

    @Test
    fun `isSafeAssetPath rejects empty path`() {
        assert(!WebExtensionController.isSafeAssetPath(""))
    }

    @Test
    fun `isSafeAssetPath rejects control characters`() {
        assert(!WebExtensionController.isSafeAssetPath("ext\u007f.xpi"))
    }

    // ========== safeSerialize (F4 analog — MED) ==========

    @Test
    fun `safeSerialize truncates oversized payload`() {
        val huge = "x".repeat(WebExtensionController.MAX_MESSAGE_BYTES + 100)
        val out = WebExtensionController.safeSerialize(huge)
        assert(out.endsWith("[truncated]")) { "Oversized output must carry truncation marker" }
        assert(out.length <= WebExtensionController.MAX_MESSAGE_BYTES + 20)
    }

    @Test
    fun `safeSerialize returns input unchanged when under cap`() {
        val small = """{"type":"hello"}"""
        val out = WebExtensionController.safeSerialize(small)
        assert(out == small)
    }

    @Test
    fun `safeSerialize handles deeply nested JSONObject`() {
        // Build a 500-deep nested object; toString() should succeed (no stack
        // overflow on org.json implementation) and the output length will be
        // truncated to the cap. Primary guard is the length cap; this test
        // documents that depth is tolerated, not a DoS vector alone.
        var inner = JSONObject()
        inner.put("leaf", "value")
        repeat(500) {
            val outer = JSONObject()
            outer.put("n", inner)
            inner = outer
        }
        val out = WebExtensionController.safeSerialize(inner)
        assert(out.isNotEmpty())
        assert(out.length <= WebExtensionController.MAX_MESSAGE_BYTES + 20)
    }

    // ========== Dual native-app-id registration ==========

    @Test
    fun `NATIVE_APP_IDS registers under both react-native and spatial relay ids`() {
        // The spatial-nav extension's relay is hard-pinned to "flutter_geckoview"
        // since its 3.0.1 hardening; the internal eval bridge uses
        // "react_native_geckoview". Both must be present so messages from either
        // surface reach the delegate.
        assert(WebExtensionController.NATIVE_APP_IDS.contains(WebExtensionController.NATIVE_APP_ID))
        assert(WebExtensionController.NATIVE_APP_IDS.contains(WebExtensionController.SPATIAL_NATIVE_APP_ID))
        assert(WebExtensionController.NATIVE_APP_ID == "react_native_geckoview")
        assert(WebExtensionController.SPATIAL_NATIVE_APP_ID == "flutter_geckoview")
        assert(WebExtensionController.NATIVE_APP_IDS.size == 2)
    }

    // ========== installExtension rejects unsafe paths ==========

    // installExtension reports unsafe paths exclusively through the callback;
    // it does NOT throw. A previous implementation invoked the callback AND
    // threw, which double-rejected the wrapping JS Promise.

    @Test
    fun `installExtension reports path traversal via callback without throwing`() {
        val controller = WebExtensionController(runtime)
        var calledWith: Pair<Boolean, Throwable?>? = null
        controller.installExtension("../../evil") { success, error ->
            calledWith = success to error
        }
        assert(calledWith != null) { "onInstalled callback must fire on unsafe path" }
        assert(calledWith!!.first == false)
        assert(calledWith!!.second is IllegalArgumentException)
    }

    @Test
    fun `installExtension reports null-byte path via callback without throwing`() {
        val controller = WebExtensionController(runtime)
        var calledWith: Pair<Boolean, Throwable?>? = null
        controller.installExtension("legit\u0000.xpi") { success, error ->
            calledWith = success to error
        }
        assert(calledWith?.first == false)
        assert(calledWith?.second is IllegalArgumentException)
    }

    @Test
    fun `installExtension reports absolute path via callback without throwing`() {
        val controller = WebExtensionController(runtime)
        var calledWith: Pair<Boolean, Throwable?>? = null
        controller.installExtension("/data/data/evil") { success, error ->
            calledWith = success to error
        }
        assert(calledWith?.first == false)
        assert(calledWith?.second is IllegalArgumentException)
    }

    @Test
    fun `installExtension does not throw when callback is null and path is unsafe`() {
        val controller = WebExtensionController(runtime)
        // No-arg form: no callback. Must not throw — the prior contract
        // leaked an uncaught IllegalArgumentException up to the caller.
        controller.installExtension("../evil")
    }

    @Test
    fun `installExtension invokes onInstalled exactly once on unsafe path`() {
        val controller = WebExtensionController(runtime)
        var callCount = 0
        controller.installExtension("../evil") { _, _ -> callCount++ }
        assert(callCount == 1) { "Callback must fire exactly once on unsafe path; got $callCount" }
    }

    @Test
    fun `sendMessage returns false when extension port is missing`() {
        val controller = WebExtensionController(runtime)
        val sent = controller.sendMessage("session-a", "missing@example.com", "{}")
        assert(!sent)
    }

    @Test
    fun `evaluateJavaScript returns false when trusted bridge port is missing`() {
        val controller = WebExtensionController(runtime)
        val promise: Promise = mockk(relaxed = true)
        val sent = controller.evaluateJavaScript("session-a", "document.title", promise)
        assert(!sent)
        verify(exactly = 0) { promise.resolve(any()) }
        verify(exactly = 0) { promise.reject(any<String>(), any<String>()) }
    }

    // ========== port-scoped rejection single-completion guard ==========
    //
    // Pinned regression: an earlier review surfaced concern that a port
    // disconnect followed by a late eval result on the same requestId would
    // double-settle the JS Promise. The fix uses an atomic `pendingEval.remove`
    // — the second settle path finds the entry gone and short-circuits.

    @Test
    fun `a port disconnect settles each of its pending evals exactly once`() {
        val controller = WebExtensionController(runtime)
        val port: WebExtension.Port = mockk(relaxed = true)
        val promise: Promise = mockk(relaxed = true)
        controller.seedPendingEvalForTest(requestId = "r1", promise = promise, port = port)

        controller.rejectPendingForPortForTest(port, "EVAL_BRIDGE_UNAVAILABLE", "disconnected")

        verify(exactly = 1) { promise.reject("EVAL_BRIDGE_UNAVAILABLE", "disconnected") }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `late eval result after disconnect does not double-settle the promise`() {
        val controller = WebExtensionController(runtime)
        val port: WebExtension.Port = mockk(relaxed = true)
        val promise: Promise = mockk(relaxed = true)
        controller.seedPendingEvalForTest(requestId = "r1", promise = promise, port = port)

        // Disconnect first — rejects r1 and removes it from the map.
        controller.rejectPendingForPortForTest(port, "EVAL_BRIDGE_UNAVAILABLE", "disconnected")
        // Then a late result message arrives for the same requestId — the
        // entry is gone, so handleEvalResult must short-circuit without
        // attempting a second settle.
        controller.simulateEvalResultForTest("r1", result = "42")

        verify(exactly = 1) { promise.reject(any<String>(), any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `a disconnect leaves evals sent through other ports pending`() {
        val controller = WebExtensionController(runtime)
        val portA: WebExtension.Port = mockk(relaxed = true)
        val portB: WebExtension.Port = mockk(relaxed = true)
        val promiseA: Promise = mockk(relaxed = true)
        val promiseB: Promise = mockk(relaxed = true)
        controller.seedPendingEvalForTest(requestId = "r1", promise = promiseA, port = portA)
        controller.seedPendingEvalForTest(requestId = "r2", promise = promiseB, port = portB)

        controller.rejectPendingForPortForTest(portA, "EVAL_BRIDGE_UNAVAILABLE", "disconnected")

        // Only portA's pending eval is rejected.
        verify(exactly = 1) { promiseA.reject("EVAL_BRIDGE_UNAVAILABLE", "disconnected") }
        verify(exactly = 0) { promiseB.reject(any<String>(), any<String>()) }

        // portB's pending eval can still be settled by a result.
        controller.simulateEvalResultForTest("r2", result = "ok")
        verify(exactly = 1) { promiseB.resolve("ok") }
    }

    @Test
    fun `rejectAllPendingEvals settles every in-flight eval once`() {
        val controller = WebExtensionController(runtime)
        val promiseA: Promise = mockk(relaxed = true)
        val promiseB: Promise = mockk(relaxed = true)
        controller.seedPendingEvalForTest(requestId = "r1", promise = promiseA, port = mockk(relaxed = true))
        controller.seedPendingEvalForTest(requestId = "r2", promise = promiseB, port = mockk(relaxed = true))

        controller.rejectAllPendingEvals("PLAYBACK_RESTRICTED", "restricted")
        controller.simulateEvalResultForTest("r1", result = "late")

        verify(exactly = 1) { promiseA.reject("PLAYBACK_RESTRICTED", "restricted") }
        verify(exactly = 1) { promiseB.reject("PLAYBACK_RESTRICTED", "restricted") }
        verify(exactly = 0) { promiseA.resolve(any()) }
    }

    // ========== isTrustedForInput — input-injection trust gate ==========

    @Test
    fun `isTrustedForInput does not trust the internal bridge extension`() {
        // Least privilege: the eval bridge never legitimately sends input
        // messages, so it must not hold input-injection trust — eval-channel
        // abuse must not amplify into synthesized input.
        val controller = WebExtensionController(runtime)
        assert(!controller.isTrustedForInputForTest(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID))
    }

    @Test
    fun `isTrustedForInput trusts allowlisted spatial-nav extension`() {
        val controller = WebExtensionController(runtime)
        // The allowlist is the single source of truth for trusted ids.
        for (id in GeckoRuntimeManager.allowedExtensionIds) {
            assert(controller.isTrustedForInputForTest(id)) { "Allowlisted id must be trusted: $id" }
        }
    }

    @Test
    fun `isTrustedForInput rejects an arbitrary extension id`() {
        val controller = WebExtensionController(runtime)
        assert(!controller.isTrustedForInputForTest("evil@attacker.example"))
        assert(!controller.isTrustedForInputForTest("unknown"))
    }

    // ========== simulateClick trust gate (incoming message dispatch) ==========
    //
    // simulateClick is an input-injection primitive. The handler must consult
    // the trust gate BEFORE resolving a target view. We observe this by mocking
    // GeckoSessionManager.getAllViews(): findBestTargetView() (and therefore
    // getAllViews) is only reached for a trusted extension.

    @Test
    fun `simulateClick from untrusted extension is ignored before view lookup`() {
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply {
            put("type", "simulateClick")
            put("x", 10.0)
            put("y", 20.0)
        }

        controller.handleMessageForTest("evil@attacker.example", message)

        // The trust gate short-circuits before any view resolution.
        verify(exactly = 0) { GeckoSessionManager.getAllViews() }
    }

    @Test
    fun `simulateClick from a trusted allowlisted extension resolves a target view`() {
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getAllViews() } returns emptyList()
        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply {
            put("type", "simulateClick")
            put("x", 10.0)
            put("y", 20.0)
        }

        controller.handleMessageForTest(SPATIAL_NAV_EXTENSION_ID, message)

        // Trusted: the handler proceeds past the gate and resolves a view
        // (empty here, so it logs and returns — no crash).
        verify(atLeast = 1) { GeckoSessionManager.getAllViews() }
    }

    @Test
    fun `simulateClick with non-finite coordinates does not dispatch a touch`() {
        mockkObject(GeckoSessionManager)
        val view: GeckoView = mockk(relaxed = true)
        every { GeckoSessionManager.getAllViews() } returns listOf(view)
        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply {
            put("type", "simulateClick")
            // No x/y -> optDouble returns NaN -> not finite.
        }

        controller.handleMessageForTest(SPATIAL_NAV_EXTENSION_ID, message)

        verify(exactly = 0) { view.dispatchTouchEvent(any()) }
    }

    @Test
    fun `simulateClick prefers a focused view and posts the click`() {
        mockkObject(GeckoSessionManager)
        val unfocused: GeckoView = mockk(relaxed = true)
        val focused: GeckoView = mockk(relaxed = true)
        every { unfocused.hasFocus() } returns false
        every { focused.hasFocus() } returns true
        every { GeckoSessionManager.getAllViews() } returns listOf(unfocused, focused)

        val controller = WebExtensionController(runtime)
        controller.handleMessageForTest(
            SPATIAL_NAV_EXTENSION_ID,
            JSONObject().apply { put("type", "simulateClick"); put("x", 5.0); put("y", 6.0) },
        )

        // findBestTargetView picks the focused view; the dispatch is queued on it.
        verify { focused.post(any()) }
    }

    @Test
    fun `simulateClick falls back to an attached view when none is focused`() {
        mockkObject(GeckoSessionManager)
        val detached: GeckoView = mockk(relaxed = true)
        val attached: GeckoView = mockk(relaxed = true)
        every { detached.hasFocus() } returns false
        every { attached.hasFocus() } returns false
        every { detached.isAttachedToWindow } returns false
        every { attached.isAttachedToWindow } returns true
        every { GeckoSessionManager.getAllViews() } returns listOf(detached, attached)

        val controller = WebExtensionController(runtime)
        controller.handleMessageForTest(
            SPATIAL_NAV_EXTENSION_ID,
            JSONObject().apply { put("type", "simulateClick"); put("x", 5.0); put("y", 6.0) },
        )

        verify { attached.post(any()) }
    }

    @Test
    fun `simulateClick attributed to a session targets that session's view over the focused one`() {
        // The sender's content script lives in one specific document; its input
        // must land in that document's view even when another view has focus.
        mockkObject(GeckoSessionManager)
        val senderSession: GeckoSession = mockk(relaxed = true)
        val senderView: GeckoView = mockk(relaxed = true)
        val focusedOther: GeckoView = mockk(relaxed = true)
        every { focusedOther.hasFocus() } returns true
        every { GeckoSessionManager.getOpenSession("sender-key") } returns senderSession
        every { GeckoSessionManager.getView(senderSession) } returns senderView
        every { GeckoSessionManager.getAllViews() } returns listOf(focusedOther, senderView)

        val controller = WebExtensionController(runtime)
        controller.handleMessageForTest(
            SPATIAL_NAV_EXTENSION_ID,
            JSONObject().apply { put("type", "simulateClick"); put("x", 5.0); put("y", 6.0) },
            "sender-key",
        )

        verify { senderView.post(any()) }
        verify(exactly = 0) { focusedOther.post(any()) }
    }

    @Test
    fun `simulateClick attributed to a session with no view dispatches nowhere`() {
        // Strict attribution: falling back to another session's view would be
        // cross-session input injection. No fallback for attributed senders.
        mockkObject(GeckoSessionManager)
        val senderSession: GeckoSession = mockk(relaxed = true)
        val otherView: GeckoView = mockk(relaxed = true)
        every { otherView.hasFocus() } returns true
        every { GeckoSessionManager.getOpenSession("sender-key") } returns senderSession
        every { GeckoSessionManager.getView(senderSession) } returns null
        every { GeckoSessionManager.getAllViews() } returns listOf(otherView)

        val controller = WebExtensionController(runtime)
        controller.handleMessageForTest(
            SPATIAL_NAV_EXTENSION_ID,
            JSONObject().apply { put("type", "simulateClick"); put("x", 5.0); put("y", 6.0) },
            "sender-key",
        )

        verify(exactly = 0) { otherView.post(any()) }
        verify(exactly = 0) { GeckoSessionManager.getAllViews() }
    }

    // ========== focusExit (incoming message dispatch) ==========

    @Test
    fun `focusExit emits onFocusExit view event with direction`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        val view: GeckoView = mockk(relaxed = true)
        every { view.id } returns 77
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getAllViews() } returns listOf(view)

        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply {
            put("type", "focusExit")
            put("direction", "DOWN")
        }

        controller.handleMessageForTest(SPATIAL_NAV_EXTENSION_ID, message)

        verify(exactly = 1) { module.sendViewEvent(77, "onFocusExit", any()) }
    }

    @Test
    fun `focusExit attributed to a session targets that session's view over the focused one`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        val senderSession: GeckoSession = mockk(relaxed = true)
        val senderView: GeckoView = mockk(relaxed = true)
        val focusedOther: GeckoView = mockk(relaxed = true)
        every { senderView.id } returns 88
        every { focusedOther.id } returns 99
        every { focusedOther.hasFocus() } returns true
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getOpenSession("sender-key") } returns senderSession
        every { GeckoSessionManager.getView(senderSession) } returns senderView
        every { GeckoSessionManager.getAllViews() } returns listOf(focusedOther, senderView)

        val controller = WebExtensionController(runtime)
        controller.handleMessageForTest(
            SPATIAL_NAV_EXTENSION_ID,
            JSONObject().apply { put("type", "focusExit"); put("direction", "LEFT") },
            "sender-key",
        )

        verify(exactly = 1) { module.sendViewEvent(88, "onFocusExit", any()) }
        verify(exactly = 0) { module.sendViewEvent(99, "onFocusExit", any()) }
    }

    @Test
    fun `focusExit with blank direction does not emit an event`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getAllViews() } returns emptyList()

        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply {
            put("type", "focusExit")
            put("direction", "")
        }

        controller.handleMessageForTest(SPATIAL_NAV_EXTENSION_ID, message)

        verify(exactly = 0) { module.sendViewEvent(any(), "onFocusExit", any()) }
    }

    @Test
    fun `focusExit without a mounted view does not emit an event`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getAllViews() } returns emptyList()

        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply {
            put("type", "focusExit")
            put("direction", "up")
        }

        controller.handleMessageForTest(SPATIAL_NAV_EXTENSION_ID, message)

        verify(exactly = 0) { module.sendViewEvent(any(), any(), any()) }
    }

    @Test
    fun `focusExit from an untrusted extension is dropped before view lookup`() {
        // The signal steers host focus, so it is gated exactly like
        // simulateClick: before the fix any installed extension could forge it.
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply {
            put("type", "focusExit")
            put("direction", "up")
        }

        controller.handleMessageForTest("evil@attacker.example", message)

        verify(exactly = 0) { GeckoSessionManager.getAllViews() }
    }

    @Test
    fun `focusExit with an invalid direction is dropped even from a trusted extension`() {
        // Positive control in the same test: a valid direction from the same
        // extension reaches the view.
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        val view: GeckoView = mockk(relaxed = true)
        every { view.id } returns 78
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getAllViews() } returns listOf(view)

        val controller = WebExtensionController(runtime)
        for (bad in listOf("diagonal", "up-left", "UPWARDS", "u p")) {
            controller.handleMessageForTest(
                SPATIAL_NAV_EXTENSION_ID,
                JSONObject().apply { put("type", "focusExit"); put("direction", bad) },
            )
        }
        verify(exactly = 0) { module.sendViewEvent(any(), "onFocusExit", any()) }

        controller.handleMessageForTest(
            SPATIAL_NAV_EXTENSION_ID,
            JSONObject().apply { put("type", "focusExit"); put("direction", "left") },
        )
        verify(exactly = 1) { module.sendViewEvent(78, "onFocusExit", any()) }
    }

    // ========== onWebExtensionMessage fan-out + modality extraction ==========

    @Test
    fun `generic message fans out onWebExtensionMessage to all views`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        val viewA: GeckoView = mockk(relaxed = true)
        val viewB: GeckoView = mockk(relaxed = true)
        every { viewA.id } returns 1
        every { viewB.id } returns 2
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getAllViews() } returns listOf(viewA, viewB)

        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply {
            put("type", "inputModalityChange")
            put("modality", "keyboard")
        }

        controller.handleMessageForTest("ext@geckoview.dev", message)

        verify(exactly = 1) { module.sendViewEvent(1, "onWebExtensionMessage", any()) }
        verify(exactly = 1) { module.sendViewEvent(2, "onWebExtensionMessage", any()) }
    }

    @Test
    fun `blank-type message is dropped without fan-out`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getAllViews() } returns emptyList()

        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply { put("type", "") }

        controller.handleMessageForTest("ext@geckoview.dev", message)

        verify(exactly = 0) { module.sendViewEvent(any(), any(), any()) }
    }

    @Test
    fun `generic message is dropped when module is not ready`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        every { GeckoViewPackage.getModuleInstance() } returns null

        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply { put("type", "someEvent") }

        // No module -> early return, no crash, no view query.
        controller.handleMessageForTest("ext@geckoview.dev", message)

        verify(exactly = 0) { GeckoSessionManager.getAllViews() }
    }

    @Test
    fun `generic message extracts direction inTrap and modality into the payload`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        val view: GeckoView = mockk(relaxed = true)
        every { view.id } returns 11
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getAllViews() } returns listOf(view)

        val params = slot<com.facebook.react.bridge.WritableMap>()
        every { module.sendViewEvent(11, "onWebExtensionMessage", capture(params)) } returns Unit

        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply {
            put("type", "inputModalityChange")
            put("direction", "up")
            put("inTrap", true)
            put("modality", "keyboard")
        }

        controller.handleMessageForTest("ext@geckoview.dev", message)

        // The forwarded payload wraps a `message` map carrying the extracted fields.
        val inner = params.captured.getMap("message")!!
        org.junit.Assert.assertEquals("inputModalityChange", inner.getString("type"))
        org.junit.Assert.assertEquals("up", inner.getString("direction"))
        org.junit.Assert.assertTrue(inner.getBoolean("inTrap"))
        org.junit.Assert.assertEquals("keyboard", inner.getString("modality"))
        org.junit.Assert.assertEquals("ext@geckoview.dev", inner.getString("extensionId"))
    }

    @Test
    fun `fan-out payload carries the sender session key when attributable`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        val view: GeckoView = mockk(relaxed = true)
        every { view.id } returns 11
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getAllViews() } returns listOf(view)

        val params = slot<com.facebook.react.bridge.WritableMap>()
        every { module.sendViewEvent(11, "onWebExtensionMessage", capture(params)) } returns Unit

        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply { put("type", "inputModalityChange") }

        controller.handleMessageForTest("ext@geckoview.dev", message, sessionKey = "session-a")

        val inner = params.captured.getMap("message")!!
        org.junit.Assert.assertEquals("session-a", inner.getString("sessionKey"))
    }

    @Test
    fun `fan-out payload omits the session key for session-agnostic senders`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        val view: GeckoView = mockk(relaxed = true)
        every { view.id } returns 11
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getAllViews() } returns listOf(view)

        val params = slot<com.facebook.react.bridge.WritableMap>()
        every { module.sendViewEvent(11, "onWebExtensionMessage", capture(params)) } returns Unit

        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply { put("type", "inputModalityChange") }

        controller.handleMessageForTest("ext@geckoview.dev", message)

        val inner = params.captured.getMap("message")!!
        org.junit.Assert.assertFalse(inner.hasKey("sessionKey"))
    }

    @Test
    fun `non-JSON message is forwarded with only extensionId and raw`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        val view: GeckoView = mockk(relaxed = true)
        every { view.id } returns 22
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getAllViews() } returns listOf(view)

        val params = slot<com.facebook.react.bridge.WritableMap>()
        every { module.sendViewEvent(22, "onWebExtensionMessage", capture(params)) } returns Unit

        val controller = WebExtensionController(runtime)
        // A plain String (not a JSONObject) takes the `else` serialization arm.
        controller.handleMessageForTest("ext@geckoview.dev", "plain-text-message")

        val inner = params.captured.getMap("message")!!
        org.junit.Assert.assertEquals("ext@geckoview.dev", inner.getString("extensionId"))
        org.junit.Assert.assertEquals("plain-text-message", inner.getString("raw"))
    }

    @Test
    fun `handleIncomingMessage swallows exceptions thrown during fan-out`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        val view: GeckoView = mockk(relaxed = true)
        every { view.id } returns 33
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getAllViews() } returns listOf(view)
        // sendViewEvent blowing up must be caught by the outer try/catch (L327-328)
        // rather than propagating out of the message handler.
        every { module.sendViewEvent(any(), any(), any()) } throws RuntimeException("dispatch boom")

        val controller = WebExtensionController(runtime)
        val message = JSONObject().apply { put("type", "someEvent") }

        // No throw escapes.
        controller.handleMessageForTest("ext@geckoview.dev", message)
    }

    // ========== EVAL_RESULT_TYPE on the port-less message channel is dead protocol ==========

    @Test
    fun `EVAL_RESULT_TYPE arriving via onMessage is dropped even from the bridge`() {
        // bridge.js always answers via port.postMessage, so a result on the
        // port-less channel is a forgery or dead protocol — drop regardless of
        // sender, fail-closed. Positive control: the same result delivered
        // through the port-scoped channel settles.
        val controller = WebExtensionController(runtime)
        val promise: Promise = mockk(relaxed = true)
        controller.seedPendingEvalForTest(requestId = "rid-1", promise = promise)

        val result = JSONObject().apply {
            put("type", WebExtensionController.EVAL_RESULT_TYPE)
            put("requestId", "rid-1")
            put("result", "hello")
        }
        controller.handleMessageForTest(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, result)

        verify(exactly = 0) { promise.resolve(any()) }
        verify(exactly = 0) { promise.reject(any<String>(), any<String>()) }

        controller.simulateEvalResultForTest("rid-1", "hello")
        verify { promise.resolve("hello") }
    }

    @Test
    fun `eval error results reject through the production port path`() {
        // End-to-end through the real transport: request out on the bridge
        // port, error result back through the registered PortDelegate.
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        val posted = slot<JSONObject>()
        every { port.postMessage(capture(posted)) } returns Unit
        val portDelegate = slot<WebExtension.PortDelegate>()
        every { port.setDelegate(capture(portDelegate)) } returns Unit

        controller.connectPortForTest(port)
        val promise: Promise = mockk(relaxed = true)
        controller.evaluateJavaScript("session-a", "x", promise)

        val result = JSONObject().apply {
            put("type", WebExtensionController.EVAL_RESULT_TYPE)
            put("requestId", posted.captured.getString("requestId"))
            put("error", "ReferenceError: x is not defined")
        }
        portDelegate.captured.onPortMessage(result, port)

        verify { promise.reject("EVAL_ERROR", "ReferenceError: x is not defined") }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `evaluateJavaScript re-keys a bridge port whose session pooled after connect`() {
        // The legitimate shape of the null-key fallback: the content script
        // connected before its session entered the pool, so the port registered
        // under the null key. By first use the owner keys correctly, the
        // attribution check passes, and eval routes into the right document.
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, session) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        every { port.postMessage(any()) } returns Unit
        // Connect-time: the session is not yet pooled.
        every { GeckoSessionManager.getSessionKey(session!!) } returns null
        controller.connectPortForTest(port)
        // Eval-time: the session has since pooled under its key.
        every { GeckoSessionManager.getSessionKey(session!!) } returns "session-a"

        val promise: Promise = mockk(relaxed = true)
        assert(controller.evaluateJavaScript("session-a", "1+1", promise)) {
            "a re-keyable bridge port must carry evaluations for its own session"
        }
        verify { port.postMessage(any()) }
    }

    @Test
    fun `evaluateJavaScript refuses a bridge port owned by a different session`() {
        // Cross-session containment: a null-keyed port whose owner keys to
        // session-b must never execute evals requested for session-a — that
        // would run the host's code in another view's document.
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, session) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-b")
        every { port.postMessage(any()) } returns Unit
        every { GeckoSessionManager.getSessionKey(session!!) } returns null
        controller.connectPortForTest(port)
        every { GeckoSessionManager.getSessionKey(session!!) } returns "session-b"

        val foreignPromise: Promise = mockk(relaxed = true)
        assert(!controller.evaluateJavaScript("session-a", "1+1", foreignPromise)) {
            "eval for session-a must not route through session-b's port"
        }
        verify(exactly = 0) { port.postMessage(any()) }

        // Positive control: the owning session's own eval routes fine.
        val ownPromise: Promise = mockk(relaxed = true)
        assert(controller.evaluateJavaScript("session-b", "1+1", ownPromise)) {
            "the owning session's eval must still route"
        }
        verify { port.postMessage(any()) }
    }

    @Test
    fun `evaluateJavaScript refuses a sessionless bridge port while sendMessage stays session-agnostic`() {
        // A port with no sender session at all is background-shaped: eval has
        // no attributable document and must refuse, while the message relay —
        // session-agnostic by design — may still use it.
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, null)
        every { port.postMessage(any()) } returns Unit
        controller.connectPortForTest(port)

        val promise: Promise = mockk(relaxed = true)
        assert(!controller.evaluateJavaScript("session-a", "1+1", promise)) {
            "eval must require positive session attribution"
        }
        verify(exactly = 0) { port.postMessage(any()) }

        // Positive control: the session-agnostic relay path still routes.
        assert(
            controller.sendMessage(
                "session-a",
                WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID,
                """{"type":"ping"}""",
            ),
        ) {
            "session-agnostic messaging must still use the null-key port"
        }
        verify { port.postMessage(any()) }
    }

    @Test
    fun `sendMessage refuses array shapes the transport corrupts or cannot widen`() {
        // Transport-fidelity pins, each tied to the verified GeckoBundle
        // conversion semantics (geckoview 162 sources):
        // - nulls are *skipped* and primitive slots keep their zero default
        //   — [1, null] would arrive as [1, 0]: silent corruption.
        // - the array type is allocated from the first element and Array.set
        //   cannot narrow — mixed kinds throw inside gecko and surface
        //   misattributed; they are refused here with a payload error instead.
        // - org.json lexes integral numbers as Integer or Long by magnitude,
        //   and gecko converts Long to double — so int-kind and double-kind
        //   must not mix even when the host wrote valid uniform-looking JSON.
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort("spatial-navigation@geckoview.dev", null)
        every { port.postMessage(any()) } returns Unit
        controller.connectPortForTest(port)

        val refused = listOf(
            """{"a":[1,null]}""", // silent-corruption shape
            """{"a":[null]}""",
            """{"a":[1,1.5]}""", // int-first then fractional: conversion throws
            """{"a":[1.5,1]}""", // uniformity contract — documented over-strictness
            """{"a":[1,3000000000]}""", // int-kind + long(double-kind): magnitude lottery
            """{"a":[1,"x"]}""", // mixed kinds
            """{"a":[[1]]}""", // nested arrays cannot cross
            """{"a":[{"k":1},"x"]}""", // object + string mix
        )
        for (bad in refused) {
            assert(!controller.sendMessage("session-a", "spatial-navigation@geckoview.dev", bad)) {
                "transport-unsafe payload must be refused: $bad"
            }
        }
        verify(exactly = 0) { port.postMessage(any()) }
    }

    @Test
    fun `sendMessage accepts transport-safe array shapes`() {
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort("spatial-navigation@geckoview.dev", null)
        every { port.postMessage(any()) } returns Unit
        controller.connectPortForTest(port)

        val accepted = listOf(
            """{"a":[1,2,3]}""", // uniform int-kind
            """{"a":[1.5,2.5]}""", // uniform double-kind
            """{"a":[3000000000,5000000000]}""", // uniform long-kind (both double-kind)
            """{"a":["x","y"]}""", // string arrays — the spatial virtualContainerSelectors shape
            """{"a":[true,false]}""",
            """{"a":[{"k":1},{"k":2}]}""", // homogeneous objects
            """{"a":[]}""", // empty carries no data to corrupt
            """{"nested":{"deep":{"arr":[1,2]}}}""", // recursion into object values
        )
        for (good in accepted) {
            assert(controller.sendMessage("session-a", "spatial-navigation@geckoview.dev", good)) {
                "transport-safe payload must be accepted: $good"
            }
        }
    }

    @Test
    fun `sendMessage rejects trailing content but tolerates trailing whitespace`() {
        // org.json's object constructor stops after the first closing brace —
        // without the exhaustion check a host's trailing garbage would be
        // silently dropped, delivering a payload different from what was sent.
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort("spatial-navigation@geckoview.dev", null)
        every { port.postMessage(any()) } returns Unit
        controller.connectPortForTest(port)

        assert(!controller.sendMessage("session-a", "spatial-navigation@geckoview.dev", """{"a":1} trailing"""))
        assert(!controller.sendMessage("session-a", "spatial-navigation@geckoview.dev", """{"a":1}{}"""))
        verify(exactly = 0) { port.postMessage(any()) }

        // Trailing whitespace is not content — no false refusal.
        assert(controller.sendMessage("session-a", "spatial-navigation@geckoview.dev", "{\"a\":1}  \n\t "))
    }

    @Test
    fun `transport-safe payloads survive the real GeckoBundle conversion losslessly`() {
        // The scan rightly noted mocked ports skip the actual conversion.
        // GeckoBundle.fromJSONObject is pure JVM — this pin runs the REAL
        // converter over representative accepted shapes and round-trips
        // through toJSONObject, asserting no corruption. If gecko's
        // conversion semantics ever change under us, this pin breaks here
        // rather than in a host's extension.
        val probe = JSONObject(
            """{"ints":[1,2,3],"doubles":[1.5,2.5],"strings":["a","b"],""" +
            """"bools":[true,false],"objs":[{"k":1}],"scalar":7,"nested":{"deep":"v"}}"""
        )
        val bundle = org.mozilla.gecko.util.GeckoBundle.fromJSONObject(probe)
        val roundTrip = bundle.toJSONObject()

        assert(roundTrip.getJSONArray("ints").let { it.getInt(0) == 1 && it.getInt(2) == 3 }) {
            "int array must survive: ${roundTrip.getJSONArray("ints")}"
        }
        assert(roundTrip.getJSONArray("doubles").getDouble(1) == 2.5)
        assert(roundTrip.getJSONArray("strings").getString(1) == "b")
        assert(roundTrip.getJSONArray("bools").getBoolean(0))
        assert(roundTrip.getJSONArray("objs").getJSONObject(0).getInt("k") == 1)
        assert(roundTrip.getInt("scalar") == 7)
        assert(roundTrip.getJSONObject("nested").getString("deep") == "v")
    }

    @Test
    fun `sendMessage delivers the host payload as the posted object itself`() {
        // Integration contract pin (spatial-navigation alignment): the
        // extension's `port.onMessage` must observe exactly what the host
        // sent — no envelope, no double-encoding. The spatial-navigation
        // extension validates inbound messages strictly (`configUpdate` /
        // `navigate` / `refresh` with typed fields); any wrapping dies in
        // its schema check and the message is dropped as malformed.
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort("spatial-navigation@geckoview.dev", null)
        val captured = slot<JSONObject>()
        every { port.postMessage(capture(captured)) } returns Unit
        controller.connectPortForTest(port)

        val payload = """{"type":"configUpdate","config":{"boundaryScrollBehavior":"exit"}}"""
        assert(controller.sendMessage("session-a", "spatial-navigation@geckoview.dev", payload))

        assert(captured.isCaptured) { "payload must reach the port" }
        assert(captured.captured.getString("type") == "configUpdate") {
            "the extension must observe the host's type at top level; got: ${captured.captured}"
        }
        val config = captured.captured.getJSONObject("config")
        assert(config.getString("boundaryScrollBehavior") == "exit")
        assert(!captured.captured.has("message")) {
            "no envelope key may survive — the payload IS the message"
        }
    }

    @Test
    fun `sendMessage refuses payloads that cannot cross the object-only transport`() {
        // `WebExtension.Port.postMessage` accepts JSONObject only — arrays,
        // scalars, and malformed JSON physically cannot be delivered. They
        // are refused at the boundary rather than delivered mangled.
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort("spatial-navigation@geckoview.dev", null)
        every { port.postMessage(any()) } returns Unit
        controller.connectPortForTest(port)

        for (bad in listOf("hello", "not json", "[1,2,3]", "\"scalar\"", "42", "true", "")) {
            assert(!controller.sendMessage("session-a", "spatial-navigation@geckoview.dev", bad)) {
                "non-object payload must be refused: $bad"
            }
        }
        verify(exactly = 0) { port.postMessage(any()) }
    }

    @Test
    fun `EVAL_RESULT_TYPE message with no result resolves undefined`() {
        val controller = WebExtensionController(runtime)
        val promise: Promise = mockk(relaxed = true)
        controller.seedPendingEvalForTest(requestId = "rid-undef", promise = promise)

        controller.simulateEvalResultForTest("rid-undef", result = null)

        verify { promise.resolve("undefined") }
    }

    @Test
    fun `eval result with a blank requestId is ignored`() {
        val controller = WebExtensionController(runtime)
        // No pending eval; a blank requestId must short-circuit before any lookup.
        controller.handleMessageForTest(
            WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID,
            JSONObject().apply {
                put("type", WebExtensionController.EVAL_RESULT_TYPE)
                put("requestId", "")
                put("result", "x")
            },
        )
        // No crash, nothing to assert beyond the no-throw contract.
    }

    @Test
    fun `eval result for an unknown requestId is ignored`() {
        val controller = WebExtensionController(runtime)
        controller.simulateEvalResultForTest("never-seen", result = "x")
        // No pending entry -> early return, no crash.
    }

    // ========== onConnect + port-backed messaging ==========

    private fun mockPort(extensionId: String, sessionKey: String?): Pair<WebExtension.Port, GeckoSession?> {
        val ext: WebExtension = mockk(relaxed = true)
        TestHelpers.setField(ext, "id", extensionId)
        val session: GeckoSession? = sessionKey?.let { mockk(relaxed = true) }
        val sender: WebExtension.MessageSender = mockk(relaxed = true)
        TestHelpers.setField(sender, "webExtension", ext)
        if (session != null) TestHelpers.setField(sender, "session", session)
        val port: WebExtension.Port = mockk(relaxed = true)
        TestHelpers.setField(port, "sender", sender)
        // The reverse lookup the controller uses to derive the PortKey sessionKey.
        if (session != null) every { GeckoSessionManager.getSessionKey(session) } returns sessionKey
        return port to session
    }

    @Test
    fun `sendMessage succeeds once a matching port is connected`() {
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort("ext@geckoview.dev", "session-a")

        controller.connectPortForTest(port)
        val sent = controller.sendMessage("session-a", "ext@geckoview.dev", """{"type":"hello"}""")

        assert(sent)
        verify { port.postMessage(any()) }
    }

    @Test
    fun `evaluateJavaScript queues to the connected bridge port and settles on result`() {
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        val posted = slot<JSONObject>()
        every { port.postMessage(capture(posted)) } returns Unit

        controller.connectPortForTest(port)
        val promise: Promise = mockk(relaxed = true)
        val queued = controller.evaluateJavaScript("session-a", "1+1", promise)

        assert(queued) { "evaluateJavaScript must queue when the bridge port is present" }
        // Pull the generated requestId from the posted eval request, then feed a
        // matching result back through the controller — the promise resolves.
        val requestId = posted.captured.getString("requestId")
        controller.simulateEvalResultForTest(requestId, "2")
        verify { promise.resolve("2") }
    }

    @Test
    fun `port delegate routes an eval result message to the pending promise`() {
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        val posted = slot<JSONObject>()
        every { port.postMessage(capture(posted)) } returns Unit
        val portDelegate = slot<WebExtension.PortDelegate>()
        every { port.setDelegate(capture(portDelegate)) } returns Unit

        controller.connectPortForTest(port)
        val promise: Promise = mockk(relaxed = true)
        controller.evaluateJavaScript("session-a", "document.title", promise)

        // Deliver the result via the registered PortDelegate (the onPortMessage
        // path) rather than the test hook.
        val requestId = posted.captured.getString("requestId")
        val result = JSONObject().apply {
            put("type", WebExtensionController.EVAL_RESULT_TYPE)
            put("requestId", requestId)
            put("result", "Example")
        }
        portDelegate.captured.onPortMessage(result, port)

        verify { promise.resolve("Example") }
    }

    @Test
    fun `eval result arriving on a port other than the request's port is dropped`() {
        // Strict identity (Class A1): a document that replaced the original one
        // connects a fresh port under the same key. A result replayed or forged
        // on it must not settle the old document's evaluation. Before the fix
        // any bridge port could settle any pending eval.
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (portA, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        val posted = slot<JSONObject>()
        every { portA.postMessage(capture(posted)) } returns Unit
        val delegateA = slot<WebExtension.PortDelegate>()
        every { portA.setDelegate(capture(delegateA)) } returns Unit

        controller.connectPortForTest(portA)
        val promise: Promise = mockk(relaxed = true)
        controller.evaluateJavaScript("session-a", "1+1", promise)
        val requestId = posted.captured.getString("requestId")

        // A second document connects a new bridge port for the same session.
        val (portB, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        val delegateB = slot<WebExtension.PortDelegate>()
        every { portB.setDelegate(capture(delegateB)) } returns Unit
        controller.connectPortForTest(portB)

        val result = JSONObject().apply {
            put("type", WebExtensionController.EVAL_RESULT_TYPE)
            put("requestId", requestId)
            put("result", "forged")
        }
        // Delivery on the NEW port must not settle the OLD port's eval...
        delegateB.captured.onPortMessage(result, portB)
        verify(exactly = 0) { promise.resolve(any()) }
        verify(exactly = 0) { promise.reject(any<String>(), any<String>()) }

        // ...while delivery on the request's own port still settles (positive control).
        delegateA.captured.onPortMessage(result, portA)
        verify { promise.resolve("forged") }
    }

    @Test
    fun `eval result from a non-bridge extension port is dropped`() {
        // The input-trusted spatial-nav extension is a different principal for
        // the eval channel: even with a valid requestId its result must be
        // ignored. Positive control: the genuine bridge port settles.
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (bridgePort, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        val posted = slot<JSONObject>()
        every { bridgePort.postMessage(capture(posted)) } returns Unit
        val bridgeDelegate = slot<WebExtension.PortDelegate>()
        every { bridgePort.setDelegate(capture(bridgeDelegate)) } returns Unit

        controller.connectPortForTest(bridgePort)
        val promise: Promise = mockk(relaxed = true)
        controller.evaluateJavaScript("session-a", "1+1", promise)
        val requestId = posted.captured.getString("requestId")

        val (foreignPort, _) = mockPort("spatial-navigation@geckoview.dev", "session-a")
        val foreignDelegate = slot<WebExtension.PortDelegate>()
        every { foreignPort.setDelegate(capture(foreignDelegate)) } returns Unit
        controller.connectPortForTest(foreignPort)

        val result = JSONObject().apply {
            put("type", WebExtensionController.EVAL_RESULT_TYPE)
            put("requestId", requestId)
            put("result", "forged")
        }
        foreignDelegate.captured.onPortMessage(result, foreignPort)
        verify(exactly = 0) { promise.resolve(any()) }

        bridgeDelegate.captured.onPortMessage(result, bridgePort)
        verify { promise.resolve("forged") }
    }

    @Test
    fun `eval result via onMessage from a non-bridge extension is dropped`() {
        // The onMessage transport shares the trust rule: only the internal
        // bridge settles evaluations. Before the fix any installed extension
        // could route EVAL_RESULT_TYPE through handleIncomingMessage.
        val controller = WebExtensionController(runtime)
        val promise: Promise = mockk(relaxed = true)
        controller.seedPendingEvalForTest(requestId = "rid-forge", promise = promise)
        val forged = JSONObject().apply {
            put("type", WebExtensionController.EVAL_RESULT_TYPE)
            put("requestId", "rid-forge")
            put("result", "forged")
        }

        controller.handleMessageForTest("spatial-navigation@geckoview.dev", forged)
        verify(exactly = 0) { promise.resolve(any()) }
        verify(exactly = 0) { promise.reject(any<String>(), any<String>()) }

        // Positive control: the port-scoped channel settles the same eval.
        controller.simulateEvalResultForTest("rid-forge", "forged")
        verify { promise.resolve("forged") }
    }

    @Test
    fun `port disconnect rejects pending evals for that port`() {
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        every { port.postMessage(any()) } returns Unit
        val portDelegate = slot<WebExtension.PortDelegate>()
        every { port.setDelegate(capture(portDelegate)) } returns Unit

        controller.connectPortForTest(port)
        val promise: Promise = mockk(relaxed = true)
        controller.evaluateJavaScript("session-a", "1+1", promise)

        portDelegate.captured.onDisconnect(port)

        verify { promise.reject("EVAL_BRIDGE_UNAVAILABLE", any<String>()) }
    }

    // ========== Review L1: rejection codes for in-flight evals ==========

    @Test
    fun `a late disconnect from a replaced document spares evals sent to the live port`() {
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.isPlaybackAllowed() } returns true
        val controller = WebExtensionController(runtime)
        val (oldPort, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        val oldDelegate = slot<WebExtension.PortDelegate>()
        every { oldPort.setDelegate(capture(oldDelegate)) } returns Unit
        val (livePort, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        val liveDelegate = slot<WebExtension.PortDelegate>()
        every { livePort.setDelegate(capture(liveDelegate)) } returns Unit

        // The next document's bridge connects before the old one disconnects
        // (for example a page kept in the back-forward cache).
        controller.connectPortForTest(oldPort)
        controller.connectPortForTest(livePort)
        val promise: Promise = mockk(relaxed = true)
        org.junit.Assert.assertTrue(controller.evaluateJavaScript("session-a", "document.title", promise))
        verify(exactly = 1) { livePort.postMessage(any()) }

        // Ports are keyed by session; this used to reject every eval for the key.
        oldDelegate.captured.onDisconnect(oldPort)
        verify(exactly = 0) { promise.reject(any<String>(), any<String>()) }

        liveDelegate.captured.onDisconnect(livePort)
        verify(exactly = 1) { promise.reject("EVAL_BRIDGE_UNAVAILABLE", any<String>()) }
    }

    @Test
    fun `in-flight evals are untouched by restriction — eval is host control, not playback`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoRuntimeManager)
        val controller = WebExtensionController(runtime)
        every { GeckoRuntimeManager.getWebExtensionController() } returns controller
        val (port, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        val portDelegate = slot<WebExtension.PortDelegate>()
        every { port.setDelegate(capture(portDelegate)) } returns Unit
        controller.connectPortForTest(port)
        val promise: Promise = mockk(relaxed = true)
        controller.evaluateJavaScript("session-a", "1+1", promise)

        // Pause-preserve: restriction pauses media but never settles evals.
        // The bridge stays connected because sessions stay open.
        every { GeckoSessionManager.isPlaybackAllowed() } returns false
        verify(exactly = 0) { promise.reject("PLAYBACK_RESTRICTED", any<String>()) }
        // The eval is still live: a late page response settles it normally.
        portDelegate.captured.onDisconnect(port)
        verify(exactly = 1) { promise.reject("EVAL_BRIDGE_UNAVAILABLE", any<String>()) }
    }

    @Test
    fun `an eval reaches the page while restricted — restriction never gates host control`() {
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        controller.connectPortForTest(port)
        // Pause-preserve regression pin: the pre-v0.4 contract rejected evals
        // here. Host control (kiosk management, automation) is not playback.
        every { GeckoSessionManager.isPlaybackAllowed() } returns false
        val promise: Promise = mockk(relaxed = true)

        val handled = controller.evaluateJavaScript("session-a", "1+1", promise)

        org.junit.Assert.assertTrue(handled)
        verify(exactly = 0) { promise.reject("PLAYBACK_RESTRICTED", any<String>()) }
        verify(exactly = 1) { port.postMessage(any()) }
    }

    @Test
    fun `sendMessage returns false when postMessage throws`() {
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort("ext@geckoview.dev", "session-a")
        every { port.postMessage(any()) } throws RuntimeException("port closed")

        controller.connectPortForTest(port)
        val sent = controller.sendMessage("session-a", "ext@geckoview.dev", """{"type":"hello"}""")

        assert(!sent) { "a throwing postMessage must surface as a false send" }
    }

    @Test
    fun `evaluateJavaScript returns false and clears state when the bridge postMessage throws`() {
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        every { port.postMessage(any()) } throws RuntimeException("bridge gone")

        controller.connectPortForTest(port)
        val promise: Promise = mockk(relaxed = true)
        val queued = controller.evaluateJavaScript("session-a", "1+1", promise)

        // The throw path returns false; the pending entry+timeout were rolled back,
        // so the promise is neither resolved nor rejected here.
        assert(!queued) { "a throwing eval postMessage must return false" }
        verify(exactly = 0) { promise.resolve(any()) }
        verify(exactly = 0) { promise.reject(any<String>(), any<String>()) }
    }

    @Test
    fun `port delegate ignores a non-eval-result port message`() {
        mockkObject(GeckoSessionManager)
        val controller = WebExtensionController(runtime)
        val (port, _) = mockPort(WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID, "session-a")
        every { port.postMessage(any()) } returns Unit
        val portDelegate = slot<WebExtension.PortDelegate>()
        every { port.setDelegate(capture(portDelegate)) } returns Unit

        controller.connectPortForTest(port)

        // A port message whose type is not EVAL_RESULT_TYPE takes the `else`
        // logging arm (L227-228) without touching any pending eval.
        portDelegate.captured.onPortMessage(
            JSONObject().apply { put("type", "somethingElse") },
            port,
        )
        // Also exercise the non-JSONObject branch.
        portDelegate.captured.onPortMessage("not-json", port)
        // No crash; nothing to settle.
    }

    // ========== messageDelegate.onMessage — sender-id resolution ==========

    @Test
    fun `onMessage resolves the sender extension id and dispatches`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        val view: GeckoView = mockk(relaxed = true)
        every { view.id } returns 55
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getAllViews() } returns listOf(view)

        // Build a MessageSender whose webExtension.id is the resolved sender id.
        val ext: WebExtension = mockk(relaxed = true)
        TestHelpers.setField(ext, "id", "sender-ext@geckoview.dev")
        val sender: WebExtension.MessageSender = mockk(relaxed = true)
        TestHelpers.setField(sender, "webExtension", ext)

        val params = slot<com.facebook.react.bridge.WritableMap>()
        every { module.sendViewEvent(55, "onWebExtensionMessage", capture(params)) } returns Unit

        val controller = WebExtensionController(runtime)
        val result = controller.dispatchOnMessageForTest(
            sender,
            JSONObject().apply { put("type", "someEvent") },
        )

        // onMessage always returns null (no synchronous response to the extension).
        org.junit.Assert.assertNull(result)
        org.junit.Assert.assertEquals(
            "sender-ext@geckoview.dev",
            params.captured.getMap("message")!!.getString("extensionId"),
        )
    }

    @Test
    fun `onMessage falls back to unknown when the sender has no extension`() {
        mockkObject(GeckoSessionManager)
        mockkObject(GeckoViewPackage.Companion)
        val module: GeckoViewModule = mockk(relaxed = true)
        val view: GeckoView = mockk(relaxed = true)
        every { view.id } returns 66
        every { GeckoViewPackage.getModuleInstance() } returns module
        every { GeckoSessionManager.getAllViews() } returns listOf(view)

        // Sender with no webExtension and no installed extension -> "unknown".
        val sender: WebExtension.MessageSender = mockk(relaxed = true)
        TestHelpers.setField(sender, "webExtension", null)

        val params = slot<com.facebook.react.bridge.WritableMap>()
        every { module.sendViewEvent(66, "onWebExtensionMessage", capture(params)) } returns Unit

        val controller = WebExtensionController(runtime)
        controller.dispatchOnMessageForTest(
            sender,
            JSONObject().apply { put("type", "someEvent") },
        )

        org.junit.Assert.assertEquals(
            "unknown",
            params.captured.getMap("message")!!.getString("extensionId"),
        )
    }

    // ========== installExtension success path (collaborator-backed) ==========

    @Test
    fun `installExtension on a safe generic path installs via installBuiltIn and reports success`() {
        val sdkController = mockk<org.mozilla.geckoview.WebExtensionController>(relaxed = true)
        every { runtime.webExtensionController } returns sdkController
        val ext: WebExtension = mockk(relaxed = true)
        every { sdkController.installBuiltIn(any()) } returns GeckoResult.fromValue(ext)

        val controller = WebExtensionController(runtime)
        var result: Pair<Boolean, Throwable?>? = null
        controller.installExtension("custom_ext") { ok, err -> result = ok to err }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assert(result?.first == true) { "safe install must report success" }
        // The message delegate must be registered under BOTH native-app ids.
        verify { ext.setMessageDelegate(any(), WebExtensionController.NATIVE_APP_ID) }
        verify { ext.setMessageDelegate(any(), WebExtensionController.SPATIAL_NATIVE_APP_ID) }
    }

    @Test
    fun `installExtension for spatial_navigation uses ensureBuiltIn with the pinned id`() {
        val sdkController = mockk<org.mozilla.geckoview.WebExtensionController>(relaxed = true)
        every { runtime.webExtensionController } returns sdkController
        val ext: WebExtension = mockk(relaxed = true)
        val idSlot = slot<String>()
        every { sdkController.ensureBuiltIn(any(), capture(idSlot)) } returns GeckoResult.fromValue(ext)

        val controller = WebExtensionController(runtime)
        var ok = false
        controller.installExtension("spatial_navigation") { success, _ -> ok = success }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assert(ok)
        assert(idSlot.captured == "spatial-navigation@geckoview.dev") {
            "spatial_navigation must install under its pinned extension id; got ${idSlot.captured}"
        }
        verify(exactly = 0) { sdkController.installBuiltIn(any()) }
    }

    @Test
    fun `installExtension reports failure when the install GeckoResult rejects`() {
        val sdkController = mockk<org.mozilla.geckoview.WebExtensionController>(relaxed = true)
        every { runtime.webExtensionController } returns sdkController
        every { sdkController.installBuiltIn(any()) } returns
            GeckoResult.fromException(RuntimeException("install failed"))

        val controller = WebExtensionController(runtime)
        var result: Pair<Boolean, Throwable?>? = null
        controller.installExtension("custom_ext") { ok, err -> result = ok to err }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assert(result?.first == false)
        assert(result?.second is RuntimeException)
    }

    @Test
    fun `installInternalBridge installs the trusted bridge under its forced id`() {
        val sdkController = mockk<org.mozilla.geckoview.WebExtensionController>(relaxed = true)
        every { runtime.webExtensionController } returns sdkController
        val ext: WebExtension = mockk(relaxed = true)
        val idSlot = slot<String>()
        val uriSlot = slot<String>()
        every { sdkController.ensureBuiltIn(capture(uriSlot), capture(idSlot)) } returns
            GeckoResult.fromValue(ext)

        val controller = WebExtensionController(runtime)
        var ok = false
        controller.installInternalBridge { success, _ -> ok = success }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assert(ok)
        assert(idSlot.captured == WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID)
        assert(uriSlot.captured.endsWith("/${WebExtensionController.INTERNAL_BRIDGE_ASSET_PATH}/"))
    }
    @Test
    fun `trusted bridge binds both existing sessions and later sessions`() {
        mockkObject(GeckoSessionManager)
        val existing = mockk<GeckoSession>(relaxed = true)
        val later = mockk<GeckoSession>(relaxed = true)
        every { GeckoSessionManager.getAllSessions() } returns mapOf("existing" to existing)
        val sdkController = mockk<org.mozilla.geckoview.WebExtensionController>(relaxed = true)
        every { runtime.webExtensionController } returns sdkController
        val bridge = mockk<WebExtension>(relaxed = true)
        every { sdkController.ensureBuiltIn(any(), WebExtensionController.INTERNAL_BRIDGE_EXTENSION_ID) } returns GeckoResult.fromValue(bridge)
        val controller = WebExtensionController(runtime)
        controller.installInternalBridge()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        controller.bindInternalBridge(later)
        verify { existing.webExtensionController.setMessageDelegate(bridge, any(), WebExtensionController.NATIVE_APP_ID) }
        verify { later.webExtensionController.setMessageDelegate(bridge, any(), WebExtensionController.NATIVE_APP_ID) }
    }

    @Test
    fun `arbitrary installed extensions do not receive the trusted content-script binding`() {
        val sdkController = mockk<org.mozilla.geckoview.WebExtensionController>(relaxed = true)
        every { runtime.webExtensionController } returns sdkController
        every { sdkController.installBuiltIn(any()) } returns GeckoResult.fromValue(mockk(relaxed = true))
        val session = mockk<GeckoSession>(relaxed = true)
        val controller = WebExtensionController(runtime)
        controller.installExtension("custom_ext")
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        controller.bindInternalBridge(session)
        verify(exactly = 0) { session.webExtensionController.setMessageDelegate(any(), any(), any()) }
    }

    @Test
    fun `directory extension URIs have exactly one trailing slash`() {
        val sdkController = mockk<org.mozilla.geckoview.WebExtensionController>(relaxed = true)
        every { runtime.webExtensionController } returns sdkController
        every { sdkController.installBuiltIn(any()) } returns GeckoResult.fromValue(mockk(relaxed = true))
        val controller = WebExtensionController(runtime)
        controller.installExtension("custom_ext")
        controller.installExtension("custom_ext/")
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        verify(exactly = 2) { sdkController.installBuiltIn("resource://android/assets/custom_ext/") }
    }

}
