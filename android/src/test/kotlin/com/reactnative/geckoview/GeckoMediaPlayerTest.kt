package com.reactnative.geckoview

import android.content.Context
import android.media.AudioManager
import android.os.Looper
import androidx.media3.common.Player
import com.facebook.react.uimanager.ThemedReactContext
import io.mockk.every
import io.mockk.mockk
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
import org.robolectric.annotation.Config

/**
 * Tests for [GeckoMediaPlayer] — the platform projection's position
 * extrapolation, command availability, and invalidation behavior.
 * Regression coverage for review round 1: each test pairs the finding's
 * failure shape with a positive control that must keep working.
 *
 * The clock seam controls extrapolation time: SystemClock is not
 * controllable under Robolectric, and position assertions across a
 * playback session are exactly the cost-only territory where vacuous
 * tests hide — every position assertion is discriminating against the
 * pre-fix anchor logic.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GeckoMediaPlayerTest {

    private lateinit var context: ThemedReactContext
    private val module: GeckoViewModule = mockk(relaxed = true)
    private val session: GeckoSession = mockk(relaxed = true)
    private val audioManager: AudioManager = mockk(relaxed = true)
    private val mediaSession: MediaSession = mockk(relaxed = true)

    private lateinit var mediaDelegate: MediaDelegate

    // The controlled clock: tests advance it explicitly. Starts non-zero
    // so a zero-elapsed extrapolation can never alias the anchor.
    private var nowMs = 1_000_000L
    private val clock: () -> Long = { nowMs }

    private class TestPositionState(duration: Double, position: Double, playbackRate: Double) :
        MediaSession.PositionState(duration, position, playbackRate)

    @Before
    fun setUp() {
        TestHelpers.mockArguments()
        // Pause-preserve enforcement is live in onPlay/onActivated: tests
        // exercising normal playback take the production phone posture.
        GeckoSessionManager.setPlaybackAllowed(true)
        context = mockk(relaxed = true)
        every { context.getSystemService(Context.AUDIO_SERVICE) } returns audioManager
        every { context.applicationContext } returns context
        every { session.isOpen } returns true
        mediaDelegate = MediaDelegate(context, module, false, 0, null)
    }

    @After
    fun tearDown() {
        TestHelpers.unmockArguments()
    }

    private fun activateAndPlay(features: Long = MediaSession.Feature.PLAY or MediaSession.Feature.PAUSE) {
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, features)
    }

    private fun newPlayer(): GeckoMediaPlayer =
        GeckoMediaPlayer(Looper.getMainLooper(), mediaDelegate, clock)

    // --- F9: launcher scrubber must follow the page's playback rate ---

    @Test
    fun `playback parameters follow the page playback rate`() {
        activateAndPlay()
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 10.0, 2.0))
        val player = newPlayer()
        player.onDelegateStateChanged()

        assertEquals(2.0f, player.playbackParameters.speed, 0.001f)
    }

    @Test
    fun `playback parameters default to normal speed without a position state`() {
        activateAndPlay()
        val player = newPlayer()
        player.onDelegateStateChanged()

        // Positive control: the rate override is the position state's doing,
        // not an unconditional constant.
        assertEquals(1.0f, player.playbackParameters.speed, 0.001f)
    }

    // --- F6: unrelated invalidations must not drag the position backwards ---

    @Test
    fun `metadata invalidation does not drag the extrapolated position backwards`() {
        activateAndPlay()
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 10.0, 1.0))
        val player = newPlayer()
        player.onDelegateStateChanged()

        // Playing at 1x for 30 wall-clock seconds: the platform position
        // advances to ~40s.
        nowMs += 30_000L
        val beforeUnrelatedEvent = player.contentPosition
        assertTrue(
            "extrapolation advances while playing (was $beforeUnrelatedEvent)",
            beforeUnrelatedEvent >= 39_000L
        )

        // A metadata/feature/artwork invalidation carries no new position
        // report — the position object in the registry is the same instance.
        // Re-anchoring it at the current time would snap the launcher back
        // to 10s (the pre-fix defect).
        player.onDelegateStateChanged()
        nowMs += 2_000L
        val afterUnrelatedEvent = player.contentPosition
        assertTrue(
            "unrelated invalidation must not move the position backwards " +
                "(before=$beforeUnrelatedEvent after=$afterUnrelatedEvent)",
            afterUnrelatedEvent >= beforeUnrelatedEvent
        )
    }

    // --- F7: page seeks must reach the platform surface ---

    @Test
    fun `a page seek re-anchors the platform position`() {
        activateAndPlay()
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 10.0, 1.0))
        val player = newPlayer()
        player.onDelegateStateChanged()

        nowMs += 30_000L // extrapolated to ~40s
        // The page seeks to 50s: GeckoView reports it as a NEW PositionState
        // instance, and the platform surface must follow. The forward mirrors
        // the production wiring one-for-one: the delegate's invalidation
        // reaches the player as onDelegateStateChanged.
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 50.0, 1.0))
        player.onDelegateStateChanged()
        nowMs += 1_000L
        val afterSeek = player.contentPosition
        assertTrue(
            "page seek must reach the platform position (was $afterSeek)",
            afterSeek >= 50_000L
        )
    }

    @Test
    fun `paused playback does not extrapolate`() {
        activateAndPlay()
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 10.0, 1.0))
        val player = newPlayer()
        player.onDelegateStateChanged()
        mediaDelegate.onPause(session, mediaSession)
        player.onDelegateStateChanged()

        nowMs += 30_000L
        val position = player.contentPosition
        // Positive control for the playing-case tests above: the advancing
        // positions there are playback-driven, not uncontrolled clock noise.
        assertEquals(10_000L, position)
    }

    @Test
    fun `resume after a long pause does not extrapolate across the paused duration`() {
        activateAndPlay()
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 10.0, 1.0))
        val player = newPlayer()
        player.onDelegateStateChanged()

        // Play for 10s (position now ~20s), pause, sit paused for a minute.
        nowMs += 10_000L
        mediaDelegate.onPause(session, mediaSession)
        player.onDelegateStateChanged()
        nowMs += 60_000L
        val pausedPosition = player.contentPosition

        // Resume: GeckoView is not contracted to emit a fresh positionstate
        // on resume — the registry object is unchanged — so the anchor must
        // restart the clock here rather than count the paused minute as
        // playback.
        mediaDelegate.onPlay(session, mediaSession)
        player.onDelegateStateChanged()
        nowMs += 2_000L
        val resumedPosition = player.contentPosition

        assertTrue(
            "paused minute must not count as playback (paused=$pausedPosition resumed=$resumedPosition)",
            resumedPosition < pausedPosition + 10_000L
        )
        // Positive control: playback after resume still advances.
        assertTrue(
            "playback must advance after resume (paused=$pausedPosition resumed=$resumedPosition)",
            resumedPosition > pausedPosition
        )
    }

    // --- Round 2: playback-rate sanitization (page-controlled crash vector) ---

    @Test
    fun `a rate rounding to zero as float does not crash getState`() {
        activateAndPlay()
        // Positive as a double, but below the smallest positive float —
        // conversion rounds it to 0.0, which PlaybackParameters rejects.
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 10.0, 1e-50))
        val player = newPlayer()
        player.onDelegateStateChanged()

        // Pre-fix this threw inside getState — the uncaught exception was
        // the host-crash primitive. The state must build and degrade to
        // normal speed.
        assertEquals(1.0f, player.playbackParameters.speed, 0.001f)
    }

    @Test
    fun `playback speed sanitization covers every illegal input class`() {
        // Positive control first: legitimate rates pass through untouched.
        assertEquals(2.0f, GeckoMediaPlayer.platformPlaybackSpeed(2.0), 0.001f)
        assertEquals(0.5f, GeckoMediaPlayer.platformPlaybackSpeed(0.5), 0.001f)

        // Every input class that would put an illegal value into
        // PlaybackParameters degrades to normal speed instead.
        assertEquals(1.0f, GeckoMediaPlayer.platformPlaybackSpeed(1e-50), 0.001f)  // rounds to +0.0f
        assertEquals(1.0f, GeckoMediaPlayer.platformPlaybackSpeed(Double.MAX_VALUE), 0.001f)  // rounds to infinity
        assertEquals(1.0f, GeckoMediaPlayer.platformPlaybackSpeed(Double.NaN), 0.001f)
        assertEquals(1.0f, GeckoMediaPlayer.platformPlaybackSpeed(0.0), 0.001f)
        assertEquals(1.0f, GeckoMediaPlayer.platformPlaybackSpeed(-2.0), 0.001f)
        assertEquals(1.0f, GeckoMediaPlayer.platformPlaybackSpeed(Double.POSITIVE_INFINITY), 0.001f)
    }

    // --- C3 leg 2: live-stream duration and position sanitization ---

    @Test
    fun `infinite duration publishes nothing to the platform metadata`() {
        activateAndPlay()
        // Live-stream shape: duration = Infinity. Pre-fix this clamped to
        // Long.MAX_VALUE and published a ~292-million-year duration against
        // a live broadcast, scrubber included.
        mediaDelegate.onPositionState(
            session, mediaSession, TestPositionState(Double.POSITIVE_INFINITY, 10.0, 1.0)
        )
        val player = newPlayer()
        player.onDelegateStateChanged()

        assertEquals(0L, GeckoMediaPlayer.sanitizeDurationMs(Double.POSITIVE_INFINITY))
        assertEquals(0L, GeckoMediaPlayer.sanitizeDurationMs(Double.NaN))
        assertEquals(0L, GeckoMediaPlayer.sanitizeDurationMs(-5.0))
        assertEquals(0L, GeckoMediaPlayer.sanitizeDurationMs(0.0))
        assertEquals(120_000L, GeckoMediaPlayer.sanitizeDurationMs(120.0))
    }

    @Test
    fun `negative live-edge positions clamp to zero on the platform surface`() {
        activateAndPlay()
        // Sliding-window live shape: position goes negative near the live
        // edge. Platform publication clamps at zero; the raw value still
        // reaches JS hosts (the negative edge is meaningful there).
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(Double.POSITIVE_INFINITY, -3.0, 1.0))
        val player = newPlayer()
        player.onDelegateStateChanged()

        assertEquals(0L, GeckoMediaPlayer.sanitizePositionMs(-3.0))
        assertEquals(0L, GeckoMediaPlayer.sanitizePositionMs(Double.NaN))
        assertEquals(10_000L, GeckoMediaPlayer.sanitizePositionMs(10.0))
    }

    @Test
    fun `extrapolation over a live stream never clamps at a phantom duration`() {
        activateAndPlay()
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(Double.POSITIVE_INFINITY, 10.0, 1.0))
        val player = newPlayer()
        player.onDelegateStateChanged()

        // Live positions extrapolate forward without a duration ceiling —
        // the pre-fix Long.MAX_VALUE clamp was meaningless either way, the
        // honest behavior is no ceiling at all.
        nowMs += 5_000
        assertTrue(player.contentPosition >= 15_000L)
    }

    @Test
    fun `non-seekable live stream hides every seek command on the platform surface`() {
        // C3 leg 3 pin: command availability is feature-driven, so a live
        // stream — which gecko never declares SEEK capabilities for — must
        // present no seek controls at all. This guards the invariant against
        // a future refactor widening availability by duration shape.
        activateAndPlay(MediaSession.Feature.PLAY or MediaSession.Feature.PAUSE)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(Double.POSITIVE_INFINITY, 10.0, 1.0))
        val player = newPlayer()
        player.onDelegateStateChanged()

        assertFalse(player.availableCommands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        assertFalse(player.availableCommands.contains(Player.COMMAND_SEEK_BACK))
        assertFalse(player.availableCommands.contains(Player.COMMAND_SEEK_FORWARD))
        assertFalse(player.availableCommands.contains(Player.COMMAND_SEEK_TO_NEXT))
        assertFalse(player.availableCommands.contains(Player.COMMAND_SEEK_TO_PREVIOUS))
        // Positive control: play/pause survive — live streams are pausable.
        assertTrue(player.availableCommands.contains(Player.COMMAND_PLAY_PAUSE))
    }

    // --- Round 2: interception changes refresh the platform surface ---

    @Test
    fun `assigning interception mid-playback refreshes available commands without a media event`() {
        // The bridged delegate: interception must refresh its internal
        // player, not a detached test instance.
        mediaDelegate = delegateWithPlatformBridge()
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, 0L)
        val player = mediaDelegate.platformPlayer!!
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(
            "positive control: nothing declared, nothing intercepted — next hidden",
            player.availableCommands.contains(Player.COMMAND_SEEK_TO_NEXT)
        )

        // The prop batch arrives while media is active. No media event
        // follows — invalidation must come from the assignment itself.
        mediaDelegate.interceptedCommands = setOf("nexttrack")
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(
            "interception assignment must refresh the platform command set",
            player.availableCommands.contains(Player.COMMAND_SEEK_TO_NEXT)
        )
    }

    // --- F3: host interception widens command availability ---

    @Test
    fun `host-intercepted command is available even when the page lacks the feature`() {
        activateAndPlay(features = 0L) // the page declares nothing
        mediaDelegate.interceptedCommands = setOf("nexttrack")
        val player = newPlayer()
        player.onDelegateStateChanged()

        assertTrue(
            "intercepted nexttrack must be offered to the platform",
            player.availableCommands.contains(Player.COMMAND_SEEK_TO_NEXT)
        )
        // Positive control: commands neither declared nor intercepted stay
        // hidden — availability is widened per intercepted command, not
        // wholesale.
        assertFalse(
            player.availableCommands.contains(Player.COMMAND_SEEK_TO_PREVIOUS)
        )
    }

    @Test
    fun `page-declared commands stay available without interception`() {
        activateAndPlay(features = MediaSession.Feature.NEXT_TRACK)
        val player = newPlayer()
        player.onDelegateStateChanged()

        // Positive control for the interception test: the feature-driven
        // path is unaffected by the widening.
        assertTrue(player.availableCommands.contains(Player.COMMAND_SEEK_TO_NEXT))
    }

    // --- F5: the empty transition must reach the platform surface ---
    // These two drive the production wiring end to end: the delegate builds
    // its own player through the injected factory, and every invalidation
    // propagates internally — exactly what the pre-fix guard skipped.

    private fun delegateWithPlatformBridge(): MediaDelegate {
        val platformSession: androidx.media3.session.MediaSession = mockk(relaxed = true)
        val factory: (android.content.Context, GeckoMediaPlayer) -> androidx.media3.session.MediaSession = { _, _ -> platformSession }
        return MediaDelegate(context, module, false, 0, factory)
    }

    @Test
    fun `deactivating the last media invalidates the platform surface`() {
        mediaDelegate = delegateWithPlatformBridge()
        activateAndPlay()
        val player = mediaDelegate.platformPlayer!!
        // The activation invalidation may still be in flight on the player
        // looper; flush so listener bookkeeping starts from a clean count.
        shadowOf(Looper.getMainLooper()).idle()

        var invalidations = 0
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                invalidations++
            }
        })

        // Positive control first: a mid-playback invalidation (pause) must
        // reach the listener, proving the observation path itself works.
        mediaDelegate.onPause(session, mediaSession)
        shadowOf(Looper.getMainLooper()).idle()
        val afterPause = invalidations
        assertTrue(
            "pause invalidation must reach the listener (positive control)",
            afterPause > 0
        )

        mediaDelegate.onDeactivated(session, mediaSession)
        shadowOf(Looper.getMainLooper()).idle()

        // Before the fix, the empty-registry transition was exactly the one
        // invalidatePlatformState skipped — the ended media stranded on the
        // launcher.
        assertTrue(
            "deactivating the last media must invalidate the platform surface " +
                "(invalidations=$invalidations afterPause=$afterPause)",
            invalidations > afterPause
        )
    }

    @Test
    fun `empty registry degrades the platform surface to idle`() {
        mediaDelegate = delegateWithPlatformBridge()
        activateAndPlay()
        val player = mediaDelegate.platformPlayer!!
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Player.STATE_READY, player.playbackState)

        mediaDelegate.onDeactivated(session, mediaSession)
        shadowOf(Looper.getMainLooper()).idle()

        // The user-facing end of F5: once nothing is activated, the surface
        // presents nothing — the launcher drops the ended item.
        assertEquals(Player.STATE_IDLE, player.playbackState)
    }

    // --- F1 construction invariant: nothing page-published reaches artwork ---

    @Test
    fun `platform metadata never carries artwork data`() {
        activateAndPlay()
        val player = newPlayer()
        player.onDelegateStateChanged()

        // Nothing page-published can reach this field — page artwork never
        // enters the delegate at all. The positive control is what makes it
        // non-vacuous: host-supplied artwork below does flow, proving the
        // projection itself is wired.
        assertEquals(null, player.playlistMetadata.artworkData)
        assertEquals(Player.STATE_READY, player.playbackState)
    }

    @Test
    fun `platform metadata carries host-supplied artwork while applied`() {
        // The trusted-input path end to end: a host supply applied against
        // active media reaches the platform surface as artworkData — bytes,
        // never a uri, so remote surfaces (car media center, SystemUI) need
        // no grants and no network back into the host process.
        activateAndPlay()
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("T", "A", "Al"))
        val bytes = byteArrayOf(1, 2, 3, 4)
        mediaDelegate.setMediaArtwork(bytes, null)
        val player = newPlayer()
        player.onDelegateStateChanged()

        assertTrue(bytes.contentEquals(player.playlistMetadata.artworkData))
    }

    @Test
    fun `player advertises COMMAND_GET_METADATA so controllers see metadata`() {
        // Scan round 1 regression pin — the defect this prevents is total:
        // media3 gates controller-visible metadata behind this command
        // (PlayerWrapper.getMediaMetadataWithCommandCheck), so without it the
        // framework bridge stripped everything before looking for artwork —
        // artworkData decoded inside the player but reached no controller,
        // and even title/artist stayed invisible. The projection tests above
        // read the raw State and are blind to the gate; this pin guards the
        // advertisement itself.
        activateAndPlay()
        val player = newPlayer()
        player.onDelegateStateChanged()
        assertTrue(player.availableCommands.contains(Player.COMMAND_GET_METADATA))
    }

    @Test
    fun `platform metadata drops artwork at the track boundary`() {
        // Invariant A visible at the surface the user sees: the metadata
        // event clears the artwork from the very next state build — the
        // wrong-artwork window is structurally zero.
        activateAndPlay()
        val bytes = byteArrayOf(1, 2, 3, 4)
        mediaDelegate.setMediaArtwork(bytes, null)
        val player = newPlayer()
        player.onDelegateStateChanged()
        assertTrue(bytes.contentEquals(player.playlistMetadata.artworkData))

        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("T2", "A2", "Al2"))
        player.onDelegateStateChanged()
        assertEquals(null, player.playlistMetadata.artworkData)
    }

    private fun artworkMetadata(
        title: String?, artist: String?, album: String?
    ): MediaSession.Metadata {
        val ctor = Class.forName("org.mozilla.geckoview.MediaSession\$Metadata")
            .getDeclaredConstructor(
                String::class.java, String::class.java, String::class.java,
                Class.forName("org.mozilla.geckoview.Image")
            )
        ctor.isAccessible = true
        return ctor.newInstance(title, artist, album, null) as MediaSession.Metadata
    }
}
