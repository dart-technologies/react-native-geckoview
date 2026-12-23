package com.reactnative.geckoview

import android.content.Context
import android.media.AudioManager
import android.os.Looper
import com.facebook.react.bridge.ReactApplicationContext
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.MediaSession
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class GeckoMediaPlatformRegistryTest {

    private lateinit var context: ReactApplicationContext
    private lateinit var module: GeckoViewModule

    @Before
    fun setup() {
        GeckoMediaPlatformRegistry.resetForTesting()
        context = mockk(relaxed = true)
        val audioManager: AudioManager = mockk(relaxed = true)
        every { context.getSystemService(Context.AUDIO_SERVICE) } returns audioManager
        every { context.applicationContext } returns context
        module = mockk(relaxed = true)
        GeckoSessionManager.setPlaybackAllowed(true)
        TestHelpers.mockArguments()
    }

    @After
    fun teardown() {
        GeckoMediaPlatformRegistry.resetForTesting()
        GeckoSessionManager.setPlaybackAllowed(true)
        TestHelpers.unmockArguments()
    }

    // A delegate with the platform bridge disabled — Robolectric cannot
    // construct framework media sessions, exactly like the existing tests.
    private fun playerWithDelegate(): Pair<MediaDelegate, GeckoMediaPlayer> {
        val delegate = MediaDelegate(context, module, false, 1, null)
        return delegate to GeckoMediaPlayer(Looper.getMainLooper(), delegate)
    }

    private fun activate(delegate: MediaDelegate, mediaSession: MediaSession) {
        // The pool hands views open sessions; a relaxed mock would report
        // closed, and the delegate ignores a closed session's media events.
        val geckoSession = mockk<org.mozilla.geckoview.GeckoSession>(relaxed = true)
        io.mockk.every { geckoSession.isOpen } returns true
        delegate.onActivated(geckoSession, mediaSession)
    }

    @Test
    fun `active player is null with nothing registered`() {
        assertNull(GeckoMediaPlatformRegistry.activePlayer())
    }

    @Test
    fun `registered player without activation is the mirror candidate`() {
        val (_, player) = playerWithDelegate()
        GeckoMediaPlatformRegistry.register(player)
        assertSame(player, GeckoMediaPlatformRegistry.activePlayer())
    }

    @Test
    fun `activated media wins over plain recency`() {
        val (delegate1, player1) = playerWithDelegate()
        val (_, player2) = playerWithDelegate()
        GeckoMediaPlatformRegistry.register(player1)
        GeckoMediaPlatformRegistry.register(player2)

        val mediaSession = mockk<MediaSession>(relaxed = true)
        activate(delegate1, mediaSession)
        shadowOf(Looper.getMainLooper()).idle()

        // player1 registered first but is the one with activated media —
        // recency among the activated, not among the registered.
        assertSame(player1, GeckoMediaPlatformRegistry.activePlayer())
    }

    @Test
    fun `unregistered player is never active`() {
        val (_, player) = playerWithDelegate()
        GeckoMediaPlatformRegistry.register(player)
        GeckoMediaPlatformRegistry.unregister(player)
        assertNull(GeckoMediaPlatformRegistry.activePlayer())
    }

    @Test
    fun `listeners fire on registration-state changes`() {
        var fired = 0
        val listener: () -> Unit = { fired++ }
        GeckoMediaPlatformRegistry.addListener(listener)
        val (_, player) = playerWithDelegate()
        // Registration itself fires: activePlayer() transitions null → the
        // new candidate immediately, which is mirror-relevant even before
        // the player's first state change.
        GeckoMediaPlatformRegistry.register(player)
        assertEquals(1, fired)
        GeckoMediaPlatformRegistry.notifyStateChanged(player)
        assertEquals(2, fired)
        GeckoMediaPlatformRegistry.unregister(player)
        assertEquals(3, fired)
        GeckoMediaPlatformRegistry.removeListener(listener)
    }

    @Test
    fun `notifyStateChanged for unknown player is a no-op`() {
        var fired = 0
        GeckoMediaPlatformRegistry.addListener { fired++ }
        val (_, player) = playerWithDelegate()
        GeckoMediaPlatformRegistry.notifyStateChanged(player)
        assertEquals(0, fired)
    }
}
