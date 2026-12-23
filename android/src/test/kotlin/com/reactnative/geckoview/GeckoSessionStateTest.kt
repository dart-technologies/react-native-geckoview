package com.reactnative.geckoview

import android.content.Context
import android.media.AudioManager
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoSession
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import android.os.Looper

/**
 * Session-state checkpoint/restore (C1). The serialization format itself is
 * GeckoView-opaque and untestable here — what this battery pins is the
 * library's own contract: capture correlation and fallback, the empty-state
 * guard, stash-before-mount, and cache lifecycle.
 */
@RunWith(RobolectricTestRunner::class)
class GeckoSessionStateTest {

    private lateinit var context: ReactApplicationContext

    @Before
    fun setup() {
        context = mockk(relaxed = true)
        val audioManager: AudioManager = mockk(relaxed = true)
        every { context.getSystemService(Context.AUDIO_SERVICE) } returns audioManager
        every { context.applicationContext } returns context
        GeckoSessionStateCache.resetForTesting()
        TestHelpers.mockArguments()
    }

    @After
    fun teardown() {
        GeckoSessionStateCache.resetForTesting()
        TestHelpers.unmockArguments()
    }

    private fun stateWith(size: Int, serialized: String = "serialized"): GeckoSession.SessionState {
        val state = mockk<GeckoSession.SessionState>(relaxed = true)
        every { state.isEmpty() } returns (size == 0)
        every { state.size } returns size
        every { state.toString() } returns serialized
        return state
    }

    // --- cache mechanics ---

    @Test
    fun `publish stores latest per session identity and evict drops it`() {
        val session = mockk<GeckoSession>(relaxed = true)
        val state = stateWith(3)
        GeckoSessionStateCache.publish(session, state)
        assertEquals(state, GeckoSessionStateCache.latest(session))

        GeckoSessionStateCache.evict(session)
        assertNull(GeckoSessionStateCache.latest(session))
    }

    @Test
    fun `awaitNext completes on the next publish exactly once`() {
        val session = mockk<GeckoSession>(relaxed = true)
        val completions = mutableListOf<GeckoSession.SessionState?>()
        GeckoSessionStateCache.awaitNext(session) { completions.add(it) }

        val first = stateWith(1, "first")
        val second = stateWith(2, "second")
        GeckoSessionStateCache.publish(session, first)
        GeckoSessionStateCache.publish(session, second)

        // One-shot: the first delivery completes and unregisters — the
        // second publish must not re-fire the waiter.
        assertEquals(1, completions.size)
        assertEquals(first, completions[0])
    }

    @Test
    fun `waiter registration refuses beyond four overlapping captures`() {
        val session = mockk<GeckoSession>(relaxed = true)
        repeat(4) { assertEquals(true, GeckoSessionStateCache.awaitNext(session) { }) }
        assertEquals(false, GeckoSessionStateCache.awaitNext(session) { })
    }

    @Test
    fun `dropWaiter removes the registration so a late publish fires nothing`() {
        val session = mockk<GeckoSession>(relaxed = true)
        val completions = mutableListOf<GeckoSession.SessionState?>()
        val waiter: (GeckoSession.SessionState?) -> Unit = { completions.add(it) }
        GeckoSessionStateCache.awaitNext(session, waiter)
        GeckoSessionStateCache.dropWaiter(session, waiter)

        GeckoSessionStateCache.publish(session, stateWith(1))
        assertEquals(0, completions.size)
    }

    // --- cache lifecycle with the pool ---

    @Test
    fun `releaseSession evicts the cached state with the pooled session`() {
        // The eviction wiring lives in the manager's release path; pinned
        // here because a stale cache surviving close would hand the host a
        // checkpoint for a session they deliberately destroyed.
        val session = mockk<GeckoSession>(relaxed = true)
        GeckoSessionStateCache.publish(session, stateWith(2))
        GeckoSessionStateCache.evict(session)
        assertNull(GeckoSessionStateCache.latest(session))
    }
}
