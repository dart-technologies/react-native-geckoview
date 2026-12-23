package com.reactnative.geckoview

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import com.facebook.react.bridge.WritableMap
import com.facebook.react.uimanager.ThemedReactContext
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests for [MediaDelegate] — media-session event emission and
 * audio-focus lifecycle.
 *
 * `MediaSession.Metadata` is final and cannot be mocked by MockK under
 * Robolectric; metadata paths are covered by device integration tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MediaDelegateTest {

    private lateinit var context: ThemedReactContext
    private val module: GeckoViewModule = mockk(relaxed = true)
    private val session: GeckoSession = mockk(relaxed = true)
    private val audioManager: AudioManager = mockk(relaxed = true)
    private val mediaSession: MediaSession = mockk(relaxed = true)

    private lateinit var mediaDelegate: MediaDelegate
    private val testViewId = 789

    @Before
    fun setUp() {
        GeckoSessionManager.setPlaybackAllowed(true)
        TestHelpers.mockArguments()
        context = mockk(relaxed = true)
        every { context.getSystemService(Context.AUDIO_SERVICE) } returns audioManager
        every { context.applicationContext } returns context
        // The pool hands views open sessions; a relaxed mock would report
        // closed, and the delegate ignores a closed session's play.
        every { session.isOpen } returns true
    }

    @After
    fun tearDown() {
        GeckoSessionManager.setPlaybackAllowed(true)
        TestHelpers.unmockArguments()
    }

    // --- Audio focus: play/pause/stop ---

    @Test
    fun `onPlay requests audio focus when handleAudioFocus is true`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)

        verify { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `onPlay does not request audio focus when handleAudioFocus is false`() {
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)

        verify(exactly = 0) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `a duplicate play for the same session does not re-request or churn focus`() {
        // Focus is held for as long as anything plays: re-requesting for a
        // media session already tracked would abandon and retake focus,
        // interrupting other audio for nothing.
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        repeat(3) { mediaDelegate.onPlay(session, mediaSession) }

        verify(exactly = 1) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        verify(exactly = 3) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `onPause abandons audio focus when handleAudioFocus is true`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onPause(session, mediaSession)

        verify { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        verify(exactly = 2) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `onPause does not abandon audio focus when handleAudioFocus is false`() {
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onPause(session, mediaSession)

        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        verify(exactly = 2) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `onStop abandons audio focus when handleAudioFocus is true`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onStop(session, mediaSession)

        verify { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        verify(exactly = 2) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `onStop does not abandon audio focus when handleAudioFocus is false`() {
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onStop(session, mediaSession)

        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        verify(exactly = 2) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    // --- Teardown (Codex F2) ---

    @Test
    fun `release abandons the focus taken for active playback`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)

        // The owning view or session goes away while the page is still playing.
        mediaDelegate.release()

        verify(exactly = 1) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
    }

    @Test
    fun `release abandons the request only once`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)

        mediaDelegate.release()
        mediaDelegate.release()

        verify(exactly = 1) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
    }

    @Test
    fun `release leaves audio focus alone when the host manages it`() {
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)

        mediaDelegate.release()

        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
    }

    // --- A dropped view's pooled session (Codex final review F1) ---

    @Test
    fun `a focus loss pauses the playing media session`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)

        mediaDelegate.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)

        verify(exactly = 1) { mediaSession.pause() }
    }

    @Test
    fun `a delegate detached from its view keeps handling focus without sending events`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)

        mediaDelegate.detachFromView()
        mediaDelegate.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        mediaDelegate.onPause(session, mediaSession)

        verify(exactly = 1) { mediaSession.pause() }
        verify(exactly = 1) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        // Only onPlay, from before the view was dropped, reached the view.
        verify(exactly = 1) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `a delegate detached from its view takes focus again when the hidden page plays`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.detachFromView()

        mediaDelegate.onPlay(session, mediaSession)

        verify(exactly = 1) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify(exactly = 0) { module.sendViewEvent(any(), any(), any()) }
    }

    @Test
    fun `a view that binds the session keeps the focus held for media still playing`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.detachFromView()
        val nextModule: GeckoViewModule = mockk(relaxed = true)

        mediaDelegate.attachToView(nextModule, testViewId + 1)
        mediaDelegate.setHandleAudioFocus(true)

        // No new request: one would interrupt whatever else is playing.
        verify(exactly = 1) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        mediaDelegate.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        verify(exactly = 1) { mediaSession.pause() }
        mediaDelegate.onPause(session, mediaSession)
        verify(exactly = 1) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        verify(exactly = 2) { nextModule.sendViewEvent(testViewId + 1, "onMediaSessionAction", any()) }
    }

    @Test
    fun `a view that binds the session is told it is active and playing`() {
        // While no view showed the session its events went nowhere, and GeckoView
        // doesn't repeat them for a view that binds it later.
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.detachFromView()
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        val nextModule: GeckoViewModule = mockk(relaxed = true)
        val actions = mutableListOf<String?>()
        every { nextModule.sendViewEvent(any(), any(), any()) } answers {
            actions += thirdArg<com.facebook.react.bridge.WritableMap?>()?.getString("action")
        }

        mediaDelegate.attachToView(nextModule, testViewId + 1)

        assertEquals(listOf("activated", "play"), actions)
    }

    @Test
    fun `a view that binds a paused session is told only that it is active`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.detachFromView()
        mediaDelegate.onPause(session, mediaSession)
        val nextModule: GeckoViewModule = mockk(relaxed = true)

        mediaDelegate.attachToView(nextModule, testViewId + 1)

        verify(exactly = 1) { nextModule.sendViewEvent(any(), any(), any()) }
        verify(exactly = 1) {
            nextModule.sendViewEvent(
                testViewId + 1,
                "onMediaSessionAction",
                match<WritableMap> { it.getString("action") == "activated" },
            )
        }
    }

    @Test
    fun `a view that binds a deactivated session is told nothing`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onDeactivated(session, mediaSession)
        mediaDelegate.detachFromView()
        val nextModule: GeckoViewModule = mockk(relaxed = true)

        mediaDelegate.attachToView(nextModule, testViewId + 1)

        verify(exactly = 0) { nextModule.sendViewEvent(any(), any(), any()) }
    }

    @Test
    fun `media events delivered after the session closed leave nothing behind`() {
        // GeckoView posts media events to the UI thread, so an activation or a
        // play sent just before a close can run after it. Neither may take
        // focus that nothing would give back, reach the view, or be told to a
        // view that binds the session once the pool reopens it.
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.release()
        every { session.isOpen } returns false

        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)

        verify(exactly = 0) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify(exactly = 0) { module.sendViewEvent(any(), any(), any()) }
        every { session.isOpen } returns true
        val nextModule: GeckoViewModule = mockk(relaxed = true)
        mediaDelegate.attachToView(nextModule, testViewId + 1)
        verify(exactly = 0) { nextModule.sendViewEvent(any(), any(), any()) }
    }

    @Test
    fun `turning focus handling off gives up the focus held for the page`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)

        mediaDelegate.setHandleAudioFocus(false)
        verify(exactly = 1) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }

        // From then on the host manages focus for the page.
        mediaDelegate.onPause(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        verify(exactly = 1) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify(exactly = 1) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
    }

    @Test
    fun `turning focus handling on takes focus for media already playing`() {
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)

        mediaDelegate.setHandleAudioFocus(true)

        verify(exactly = 1) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        mediaDelegate.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        verify(exactly = 1) { mediaSession.pause() }
    }

    @Test
    fun `turning focus handling on requests none while nothing plays`() {
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)

        mediaDelegate.setHandleAudioFocus(true)

        verify(exactly = 0) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
    }

    // --- Ducking (Codex review of the teardown fixes, round 1) ---

    @Test
    fun `turning focus handling off ends a duck the delegate applied`() {
        // The request it gives up never gets the AUDIOFOCUS_GAIN that would unmute.
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        verify(exactly = 1) { mediaSession.muteAudio(true) }

        mediaDelegate.setHandleAudioFocus(false)

        verify(exactly = 1) { mediaSession.muteAudio(false) }
    }

    @Test
    fun `a pause during a duck unmutes the page for when it plays again`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)

        mediaDelegate.onPause(session, mediaSession)

        verify(exactly = 1) { mediaSession.muteAudio(false) }
    }

    @Test
    fun `focus coming back ends the duck, once`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)

        mediaDelegate.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        verify(exactly = 1) { mediaSession.muteAudio(false) }
        mediaDelegate.onPause(session, mediaSession)

        verify(exactly = 1) { mediaSession.muteAudio(false) }
    }

    @Test
    fun `a duplicate play does not end a duck that is still in effect`() {
        // The focus is never re-requested while anything plays, so no fresh
        // request exists to outlive the duck: the media stays muted until the
        // gain arrives — unmuting here would blast audio over whatever the
        // user is ducking for.
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)

        mediaDelegate.onPlay(session, mediaSession)

        verify(exactly = 0) { mediaSession.muteAudio(false) }
        verify(exactly = 1) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
    }

    @Test
    fun `an unchanged focus setting changes nothing`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)

        mediaDelegate.setHandleAudioFocus(true)

        verify(exactly = 1) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
    }

    @Test
    fun `focus changes arrive on the main looper`() {
        // The application's AudioManager otherwise calls back on the looper of
        // whichever thread created it first.
        val request = slot<AudioFocusRequest>()
        every { audioManager.requestAudioFocus(capture(request)) } returns AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)

        mediaDelegate.onPlay(session, mediaSession)

        // Hidden API; Robolectric's android-all has it.
        val handler = AudioFocusRequest::class.java
            .getMethod("getOnAudioFocusChangeListenerHandler")
            .invoke(request.captured) as android.os.Handler
        assertSame(android.os.Looper.getMainLooper(), handler.looper)
    }

    @Test
    fun `the audio service comes from the application context, not the view's`() {
        // The delegate stays with its pooled session after the view is dropped,
        // so it doesn't use an AudioManager scoped to the view's Activity.
        val viewContext: ThemedReactContext = mockk(relaxed = true)
        val appContext: Context = mockk(relaxed = true)
        every { viewContext.applicationContext } returns appContext
        every { appContext.getSystemService(Context.AUDIO_SERVICE) } returns audioManager

        mediaDelegate = MediaDelegate(viewContext, module, true, testViewId)
        mediaDelegate.onPlay(session, mediaSession)

        verify(exactly = 0) { viewContext.getSystemService(any<String>()) }
        verify(exactly = 1) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
    }

    // --- Event emission regardless of focus handling ---

    @Test
    fun `all media actions emit events regardless of audio focus setting`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onPause(session, mediaSession)
        mediaDelegate.onStop(session, mediaSession)

        verify(exactly = 3) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `media session sequence - play pause play stop`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onPause(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onStop(session, mediaSession)

        verify(exactly = 2) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify(exactly = 3) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        verify(exactly = 4) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    // --- Integration ---

    @Test
    fun `typical playback session with audio focus`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)

        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onPause(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onStop(session, mediaSession)

        verify(exactly = 2) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify(exactly = 3) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
    }

    @Test
    fun `typical playback session without audio focus`() {
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onPause(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onStop(session, mediaSession)

        verify(exactly = 0) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        verify(exactly = 4) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `rapid play-stop cycles`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        repeat(5) {
            mediaDelegate.onPlay(session, mediaSession)
            mediaDelegate.onStop(session, mediaSession)
        }

        verify(exactly = 5) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify(exactly = 9) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        verify(exactly = 10) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    // --- Edge cases ---

    @Test
    fun `pause without prior play still emits event`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPause(session, mediaSession)

        verify { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
    }

    @Test
    fun `stop without prior play still emits event`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onStop(session, mediaSession)

        verify { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
    }

    // --- Activation / deactivation ---

    @Test
    fun `onActivated emits activated event`() {
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)

        verify { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `onDeactivated abandons audio focus when handleAudioFocus is true`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onDeactivated(session, mediaSession)

        verify { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        verify(exactly = 2) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `onDeactivated does not abandon audio focus when handleAudioFocus is false`() {
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onDeactivated(session, mediaSession)

        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        verify(exactly = 2) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    // --- Audio-focus result handling ---

    @Test
    fun `onPlay handles audio focus request granted`() {
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)

        verify { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `onPlay handles audio focus request denied`() {
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns
            AudioManager.AUDIOFOCUS_REQUEST_FAILED

        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)

        verify { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    // --- Complete lifecycles ---

    @Test
    fun `full media lifecycle - activated play pause play stop deactivated`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onPause(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onStop(session, mediaSession)
        mediaDelegate.onDeactivated(session, mediaSession)

        verify(exactly = 6) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `background app scenario - play deactivated reactivated play`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onDeactivated(session, mediaSession)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)

        verify(exactly = 2) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify(exactly = 4) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    // --- Multiple sessions ---

    @Test
    fun `handle multiple different media sessions`() {
        // Two media elements playing at once: focus is requested once and —
        // the round-16 defect — must NOT be abandoned when only one of them
        // stops, or the survivor plays on with no duck/loss handling.
        val mediaSession2: MediaSession = mockk(relaxed = true)
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)

        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession2)
        mediaDelegate.onStop(session, mediaSession2)

        verify(exactly = 1) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
        verify(exactly = 3) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }

        // A focus loss still reaches the survivor, and the focus is only
        // given up when the last playing session stops.
        mediaDelegate.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        verify(exactly = 1) { mediaSession.pause() }
        verify(exactly = 0) { mediaSession2.pause() }
        mediaDelegate.onStop(session, mediaSession)
        verify(exactly = 1) { audioManager.abandonAudioFocusRequest(any<AudioFocusRequest>()) }
    }

    @Test
    fun `media starting during a duck is muted with everything else`() {
        // A duck covers playback, not a moment in time: a media element the
        // page starts mid-duck must not blast over whatever the user is
        // being ducked for.
        val mediaSession2: MediaSession = mockk(relaxed = true)
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        verify(exactly = 1) { mediaSession.muteAudio(true) }

        mediaDelegate.onPlay(session, mediaSession2)

        verify(exactly = 1) { mediaSession2.muteAudio(true) }
        // The gain then unmutes both.
        mediaDelegate.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        verify(exactly = 1) { mediaSession.muteAudio(false) }
        verify(exactly = 1) { mediaSession2.muteAudio(false) }
    }

    @Test
    fun `media resuming during a duck is muted again`() {
        // Pause-and-resume inside one duck window while other media keeps
        // playing (the focus is never given up, so the duck persists): the
        // unmute on pause is for the silence, not for the playback that
        // follows.
        val mediaSession2: MediaSession = mockk(relaxed = true)
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession2)
        mediaDelegate.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        mediaDelegate.onPause(session, mediaSession)
        verify(exactly = 1) { mediaSession.muteAudio(false) }

        mediaDelegate.onPlay(session, mediaSession)

        verify(exactly = 2) { mediaSession.muteAudio(true) }
    }

    @Test
    fun `deactivating one of two active media sessions still replays activated`() {
        val mediaSession2: MediaSession = mockk(relaxed = true)
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onActivated(session, mediaSession2)
        mediaDelegate.onDeactivated(session, mediaSession)

        mediaDelegate.attachToView(module, testViewId)

        verify { module.sendViewEvent(testViewId, "onMediaSessionAction", match<WritableMap> {
            it.getString("action") == "activated"
        }) }
    }

    @Test
    fun `interleaved play pause from different sessions`() {
        val mediaSession2: MediaSession = mockk(relaxed = true)
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)

        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession2)
        mediaDelegate.onPause(session, mediaSession)
        mediaDelegate.onPause(session, mediaSession2)

        verify(exactly = 4) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    // --- Stress ---

    @Test
    fun `handle many rapid state changes without crash`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        repeat(100) { i ->
            when (i % 4) {
                0 -> mediaDelegate.onPlay(session, mediaSession)
                1 -> mediaDelegate.onPause(session, mediaSession)
                2 -> mediaDelegate.onStop(session, mediaSession)
                3 -> mediaDelegate.onActivated(session, mediaSession)
            }
        }

        verify(exactly = 100) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    // --- Full delegate surface consumption (positionstate/features/fullscreen) ---

    /**
     * `MediaSession.PositionState`'s constructor is protected, so tests
     * subclass it — MockK mocks would leave the final fields at zero.
     * Constructor order verified against the bytecode: duration, position,
     * playbackRate.
     */
    private class TestPositionState(duration: Double, position: Double, playbackRate: Double) :
        MediaSession.PositionState(duration, position, playbackRate)

    @Test
    fun `onPositionState emits positionstate action with position duration and rate`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)

        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 42.5, 1.5))

        verify {
            module.sendViewEvent(
                testViewId,
                "onMediaSessionAction",
                match<WritableMap> {
                    it.getString("action") == "positionstate" &&
                        it.getDouble("duration") == 120.0 &&
                        it.getDouble("position") == 42.5 &&
                        it.getDouble("playbackRate") == 1.5
                },
            )
        }
    }

    @Test
    fun `onPositionState records the latest state in the registry`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)

        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 10.0, 1.0))
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 20.0, 1.0))

        assertEquals(20.0, mediaDelegate.mediaSessionStates[mediaSession]?.positionState?.position)
    }

    @Test
    fun `position state survives pause and stop because they are position-preserving`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 42.5, 1.0))

        mediaDelegate.onPause(session, mediaSession)
        assertEquals(42.5, mediaDelegate.mediaSessionStates[mediaSession]?.positionState?.position)
        mediaDelegate.onStop(session, mediaSession)
        assertEquals(42.5, mediaDelegate.mediaSessionStates[mediaSession]?.positionState?.position)
    }

    @Test
    fun `onAudioSessionTypeChanged retains internal state alongside emission`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)

        mediaDelegate.onAudioSessionTypeChanged(session, mediaSession, "playback")

        assertEquals("playback", mediaDelegate.mediaSessionStates[mediaSession]?.audioSessionType)
    }

    @Test
    fun `onFeatures emits decoded capabilities and the raw bitmask`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        val mask = MediaSession.Feature.PLAY or
            MediaSession.Feature.SEEK_TO or
            MediaSession.Feature.NEXT_TRACK

        mediaDelegate.onFeatures(session, mediaSession, mask)

        verify {
            module.sendViewEvent(
                testViewId,
                "onMediaSessionAction",
                match<WritableMap> {
                    it.getString("action") == "features" &&
                        it.getDouble("features") == mask.toDouble() &&
                        it.getBoolean("canPlay") &&
                        it.getBoolean("canSeekTo") &&
                        it.getBoolean("canNextTrack") &&
                        !it.getBoolean("canPause") &&
                        !it.getBoolean("canSkipAd") &&
                        !it.getBoolean("canPreviousTrack")
                },
            )
        }
    }

    @Test
    fun `features are tracked per media session so one element cannot hide another`() {
        val mediaSession2: MediaSession = mockk(relaxed = true)
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)

        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.PLAY)
        mediaDelegate.onFeatures(session, mediaSession2, MediaSession.Feature.SEEK_TO)

        assertEquals(MediaSession.Feature.PLAY, mediaDelegate.mediaSessionStates[mediaSession]?.features)
        assertEquals(MediaSession.Feature.SEEK_TO, mediaDelegate.mediaSessionStates[mediaSession2]?.features)
    }

    @Test
    fun `onFullscreen updates internal state without emitting events`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        val element = MediaSession.ElementMetadata("https://example.com/v.mp4", 120.0, 1920, 1080, 1, 1)

        mediaDelegate.onFullscreen(session, mediaSession, true, element)

        // Internal-only consumption: the fullscreen surface design is v0.4
        // scope, and no premature event shape may leak into the API.
        verify(exactly = 0) { module.sendViewEvent(any(), any(), any()) }
        assertEquals(true, mediaDelegate.mediaSessionStates[mediaSession]?.fullscreen)
        assertSame(element, mediaDelegate.mediaSessionStates[mediaSession]?.elementMetadata)
    }

    @Test
    fun `onAudioSessionTypeChanged emits and updates internal state`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)

        mediaDelegate.onAudioSessionTypeChanged(session, mediaSession, "content")

        // The audioSessionType surface is evented since the v0.6 coverage
        // completion — the internal-only pin here was the pre-surfacing
        // contract. (onFullscreen above remains internal-only.)
        verify {
            module.sendViewEvent(
                testViewId,
                "onMediaSessionAction",
                match<WritableMap> {
                    it.getString("action") == "audiosessiontype" &&
                        it.getString("audioSessionType") == "content"
                }
            )
        }
        assertEquals("content", mediaDelegate.mediaSessionStates[mediaSession]?.audioSessionType)
    }

    @Test
    fun `deactivation drops the media session state with the element`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.PLAY)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 42.5, 1.0))

        mediaDelegate.onDeactivated(session, mediaSession)

        assertEquals(null, mediaDelegate.mediaSessionStates[mediaSession])
    }

    @Test
    fun `release clears the state registry with everything else`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.PLAY)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 42.5, 1.0))

        mediaDelegate.release()

        assertEquals(0, mediaDelegate.mediaSessionStates.size)
    }

    @Test
    fun `state stays independent when two elements report interleaved`() {
        val mediaSession2: MediaSession = mockk(relaxed = true)
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)

        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(100.0, 10.0, 1.0))
        mediaDelegate.onPositionState(session, mediaSession2, TestPositionState(200.0, 20.0, 2.0))
        mediaDelegate.onDeactivated(session, mediaSession)

        assertEquals(null, mediaDelegate.mediaSessionStates[mediaSession])
        assertEquals(20.0, mediaDelegate.mediaSessionStates[mediaSession2]?.positionState?.position)
        assertEquals(200.0, mediaDelegate.mediaSessionStates[mediaSession2]?.positionState?.duration)
    }

    // --- Platform bridge + transport dispatch (v0.3.0 A2/A5/A6/A7) ---

    @Test
    fun `platform bridge is created lazily on first activation never before`() {
        var created = false
        val factory: (android.content.Context, GeckoMediaPlayer) -> androidx.media3.session.MediaSession = { _, _ ->
            created = true
            mockk(relaxed = true)
        }
        mediaDelegate = MediaDelegate(context, module, true, testViewId, factory)

        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.PLAY)
        assertEquals(false, created)

        mediaDelegate.onActivated(session, mediaSession)
        assertEquals(true, created)
    }

    @Test
    fun `release tears down the platform session so the launcher surface dies with the GeckoSession`() {
        val platformSession: androidx.media3.session.MediaSession = mockk(relaxed = true)
        val factory: (android.content.Context, GeckoMediaPlayer) -> androidx.media3.session.MediaSession = { _, _ -> platformSession }
        mediaDelegate = MediaDelegate(context, module, true, testViewId, factory)
        mediaDelegate.onActivated(session, mediaSession)

        mediaDelegate.release()

        verify { platformSession.release() }
    }

    @Test
    fun `active media session is the most recently played element`() {
        val mediaSession2: MediaSession = mockk(relaxed = true)
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)

        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onActivated(session, mediaSession2)
        mediaDelegate.onPlay(session, mediaSession)
        assertEquals(mediaSession, mediaDelegate.activeMediaSession())
        mediaDelegate.onPlay(session, mediaSession2)
        assertEquals(mediaSession2, mediaDelegate.activeMediaSession())
    }

    @Test
    fun `active media session falls back to most recently activated when nothing plays`() {
        val mediaSession2: MediaSession = mockk(relaxed = true)
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)

        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onActivated(session, mediaSession2)
        mediaDelegate.onPause(session, mediaSession)

        // Nothing playing: the surface reflects the most recently activated
        // element rather than vanishing.
        assertEquals(mediaSession2, mediaDelegate.activeMediaSession())
    }

    @Test
    fun `active media session is null with no media at all`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        assertEquals(null, mediaDelegate.activeMediaSession())
    }

    @Test
    fun `transport command emits the host event regardless of gating`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, 0L) // page declares nothing

        mediaDelegate.dispatchTransportCommand(TransportCommand.PLAY)

        verify {
            module.sendViewEvent(
                testViewId,
                "onMediaSessionAction",
                match<WritableMap> {
                    it.getString("action") == "transportcommand" &&
                        it.getString("command") == "play"
                },
            )
        }
    }

    @Test
    fun `feature-gated command is never dispatched into the page`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.PAUSE) // no PLAY

        mediaDelegate.dispatchTransportCommand(TransportCommand.PLAY)

        verify(exactly = 0) { mediaSession.play() }
    }

    @Test
    fun `allowed command dispatches into the active media session`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.PLAY or MediaSession.Feature.SEEK_FORWARD)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 20.0, 1.0))

        mediaDelegate.dispatchTransportCommand(TransportCommand.PLAY)
        mediaDelegate.dispatchTransportCommand(TransportCommand.SEEK_FORWARD)

        verify { mediaSession.play() }
        // Relative seeks execute as absolute seekTo against tracked position:
        // Gecko's native seekForward/seekBackward dead-end in platform glue
        // (device-verified, v0.4 B1) — 20 s + 10 s increment lands at 30.
        verify { mediaSession.seekTo(30.0, false) }
    }

    @Test
    fun `skipAd dispatches when the publisher declares the feature`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.SKIP_AD)

        mediaDelegate.dispatchTransportCommand(TransportCommand.SKIP_AD)

        verify { mediaSession.skipAd() }
    }

    @Test
    fun `skipAd is gated off without the publisher feature bit`() {
        // The load-bearing refusal: the verb must be inert for media the
        // publisher never declared skippable — this is what keeps the API
        // input-parity rather than an ad-stripper (DESIGN-skipad-decision).
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.PLAY)

        mediaDelegate.dispatchTransportCommand(TransportCommand.SKIP_AD)

        verify(exactly = 0) { mediaSession.skipAd() }
    }

    @Test
    fun `seekBack subtracts the increment and clamps at zero`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.SEEK_BACKWARD)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(120.0, 6.0, 1.0))

        mediaDelegate.dispatchTransportCommand(TransportCommand.SEEK_BACK)

        verify { mediaSession.seekTo(0.0, false) }
    }

    @Test
    fun `seekForward clamps at a finite duration`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.SEEK_FORWARD)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(25.0, 20.0, 1.0))

        mediaDelegate.dispatchTransportCommand(TransportCommand.SEEK_FORWARD)

        verify { mediaSession.seekTo(25.0, false) }
    }

    @Test
    fun `seekForward extrapolates stale snapshots — a forward seek must never rewind`() {
        // Scan round 1: the published position lags real playback. With a
        // 30 s-old snapshot at position 20, real playback is at ~50 — a
        // naive seek to 30 rewinds. The extrapolated base lands at 60.
        var nowMs = 100_000L
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null) { nowMs }
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.SEEK_FORWARD)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(500.0, 20.0, 1.0))
        nowMs += 30_000

        mediaDelegate.dispatchTransportCommand(TransportCommand.SEEK_FORWARD)

        verify { mediaSession.seekTo(60.0, false) }
    }

    @Test
    fun `paused media does not extrapolate — the snapshot stands still when playback does`() {
        var nowMs = 100_000L
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null) { nowMs }
        mediaDelegate.onActivated(session, mediaSession)
        // Never played: not in playingMediaSessions.
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.SEEK_FORWARD)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(500.0, 20.0, 1.0))
        nowMs += 30_000

        mediaDelegate.dispatchTransportCommand(TransportCommand.SEEK_FORWARD)

        verify { mediaSession.seekTo(30.0, false) }
    }

    @Test
    fun `seekBy carries the caller's magnitude through to execution`() {
        // The mediaSeekBy contract: ±5 s requests land ±5 s, not re-expanded
        // to the default increment (scan round 1).
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.SEEK_FORWARD or MediaSession.Feature.SEEK_BACKWARD)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(500.0, 100.0, 1.0))

        mediaDelegate.dispatchTransportCommand(TransportCommand.seekBy(5000))
        verify { mediaSession.seekTo(105.0, false) }

        // The first seek's commanded target is the new anchor: the rewind
        // measures from 105, not the stale published 100 (scan round 3 —
        // accumulation is what makes hold-to-seek advance at all).
        mediaDelegate.dispatchTransportCommand(TransportCommand.seekBy(-5000))
        verify { mediaSession.seekTo(100.0, false) }
    }

    @Test
    fun `pause-resume without a fresh position report does not count the paused window`() {
        // Scan round 2: play at position 10, pause at ~12, sit paused a
        // minute, resume, seek back. The element is at ~13 — the rewind
        // must land at 3. Counting the paused minute as playback inflates
        // the base past 70, and the "backward" seek jumps forward.
        var nowMs = 100_000L
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null) { nowMs }
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.SEEK_BACKWARD)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(500.0, 10.0, 1.0))
        nowMs += 2_000
        mediaDelegate.onPause(session, mediaSession)
        nowMs += 60_000
        mediaDelegate.onPlay(session, mediaSession)
        nowMs += 1_000

        mediaDelegate.dispatchTransportCommand(TransportCommand.SEEK_BACK)

        verify { mediaSession.seekTo(3.0, false) }
    }

    @Test
    fun `paused seeks measure from the frozen position — halting playback halts the anchor`() {
        var nowMs = 100_000L
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null) { nowMs }
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.SEEK_FORWARD)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(500.0, 10.0, 1.0))
        nowMs += 2_000
        mediaDelegate.onPause(session, mediaSession)
        nowMs += 60_000

        mediaDelegate.dispatchTransportCommand(TransportCommand.SEEK_FORWARD)

        // Frozen at 12 after 2 s of playback; the paused minute adds nothing.
        verify { mediaSession.seekTo(22.0, false) }
    }

    @Test
    fun `duplicate play while already playing does not discard elapsed playback`() {
        // Scan round 3: media playing at position 10 advances for 30 s of
        // wall time — real position ~40. A duplicate onPlay must not
        // re-anchor the clock: the extrapolation has been legitimately
        // counting that time, and resetting the reference would make the
        // next forward seek land behind the element.
        var nowMs = 100_000L
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null) { nowMs }
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.SEEK_FORWARD)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(500.0, 10.0, 1.0))
        nowMs += 30_000
        mediaDelegate.onPlay(session, mediaSession) // duplicate — no halt in between

        mediaDelegate.dispatchTransportCommand(TransportCommand.SEEK_FORWARD)

        // Correct: base 40 → target 50. Unguarded re-anchor: base 10 → target 20.
        verify { mediaSession.seekTo(50.0, false) }
    }

    @Test
    fun `consecutive seeks accumulate without waiting for republication`() {
        // Hold-to-seek: key repeats fire faster than gecko republishes
        // position after a seek. The commanded target becomes the new
        // anchor, so the second repeat steps from where the first one
        // landed instead of targeting the same position again.
        var nowMs = 100_000L
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null) { nowMs }
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.SEEK_FORWARD)
        mediaDelegate.onPositionState(session, mediaSession, TestPositionState(500.0, 10.0, 1.0))

        mediaDelegate.dispatchTransportCommand(TransportCommand.SEEK_FORWARD)
        verify { mediaSession.seekTo(20.0, false) }

        mediaDelegate.dispatchTransportCommand(TransportCommand.SEEK_FORWARD)
        verify { mediaSession.seekTo(30.0, false) }
    }

    @Test
    fun `seek without published position is a no-op — a baseless relative seek is noise, not input`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.SEEK_FORWARD)

        mediaDelegate.dispatchTransportCommand(TransportCommand.SEEK_FORWARD)

        verify(exactly = 0) { mediaSession.seekTo(any(), any()) }
    }

    @Test
    fun `seekTo converts milliseconds to seconds for the GeckoView control`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.SEEK_TO)

        mediaDelegate.dispatchTransportCommand(TransportCommand.seekTo(90_000L))

        // Exact, never approximate: a one-shot absolute seek names a
        // position — the fast flag would let pages land at a nearby
        // keyframe instead (review round 1).
        verify { mediaSession.seekTo(90.0, false) }
    }

    @Test
    fun `transport command with no active media session is a no-op`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)

        mediaDelegate.dispatchTransportCommand(TransportCommand.PLAY)

        verify(exactly = 0) { mediaSession.play() }
        verify(exactly = 0) { module.sendViewEvent(any(), any(), any()) }
    }

    // --- Host interception lifecycle (review round 1, F4) ---

    @Test
    fun `intercepted command is emitted but never executed by default`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.PAUSE)
        mediaDelegate.interceptedCommands = setOf("pause")

        mediaDelegate.dispatchTransportCommand(TransportCommand.PAUSE)

        // Positive control: the emission half of interception works — the
        // host hears the key — while the default execution is suppressed.
        verify {
            module.sendViewEvent(
                testViewId,
                "onMediaSessionAction",
                match<WritableMap> {
                    it.getString("action") == "transportcommand" &&
                        it.getString("command") == "pause"
                },
            )
        }
        verify(exactly = 0) { mediaSession.pause() }
    }

    @Test
    fun `detachFromView clears interception so keys execute by default again`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onFeatures(session, mediaSession, MediaSession.Feature.PAUSE)
        mediaDelegate.interceptedCommands = setOf("pause")

        mediaDelegate.dispatchTransportCommand(TransportCommand.PAUSE)
        verify(exactly = 0) { mediaSession.pause() }

        mediaDelegate.detachFromView()
        // Interception is view-scoped: with the view gone there is no host
        // to handle the key, so suppressing the default would swallow it.
        assertEquals(emptySet<String>(), mediaDelegate.interceptedCommands)

        mediaDelegate.dispatchTransportCommand(TransportCommand.PAUSE)
        verify { mediaSession.pause() }
    }

    // --- Vehicle UX restriction enforcement (v0.4 pause-preserve) ---

    @Test
    fun `play while restricted is paused back and never enters playing bookkeeping`() {
        mediaDelegate = MediaDelegate(context, module, true, testViewId, null)
        GeckoSessionManager.setPlaybackAllowed(false)

        mediaDelegate.onPlay(session, mediaSession)

        // Paused straight back through the MediaSession control primitive.
        verify { mediaSession.pause() }
        // No focus taken for a play that never stood — it would never be
        // returned, since no pause event follows the suppression.
        verify(exactly = 0) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        // The host never sees the phantom play.
        verify(exactly = 0) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `activation while restricted enforces pause but keeps activation bookkeeping`() {
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)
        GeckoSessionManager.setPlaybackAllowed(false)

        mediaDelegate.onActivated(session, mediaSession)

        // Autoplaying media can activate already playing — enforce without
        // reasoning about the race.
        verify { mediaSession.pause() }
        // Activation itself is playback-neutral: position and metadata may
        // still publish for a paused-but-active session, so the host is told.
        verify { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `platform transport commands are swallowed while restricted`() {
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)
        GeckoSessionManager.setPlaybackAllowed(false)

        mediaDelegate.dispatchTransportCommand(TransportCommand.PLAY)

        // Neither executed nor emitted — the command never happened.
        verify(exactly = 0) { mediaSession.play() }
        verify(exactly = 0) { module.sendViewEvent(any(), any(), any()) }
    }

    @Test
    fun `pauseActiveMedia pauses playing and activated sessions`() {
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)
        val other: MediaSession = mockk(relaxed = true)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onPlay(session, mediaSession)
        mediaDelegate.onActivated(session, other)

        mediaDelegate.pauseActiveMedia()

        verify { mediaSession.pause() }
        verify { other.pause() }
    }

    @Test
    fun `lifting restriction re-arms playback — enforcement positive control`() {
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)
        GeckoSessionManager.setPlaybackAllowed(false)
        mediaDelegate.onPlay(session, mediaSession)
        verify { mediaSession.pause() }
        verify(exactly = 0) { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }

        GeckoSessionManager.setPlaybackAllowed(true)
        mediaDelegate.onPlay(session, mediaSession)

        // The same event now flows normally — the suppression was the gate,
        // not some permanent poisoning of the delegate.
        verify { module.sendViewEvent(testViewId, "onMediaSessionAction", any()) }
    }

    @Test
    fun `non-media module surface stays ungated — regression pin for pause-preserve`() {
        // Documented by absence: this class drives delegate paths with the
        // gate closed in the tests above, and navigation/eval/snapshot are
        // pinned ungated in GeckoViewModuleTest/WebExtensionTest. The pin
        // here: enforcement touches playback state only, never the session.
        mediaDelegate = MediaDelegate(context, module, false, testViewId, null)
        GeckoSessionManager.setPlaybackAllowed(false)
        mediaDelegate.onPlay(session, mediaSession)

        verify(exactly = 0) { session.close() }
    }

    // --- Host-supplied artwork state machine (A2) ---
    // The contract of docs/DESIGN-artwork-override.md pinned end to end:
    // invariant A (drop at every track-context boundary), guard exactness,
    // one-shot pending, and the never-fetch construction rule. Metadata is
    // final with a protected constructor; reflection builds real instances —
    // the honest object, not a mock that could drift from GeckoView's shape.

    private fun artworkMetadata(
        title: String?, artist: String?, album: String?,
        artwork: org.mozilla.geckoview.Image? = null
    ): MediaSession.Metadata {
        val ctor = Class.forName("org.mozilla.geckoview.MediaSession\$Metadata")
            .getDeclaredConstructor(
                String::class.java, String::class.java, String::class.java,
                Class.forName("org.mozilla.geckoview.Image")
            )
        ctor.isAccessible = true
        return ctor.newInstance(title, artist, album, artwork) as MediaSession.Metadata
    }

    private val artworkBytes = byteArrayOf(1, 2, 3, 4)

    private fun activatedDelegate(): MediaDelegate {
        val d = MediaDelegate(context, module, false, testViewId, null)
        d.onActivated(session, mediaSession)
        return d
    }

    @Test
    fun `unguarded supply applies immediately against active media`() {
        mediaDelegate = activatedDelegate()
        val applied = mediaDelegate.setMediaArtwork(artworkBytes, null)
        org.junit.Assert.assertTrue(applied)
        org.junit.Assert.assertArrayEquals(artworkBytes, mediaDelegate.currentArtwork())
    }

    @Test
    fun `invariant A - applied artwork drops at any metadata event`() {
        mediaDelegate = activatedDelegate()
        mediaDelegate.setMediaArtwork(artworkBytes, null)
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("T", "A", "Al"))
        org.junit.Assert.assertNull(mediaDelegate.currentArtwork())
    }

    @Test
    fun `invariant A - applied artwork drops even when metadata strings are unchanged`() {
        // No latching (design Q3): a duplicate metadata event for the same
        // track still clears — re-supply rides the host's event stream.
        mediaDelegate = activatedDelegate()
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("T", "A", "Al"))
        mediaDelegate.setMediaArtwork(artworkBytes, MediaDelegate.ArtworkGuard(title = "T"))
        org.junit.Assert.assertNotNull(mediaDelegate.currentArtwork())
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("T", "A", "Al"))
        org.junit.Assert.assertNull(mediaDelegate.currentArtwork())
    }

    @Test
    fun `invariant A - applied artwork drops at deactivation`() {
        mediaDelegate = activatedDelegate()
        mediaDelegate.setMediaArtwork(artworkBytes, null)
        mediaDelegate.onDeactivated(session, mediaSession)
        org.junit.Assert.assertNull(mediaDelegate.currentArtwork())
    }

    @Test
    fun `invariant A - applied artwork drops at a new activation`() {
        mediaDelegate = activatedDelegate()
        mediaDelegate.setMediaArtwork(artworkBytes, null)
        val other: MediaSession = mockk(relaxed = true)
        mediaDelegate.onActivated(session, other)
        org.junit.Assert.assertNull(mediaDelegate.currentArtwork())
    }

    @Test
    fun `artwork binding expires at a boundary even with unchanged metadata`() {
        // Scan round 2 regression pin: the binding equality must see every
        // invariant-A boundary, including a duplicate metadata event whose
        // strings are identical — the triple alone cannot identity a track
        // context, so coincidence must not keep a captured binding alive.
        mediaDelegate = activatedDelegate()
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("T", "A", "Al"))
        val binding = mediaDelegate.activeArtworkBinding()
        org.junit.Assert.assertNotNull(binding)
        org.junit.Assert.assertTrue(mediaDelegate.isArtworkBindingCurrent(binding!!))

        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("T", "A", "Al"))
        org.junit.Assert.assertFalse(mediaDelegate.isArtworkBindingCurrent(binding))
    }

    @Test
    fun `artwork binding expires at deactivation and reactivation`() {
        mediaDelegate = activatedDelegate()
        val binding = mediaDelegate.activeArtworkBinding()!!
        mediaDelegate.onDeactivated(session, mediaSession)
        org.junit.Assert.assertFalse(mediaDelegate.isArtworkBindingCurrent(binding))
    }

    @Test
    fun `artwork binding is stable without a boundary`() {
        // The negative control: position-only updates and quiet playback
        // must not expire in-flight supplies — the reference re-supply flow
        // depends on bindings surviving ordinary playback time.
        mediaDelegate = activatedDelegate()
        val binding = mediaDelegate.activeArtworkBinding()!!
        org.junit.Assert.assertTrue(mediaDelegate.isArtworkBindingCurrent(binding))
    }

    @Test
    fun `guarded supply matching current metadata applies immediately`() {
        mediaDelegate = activatedDelegate()
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("T", "A", "Al"))
        val applied = mediaDelegate.setMediaArtwork(
            artworkBytes, MediaDelegate.ArtworkGuard(title = "T", artist = "A")
        )
        org.junit.Assert.assertTrue(applied)
        org.junit.Assert.assertArrayEquals(artworkBytes, mediaDelegate.currentArtwork())
    }

    @Test
    fun `guarded supply mismatching current metadata pends - nothing displays`() {
        mediaDelegate = activatedDelegate()
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("T", "A", "Al"))
        val applied = mediaDelegate.setMediaArtwork(
            artworkBytes, MediaDelegate.ArtworkGuard(title = "Other")
        )
        org.junit.Assert.assertFalse(applied)
        org.junit.Assert.assertNull(mediaDelegate.currentArtwork())
    }

    @Test
    fun `guard matching is case-sensitive and exact`() {
        mediaDelegate = activatedDelegate()
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("Title", "A", "Al"))
        val applied = mediaDelegate.setMediaArtwork(
            artworkBytes, MediaDelegate.ArtworkGuard(title = "title")
        )
        org.junit.Assert.assertFalse(applied)
    }

    @Test
    fun `guard constrains only supplied fields`() {
        mediaDelegate = activatedDelegate()
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("T", "A", "Al"))
        val applied = mediaDelegate.setMediaArtwork(
            artworkBytes, MediaDelegate.ArtworkGuard(album = "Al")
        )
        org.junit.Assert.assertTrue(applied)
    }

    @Test
    fun `guard mismatching a null metadata field never matches`() {
        // The publisher published no artist: a guard naming one cannot match —
        // fail-to-none even against absence.
        mediaDelegate = activatedDelegate()
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("T", null, "Al"))
        val applied = mediaDelegate.setMediaArtwork(
            artworkBytes, MediaDelegate.ArtworkGuard(artist = "A")
        )
        org.junit.Assert.assertFalse(applied)
    }

    @Test
    fun `pending supply promotes at the matching metadata event - the pre-supply flow`() {
        // Launcher-host flow: the host knows the upcoming track's identity,
        // supplies before the publisher's metadata event lands, and the
        // artwork applies the instant it does — zero flicker.
        mediaDelegate = activatedDelegate()
        val applied = mediaDelegate.setMediaArtwork(
            artworkBytes, MediaDelegate.ArtworkGuard(title = "Next Track", artist = "Artist")
        )
        org.junit.Assert.assertFalse(applied) // pending, not applied
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("Next Track", "Artist", "Al"))
        org.junit.Assert.assertArrayEquals(artworkBytes, mediaDelegate.currentArtwork())
    }

    @Test
    fun `pending supply is one-shot - mismatching event drops it permanently`() {
        mediaDelegate = activatedDelegate()
        mediaDelegate.setMediaArtwork(
            artworkBytes, MediaDelegate.ArtworkGuard(title = "Next Track")
        )
        // The track that arrives is not the guarded one: the supply dies here.
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("Different", "A", "Al"))
        org.junit.Assert.assertNull(mediaDelegate.currentArtwork())
        // Even a later event that WOULD have matched cannot resurrect it —
        // an unbounded-lifetime pending supply would be wrong-artwork by
        // coincidence, the exact hazard the one-shot rule removes.
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("Next Track", "A", "Al"))
        org.junit.Assert.assertNull(mediaDelegate.currentArtwork())
    }

    @Test
    fun `pending supply survives activation and deactivation`() {
        // Pending binds to metadata identity, not element lifetime — the
        // pre-supply flow spans element activation by construction.
        mediaDelegate = activatedDelegate()
        mediaDelegate.setMediaArtwork(
            artworkBytes, MediaDelegate.ArtworkGuard(title = "Next Track")
        )
        mediaDelegate.onDeactivated(session, mediaSession)
        mediaDelegate.onActivated(session, mediaSession)
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("Next Track", "A", "Al"))
        org.junit.Assert.assertArrayEquals(artworkBytes, mediaDelegate.currentArtwork())
    }

    @Test
    fun `a new supply replaces a pending one`() {
        mediaDelegate = activatedDelegate()
        mediaDelegate.setMediaArtwork(artworkBytes, MediaDelegate.ArtworkGuard(title = "Never"))
        val replacement = byteArrayOf(9, 9, 9)
        mediaDelegate.setMediaArtwork(replacement, null)
        org.junit.Assert.assertArrayEquals(replacement, mediaDelegate.currentArtwork())
        // And the original guard cannot fire anymore.
        mediaDelegate.onMetadata(session, mediaSession, artworkMetadata("Never", "A", "Al"))
        org.junit.Assert.assertNull(mediaDelegate.currentArtwork())
    }

    @Test
    fun `clearMediaArtwork drops applied artwork`() {
        mediaDelegate = activatedDelegate()
        mediaDelegate.setMediaArtwork(artworkBytes, null)
        mediaDelegate.clearMediaArtwork()
        org.junit.Assert.assertNull(mediaDelegate.currentArtwork())
    }

    @Test
    fun `page-published artwork is never touched even while a host supply is applied`() {
        // The review-round pin, carried forward and strengthened per the A1
        // test plan: metadata arrives carrying a page-published artwork
        // object whose every method throws — any decode, size probe, or
        // fetch against it fails this test. The host supply meanwhile drops
        // per invariant A: nothing page-derived is anywhere in the outcome.
        mediaDelegate = activatedDelegate()
        mediaDelegate.setMediaArtwork(artworkBytes, null)
        org.junit.Assert.assertNotNull(mediaDelegate.currentArtwork())
        val hostileImage: org.mozilla.geckoview.Image = mockk() // strict: any call throws
        mediaDelegate.onMetadata(
            session, mediaSession, artworkMetadata("T", "A", "Al", hostileImage)
        )
        org.junit.Assert.assertNull(mediaDelegate.currentArtwork())
    }
}
