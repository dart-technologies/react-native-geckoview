package com.reactnative.geckoview

import com.facebook.react.bridge.JavaOnlyMap
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.uimanager.UIManagerHelper
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Tests for [GeckoViewModule] helpers.
 *
 * The full [GeckoViewModule] lifecycle requires a live React context, so we
 * test the security-critical pure helper [GeckoViewModule.isSafeLoadUrl]
 * directly here, and rely on integration tests for the @ReactMethod surface.
 * Instance-level tests use the `internal *ForTest` hooks plus a mocked
 * [ReactApplicationContext].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GeckoViewModuleTest {

    private companion object {
        // PROMPT_TIMEOUT_MS in production is 60s. Add a small buffer so the
        // simulated looper crosses the postDelayed deadline.
        const val PROMPT_TIMEOUT_BUFFER_MS = 65_000L

        // EVAL_BRIDGE_MAX_RETRIES (20) × EVAL_BRIDGE_RETRY_DELAY_MS (100ms) = 2s.
        // Add a buffer so the simulated looper drains every retry.
        const val EVAL_RETRY_DRAIN_MS = 2_500L
    }

    // ========== isSafeLoadUrl — URL scheme allowlist (Finding #4) ==========

    @Test
    fun `isSafeLoadUrl accepts http`() {
        assertTrue(GeckoViewModule.isSafeLoadUrl("http://example.com"))
    }

    @Test
    fun `isSafeLoadUrl accepts https`() {
        assertTrue(GeckoViewModule.isSafeLoadUrl("https://example.com/path?query=1"))
    }

    @Test
    fun `isSafeLoadUrl accepts about`() {
        assertTrue(GeckoViewModule.isSafeLoadUrl("about:blank"))
    }

    @Test
    fun `isSafeLoadUrl rejects javascript URI (XSS primitive)`() {
        assertFalse(GeckoViewModule.isSafeLoadUrl("javascript:alert(document.cookie)"))
    }

    @Test
    fun `isSafeLoadUrl rejects data URI (inline script)`() {
        assertFalse(GeckoViewModule.isSafeLoadUrl("data:text/html,<script>alert(1)</script>"))
    }

    @Test
    fun `isSafeLoadUrl rejects file URI (sandbox probe)`() {
        assertFalse(GeckoViewModule.isSafeLoadUrl("file:///data/data/com.example/cookies"))
    }

    @Test
    fun `isSafeLoadUrl rejects content URI`() {
        assertFalse(GeckoViewModule.isSafeLoadUrl("content://com.android.contacts/contacts/1"))
    }

    @Test
    fun `isSafeLoadUrl rejects blob URI`() {
        assertFalse(GeckoViewModule.isSafeLoadUrl("blob:https://example.com/abc"))
    }

    @Test
    fun `isSafeLoadUrl rejects intent URI`() {
        assertFalse(GeckoViewModule.isSafeLoadUrl("intent://example#Intent;scheme=myapp;end"))
    }

    @Test
    fun `isSafeLoadUrl rejects empty string`() {
        assertFalse(GeckoViewModule.isSafeLoadUrl(""))
    }

    @Test
    fun `isSafeLoadUrl rejects whitespace only`() {
        assertFalse(GeckoViewModule.isSafeLoadUrl("   "))
    }

    @Test
    fun `isSafeLoadUrl is case-insensitive on scheme`() {
        assertTrue(GeckoViewModule.isSafeLoadUrl("HTTPS://example.com"))
        assertTrue(GeckoViewModule.isSafeLoadUrl("HtTpS://example.com"))
        assertFalse(GeckoViewModule.isSafeLoadUrl("JavaScript:alert(1)"))
        assertFalse(GeckoViewModule.isSafeLoadUrl("JAVASCRIPT:alert(1)"))
    }

    @Test
    fun `isSafeLoadUrl rejects url missing scheme`() {
        assertFalse(GeckoViewModule.isSafeLoadUrl("example.com"))
    }

    // ========== closeSession scoped snapshot cleanup (Fix 2) ==========

    @After
    fun tearDown() {
        unmockkAll()
        GeckoSecurityConfig.resetForTests()
        // GeckoSessionManager is process-wide; leave the gate open for the next test.
        GeckoSessionManager.setPlaybackAllowed(true)
    }

    @Test
    fun `getName returns the registered module name`() {
        assertEquals("GeckoViewModule", newModule().name)
    }

    /** Snapshot encoding runs inline so tests settle deterministically. */
    private val inlineExecutor = java.util.concurrent.Executor { it.run() }

    private fun newModule(): GeckoViewModule {
        val ctx: ReactApplicationContext = mockk(relaxed = true)
        every { ctx.applicationContext } returns ctx
        return GeckoViewModule(ctx).apply { snapshotExecutor = inlineExecutor }
    }

    /**
     * Construct a module wired to a real on-disk `noBackupFilesDir` so
     * captureSnapshot's File.createTempFile + FileOutputStream don't try to
     * write to a mocked File. The directory is unique per test and lives in
     * the JUnit temp area.
     */
    private fun newModuleWithRealFilesDir(): Pair<GeckoViewModule, java.io.File> {
        val dir = java.io.File(
            System.getProperty("java.io.tmpdir"),
            "geckoview-test-${java.util.UUID.randomUUID()}",
        ).also { it.mkdirs() }
        val ctx: ReactApplicationContext = mockk(relaxed = true)
        every { ctx.applicationContext } returns ctx
        every { ctx.noBackupFilesDir } returns dir
        return GeckoViewModule(ctx).apply { snapshotExecutor = inlineExecutor } to dir
    }

    @Test
    fun `cleanupSnapshotsForSession deletes only the closed sessions files`() {
        val module = newModule()
        val tmp = java.io.File.createTempFile("snapshot-a", ".png").also { it.deleteOnExit() }
        val tmp2 = java.io.File.createTempFile("snapshot-b", ".png").also { it.deleteOnExit() }
        module.seedSnapshotForTest("session-a", tmp)
        module.seedSnapshotForTest("session-b", tmp2)

        module.cleanupSnapshotsForSessionForTest("session-a")

        // session-a's tracked files are gone from the in-memory index AND the disk.
        assertTrue(module.snapshotsForSessionForTest("session-a").isEmpty())
        assertFalse("session-a snapshot must be deleted from disk", tmp.exists())
        // session-b survives both the index and the disk check.
        assertEquals(setOf(tmp2), module.snapshotsForSessionForTest("session-b"))
        assertTrue("session-b snapshot must remain", tmp2.exists())
        // Cleanup
        tmp2.delete()
    }

    @Test
    fun `cleanupSnapshotsForSession is a no-op for an unknown session`() {
        val module = newModule()
        val tmp = java.io.File.createTempFile("snapshot-a", ".png").also { it.deleteOnExit() }
        module.seedSnapshotForTest("session-a", tmp)

        module.cleanupSnapshotsForSessionForTest("ghost-session")

        // session-a is untouched.
        assertEquals(setOf(tmp), module.snapshotsForSessionForTest("session-a"))
        assertTrue(tmp.exists())
        tmp.delete()
    }

    @Test
    fun `cleanupSnapshotsForSession can be called twice safely`() {
        val module = newModule()
        val tmp = java.io.File.createTempFile("snapshot-a", ".png").also { it.deleteOnExit() }
        module.seedSnapshotForTest("session-a", tmp)

        module.cleanupSnapshotsForSessionForTest("session-a")
        module.cleanupSnapshotsForSessionForTest("session-a") // second call must not throw

        assertTrue(module.snapshotsForSessionForTest("session-a").isEmpty())
    }

    // ========== captureSnapshot (Fixes 4 + 7) ==========
    //
    // captureSnapshot has four reject branches and one resolve branch:
    //   - VIEW_NOT_FOUND   (no GeckoView attached to the session)
    //   - SNAPSHOT_TOO_LARGE (view dimensions exceed MAX_SNAPSHOT_PIXELS)
    //   - SNAPSHOT_ERROR   (capturePixels reports null)
    //   - SNAPSHOT_ERROR   (capturePixels throws via the new error listener — Fix 7)
    //   - resolve(filePath) (success path; bitmap must be recycled — Fix 4)

    @Test
    fun `captureSnapshot rejects with VIEW_NOT_FOUND when no view is attached`() {
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        every { GeckoSessionManager.getView(any()) } returns null

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        module.captureSnapshot("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("VIEW_NOT_FOUND", any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    // ========== session-state checkpoint/restore (C1) ==========

    @Test
    fun `captureSessionState resolves null when no session is open`() {
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns null

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        module.captureSessionState("session-none", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        // Null rather than rejection: the backgrounding-hook checkpoint
        // cannot know which sessions are open, and empty is a correct answer.
        verify { promise.resolve(null) }
    }

    @Test
    fun `captureSessionState resolves the fresh serialized state when flush delivery arrives`() {
        val session: GeckoSession = mockk(relaxed = true)
        every { session.isOpen } returns true
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession("session-a") } returns session

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)
        val captured = mutableListOf<Any?>()
        every { promise.resolve(any()) } answers { captured.add(firstArg()); Unit }
        every { promise.resolve(isNull()) } answers { captured.add(null); Unit }

        module.captureSessionState("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        // Simulate gecko answering the flush: the delegate publishes and the
        // one-shot waiter completes with post-flush freshness.
        val state: GeckoSession.SessionState = mockk(relaxed = true)
        every { state.toString() } returns "fresh-serialized"
        GeckoSessionStateCache.publish(session, state)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertEquals(listOf<Any?>("fresh-serialized"), captured)
    }

    @Test
    fun `captureSessionState falls back to the last published state when flush delivery never arrives`() {
        val session: GeckoSession = mockk(relaxed = true)
        every { session.isOpen } returns true
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession("session-a") } returns session

        // A stale-but-real publication predates the capture.
        val stale: GeckoSession.SessionState = mockk(relaxed = true)
        every { stale.toString() } returns "stale-serialized"
        GeckoSessionStateCache.resetForTesting()
        GeckoSessionStateCache.publish(session, stale)
        // The waiter must survive the publish — re-await happens inside
        // capture. Publishing consumed nothing because no waiter existed.

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)
        val captured = mutableListOf<Any?>()
        every { promise.resolve(any()) } answers { captured.add(firstArg()); Unit }

        module.captureSessionState("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        // No delivery arrives — advance past the 1500ms capture timeout.
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1600))

        assertEquals(listOf<Any?>("stale-serialized"), captured)
    }

    @Test
    fun `captureSessionState resolves null on timeout when nothing was ever published`() {
        val session: GeckoSession = mockk(relaxed = true)
        every { session.isOpen } returns true
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession("session-a") } returns session
        GeckoSessionStateCache.resetForTesting()

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)
        val captured = mutableListOf<Any?>()
        every { promise.resolve(isNull()) } answers { captured.add(null); Unit }

        module.captureSessionState("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1600))

        assertEquals(listOf<Any?>(null), captured)
    }

    @Test
    fun `restoreSessionState resolves false for unparseable garbage — lenient-parser reality`() {
        mockkObject(GeckoSessionManager)
        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        // The real parser is lenient: garbage does not throw, it yields an
        // empty state — so the empty guard is what answers malformed input
        // in practice, and the contract hosts observe is resolve(false).
        module.restoreSessionState("session-a", "garbage-not-a-state", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.resolve(false) }
    }

    @Test
    fun `restoreSessionState rejects when parsing throws — structurally-corrupt input`() {
        mockkObject(GeckoSessionManager)
        // The throw path is real but unreachable with lenient-parse inputs:
        // structurally-valid-but-corrupt serializations throw deeper in.
        // Stubbed because constructing such input requires gecko internals.
        mockkStatic(GeckoSession.SessionState::class)
        every { GeckoSession.SessionState.fromString("corrupt") } throws RuntimeException("corrupt state")

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        module.restoreSessionState("session-a", "corrupt", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("SESSION_STATE_MALFORMED", any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `restoreSessionState resolves true and stashes when no session is open`() {
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession("session-a") } returns null
        every { GeckoSessionManager.stashPendingRestore(any(), any()) } returns Unit

        // A parseable, non-empty state: static parsing is stubbed because
        // the serialization format is gecko-internal and untestable here.
        mockkStatic(GeckoSession.SessionState::class)
        val state: GeckoSession.SessionState = mockk(relaxed = true)
        every { state.isEmpty() } returns false
        every { GeckoSession.SessionState.fromString("valid") } returns state

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        module.restoreSessionState("session-a", "valid", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.resolve(true) }
        verify { GeckoSessionManager.stashPendingRestore("session-a", state) }
    }

    @Test
    fun `restoreSessionState applies directly when the session is open`() {
        val session: GeckoSession = mockk(relaxed = true)
        every { session.isOpen } returns true
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession("session-a") } returns session

        mockkStatic(GeckoSession.SessionState::class)
        val state: GeckoSession.SessionState = mockk(relaxed = true)
        every { state.isEmpty() } returns false
        every { GeckoSession.SessionState.fromString("valid") } returns state

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        module.restoreSessionState("session-a", "valid", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { session.restoreState(state) }
        verify { promise.resolve(true) }
        verify(exactly = 0) { GeckoSessionManager.stashPendingRestore(any(), any()) }
    }

    @Test
    fun `restoreSessionState resolves false for an empty state — the bug-1687523 guard`() {
        mockkObject(GeckoSessionManager)
        mockkStatic(GeckoSession.SessionState::class)
        val state: GeckoSession.SessionState = mockk(relaxed = true)
        every { state.isEmpty() } returns true
        every { GeckoSession.SessionState.fromString("emptyish") } returns state

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        module.restoreSessionState("session-a", "emptyish", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.resolve(false) }
        verify(exactly = 0) { GeckoSessionManager.getOpenSession(any()) }
    }

    @Test
    fun `captureSnapshot rejects with SNAPSHOT_TOO_LARGE when view exceeds MAX_SNAPSHOT_PIXELS`() {
        val view: GeckoView = mockk(relaxed = true)
        every { view.width } returns 5000
        every { view.height } returns 5000  // 25M > 16M cap

        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        every { GeckoSessionManager.getView(any()) } returns view

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        module.captureSnapshot("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject(eq("SNAPSHOT_TOO_LARGE"), any<String>()) }
        verify(exactly = 0) { view.capturePixels() } // must short-circuit before native capture
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `captureSnapshot rejects with SNAPSHOT_ERROR when capturePixels resolves to null`() {
        val view: GeckoView = mockk(relaxed = true)
        every { view.width } returns 800
        every { view.height } returns 600
        every { view.capturePixels() } returns GeckoResult.fromValue<android.graphics.Bitmap>(null)

        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        every { GeckoSessionManager.getView(any()) } returns view

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        module.captureSnapshot("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject(eq("SNAPSHOT_ERROR"), any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `captureSnapshot rejects with SNAPSHOT_ERROR when capturePixels throws (Fix 7)`() {
        val view: GeckoView = mockk(relaxed = true)
        every { view.width } returns 800
        every { view.height } returns 600
        every { view.capturePixels() } returns
            GeckoResult.fromException(RuntimeException("capturePixels failed: GPU crashed"))

        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        every { GeckoSessionManager.getView(any()) } returns view

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        module.captureSnapshot("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        // The OnExceptionListener path forwards the message through promise.reject(code, message, throwable).
        verify {
            promise.reject(
                eq("SNAPSHOT_ERROR"),
                eq("capturePixels failed: GPU crashed"),
                any<Throwable>(),
            )
        }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `captureSnapshot captures on the main thread and encodes off it`() {
        // React calls captureSnapshot on the native-modules thread, but GeckoView's
        // ScreenshotBuilder.capture() asserts the UI thread (self-review M3). The
        // PNG encode and file write then leave the UI thread (Codex round 2).
        val (module, dir) = newModuleWithRealFilesDir()
        val queued = mutableListOf<Runnable>()
        module.snapshotExecutor = java.util.concurrent.Executor { queued += it }
        val bitmap = android.graphics.Bitmap.createBitmap(
            16, 16, android.graphics.Bitmap.Config.ARGB_8888
        )
        val view: GeckoView = mockk(relaxed = true)
        every { view.width } returns 16
        every { view.height } returns 16
        var captureThread: Thread? = null
        every { view.capturePixels() } answers {
            captureThread = Thread.currentThread()
            GeckoResult.fromValue(bitmap)
        }
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        every { GeckoSessionManager.getView(any()) } returns view
        var settledThread: Thread? = null
        val promise: Promise = mockk(relaxed = true)
        every { promise.resolve(any()) } answers { settledThread = Thread.currentThread() }

        val nativeModulesThread = Thread { module.captureSnapshot("session-a", promise) }
        nativeModulesThread.start()
        nativeModulesThread.join()
        verify(exactly = 0) { view.capturePixels() }

        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val mainThread = android.os.Looper.getMainLooper().thread
        assertSame(mainThread, captureThread)
        assertEquals(1, queued.size)
        verify(exactly = 0) { promise.resolve(any()) }

        val snapshotThread = Thread { queued.single().run() }
        snapshotThread.start()
        snapshotThread.join()
        assertSame(snapshotThread, settledThread)
        dir.deleteRecursively()
    }

    /** A 16x16 capture of "session-a", with GeckoSessionManager mocked to serve its view. */
    private fun stubCapture(): Pair<android.graphics.Bitmap, GeckoView> {
        val bitmap = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
        val view: GeckoView = mockk(relaxed = true)
        every { view.width } returns 16
        every { view.height } returns 16
        every { view.capturePixels() } returns GeckoResult.fromValue(bitmap)
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        every { GeckoSessionManager.getView(any()) } returns view
        return bitmap to view
    }

    @Test
    fun `captureSnapshot discards a save whose session closed while it waited`() {
        // Codex round 3: closeSession could finish cleanup while a captured
        // bitmap waited on the snapshot executor, and the save then registered
        // a screenshot for the closed session.
        val (module, dir) = newModuleWithRealFilesDir()
        val queued = mutableListOf<Runnable>()
        module.snapshotExecutor = java.util.concurrent.Executor { queued += it }
        val (bitmap, _) = stubCapture()
        val promise: Promise = mockk(relaxed = true)

        module.captureSnapshot("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        module.cleanupSnapshotsForSessionForTest("session-a")
        queued.single().run()

        verify { promise.reject(eq("VIEW_NOT_FOUND"), any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
        assertTrue(module.snapshotsForSessionForTest("session-a").isEmpty())
        assertTrue(bitmap.isRecycled)
        val left = java.io.File(dir, "geckoview_snapshots").listFiles().orEmpty()
        assertTrue("no screenshot may outlive its session", left.isEmpty())
        dir.deleteRecursively()
    }

    @Test
    fun `captureSnapshot discards a save whose session closed while it was being saved`() {
        val dir = java.io.File(
            System.getProperty("java.io.tmpdir"),
            "geckoview-test-${java.util.UUID.randomUUID()}",
        ).also { it.mkdirs() }
        val ctx: ReactApplicationContext = mockk(relaxed = true)
        every { ctx.applicationContext } returns ctx
        val module = GeckoViewModule(ctx).apply { snapshotExecutor = inlineExecutor }
        // The save reads noBackupFilesDir after its first cancellation check and
        // before it registers the file: close the session at that point.
        every { ctx.noBackupFilesDir } answers {
            module.cleanupSnapshotsForSessionForTest("session-a")
            dir
        }
        val (bitmap, _) = stubCapture()
        val promise: Promise = mockk(relaxed = true)

        module.captureSnapshot("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject(eq("VIEW_NOT_FOUND"), any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
        assertTrue(module.snapshotsForSessionForTest("session-a").isEmpty())
        assertTrue(bitmap.isRecycled)
        val left = java.io.File(dir, "geckoview_snapshots").listFiles().orEmpty()
        assertTrue("the written file must be deleted", left.isEmpty())
        dir.deleteRecursively()
    }

    @Test
    fun `captureSnapshot cancels a capture whose session closes before the pixels arrive`() {
        // Codex round 4: the pending slot used to be taken only once the pixels
        // arrived, so a session closed mid-capture still saved a screenshot.
        val (module, dir) = newModuleWithRealFilesDir()
        val (bitmap, view) = stubCapture()
        val pixels = GeckoResult<android.graphics.Bitmap>()
        every { view.capturePixels() } returns pixels
        val promise: Promise = mockk(relaxed = true)

        module.captureSnapshot("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        module.cleanupSnapshotsForSessionForTest("session-a")
        pixels.complete(bitmap)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject(eq("VIEW_NOT_FOUND"), any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
        assertTrue(module.snapshotsForSessionForTest("session-a").isEmpty())
        assertTrue(bitmap.isRecycled)
        val left = java.io.File(dir, "geckoview_snapshots").listFiles().orEmpty()
        assertTrue("no screenshot may outlive its session", left.isEmpty())
        dir.deleteRecursively()
    }

    @Test
    fun `captureSnapshot admits two captures before any pixels arrive`() {
        // Codex round 4: a burst issued before capture results arrived bypassed the limit.
        val (module, dir) = newModuleWithRealFilesDir()
        val (_, view) = stubCapture()
        every { view.capturePixels() } answers { GeckoResult() }
        val promises = List(GeckoViewModule.MAX_PENDING_SNAPSHOTS + 1) { mockk<Promise>(relaxed = true) }

        promises.forEach { module.captureSnapshot("session-a", it) }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify(exactly = GeckoViewModule.MAX_PENDING_SNAPSHOTS) { view.capturePixels() }
        verify { promises.last().reject(eq(GeckoViewModule.SNAPSHOT_BUSY), any<String>()) }
        dir.deleteRecursively()
    }

    @Test
    fun `captureSnapshot gives the slot back when the capture fails`() {
        val (module, dir) = newModuleWithRealFilesDir()
        val (_, view) = stubCapture()
        every { view.capturePixels() } returns GeckoResult.fromException(RuntimeException("GPU lost"))

        repeat(GeckoViewModule.MAX_PENDING_SNAPSHOTS + 1) {
            module.captureSnapshot("session-a", mockk(relaxed = true))
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }

        // Each failure released its slot, so none of the later captures was refused as busy.
        verify(exactly = GeckoViewModule.MAX_PENDING_SNAPSHOTS + 1) { view.capturePixels() }
        dir.deleteRecursively()
    }

    @Test
    fun `captureSnapshot rejects with SNAPSHOT_BUSY when the save queue is full`() {
        // Codex round 3: an unbounded save queue held every captured bitmap.
        val (module, dir) = newModuleWithRealFilesDir()
        module.snapshotExecutor = java.util.concurrent.Executor {
            throw java.util.concurrent.RejectedExecutionException("full")
        }
        val (bitmap, _) = stubCapture()
        val promise: Promise = mockk(relaxed = true)

        module.captureSnapshot("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject(eq(GeckoViewModule.SNAPSHOT_BUSY), any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
        assertTrue(bitmap.isRecycled)
        dir.deleteRecursively()
    }

    @Test
    fun `captureSnapshot refuses to capture while two saves are pending`() {
        val (module, dir) = newModuleWithRealFilesDir()
        val queued = mutableListOf<Runnable>()
        module.snapshotExecutor = java.util.concurrent.Executor { queued += it }
        stubCapture()

        repeat(GeckoViewModule.MAX_PENDING_SNAPSHOTS) {
            module.captureSnapshot("session-a", mockk(relaxed = true))
        }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(GeckoViewModule.MAX_PENDING_SNAPSHOTS, queued.size)

        val third: Promise = mockk(relaxed = true)
        module.captureSnapshot("session-a", third)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { third.reject(eq(GeckoViewModule.SNAPSHOT_BUSY), any<String>()) }
        assertEquals(GeckoViewModule.MAX_PENDING_SNAPSHOTS, queued.size)
        dir.deleteRecursively()
    }

    @Test
    fun `captureSnapshot recycles the bitmap on the success path (Fix 4)`() {
        val (module, dir) = newModuleWithRealFilesDir()
        val bitmap = android.graphics.Bitmap.createBitmap(
            64, 64, android.graphics.Bitmap.Config.ARGB_8888
        )

        val view: GeckoView = mockk(relaxed = true)
        every { view.width } returns 64
        every { view.height } returns 64
        every { view.capturePixels() } returns GeckoResult.fromValue(bitmap)

        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        every { GeckoSessionManager.getView(any()) } returns view

        val promise: Promise = mockk(relaxed = true)
        module.captureSnapshot("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue("bitmap.recycle() must run on the success path", bitmap.isRecycled)
        verify { promise.resolve(any<String>()) }
        verify(exactly = 0) { promise.reject(any<String>(), any<String>()) }

        // Ensure the success path recorded the file under the closing session,
        // and that closeSession then deletes it.
        val tracked = module.snapshotsForSessionForTest("session-a")
        assertEquals(1, tracked.size)
        assertTrue("Snapshot file must exist on disk", tracked.first().exists())

        module.cleanupSnapshotsForSessionForTest("session-a")
        assertFalse("Snapshot file must be deleted after closeSession", tracked.first().exists())

        dir.deleteRecursively()
    }

    @Test
    fun `captureSnapshot tracks files by sessionKey (Fix 2 integration)`() {
        val (module, dir) = newModuleWithRealFilesDir()
        val bitmapA = android.graphics.Bitmap.createBitmap(
            32, 32, android.graphics.Bitmap.Config.ARGB_8888
        )
        val bitmapB = android.graphics.Bitmap.createBitmap(
            32, 32, android.graphics.Bitmap.Config.ARGB_8888
        )

        val view: GeckoView = mockk(relaxed = true)
        every { view.width } returns 32
        every { view.height } returns 32
        every { view.capturePixels() } returnsMany listOf(
            GeckoResult.fromValue(bitmapA),
            GeckoResult.fromValue(bitmapB),
        )

        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        every { GeckoSessionManager.getView(any()) } returns view

        val promise: Promise = mockk(relaxed = true)
        module.captureSnapshot("session-a", promise)
        module.captureSnapshot("session-b", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val a = module.snapshotsForSessionForTest("session-a")
        val b = module.snapshotsForSessionForTest("session-b")
        assertEquals(1, a.size)
        assertEquals(1, b.size)
        assertTrue("Per-session sets must not overlap", a.intersect(b).isEmpty())

        // Closing only session-a must leave session-b's snapshot intact (Fix 2).
        module.cleanupSnapshotsForSessionForTest("session-a")
        assertFalse(a.first().exists())
        assertTrue("session-b snapshot must survive session-a close", b.first().exists())

        dir.deleteRecursively()
    }

    @Test
    fun `captureSnapshot evicts stale snapshot files and prunes them from the index`() {
        val (module, dir) = newModuleWithRealFilesDir()
        // The capture writes into <noBackupFilesDir>/geckoview_snapshots; pre-seed
        // that directory with a stale PNG (mtime well past SNAPSHOT_TTL_MS) and a
        // fresh one. evictStaleSnapshots must delete only the stale file.
        val snapDir = java.io.File(dir, "geckoview_snapshots").also { it.mkdirs() }
        val stale = java.io.File(snapDir, "stale.png").also {
            it.writeBytes(ByteArray(8))
            // 10 minutes ago — older than the 5-minute TTL.
            it.setLastModified(System.currentTimeMillis() - 10L * 60L * 1000L)
        }
        val fresh = java.io.File(snapDir, "fresh.png").also {
            it.writeBytes(ByteArray(8))
            it.setLastModified(System.currentTimeMillis())
        }
        // Track the stale file in the in-memory index so the prune path (L450-454)
        // is exercised, not just the on-disk delete.
        module.seedSnapshotForTest("session-a", stale)

        val bitmap = android.graphics.Bitmap.createBitmap(
            16, 16, android.graphics.Bitmap.Config.ARGB_8888
        )
        val view: GeckoView = mockk(relaxed = true)
        every { view.width } returns 16
        every { view.height } returns 16
        every { view.capturePixels() } returns GeckoResult.fromValue(bitmap)

        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        every { GeckoSessionManager.getView(any()) } returns view

        val promise: Promise = mockk(relaxed = true)
        module.captureSnapshot("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertFalse("stale snapshot must be deleted", stale.exists())
        assertTrue("fresh snapshot must survive eviction", fresh.exists())
        // The evicted file must no longer be tracked for the session.
        assertFalse(
            "evicted file must be pruned from the in-memory index",
            module.snapshotsForSessionForTest("session-a").contains(stale),
        )
        verify { promise.resolve(any<String>()) }

        dir.deleteRecursively()
    }

    // ========== schedulePromptTimeout (Fix 6) ==========
    //
    // The timeout fires after PROMPT_TIMEOUT_MS (60s). Robolectric's idleable
    // looper advances all pending tasks regardless of delay, so we don't need
    // to wait real time.

    @Test
    fun `schedulePromptTimeout dismisses an AlertPrompt and completes its result`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val alertPrompt: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
        every { alertPrompt.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        @Suppress("UNCHECKED_CAST")
        module.storePendingPrompt("p-alert", alertPrompt, result, pooledSession("s-alert-timeout"))
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))

        verify { alertPrompt.dismiss() }
        verify { result.complete(response) }
    }

    @Test
    fun `schedulePromptTimeout dismisses a ButtonPrompt and completes its result`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val buttonPrompt: GeckoSession.PromptDelegate.ButtonPrompt = mockk(relaxed = true)
        every { buttonPrompt.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-button", buttonPrompt, result, pooledSession("s-button-timeout"))
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))

        verify { buttonPrompt.dismiss() }
        verify { result.complete(response) }
    }

    // ========== Per-session pending-prompt cap (F4) ==========

    @Test
    fun `storePendingPrompt denies fail-closed beyond the per-session cap`() {
        // Popup prompts do not block the page, so a hostile page can mint
        // them in parallel — each would otherwise sit for the full timeout.
        val module = newModule()
        val session = pooledSession("s-cap")
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)

        repeat(GeckoViewModule.MAX_PENDING_PROMPTS_PER_SESSION) { i ->
            val alert: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
            assertTrue(module.storePendingPrompt("p-$i", alert, mockk(relaxed = true), session))
        }

        // The next one is dismissed immediately and not stored for an event.
        val overAlert: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
        every { overAlert.dismiss() } returns response
        val overResult: GeckoResult<Any> = mockk(relaxed = true)
        assertFalse(module.storePendingPrompt("p-over", overAlert, overResult, session))
        verify { overAlert.dismiss() }
        verify { overResult.complete(response) }
    }

    @Test
    fun `storePendingPrompt cap is per session, not global`() {
        val module = newModule()
        val sessionA: GeckoSession = mockk(relaxed = true)
        val sessionB: GeckoSession = mockk(relaxed = true)
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getSessionKey(sessionA) } returns "s-cap-a"
        every { GeckoSessionManager.getSessionKey(sessionB) } returns "s-cap-b"

        repeat(GeckoViewModule.MAX_PENDING_PROMPTS_PER_SESSION) { i ->
            val alert: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
            assertTrue(
                "store #$i for the capped session must succeed",
                module.storePendingPrompt("pa-$i", alert, mockk(relaxed = true), sessionA)
            )
        }

        // Another session of the same host still stores fine.
        val alert: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
        assertTrue(
            "a different session must not inherit the cap",
            module.storePendingPrompt("pb-0", alert, mockk(relaxed = true), sessionB)
        )
    }

    @Test
    fun `storePendingPermission denies beyond the per-session cap`() {
        val module = newModule()
        val session = pooledSession("s-perm-cap")

        repeat(GeckoViewModule.MAX_PENDING_PROMPTS_PER_SESSION) { i ->
            assertTrue(module.storePendingPermission("perm-$i", mockk(relaxed = true), session))
        }

        val overResult: GeckoResult<Int> = mockk(relaxed = true)
        assertFalse(module.storePendingPermission("perm-over", overResult, session))
        verify { overResult.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY) }
    }

    @Test
    fun `storePendingPrompt rejects when attribution is lost between resolution and insert`() {
        // The close race: the key resolves, then releaseSession unindexes the
        // session before the insert lock — the recheck inside the critical
        // section must settle fail-closed rather than store an answerable
        // entry for a dead page. Simulated by the second lookup going null.
        val module = newModule()
        val session: GeckoSession = mockk(relaxed = true)
        mockkObject(GeckoSessionManager)
        var lookups = 0
        every { GeckoSessionManager.getSessionKey(session) } answers {
            if (lookups++ == 0) "s-race" else null
        }
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val alert: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
        every { alert.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        assertFalse(module.storePendingPrompt("p-race", alert, result, session))
        verify { alert.dismiss() }
        verify { result.complete(response) }
    }

    @Test
    fun `storePendingPermission rejects when attribution is lost between resolution and insert`() {
        val module = newModule()
        val session: GeckoSession = mockk(relaxed = true)
        mockkObject(GeckoSessionManager)
        var lookups = 0
        every { GeckoSessionManager.getSessionKey(session) } answers {
            if (lookups++ == 0) "s-race-perm" else null
        }
        val result: GeckoResult<Int> = mockk(relaxed = true)

        assertFalse(module.storePendingPermission("perm-race", result, session))
        verify { result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY) }
    }

    // ========== configureSecurity option typing ==========

    @Test
    fun `configureSecurity rejects INVALID_OPTIONS on a wrong-typed option rather than hanging`() {
        // JS is untyped: a string where a boolean belongs throws inside the
        // option getters, and an exception escaping a @ReactMethod does NOT
        // reject the promise — without the guard the awaiting host hangs.
        val module = newModule()
        val promise: Promise = mockk(relaxed = true)
        val options = JavaOnlyMap.of().apply {
            putString("allowDrm", "not-a-boolean")
        }

        module.configureSecurity(options, promise)

        verify { promise.reject(eq("INVALID_OPTIONS"), any<Throwable>()) }
        // Positive control: nothing resolves.
        verify(exactly = 0) { promise.resolve(any()) }
    }

    // ========== session-close settlement ==========
    //
    // A prompt or permission belongs to the page that raised it: once that
    // session closes the decision is meaningless, and a host answer in the
    // interim would complete a dead GeckoResult. The close path settles them
    // immediately — prompts dismissed, permissions denied, both fail-closed.

    @Test
    fun `closing a session dismisses its pending prompts but not another session's`() {
        mockkObject(GeckoSessionManager)
        val sessionA: GeckoSession = mockk(relaxed = true)
        val sessionB: GeckoSession = mockk(relaxed = true)
        every { GeckoSessionManager.getSessionKey(sessionA) } returns "session-a"
        every { GeckoSessionManager.getSessionKey(sessionB) } returns "session-b"

        val responseA: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val alertA: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
        every { alertA.dismiss() } returns responseA
        val alertB: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
        val resultA: GeckoResult<Any> = mockk(relaxed = true)
        val resultB: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-a", alertA, resultA, sessionA)
        module.storePendingPrompt("p-b", alertB, resultB, sessionB)

        module.onSessionClosing("session-a")

        verify { alertA.dismiss() }
        verify { resultA.complete(responseA) }
        // Positive control: the surviving session's prompt is untouched.
        verify(exactly = 0) { alertB.dismiss() }
        verify(exactly = 0) { resultB.complete(any()) }
    }

    @Test
    fun `closing a session denies its pending permissions but not another session's`() {
        mockkObject(GeckoSessionManager)
        val sessionA: GeckoSession = mockk(relaxed = true)
        val sessionB: GeckoSession = mockk(relaxed = true)
        every { GeckoSessionManager.getSessionKey(sessionA) } returns "session-a"
        every { GeckoSessionManager.getSessionKey(sessionB) } returns "session-b"

        val resultA: GeckoResult<Int> = mockk(relaxed = true)
        val resultB: GeckoResult<Int> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPermission("perm-a", resultA, sessionA)
        // Positive control: another session's entry must be untouched.
        module.storePendingPermission("perm-b", resultB, sessionB)

        module.onSessionClosing("session-a")

        verify { resultA.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY) }
        verify(exactly = 0) { resultB.complete(any()) }
    }

    @Test
    fun `an unattributable permission request is denied immediately rather than stored`() {
        // A request whose session is not in the pool can never be matched by a
        // close notification — storing it would strand it for the full timeout
        // with a dead page behind it. It must settle fail-closed at store time.
        mockkObject(GeckoSessionManager)
        val unpooled: GeckoSession = mockk(relaxed = true)
        every { GeckoSessionManager.getSessionKey(unpooled) } returns null
        val result: GeckoResult<Int> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPermission("perm-unpooled", result, unpooled)

        // Immediate denial — no looper idling required.
        verify { result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY) }
    }

    @Test
    fun `an unattributable prompt is dismissed immediately rather than stored`() {
        // Same reasoning as permissions: a prompt from a session the pool
        // cannot attribute would outlive its page. Dismiss at store time.
        mockkObject(GeckoSessionManager)
        val unpooled: GeckoSession = mockk(relaxed = true)
        every { GeckoSessionManager.getSessionKey(unpooled) } returns null
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val alert: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
        every { alert.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-unpooled", alert, result, unpooled)

        verify { alert.dismiss() }
        verify { result.complete(response) }
    }

    @Test
    fun `a misrouted prompt resolution does not strip a permission's timeout`() {
        // resolvePrompt with a PERMISSION id must no-op entirely — before the
        // ordering fix it cancelled the permission's deny-timeout while leaving
        // the entry behind, hanging the engine's GeckoResult forever.
        mockkObject(GeckoSessionManager)
        val session: GeckoSession = mockk(relaxed = true)
        every { GeckoSessionManager.getSessionKey(session) } returns "session-x"
        val permResult: GeckoResult<Int> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPermission("shared-id", permResult, session)

        module.resolvePrompt("shared-id", true, null, null, null)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        // Nothing settled yet: the permission is still pending.
        verify(exactly = 0) { permResult.complete(any()) }
        // And its timeout is intact — it still denies at the deadline.
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))
        verify { permResult.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY) }
    }

    @Test
    fun `a misrouted permission resolution does not strip a prompt's timeout`() {
        // Symmetric to the prompt case: resolvePermission with a PROMPT id
        // must leave the prompt's dismiss-timeout fully intact.
        mockkObject(GeckoSessionManager)
        val session: GeckoSession = mockk(relaxed = true)
        every { GeckoSessionManager.getSessionKey(session) } returns "session-x"
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val alert: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
        every { alert.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("shared-id", alert, result, session)

        module.resolvePermission("shared-id", false)

        verify(exactly = 0) { result.complete(any()) }
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))
        verify { result.complete(response) }
    }

    @Test
    fun `a prompt settled at session close cannot be answered twice by the host`() {
        mockkObject(GeckoSessionManager)
        val sessionA: GeckoSession = mockk(relaxed = true)
        every { GeckoSessionManager.getSessionKey(sessionA) } returns "session-a"

        val responseA: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val alertA: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
        every { alertA.dismiss() } returns responseA
        val resultA: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-a", alertA, resultA, sessionA)
        module.onSessionClosing("session-a")

        // The entry is gone: a late host answer finds nothing to complete.
        module.resolvePrompt("p-a", true, null, null, null)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify(exactly = 1) { resultA.complete(any()) }
    }

    /**
     * A session the pool recognizes under [key]. Production store calls always
     * carry a poolable session — sessionless stores now settle immediately
     * rather than waiting out a timeout, so timeout-path tests must key theirs.
     */
    private fun pooledSession(key: String): GeckoSession {
        mockkObject(GeckoSessionManager)
        val session: GeckoSession = mockk(relaxed = true)
        every { GeckoSessionManager.getSessionKey(session) } returns key
        return session
    }

    @Test
    fun `schedulePromptTimeout dismisses a TextPrompt and completes its result`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val textPrompt: GeckoSession.PromptDelegate.TextPrompt = mockk(relaxed = true)
        every { textPrompt.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-text", textPrompt, result, pooledSession("s-text"))
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))

        verify { textPrompt.dismiss() }
        verify { result.complete(response) }
    }

    @Test
    fun `schedulePromptTimeout still respects PopupPromptWrapper`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val wrapper: PopupPromptWrapper = mockk(relaxed = true)
        every { wrapper.respond(false) } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-popup", wrapper, result, pooledSession("s-popup"))
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))

        verify { wrapper.respond(false) }
        verify { result.complete(response) }
    }

    @Test
    fun `schedulePromptTimeout still respects BeforeUnloadPromptWrapper`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val wrapper: BeforeUnloadPromptWrapper = mockk(relaxed = true)
        every { wrapper.confirm(false) } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-bu", wrapper, result, pooledSession("s-bu"))
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))

        verify { wrapper.confirm(false) }
        verify { result.complete(response) }
    }

    @Test
    fun `schedulePromptTimeout still respects AuthPromptWrapper`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val wrapper: AuthPromptWrapper = mockk(relaxed = true)
        every { wrapper.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-auth", wrapper, result, pooledSession("s-auth"))
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))

        verify { wrapper.dismiss() }
        verify { result.complete(response) }
    }

    @Test
    fun `schedulePromptTimeout logs and skips an unrecognized prompt type`() {
        // A prompt that is neither a wrapper nor a BasePrompt hits the `else`
        // branch (L408-410): it is logged and the GeckoResult is left
        // uncompleted rather than crashing the timeout runnable.
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-unknown", Any(), result, pooledSession("s-unknown"))
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))

        verify(exactly = 0) { result.complete(any()) }
    }

    @Test
    fun `schedulePromptTimeout dismisses a bare BasePrompt`() {
        // Alert/Button/Text prompts are stored unwrapped; on timeout the
        // `is BasePrompt` arm dismisses them (regression guard for the prior
        // `else -> null` leak that hung the UI prompt).
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val prompt: GeckoSession.PromptDelegate.BasePrompt = mockk(relaxed = true)
        every { prompt.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-base", prompt, result, pooledSession("s-base-timeout"))
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))

        verify { prompt.dismiss() }
        verify { result.complete(response) }
    }

    // ========== schedulePermissionTimeout (timeout -> VALUE_DENY) ==========

    @Test
    fun `schedulePermissionTimeout denies the pending permission after the deadline`() {
        val result: GeckoResult<Int> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPermission("perm-timeout", result, pooledSession("s-perm-timeout"))
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))

        verify {
            result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
        }
    }

    @Test
    fun `resolvePermission before the deadline cancels the deny timeout`() {
        val result: GeckoResult<Int> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPermission("perm-fast", result, pooledSession("s-perm-fast"))
        // Resolve first; this must cancel the scheduled timeout runnable.
        module.resolvePermission("perm-fast", allow = true)
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))

        // ALLOW completes exactly once; the timeout must NOT also fire VALUE_DENY.
        verify(exactly = 1) {
            result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
        }
        verify(exactly = 0) {
            result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
        }
    }

    @Test
    fun `schedulePromptTimeout swallows exceptions from dismiss to keep the timeout drained`() {
        val alertPrompt: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
        every { alertPrompt.dismiss() } throws RuntimeException("dismiss boom")
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        // Must not propagate the exception; the timeout runnable swallows it.
        module.storePendingPrompt("p-alert-throws", alertPrompt, result, pooledSession("s-alert-throws"))
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))

        verify { alertPrompt.dismiss() }
        verify(exactly = 0) { result.complete(any()) }
    }

    // ========== resolvePrompt — auth password channel ==========
    //
    // resolvePrompt(promptId, confirm, text?, username?, password?) routes auth
    // confirmations through `password ?: text`. The explicit `password` arg wins
    // when present; older callers that passed the secret positionally as `text`
    // still work via the fallback.

    @Test
    fun `resolvePrompt auth uses explicit password channel when present`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val wrapper: AuthPromptWrapper = mockk(relaxed = true)
        every { wrapper.confirm(any(), any()) } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-auth", wrapper, result, pooledSession("s-auth"))
        module.resolvePrompt("p-auth", confirm = true, text = "fromText", username = "alice", password = "secret")

        verify { wrapper.confirm("alice", "secret") }
        verify(exactly = 0) { wrapper.confirm("alice", "fromText") }
        verify { result.complete(response) }
    }

    @Test
    fun `resolvePrompt auth falls back to text when password is null`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val wrapper: AuthPromptWrapper = mockk(relaxed = true)
        every { wrapper.confirm(any(), any()) } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-auth", wrapper, result, pooledSession("s-auth"))
        module.resolvePrompt("p-auth", confirm = true, text = "positionalPw", username = "bob", password = null)

        verify { wrapper.confirm("bob", "positionalPw") }
    }

    @Test
    fun `resolvePrompt auth dismisses when not confirmed`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val wrapper: AuthPromptWrapper = mockk(relaxed = true)
        every { wrapper.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-auth", wrapper, result, pooledSession("s-auth"))
        module.resolvePrompt("p-auth", confirm = false, text = null, username = "bob", password = "secret")

        verify { wrapper.dismiss() }
        verify(exactly = 0) { wrapper.confirm(any(), any()) }
    }

    // resolvePrompt uses the typed GeckoView 159 prompt API (self-review M4).
    // The reflective lookups it replaced all failed on 159: AlertPrompt declares
    // no confirm(), ButtonPrompt.confirm takes an int Type, and dismiss() lives
    // on BasePrompt. The GeckoResult was never completed, so the page stayed
    // blocked on the prompt until it navigated.

    @Test
    fun `resolvePrompt acknowledges an AlertPrompt by dismissing it`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val prompt: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
        every { prompt.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-alert", prompt, result, pooledSession("s-alert-ack"))
        module.resolvePrompt("p-alert", confirm = true, text = null, username = null, password = null)

        verify(exactly = 1) { result.complete(response) }
    }

    @Test
    fun `resolvePrompt from the native-modules thread answers on the UI thread`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val prompt: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
        every { prompt.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-alert-worker", prompt, result, pooledSession("s-alert-worker"))
        val worker = Thread {
            module.resolvePrompt("p-alert-worker", confirm = true, text = null, username = null, password = null)
        }
        worker.start()
        worker.join()

        verify(exactly = 0) { prompt.dismiss() }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        verify(exactly = 1) { prompt.dismiss() }
        verify(exactly = 1) { result.complete(response) }
    }

    @Test
    fun `resolvePrompt answers a ButtonPrompt with the POSITIVE or NEGATIVE type`() {
        val positive: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val negative: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val okPrompt: GeckoSession.PromptDelegate.ButtonPrompt = mockk(relaxed = true)
        val cancelPrompt: GeckoSession.PromptDelegate.ButtonPrompt = mockk(relaxed = true)
        every { okPrompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE) } returns positive
        every { cancelPrompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE) } returns negative
        val okResult: GeckoResult<Any> = mockk(relaxed = true)
        val cancelResult: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        val btnSession = pooledSession("s-btn")
        module.storePendingPrompt("p-btn-ok", okPrompt, okResult, btnSession)
        module.storePendingPrompt("p-btn-cancel", cancelPrompt, cancelResult, btnSession)
        module.resolvePrompt("p-btn-ok", confirm = true, text = null, username = null, password = null)
        module.resolvePrompt("p-btn-cancel", confirm = false, text = null, username = null, password = null)

        verify(exactly = 1) { okResult.complete(positive) }
        verify(exactly = 1) { cancelResult.complete(negative) }
    }

    @Test
    fun `resolvePrompt confirms a TextPrompt with the entered text`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val prompt: GeckoSession.PromptDelegate.TextPrompt = mockk(relaxed = true)
        every { prompt.confirm("answer") } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-text-c", prompt, result, pooledSession("s-text-c"))
        module.resolvePrompt("p-text-c", confirm = true, text = "answer", username = null, password = null)

        verify(exactly = 1) { result.complete(response) }
    }

    @Test
    fun `resolvePrompt dismisses a cancelled TextPrompt`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val prompt: GeckoSession.PromptDelegate.TextPrompt = mockk(relaxed = true)
        every { prompt.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-text-d", prompt, result, pooledSession("s-text-d"))
        module.resolvePrompt("p-text-d", confirm = false, text = null, username = null, password = null)

        verify(exactly = 1) { result.complete(response) }
        verify(exactly = 0) { prompt.confirm(any<String>()) }
    }

    @Test
    fun `resolvePrompt dismisses the prompt when building the answer throws`() {
        // The pending entry and its timeout are gone by then, so a failure must
        // still complete the GeckoResult or the page blocks until it navigates.
        val dismissed: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val prompt: GeckoSession.PromptDelegate.ButtonPrompt = mockk(relaxed = true)
        every { prompt.confirm(any<Int>()) } throws IllegalStateException("prompt already answered")
        every { prompt.dismiss() } returns dismissed
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-btn-fail", prompt, result, pooledSession("s-btn-fail"))
        module.resolvePrompt("p-btn-fail", confirm = true, text = null, username = null, password = null)

        verify(exactly = 1) { result.complete(dismissed) }
    }

    @Test
    fun `a resolved prompt is completed once and its timeout never fires`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val prompt: GeckoSession.PromptDelegate.AlertPrompt = mockk(relaxed = true)
        every { prompt.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-alert-once", prompt, result, pooledSession("s-alert-once"))
        module.resolvePrompt("p-alert-once", confirm = true, text = null, username = null, password = null)
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(PROMPT_TIMEOUT_BUFFER_MS))

        verify(exactly = 1) { result.complete(any()) }
        verify(exactly = 1) { prompt.dismiss() }
    }

    @Test
    fun `resolvePrompt routes a PopupPromptWrapper through respond`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val wrapper: PopupPromptWrapper = mockk(relaxed = true)
        every { wrapper.respond(true) } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-popup", wrapper, result, pooledSession("s-popup"))
        module.resolvePrompt("p-popup", confirm = true, text = null, username = null, password = null)

        verify { wrapper.respond(true) }
        verify { result.complete(response) }
    }

    @Test
    fun `resolvePrompt routes a BeforeUnloadPromptWrapper through confirm`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val wrapper: BeforeUnloadPromptWrapper = mockk(relaxed = true)
        every { wrapper.confirm(true) } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-bu", wrapper, result, pooledSession("s-bu"))
        module.resolvePrompt("p-bu", confirm = true, text = null, username = null, password = null)

        verify { wrapper.confirm(true) }
        verify { result.complete(response) }
    }

    @Test
    fun `resolvePrompt is a no-op for an unknown promptId`() {
        val module = newModule()
        // No stored prompt -> remove() returns null -> nothing happens, no throw.
        module.resolvePrompt("ghost-prompt", confirm = true, text = null, username = null, password = null)
    }

    @Test
    fun `resolvePrompt auth dismisses when username missing`() {
        val response: GeckoSession.PromptDelegate.PromptResponse = mockk(relaxed = true)
        val wrapper: AuthPromptWrapper = mockk(relaxed = true)
        every { wrapper.dismiss() } returns response
        val result: GeckoResult<Any> = mockk(relaxed = true)

        val module = newModule()
        module.storePendingPrompt("p-auth", wrapper, result, pooledSession("s-auth"))
        // confirm=true but no username -> cannot authenticate -> dismiss.
        module.resolvePrompt("p-auth", confirm = true, text = null, username = null, password = "secret")

        verify { wrapper.dismiss() }
        verify(exactly = 0) { wrapper.confirm(any(), any()) }
    }

    // ========== configureSecurity — option parsing ==========

    @Test
    fun `configureSecurity parses cookieBehavior and maxSnapshotPixels into Options`() {
        mockkObject(GeckoRuntimeManager)
        val captured = slot<GeckoSecurityConfig.Options>()
        every { GeckoRuntimeManager.configureSecurity(capture(captured)) } returns true

        val module = newModule()
        val opts = JavaOnlyMap().apply {
            putBoolean("allowDrm", true)
            putBoolean("allowAutoplay", true)
            putBoolean("enableConsoleOutput", true)
            putBoolean("allowLegacyTitleFocusExit", true)
            putInt("cookieBehavior", ContentBlocking.CookieBehavior.ACCEPT_NONE)
            // ReadableMap has no putLong; doubles round-trip pixel counts.
            putDouble("maxSnapshotPixels", (1024.0 * 1024.0))
        }
        val promise: Promise = mockk(relaxed = true)

        module.configureSecurity(opts, promise)

        assertEquals(ContentBlocking.CookieBehavior.ACCEPT_NONE, captured.captured.cookieBehavior)
        assertEquals(1024L * 1024L, captured.captured.maxSnapshotPixels)
        assertTrue(captured.captured.allowDrm)
        assertTrue(captured.captured.allowAutoplay)
        assertTrue(captured.captured.enableConsoleOutput)
        assertTrue(captured.captured.allowLegacyTitleFocusExit)
        verify { promise.resolve(null) }
    }

    @Test
    fun `configureSecurity applies conservative defaults when keys absent`() {
        mockkObject(GeckoRuntimeManager)
        val captured = slot<GeckoSecurityConfig.Options>()
        every { GeckoRuntimeManager.configureSecurity(capture(captured)) } returns true

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        module.configureSecurity(JavaOnlyMap(), promise)

        assertEquals(
            ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS,
            captured.captured.cookieBehavior,
        )
        assertEquals(4096L * 4096L, captured.captured.maxSnapshotPixels)
        assertFalse(captured.captured.allowDrm)
        assertFalse(captured.captured.allowAutoplay)
        assertFalse(captured.captured.enableConsoleOutput)
        // Forgeable-signal opt-in must default off.
        assertFalse(captured.captured.allowLegacyTitleFocusExit)
    }

    @Test
    fun `configureSecurity rejects when runtime already initialized`() {
        mockkObject(GeckoRuntimeManager)
        every { GeckoRuntimeManager.configureSecurity(any()) } returns false

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        module.configureSecurity(JavaOnlyMap(), promise)

        verify { promise.reject("GECKO_RUNTIME_ALREADY_INITIALIZED", any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    // ========== native-modules-thread dispatch ==========
    //
    // React invokes module methods on the native-modules thread, and
    // GeckoSession.isOpen — read inside getOpenSession — asserts the UI
    // thread. Every session-touching command must hop.

    @Test
    fun `loadUrl issued on the native-modules thread reaches the session on the UI thread`() {
        val session: GeckoSession = mockk(relaxed = true)
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.isPlaybackAllowed() } returns true
        every { GeckoSessionManager.getOpenSession("session-a") } returns session
        var loadThread: Thread? = null
        every { session.loadUri(any<String>()) } answers { loadThread = Thread.currentThread() }
        val module = newModule()

        val nativeModulesThread = Thread { module.loadUrl("session-a", "https://example.com") }
        nativeModulesThread.start()
        nativeModulesThread.join()
        // Nothing yet: the command hopped rather than dying in the gate.
        verify(exactly = 0) { session.loadUri(any<String>()) }

        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify(exactly = 1) { session.loadUri("https://example.com") }
        assertSame(android.os.Looper.getMainLooper().thread, loadThread)
    }

    @Test
    fun `evaluateJavaScript issued on the native-modules thread reaches the bridge on the UI thread`() {
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.isPlaybackAllowed() } returns true
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        mockkObject(GeckoRuntimeManager)
        val controller: WebExtensionController = mockk(relaxed = true)
        every { GeckoRuntimeManager.getWebExtensionController() } returns controller
        var controllerThread: Thread? = null
        every { controller.evaluateJavaScript(any(), any(), any()) } answers {
            controllerThread = Thread.currentThread()
            true
        }
        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        val nativeModulesThread = Thread { module.evaluateJavaScript("session-a", "1+1", promise) }
        nativeModulesThread.start()
        nativeModulesThread.join()
        verify(exactly = 0) { controller.evaluateJavaScript(any(), any(), any()) }

        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify(exactly = 1) { controller.evaluateJavaScript("session-a", "1+1", promise) }
        assertSame(android.os.Looper.getMainLooper().thread, controllerThread)
    }

    // ========== evaluateJavaScript — bridge connect-race retry ==========
    //
    // tryEvaluateJavaScript retries up to EVAL_BRIDGE_MAX_RETRIES (20 × 100ms)
    // for the trusted bridge port to appear, then rejects EVAL_BRIDGE_UNAVAILABLE.

    @Test
    fun `evaluateJavaScript rejects EVAL_BRIDGE_UNAVAILABLE after exhausting retries`() {
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        mockkObject(GeckoRuntimeManager)
        // No controller at all -> every attempt fails to queue.
        every { GeckoRuntimeManager.getWebExtensionController() } returns null

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        module.evaluateJavaScript("session-a", "1+1", promise)
        // Drain all 20 postDelayed retries (20 × 100ms); add a buffer so the
        // simulated looper crosses the final retry deadline.
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(EVAL_RETRY_DRAIN_MS))

        verify { promise.reject("EVAL_BRIDGE_UNAVAILABLE", any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
        // The retry loop must have polled the controller more than once.
        verify(atLeast = 2) { GeckoRuntimeManager.getWebExtensionController() }
    }

    @Test
    fun `evaluateJavaScript stops retrying once the bridge accepts the request`() {
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        mockkObject(GeckoRuntimeManager)
        val controller: WebExtensionController = mockk(relaxed = true)
        // First poll: no port yet (false). Second poll: queued (true) -> the
        // bridge now owns the promise, so the module must NOT reject.
        every { controller.evaluateJavaScript(any(), any(), any()) } returnsMany listOf(false, true)
        every { GeckoRuntimeManager.getWebExtensionController() } returns controller

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        module.evaluateJavaScript("session-a", "1+1", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(EVAL_RETRY_DRAIN_MS))

        verify(exactly = 0) { promise.reject(any<String>(), any<String>()) }
        verify(exactly = 0) { promise.reject(any<String>(), any<String>(), any<Throwable>()) }
        // Exactly two queue attempts: the failed one and the accepted one.
        verify(exactly = 2) { controller.evaluateJavaScript("session-a", "1+1", promise) }
    }

    @Test
    fun `evaluateJavaScript waiting for the bridge outlasts a restriction and reports the honest failure`() {
        // Review L1: the gate was checked once on entry, so a restriction landing
        // during the connect-race retries surfaced as EVAL_BRIDGE_UNAVAILABLE.
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        // Allowed for the first attempt, restricted by the first retry.
        every { GeckoSessionManager.isPlaybackAllowed() } returnsMany listOf(true, false)
        mockkObject(GeckoRuntimeManager)
        every { GeckoRuntimeManager.getWebExtensionController() } returns null

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)
        module.evaluateJavaScript("session-a", "1+1", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(EVAL_RETRY_DRAIN_MS))

        // Pause-preserve: restriction no longer gates eval — the connect
        // race runs its course and surfaces the honest bridge failure.
        verify(exactly = 0) { promise.reject("PLAYBACK_RESTRICTED", any<String>()) }
        verify(exactly = 1) { promise.reject("EVAL_BRIDGE_UNAVAILABLE", any<String>()) }
    }

    @Test
    fun `evaluateJavaScript on a closed session rejects at once and never rebuilds it`() {
        // production-host's Vimeo tier: stop() calls closeSession while the view stays
        // mounted, then the progress poll keeps evaluating every 1.5 s. Each
        // call used to rebuild an unopened orphan session and queue 20 retries.
        mockkObject(GeckoRuntimeManager)
        val controller: WebExtensionController = mockk(relaxed = true)
        every { GeckoRuntimeManager.getRuntime(any()) } returns mockk(relaxed = true)
        every { GeckoRuntimeManager.getWebExtensionController() } returns controller
        GeckoSessionManager.setPlaybackAllowed(true)
        val module = newModule()
        GeckoSessionManager.getOrCreateSession("vimeo-tier")
        module.closeSession("vimeo-tier")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val promise: Promise = mockk(relaxed = true)
        module.evaluateJavaScript("vimeo-tier", "player.currentTime", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        // Settled on the first UI-thread pass, before any retry could run.
        verify(exactly = 1) { promise.reject("EVAL_BRIDGE_UNAVAILABLE", any<String>()) }
        assertFalse(GeckoSessionManager.getAllSessions().containsKey("vimeo-tier"))

        Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(EVAL_RETRY_DRAIN_MS))
        verify(exactly = 0) { controller.evaluateJavaScript(any(), any(), any()) }
        verify(exactly = 1) { promise.reject(any<String>(), any<String>()) }
        assertFalse(GeckoSessionManager.getAllSessions().containsKey("vimeo-tier"))
    }

    @Test
    fun `ref methods never create a session for a closed or unknown key`() {
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns null
        val module = newModule()

        module.reload("gone")
        module.goBack("gone")
        module.goForward("gone")
        module.stop("gone")
        module.loadUrl("gone", "https://example.com")
        module.setUserAgent("gone", "CustomUA/1.0")
        val promise: Promise = mockk(relaxed = true)
        module.captureSnapshot("gone", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        // getOrCreateSession is UI-thread only; on the native-modules thread it
        // used to build an orphan session whose open() threw.
        verify(exactly = 0) { GeckoSessionManager.getOrCreateSession(any(), any()) }
        verify { promise.reject("VIEW_NOT_FOUND", any<String>()) }
    }

    // ========== @ReactMethod navigation passthroughs ==========

    @Test
    fun `exitFullscreen forwards to the session — host-driven exit path`() {
        // The imperative half of the cooperation contract: hosts wire BACK
        // and product exit input here; routing correctness is the whole pin.
        mockkObject(GeckoSessionManager)
        val session = TestHelpers.createMockGeckoSession()
        every { GeckoSessionManager.getOpenSession("s") } returns session

        newModule().exitFullscreen("s")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        verify { session.exitFullScreen() }
    }

    @Test
    fun `exitFullscreen is a no-op for an unknown session`() {
        // Contract: safe to call when not fullscreen OR not even open — the
        // host never has to guard the call itself.
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession("missing") } returns null

        newModule().exitFullscreen("missing")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        // Completing without throwing is the assertion.
    }

    @Test
    fun `reload forwards to the session`() {
        mockkObject(GeckoSessionManager)
        val session = TestHelpers.createMockGeckoSession()
        every { GeckoSessionManager.getOpenSession("s") } returns session

        newModule().reload("s")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { session.reload() }
    }

    @Test
    fun `goBack forwards to the session`() {
        mockkObject(GeckoSessionManager)
        val session = TestHelpers.createMockGeckoSession()
        every { GeckoSessionManager.getOpenSession("s") } returns session

        newModule().goBack("s")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { session.goBack() }
    }

    @Test
    fun `goForward forwards to the session`() {
        mockkObject(GeckoSessionManager)
        val session = TestHelpers.createMockGeckoSession()
        every { GeckoSessionManager.getOpenSession("s") } returns session

        newModule().goForward("s")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { session.goForward() }
    }

    @Test
    fun `stop forwards to the session`() {
        mockkObject(GeckoSessionManager)
        val session = TestHelpers.createMockGeckoSession()
        every { GeckoSessionManager.getOpenSession("s") } returns session

        newModule().stop("s")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { session.stop() }
    }

    @Test
    fun `loadUrl loads a safe http url`() {
        mockkObject(GeckoSessionManager)
        val session = TestHelpers.createMockGeckoSession()
        every { GeckoSessionManager.getOpenSession("s") } returns session

        newModule().loadUrl("s", "https://example.com")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { session.loadUri("https://example.com") }
    }

    @Test
    fun `loadUrl rejects a javascript url without touching the session`() {
        mockkObject(GeckoSessionManager)
        val session = TestHelpers.createMockGeckoSession()
        every { GeckoSessionManager.getOpenSession(any()) } returns session

        newModule().loadUrl("s", "javascript:alert(document.cookie)")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify(exactly = 0) { session.loadUri(any<String>()) }
        // A disallowed scheme must not even resolve a session.
        verify(exactly = 0) { GeckoSessionManager.getOpenSession(any()) }
    }

    @Test
    fun `setUserAgent with empty string resets to mobile mode`() {
        mockkObject(GeckoSessionManager)
        val session = TestHelpers.createMockGeckoSession()
        val settings = mockk<org.mozilla.geckoview.GeckoSessionSettings>(relaxed = true)
        every { session.settings } returns settings
        every { GeckoSessionManager.getOpenSession("s") } returns session

        newModule().setUserAgent("s", "")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { settings.userAgentMode = org.mozilla.geckoview.GeckoSessionSettings.USER_AGENT_MODE_MOBILE }
        verify { settings.userAgentOverride = null }
    }

    @Test
    fun `setUserAgent with a value switches to desktop override`() {
        mockkObject(GeckoSessionManager)
        val session = TestHelpers.createMockGeckoSession()
        val settings = mockk<org.mozilla.geckoview.GeckoSessionSettings>(relaxed = true)
        every { session.settings } returns settings
        every { GeckoSessionManager.getOpenSession("s") } returns session

        newModule().setUserAgent("s", "CustomUA/1.0")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { settings.userAgentMode = org.mozilla.geckoview.GeckoSessionSettings.USER_AGENT_MODE_DESKTOP }
        verify { settings.userAgentOverride = "CustomUA/1.0" }
    }

    // ========== resolvePermission ==========

    @Test
    fun `resolvePermission allow completes with VALUE_ALLOW`() {
        val module = newModule()
        val result: GeckoResult<Int> = mockk(relaxed = true)
        module.storePendingPermission("perm-1", result, pooledSession("s-perm-allow"))

        module.resolvePermission("perm-1", allow = true)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify {
            result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
        }
    }

    @Test
    fun `resolvePermission deny completes with VALUE_DENY`() {
        val module = newModule()
        val result: GeckoResult<Int> = mockk(relaxed = true)
        module.storePendingPermission("perm-1", result, pooledSession("s-perm-deny"))

        module.resolvePermission("perm-1", allow = false)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify {
            result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
        }
    }

    @Test
    fun `resolvePermission for an unknown id is a no-op`() {
        val module = newModule()
        val result: GeckoResult<Int> = mockk(relaxed = true)
        module.storePendingPermission("perm-1", result, pooledSession("s-perm-ghost"))

        module.resolvePermission("ghost", allow = true)

        verify(exactly = 0) { result.complete(any()) }
    }

    // ========== clearCaches ==========

    @Test
    fun `clearCaches resolves after eviction completes with ALL_CACHES flags`() {
        mockkObject(GeckoRuntimeManager)
        val runtime = mockk<org.mozilla.geckoview.GeckoRuntime>(relaxed = true)
        val sc = mockk<org.mozilla.geckoview.StorageController>()
        val result = mockk<org.mozilla.geckoview.GeckoResult<Void>>()
        every { GeckoRuntimeManager.getRuntime() } returns runtime
        every { runtime.storageController } returns sc
        every { sc.clearData(org.mozilla.geckoview.StorageController.ClearFlags.ALL_CACHES) } returns result
        every { result.accept(any(), any()) } answers {
            firstArg<org.mozilla.geckoview.GeckoResult.Consumer<Void?>>().accept(null)
            result
        }

        val promise: Promise = mockk(relaxed = true)
        newModule().clearCaches(promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { sc.clearData(org.mozilla.geckoview.StorageController.ClearFlags.ALL_CACHES) }
        verify { promise.resolve(null) }
        verify(exactly = 0) { promise.reject(any(), any<String>()) }
    }

    @Test
    fun `clearCaches rejects CACHE_CLEAR_FAILED when eviction errors`() {
        mockkObject(GeckoRuntimeManager)
        val runtime = mockk<org.mozilla.geckoview.GeckoRuntime>(relaxed = true)
        val sc = mockk<org.mozilla.geckoview.StorageController>()
        val result = mockk<org.mozilla.geckoview.GeckoResult<Void>>()
        every { GeckoRuntimeManager.getRuntime() } returns runtime
        every { runtime.storageController } returns sc
        every { sc.clearData(any()) } returns result
        every { result.accept(any(), any()) } answers {
            secondArg<org.mozilla.geckoview.GeckoResult.Consumer<Throwable>>().accept(RuntimeException("disk gone"))
            result
        }

        val promise: Promise = mockk(relaxed = true)
        newModule().clearCaches(promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("CACHE_CLEAR_FAILED", any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `clearCaches rejects GECKO_RUNTIME when the runtime is not initialized`() {
        mockkObject(GeckoRuntimeManager)
        every { GeckoRuntimeManager.getRuntime() } returns null

        val promise: Promise = mockk(relaxed = true)
        newModule().clearCaches(promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("GECKO_RUNTIME", any<String>()) }
    }

    // ========== setEnhancedTrackingProtectionLevel / setCookieBannerMode ==========

    @Test
    fun `setEnhancedTrackingProtectionLevel resolves on a valid level`() {
        mockkObject(GeckoRuntimeManager)
        every { GeckoRuntimeManager.getRuntime() } returns mockk(relaxed = true)

        val promise: Promise = mockk(relaxed = true)
        newModule().setEnhancedTrackingProtectionLevel(2, promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.resolve(null) }
    }

    @Test
    fun `setEnhancedTrackingProtectionLevel rejects when runtime is uninitialized`() {
        mockkObject(GeckoRuntimeManager)
        every { GeckoRuntimeManager.getRuntime() } returns null

        val promise: Promise = mockk(relaxed = true)
        newModule().setEnhancedTrackingProtectionLevel(2, promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("GECKO_RUNTIME", any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `setEnhancedTrackingProtectionLevel rejects an out-of-range level as INVALID_ETP_LEVEL`() {
        mockkObject(GeckoRuntimeManager)
        every { GeckoRuntimeManager.getRuntime() } returns mockk(relaxed = true)

        val promise: Promise = mockk(relaxed = true)
        newModule().setEnhancedTrackingProtectionLevel(99, promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("INVALID_ETP_LEVEL", any<String>()) }
    }

    @Test
    fun `setEnhancedTrackingProtectionLevel rejects ETP_SET_FAILED when the underlying call throws`() {
        mockkObject(GeckoRuntimeManager)
        val runtime = mockk<org.mozilla.geckoview.GeckoRuntime>(relaxed = true)
        val rtSettings = mockk<org.mozilla.geckoview.GeckoRuntimeSettings>(relaxed = true)
        val cb = mockk<org.mozilla.geckoview.ContentBlocking.Settings>(relaxed = true)
        every { runtime.settings } returns rtSettings
        every { rtSettings.contentBlocking } returns cb
        // A non-IllegalArgumentException must fall through to the generic catch.
        every { cb.setEnhancedTrackingProtectionLevel(any()) } throws RuntimeException("native boom")
        every { GeckoRuntimeManager.getRuntime() } returns runtime

        val promise: Promise = mockk(relaxed = true)
        newModule().setEnhancedTrackingProtectionLevel(2, promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("ETP_SET_FAILED", any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `setCookieBannerMode rejects COOKIE_BANNER_SET_FAILED when the underlying call throws`() {
        mockkObject(GeckoRuntimeManager)
        val runtime = mockk<org.mozilla.geckoview.GeckoRuntime>(relaxed = true)
        val rtSettings = mockk<org.mozilla.geckoview.GeckoRuntimeSettings>(relaxed = true)
        val cb = mockk<org.mozilla.geckoview.ContentBlocking.Settings>(relaxed = true)
        every { runtime.settings } returns rtSettings
        every { rtSettings.contentBlocking } returns cb
        // GeckoView 159 removed cookie banner actions. The bridge must reject.
        every { GeckoRuntimeManager.getRuntime() } returns runtime

        val promise: Promise = mockk(relaxed = true)
        newModule().setCookieBannerMode(1, promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("COOKIE_BANNER_SET_FAILED", any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `setCookieBannerMode resolves on disabled mode`() {
        mockkObject(GeckoRuntimeManager)
        every { GeckoRuntimeManager.getRuntime() } returns mockk(relaxed = true)

        val promise: Promise = mockk(relaxed = true)
        newModule().setCookieBannerMode(0, promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.resolve(null) }
    }

    @Test
    fun `setCookieBannerMode rejects when runtime is uninitialized`() {
        mockkObject(GeckoRuntimeManager)
        every { GeckoRuntimeManager.getRuntime() } returns null

        val promise: Promise = mockk(relaxed = true)
        newModule().setCookieBannerMode(1, promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("GECKO_RUNTIME", any<String>()) }
    }

    @Test
    fun `setCookieBannerMode rejects an out-of-range mode as INVALID_COOKIE_BANNER_MODE`() {
        mockkObject(GeckoRuntimeManager)
        every { GeckoRuntimeManager.getRuntime() } returns mockk(relaxed = true)

        val promise: Promise = mockk(relaxed = true)
        newModule().setCookieBannerMode(42, promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("INVALID_COOKIE_BANNER_MODE", any<String>()) }
    }

    // ========== sendWebExtensionMessage ==========

    @Test
    fun `sendWebExtensionMessage resolves when the port accepts the message`() {
        mockkObject(GeckoRuntimeManager)
        val controller: WebExtensionController = mockk(relaxed = true)
        every { controller.sendMessage("s", "ext@x", "{}") } returns true
        every { GeckoRuntimeManager.getWebExtensionController() } returns controller

        val promise: Promise = mockk(relaxed = true)
        newModule().sendWebExtensionMessage("s", "ext@x", "{}", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.resolve(null) }
    }

    @Test
    fun `sendWebExtensionMessage rejects when no port is connected`() {
        mockkObject(GeckoRuntimeManager)
        every { GeckoRuntimeManager.getWebExtensionController() } returns null

        val promise: Promise = mockk(relaxed = true)
        newModule().sendWebExtensionMessage("s", "ext@x", "{}", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("WEB_EXTENSION_PORT_UNAVAILABLE", any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `sendWebExtensionMessage rejects non-object payloads with their own error`() {
        // Error-attribution pin: a malformed payload is a host bug, not a
        // connectivity problem — it must not surface as
        // WEB_EXTENSION_PORT_UNAVAILABLE, which would send the host hunting
        // for a phantom port issue. And it must short-circuit before the
        // port lookup: no transport work happens for a payload that cannot
        // cross it.
        mockkObject(GeckoRuntimeManager)
        val controller: WebExtensionController = mockk(relaxed = true)
        every { GeckoRuntimeManager.getWebExtensionController() } returns controller

        for (bad in listOf("hello", "[1,2]", "42", "")) {
            val promise: Promise = mockk(relaxed = true)
            newModule().sendWebExtensionMessage("s", "ext@x", bad, promise)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            verify { promise.reject("INVALID_WEB_EXTENSION_MESSAGE", any<String>()) }
            verify(exactly = 0) { promise.resolve(any()) }
        }
        verify(exactly = 0) { controller.sendMessage(any(), any(), any()) }
    }

    @Test
    fun `sendWebExtensionMessage passes valid object payloads through to the controller`() {
        mockkObject(GeckoRuntimeManager)
        val controller: WebExtensionController = mockk(relaxed = true)
        val payload = """{"type":"configUpdate","config":{"boundaryScrollBehavior":"exit"}}"""
        every { controller.sendMessage("s", "spatial-navigation@geckoview.dev", payload) } returns true
        every { GeckoRuntimeManager.getWebExtensionController() } returns controller

        val promise: Promise = mockk(relaxed = true)
        newModule().sendWebExtensionMessage("s", "spatial-navigation@geckoview.dev", payload, promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { controller.sendMessage("s", "spatial-navigation@geckoview.dev", payload) }
        verify { promise.resolve(null) }
    }

    // ========== installWebExtension ==========

    @Test
    fun `installWebExtension resolves on a successful install`() {
        mockkObject(GeckoRuntimeManager)
        val controller: WebExtensionController = mockk(relaxed = true)
        every { GeckoRuntimeManager.getRuntime(any()) } returns mockk(relaxed = true)
        every { GeckoRuntimeManager.getWebExtensionController() } returns controller
        every { controller.installExtension(any(), any()) } answers {
            secondArg<(Boolean, Throwable?) -> Unit>().invoke(true, null)
        }

        val promise: Promise = mockk(relaxed = true)
        newModule().installWebExtension("spatial_navigation", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.resolve(null) }
    }

    @Test
    fun `installWebExtension maps IllegalArgumentException to INVALID_ASSET_PATH`() {
        mockkObject(GeckoRuntimeManager)
        val controller: WebExtensionController = mockk(relaxed = true)
        every { GeckoRuntimeManager.getRuntime(any()) } returns mockk(relaxed = true)
        every { GeckoRuntimeManager.getWebExtensionController() } returns controller
        every { controller.installExtension(any(), any()) } answers {
            secondArg<(Boolean, Throwable?) -> Unit>().invoke(false, IllegalArgumentException("bad path"))
        }

        val promise: Promise = mockk(relaxed = true)
        newModule().installWebExtension("../evil", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("INVALID_ASSET_PATH", any<String>()) }
    }

    @Test
    fun `installWebExtension maps a generic failure to WEB_EXTENSION_INSTALL`() {
        mockkObject(GeckoRuntimeManager)
        val controller: WebExtensionController = mockk(relaxed = true)
        every { GeckoRuntimeManager.getRuntime(any()) } returns mockk(relaxed = true)
        every { GeckoRuntimeManager.getWebExtensionController() } returns controller
        every { controller.installExtension(any(), any()) } answers {
            secondArg<(Boolean, Throwable?) -> Unit>().invoke(false, RuntimeException("boom"))
        }

        val promise: Promise = mockk(relaxed = true)
        newModule().installWebExtension("spatial_navigation", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("WEB_EXTENSION_INSTALL", any<String>()) }
    }

    @Test
    fun `installWebExtension rejects WEB_EXTENSION_INSTALL when runtime init throws`() {
        mockkObject(GeckoRuntimeManager)
        // getRuntime blowing up must be caught by the outer try/catch (L220-221)
        // and surfaced as a rejection rather than an uncaught exception.
        every { GeckoRuntimeManager.getRuntime(any()) } throws RuntimeException("runtime boom")

        val promise: Promise = mockk(relaxed = true)
        newModule().installWebExtension("spatial_navigation", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject(eq("WEB_EXTENSION_INSTALL"), any<Throwable>()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `installWebExtension rejects when the controller is unavailable`() {
        mockkObject(GeckoRuntimeManager)
        every { GeckoRuntimeManager.getRuntime(any()) } returns mockk(relaxed = true)
        every { GeckoRuntimeManager.getWebExtensionController() } returns null

        val promise: Promise = mockk(relaxed = true)
        newModule().installWebExtension("spatial_navigation", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("GECKO_RUNTIME", any<String>()) }
    }

    @Test
    fun `installWebExtension creates the runtime on the main thread`() {
        // Called before any GeckoView mounts, getRuntime has to create the
        // runtime, and GeckoRuntime.create asserts the UI thread.
        mockkObject(GeckoRuntimeManager)
        var runtimeThread: Thread? = null
        every { GeckoRuntimeManager.getRuntime(any()) } answers {
            runtimeThread = Thread.currentThread()
            mockk<org.mozilla.geckoview.GeckoRuntime>(relaxed = true)
        }
        every { GeckoRuntimeManager.getWebExtensionController() } returns null
        val module = newModule()
        val promise: Promise = mockk(relaxed = true)

        val nativeModulesThread = Thread { module.installWebExtension("spatial_navigation", promise) }
        nativeModulesThread.start()
        nativeModulesThread.join()
        verify(exactly = 0) { GeckoRuntimeManager.getRuntime(any()) }

        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertSame(android.os.Looper.getMainLooper().thread, runtimeThread)
    }

    // ========== shutdown / closeSession ==========

    @Test
    fun `shutdown runs the runtime teardown on the main thread`() {
        // GeckoRuntimeManager.shutdown closes sessions, and GeckoSession.close
        // asserts the UI thread; React calls shutdown on the native-modules thread.
        mockkObject(GeckoRuntimeManager)
        var shutdownThread: Thread? = null
        every { GeckoRuntimeManager.shutdown() } answers { shutdownThread = Thread.currentThread() }
        val module = newModule()

        val nativeModulesThread = Thread { module.shutdown() }
        nativeModulesThread.start()
        nativeModulesThread.join()
        verify(exactly = 0) { GeckoRuntimeManager.shutdown() }

        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        verify(exactly = 1) { GeckoRuntimeManager.shutdown() }
        assertSame(android.os.Looper.getMainLooper().thread, shutdownThread)
    }

    @Test
    fun `closeSession releases the session and cleans up its snapshots`() {
        // The real releaseSession runs: it reports the close back to the module.
        mockkObject(GeckoSessionManager)

        val module = newModule()
        val tmp = java.io.File.createTempFile("snap-close", ".png").also { it.deleteOnExit() }
        module.seedSnapshotForTest("s", tmp)

        module.closeSession("s")
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { GeckoSessionManager.releaseSession("s") }
        assertTrue(module.snapshotsForSessionForTest("s").isEmpty())
        assertFalse("snapshot file must be deleted on close", tmp.exists())
    }

    // ========== bulk session close (Codex final review F2) ==========
    //
    // Shutdown and the UX restriction close sessions through
    // GeckoSessionManager.closeAllSessions, not closeSession, and skipped its
    // snapshot cleanup: a save in flight wrote and resolved a screenshot for a
    // closed session, and saved snapshots stayed on disk.

    private class InFlightCapture(
        val module: GeckoViewModule,
        val dir: java.io.File,
        val saved: java.io.File,
        val save: Runnable,
        val bitmap: android.graphics.Bitmap,
        val promise: Promise,
    )

    /** A saved snapshot, and a capture whose save waits, for a real pooled "session-a". */
    private fun captureInFlight(): InFlightCapture {
        mockkObject(GeckoRuntimeManager)
        every { GeckoRuntimeManager.getRuntime(any()) } returns mockk(relaxed = true)
        every { GeckoRuntimeManager.getWebExtensionController() } returns null
        GeckoSessionManager.setPlaybackAllowed(true)
        val (module, dir) = newModuleWithRealFilesDir()
        val queued = mutableListOf<Runnable>()
        module.snapshotExecutor = java.util.concurrent.Executor { queued += it }
        val session = GeckoSessionManager.getOrCreateSession("session-a")
        val bitmap = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
        val view: GeckoView = mockk(relaxed = true)
        every { view.width } returns 16
        every { view.height } returns 16
        every { view.capturePixels() } returns GeckoResult.fromValue(bitmap)
        GeckoSessionManager.registerView(session, view)
        val saved = java.io.File.createTempFile("snapshot-saved", ".png").also { it.deleteOnExit() }
        module.seedSnapshotForTest("session-a", saved)
        val promise: Promise = mockk(relaxed = true)

        module.captureSnapshot("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        return InFlightCapture(module, dir, saved, queued.single(), bitmap, promise)
    }

    private fun assertSnapshotsDropped(capture: InFlightCapture, code: String) {
        capture.save.run()

        verify { capture.promise.reject(eq(code), any<String>()) }
        verify(exactly = 0) { capture.promise.resolve(any()) }
        assertTrue(capture.bitmap.isRecycled)
        assertTrue(capture.module.snapshotsForSessionForTest("session-a").isEmpty())
        assertFalse("a saved snapshot must not outlive its session", capture.saved.exists())
        val left = java.io.File(capture.dir, "geckoview_snapshots").listFiles().orEmpty()
        assertTrue("no screenshot may outlive its session", left.isEmpty())
        capture.dir.deleteRecursively()
    }

    @Test
    fun `shutdown cancels snapshot saves in flight and deletes saved snapshots`() {
        val capture = captureInFlight()

        capture.module.shutdown()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(GeckoSessionManager.getAllSessions().isEmpty())
        assertSnapshotsDropped(capture, "VIEW_NOT_FOUND")
    }

    @Test
    fun `a UX restriction leaves snapshot saves in flight and sessions unaffected`() {
        val capture = captureInFlight()

        GeckoSessionManager.setPlaybackAllowed(false)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        // Pause-preserve: restriction pauses media playback only. Sessions
        // survive and snapshot capture — host control, not playback — is
        // neither cancelled nor rejected.
        assertTrue(GeckoSessionManager.getAllSessions().isNotEmpty())
        verify(exactly = 0) { capture.promise.reject(eq(GeckoSessionManager.PLAYBACK_RESTRICTED), any<String>()) }
    }

    @Test
    fun `dropping the view of a session the JS wrapper keyed cancels its saves and deletes its snapshots`() {
        // That session closes with its view, like any other close.
        val capture = captureInFlight()
        val view: GeckoView = mockk(relaxed = true)
        val session = requireNotNull(GeckoSessionManager.getOpenSession("session-a"))
        every { view.session } returns session
        // captureInFlight registered its own view for the session; re-register
        // the dropped view as the owner — production reality is that the view
        // displaying a session is the one last registered for it, and only the
        // owner performs teardown (round-5 ownership guard).
        GeckoSessionManager.registerView(session, view)
        val manager = GeckoViewManagerImpl()
        manager.setCloseSessionOnDrop(view, true)

        manager.onDropViewInstance(view)

        assertFalse(GeckoSessionManager.getAllSessions().containsKey("session-a"))
        assertSnapshotsDropped(capture, "VIEW_NOT_FOUND")
    }

    @Test
    fun `a save finishing across a restriction transition completes normally`() {
        // Pause-preserve: the restriction never closes sessions, so the save
        // neither rejects nor deletes — the regression pin for the pre-v0.4
        // gate-check inside the save path.
        val dir = java.io.File(
            System.getProperty("java.io.tmpdir"),
            "geckoview-test-${java.util.UUID.randomUUID()}",
        ).also { it.mkdirs() }
        val ctx: ReactApplicationContext = mockk(relaxed = true)
        every { ctx.applicationContext } returns ctx
        val module = GeckoViewModule(ctx).apply { snapshotExecutor = inlineExecutor }
        // The save reads noBackupFilesDir after its first check and before it
        // registers the file: close the gate at that point.
        every { ctx.noBackupFilesDir } answers {
            GeckoSessionManager.setPlaybackAllowed(false)
            dir
        }
        val (bitmap, _) = stubCapture()
        val promise: Promise = mockk(relaxed = true)

        module.captureSnapshot("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify(exactly = 0) { promise.reject(eq(GeckoSessionManager.PLAYBACK_RESTRICTED), any<String>()) }
        verify(exactly = 1) { promise.resolve(any()) }
        assertTrue(module.snapshotsForSessionForTest("session-a").isNotEmpty())
        dir.deleteRecursively()
    }

    // ========== media transport restriction gate — execution-time check ==========

    private fun stubTransportSession(): MediaDelegate {
        val delegate: MediaDelegate = mockk(relaxed = true)
        every { delegate.activeMediaSession() } returns mockk(relaxed = true)
        every { delegate.executeTransportControl(any()) } returns true
        val session: GeckoSession = mockk(relaxed = true)
        every { session.mediaSessionDelegate } returns delegate
        every { GeckoSessionManager.getOpenSession("session-a") } returns session
        return delegate
    }

    @Test
    fun `transport received while allowed is rejected when driving starts before execution`() {
        // Review-round-1 race regression: the gate must be checked at execution
        // time on the UI thread, not at receipt — a receipt-time check lets the
        // command execute unrestricted when driving starts in between, and the
        // host is told it succeeded.
        mockkObject(GeckoSessionManager)
        var gateOpen = true
        every { GeckoSessionManager.isPlaybackAllowed() } answers { gateOpen }
        val delegate = stubTransportSession()

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)
        module.mediaPlay("session-a", promise)
        // Driving starts while the command is in flight to the UI thread.
        gateOpen = false
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify(exactly = 1) {
            promise.reject(eq(GeckoSessionManager.PLAYBACK_RESTRICTED), any<String>())
        }
        verify(exactly = 0) { delegate.executeTransportControl(any()) }
    }

    @Test
    fun `transport received while allowed executes when the gate stays open`() {
        // Positive control for the race regression: an unrestricted command
        // must still execute and resolve — the execution-time check can't
        // reject everything.
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.isPlaybackAllowed() } returns true
        val delegate = stubTransportSession()

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)
        module.mediaPlay("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify(exactly = 1) { delegate.executeTransportControl(any()) }
        verify(exactly = 1) { promise.resolve(any()) }
        verify(exactly = 0) { promise.reject(eq(GeckoSessionManager.PLAYBACK_RESTRICTED), any<String>()) }
    }

    // ========== sendEvent / sendViewEvent ==========

    @Test
    fun `sendEvent emits through the device event emitter`() {
        val ctx: ReactApplicationContext = mockk(relaxed = true)
        every { ctx.applicationContext } returns ctx
        val emitter =
            mockk<com.facebook.react.modules.core.DeviceEventManagerModule.RCTDeviceEventEmitter>(relaxed = true)
        every {
            ctx.getJSModule(com.facebook.react.modules.core.DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
        } returns emitter

        val module = GeckoViewModule(ctx)
        val params = JavaOnlyMap()
        module.sendEvent("onSomething", params)

        verify { emitter.emit("onSomething", params) }
    }

    @Test
    fun `sendViewEvent rewrites on-prefixed names to top and dispatches`() {
        mockkStatic(UIManagerHelper::class)
        val dispatcher = mockk<com.facebook.react.uimanager.events.EventDispatcher>(relaxed = true)
        every { UIManagerHelper.getEventDispatcher(any()) } returns dispatcher

        val module = newModule()
        module.sendViewEvent(42, "onGeckoPageStart", JavaOnlyMap())

        verify {
            dispatcher.dispatchEvent(withArg {
                assertEquals("topGeckoPageStart", it.eventName)
            })
        }
    }

    @Test
    fun `view events are never coalesced`() {
        // Codex round 2 on the teardown fixes: a view that binds a playing pooled
        // session gets activated then play, and coalescing would drop the first.
        mockkStatic(UIManagerHelper::class)
        val dispatcher = mockk<com.facebook.react.uimanager.events.EventDispatcher>(relaxed = true)
        every { UIManagerHelper.getEventDispatcher(any()) } returns dispatcher

        newModule().sendViewEvent(42, "onMediaSessionAction", JavaOnlyMap())

        verify { dispatcher.dispatchEvent(withArg { assertFalse(it.canCoalesce()) }) }
    }

    @Test
    fun `sendViewEvent drops the event when no dispatcher is available`() {
        mockkStatic(UIManagerHelper::class)
        every { UIManagerHelper.getEventDispatcher(any()) } returns null

        val module = newModule()
        // No dispatcher -> early return, no crash.
        module.sendViewEvent(7, "onGeckoPageStop", JavaOnlyMap())
    }

    @Test
    fun `sendViewEvent passes a non-on-prefixed name through unchanged`() {
        mockkStatic(UIManagerHelper::class)
        val dispatcher = mockk<com.facebook.react.uimanager.events.EventDispatcher>(relaxed = true)
        every { UIManagerHelper.getEventDispatcher(any()) } returns dispatcher

        val module = newModule()
        module.sendViewEvent(9, "customEvent", JavaOnlyMap())

        verify {
            dispatcher.dispatchEvent(withArg {
                assertEquals("customEvent", it.eventName)
            })
        }
    }

    // ========== captureSnapshot — post-capture size guard ==========

    @Test
    fun `captureSnapshot rejects when the captured bitmap exceeds the pixel cap`() {
        // View dimensions pass the pre-check, but the returned bitmap is larger
        // than maxSnapshotPixels -> SNAPSHOT_TOO_LARGE on the post-capture path.
        GeckoSecurityConfig.set(GeckoSecurityConfig.Options(maxSnapshotPixels = 16L))

        val view: GeckoView = mockk(relaxed = true)
        every { view.width } returns 2
        every { view.height } returns 2 // 4 px <= 16 cap, passes pre-check
        val bitmap = android.graphics.Bitmap.createBitmap(
            8, 8, android.graphics.Bitmap.Config.ARGB_8888
        ) // 64 px > 16 cap
        every { view.capturePixels() } returns GeckoResult.fromValue(bitmap)

        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession(any()) } returns mockk(relaxed = true)
        every { GeckoSessionManager.getView(any()) } returns view

        val module = newModule()
        val promise: Promise = mockk(relaxed = true)
        module.captureSnapshot("s", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject(eq("SNAPSHOT_TOO_LARGE"), any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
        assertTrue("bitmap must still be recycled on the reject path", bitmap.isRecycled)
    }

    // ========== host-supplied artwork — module taxonomy (A2) ==========

    private fun stubArtworkSession(active: Boolean): MediaDelegate {
        val delegate: MediaDelegate = mockk(relaxed = true)
        every { delegate.activeMediaSession() } returns
            (if (active) mockk(relaxed = true) else null)
        every { delegate.setMediaArtwork(any(), any()) } returns true
        // The unguarded staleness revalidation defaults to current — the
        // dedicated pins below override it for the expiry cases, and every
        // other test exercises the unchanged-track happy path.
        every { delegate.isArtworkBindingCurrent(any()) } returns true
        val session: GeckoSession = mockk(relaxed = true)
        every { session.mediaSessionDelegate } returns delegate
        every { GeckoSessionManager.getOpenSession("session-a") } returns session
        return delegate
    }

    private fun artworkModule(): GeckoViewModule {
        val ctx: ReactApplicationContext = mockk(relaxed = true)
        every { ctx.applicationContext } returns ctx
        return GeckoViewModule(ctx).apply { artworkExecutor = inlineExecutor }
    }

    @Test
    fun `setMediaArtwork rejects SESSION_NOT_FOUND for an unknown key`() {
        mockkObject(GeckoSessionManager)
        every { GeckoSessionManager.getOpenSession("session-a") } returns null
        val module = artworkModule()
        val promise: Promise = mockk(relaxed = true)

        module.setMediaArtwork("session-a", JavaOnlyMap.of("uri", "file:///x.png"), promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("SESSION_NOT_FOUND", any<String>()) }
    }

    @Test
    fun `setMediaArtwork rejects ARTWORK_INVALID_INPUT without a uri`() {
        mockkObject(GeckoSessionManager)
        stubArtworkSession(active = true)
        val module = artworkModule()
        val promise: Promise = mockk(relaxed = true)

        module.setMediaArtwork("session-a", JavaOnlyMap(), promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("ARTWORK_INVALID_INPUT", any<String>()) }
    }

    @Test
    fun `unguarded setMediaArtwork rejects MEDIA_INACTIVE when nothing is active`() {
        // Unguarded means "whatever is playing now"; with nothing playing
        // there is no now — the host's sequencing bug is reported, never
        // silently parked (design: no-artwork must always be reachable and
        // honest).
        mockkObject(GeckoSessionManager)
        stubArtworkSession(active = false)
        val module = artworkModule()
        val promise: Promise = mockk(relaxed = true)

        module.setMediaArtwork("session-a", JavaOnlyMap.of("uri", "file:///x.png"), promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("MEDIA_INACTIVE", any<String>()) }
    }

    @Test
    fun `guarded setMediaArtwork is not rejected for inactivity - the pre-supply flow`() {
        // The catalog host supplies before the element even activates: the
        // guard carries the binding, so inactivity is normal pending state.
        mockkObject(GeckoSessionManager)
        TestHelpers.mockArguments()
        val delegate = stubArtworkSession(active = false)
        val module = artworkModule()
        val promise: Promise = mockk(relaxed = true)
        val artFile = java.io.File.createTempFile("art", ".png").apply {
            writeBytes(java.util.Base64.getMimeDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="))
            deleteOnExit()
        }
        val guard = JavaOnlyMap.of("title", "T")
        val source = JavaOnlyMap.of("uri", "file://" + artFile.absolutePath, "guard", guard)

        module.setMediaArtwork("session-a", source, promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify(exactly = 0) { promise.reject(eq("MEDIA_INACTIVE"), any<String>()) }
        verify { delegate.setMediaArtwork(any(), any()) }
        verify { promise.resolve(any()) }
    }

    @Test
    fun `an all-empty guard is unguarded - MEDIA_INACTIVE applies`() {
        // Normalization pin: guard {} constrains nothing, so it must share
        // unguarded semantics exactly — including the active-media
        // requirement — rather than slipping past it on a technicality.
        mockkObject(GeckoSessionManager)
        stubArtworkSession(active = false)
        val module = artworkModule()
        val promise: Promise = mockk(relaxed = true)

        module.setMediaArtwork(
            "session-a",
            JavaOnlyMap.of("uri", "file:///x.png", "guard", JavaOnlyMap()),
            promise
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("MEDIA_INACTIVE", any<String>()) }
    }

    @Test
    fun `setMediaArtwork resolution failure rejects with the resolver code`() {
        // A file that does not exist fails honestly at resolution — the pin
        // rides the real resolver end to end rather than a mocked seam.
        mockkObject(GeckoSessionManager)
        stubArtworkSession(active = true)
        val module = artworkModule()
        val promise: Promise = mockk(relaxed = true)

        module.setMediaArtwork(
            "session-a",
            JavaOnlyMap.of("uri", "file:///definitely/not/here-${java.util.UUID.randomUUID()}.png"),
            promise
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject("ARTWORK_READ_FAILED", any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `unguarded supply expired mid-resolution rejects ARTWORK_STALE`() {
        // Scan round 1 regression pin: the track context moved while the
        // bytes were loading — applying now would install the old track's
        // image on the new one, the one hole in invariant A. The supply
        // must expire with a typed rejection instead.
        mockkObject(GeckoSessionManager)
        TestHelpers.mockArguments()
        val delegate = stubArtworkSession(active = true)
        every { delegate.isArtworkBindingCurrent(any()) } returns false
        val module = artworkModule()
        val promise: Promise = mockk(relaxed = true)
        val artFile = java.io.File.createTempFile("art", ".png").apply {
            writeBytes(java.util.Base64.getMimeDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="))
            deleteOnExit()
        }

        module.setMediaArtwork(
            "session-a", JavaOnlyMap.of("uri", "file://" + artFile.absolutePath), promise
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { promise.reject(eq("ARTWORK_STALE"), any<String>()) }
        verify(exactly = 0) { delegate.setMediaArtwork(any(), any()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }

    @Test
    fun `guarded supply skips staleness capture - the guard is the binding`() {
        // A guarded supply is correct at arbitrary delay by construction:
        // the guard re-evaluates fresh at apply time. It must not capture or
        // consult any binding — pinned here because the pre-supply flow
        // depends on surviving activation boundaries a binding would forbid.
        mockkObject(GeckoSessionManager)
        TestHelpers.mockArguments()
        val delegate = stubArtworkSession(active = true)
        val module = artworkModule()
        val promise: Promise = mockk(relaxed = true)
        val artFile = java.io.File.createTempFile("art", ".png").apply {
            writeBytes(java.util.Base64.getMimeDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="))
            deleteOnExit()
        }
        val guard = JavaOnlyMap.of("title", "T")
        val source = JavaOnlyMap.of("uri", "file://" + artFile.absolutePath, "guard", guard)

        module.setMediaArtwork("session-a", source, promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify(exactly = 0) { delegate.isArtworkBindingCurrent(any()) }
        verify { delegate.setMediaArtwork(any(), any()) }
        verify { promise.resolve(any()) }
    }

    @Test
    fun `setMediaArtwork resolves applied state for valid input against active media`() {
        mockkObject(GeckoSessionManager)
        TestHelpers.mockArguments()
        stubArtworkSession(active = true)
        val module = artworkModule()
        val promise: Promise = mockk(relaxed = true)
        val artFile = java.io.File.createTempFile("art", ".png").apply {
            writeBytes(java.util.Base64.getMimeDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="))
            deleteOnExit()
        }

        module.setMediaArtwork(
            "session-a", JavaOnlyMap.of("uri", "file://" + artFile.absolutePath), promise
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val resolved = slot<Any>()
        verify { promise.resolve(capture(resolved)) }
        assertTrue(resolved.captured is com.facebook.react.bridge.ReadableMap)
    }

    @Test
    fun `clearMediaArtwork invokes the delegate clearer`() {
        mockkObject(GeckoSessionManager)
        val delegate = stubArtworkSession(active = true)
        val module = artworkModule()
        val promise: Promise = mockk(relaxed = true)

        module.clearMediaArtwork("session-a", promise)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        verify { delegate.clearMediaArtwork() }
        verify { promise.resolve(any()) }
    }
}
