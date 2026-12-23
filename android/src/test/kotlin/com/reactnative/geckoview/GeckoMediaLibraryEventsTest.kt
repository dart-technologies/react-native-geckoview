package com.reactnative.geckoview

import android.util.Log
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * The cold-start stash contract. Launcher initiation is cold-start-shaped —
 * a car boots, a tap arrives before any JS exists — so dispatch must never
 * depend on subscription timing. These tests reach into the object's
 * internals through the public surface only: dispatch, register, attach.
 */
class GeckoMediaLibraryEventsTest {

    // The object is process-global — every test re-seats it to a known
    // state through the same entry points production uses.
    @Before
    fun reset() {
        // android.util.Log is unmocked in plain unit tests; the replay path
        // logs diagnostically. mockkStatic is the project convention.
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        // registerEmitter resets jsAttached by design (fresh bridge semantics)
        GeckoMediaLibraryEvents.registerEmitterInternalForTest {}
    }

    @After
    fun teardown() {
        unmockkStatic(Log::class)
    }

    @Test
    fun `dispatch before attach stashes and replay fires on attach`() {
        val delivered = mutableListOf<String>()
        GeckoMediaLibraryEvents.registerEmitterInternalForTest { delivered.add(it) }
        GeckoMediaLibraryEvents.dispatchDeepLink("alpha")
        // Nothing live — not attached yet
        assertEquals(emptyList<String>(), delivered)
        GeckoMediaLibraryEvents.onJsListenerAttached()
        assertEquals(listOf("alpha"), delivered)
    }

    @Test
    fun `dispatch after attach delivers live with no replay duplication`() {
        val delivered = mutableListOf<String>()
        GeckoMediaLibraryEvents.registerEmitterInternalForTest { delivered.add(it) }
        GeckoMediaLibraryEvents.onJsListenerAttached()
        GeckoMediaLibraryEvents.dispatchDeepLink("beta")
        assertEquals(listOf("beta"), delivered)
        // A second attach (reload re-subscription) must not replay what
        // already went out live.
        GeckoMediaLibraryEvents.onJsListenerAttached()
        assertEquals(listOf("beta"), delivered)
    }

    @Test
    fun `latest wins when multiple initiations stash`() {
        val delivered = mutableListOf<String>()
        GeckoMediaLibraryEvents.registerEmitterInternalForTest { delivered.add(it) }
        GeckoMediaLibraryEvents.dispatchDeepLink("first")
        GeckoMediaLibraryEvents.dispatchDeepLink("second")
        GeckoMediaLibraryEvents.onJsListenerAttached()
        // Initiation is about the most recent request, never a queue.
        assertEquals(listOf("second"), delivered)
    }

    @Test
    fun `register resets attachment so reload re-stashes until re-attach`() {
        val delivered = mutableListOf<String>()
        GeckoMediaLibraryEvents.registerEmitterInternalForTest { delivered.add(it) }
        GeckoMediaLibraryEvents.onJsListenerAttached()
        // Bridge reload: module re-initializes, re-registering the emitter.
        GeckoMediaLibraryEvents.registerEmitterInternalForTest { delivered.add("reloaded:$it") }
        GeckoMediaLibraryEvents.dispatchDeepLink("gamma")
        // Delivered into nothing — no live emit before re-attach, it stashes.
        assertEquals(emptyList<String>(), delivered)
        GeckoMediaLibraryEvents.onJsListenerAttached()
        assertEquals(listOf("reloaded:gamma"), delivered)
    }

    @Test
    fun `concurrent dispatch and attachment never lose an initiation`() {
        // Regression pin for the atomicity fix: pre-synchronization, a
        // dispatch deciding to buffer just as attachment drained the empty
        // stash stranded the initiation permanently. The hammer cannot
        // force that exact interleaving, but under it any atomicity hole
        // surfaces as a lost or duplicated emission within a few hundred
        // rounds — pre-fix this fails quickly on multicore.
        val emitted = java.util.Collections.synchronizedList(mutableListOf<String>())
        repeat(200) { round ->
            GeckoMediaLibraryEvents.registerEmitterInternalForTest { emitted.add(it) }
            val t1 = Thread { GeckoMediaLibraryEvents.dispatchDeepLink("id-$round") }
            val t2 = Thread { GeckoMediaLibraryEvents.onJsListenerAttached() }
            t1.start(); t2.start()
            t1.join(); t2.join()
            // Whether dispatch won or lost the race against attach, the
            // initiation must be delivered: live-emitted, or stashed then
            // replayed by this or a subsequent attach. Drain anything left.
            GeckoMediaLibraryEvents.onJsListenerAttached()
        }
        val ids = emitted.filter { it.startsWith("id-") }.toSet()
        assertEquals(200, ids.size)
    }
}
