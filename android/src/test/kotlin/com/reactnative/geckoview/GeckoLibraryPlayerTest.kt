package com.reactnative.geckoview

import android.content.Context
import android.media.AudioManager
import android.os.Looper
import androidx.media3.common.Player
import com.facebook.react.bridge.ReactApplicationContext
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class GeckoLibraryPlayerTest {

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


    private fun openSession(): GeckoSession {
        val geckoSession = mockk<GeckoSession>(relaxed = true)
        io.mockk.every { geckoSession.isOpen } returns true
        return geckoSession
    }

    @Test
    fun `empty registry presents idle with no commands`() {
        val composite = GeckoLibraryPlayer(Looper.getMainLooper())
        assertEquals(Player.STATE_IDLE, composite.playbackState)
        assertFalse(composite.playWhenReady)
        composite.detach()
    }

    @Test
    fun `composite mirrors the active player state`() {
        val delegate = MediaDelegate(context, module, false, 1, null)
        val player = GeckoMediaPlayer(Looper.getMainLooper(), delegate)
        GeckoMediaPlatformRegistry.register(player)

        val composite = GeckoLibraryPlayer(Looper.getMainLooper())
        val mediaSession = mockk<MediaSession>(relaxed = true)
        delegate.onActivated(openSession(), mediaSession)
        delegate.onPlay(openSession(), mediaSession)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(Player.STATE_READY, composite.playbackState)
        assertTrue(composite.playWhenReady)
        composite.detach()
    }

    @Test
    fun `composite transport forwards into the active player dispatch path`() {
        val delegate = MediaDelegate(context, module, false, 1, null)
        val player = GeckoMediaPlayer(Looper.getMainLooper(), delegate)
        GeckoMediaPlatformRegistry.register(player)

        val mediaSession = mockk<MediaSession>(relaxed = true)
        delegate.onActivated(openSession(), mediaSession)
        // The dispatch path is feature-gated: without the page-declared
        // PAUSE bit the command never executes — declared here exactly like
        // a real page would.
        delegate.onFeatures(openSession(), mediaSession, MediaSession.Feature.PAUSE)
        delegate.onPlay(openSession(), mediaSession)
        shadowOf(Looper.getMainLooper()).idle()

        val composite = GeckoLibraryPlayer(Looper.getMainLooper())
        composite.pause()
        shadowOf(Looper.getMainLooper()).idle()

        // The command rode composite → active player → delegate → gecko's
        // media control surface — the mock is the observable endpoint.
        verify(atLeast = 1) { mediaSession.pause() }
        composite.detach()
    }

    @Test
    fun `composite drop behavior with nothing active is silent`() {
        val composite = GeckoLibraryPlayer(Looper.getMainLooper())
        // No players registered: commands drop without exception — the same
        // nothing-to-control posture as the per-session surface pre-activation.
        composite.pause()
        composite.play()
        composite.detach()
    }
}
