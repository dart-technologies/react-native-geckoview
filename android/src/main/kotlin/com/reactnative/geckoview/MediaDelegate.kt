package com.reactnative.geckoview

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.facebook.react.bridge.Arguments
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession

/**
 * Handles media session events from GeckoView.
 * Implements MediaSession.Delegate to receive playback state changes and
 * manages audio focus acquisition and release based on playback state.
 * 
 * Audio handling is OPT-IN via the handleAudioFocus parameter.
 */
class MediaDelegate(
    context: Context,
    module: GeckoViewModule,
    handleAudioFocus: Boolean = false,
    viewId: Int = 0
) : MediaSession.Delegate {

    // The application's AudioManager, not one scoped to the view's Activity:
    // this delegate stays with its pooled session after the view is dropped
    // (see [detachFromView]).
    private val audioManager: AudioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    // The view this delegate reports to ([attachToView]); the module is null
    // while no view shows the session.
    private var module: GeckoViewModule? = module
    private var viewId: Int = viewId
    private var handleAudioFocus: Boolean = handleAudioFocus

    // Every MediaSession currently playing, not just the latest: one page can
    // surface several media elements, and keying state to only the most recent
    // abandons audio focus when any one of them pauses — leaving the rest
    // audible with no duck/loss handling while the OS hands focus elsewhere.
    private val playingMediaSessions = mutableSetOf<MediaSession>()
    // Muted for a duck, until focus comes back or the request is given up.
    private val duckedMediaSessions = mutableSetOf<MediaSession>()
    // The media sessions between onActivated and onDeactivated, so a view
    // that binds the session later can be told ([attachToView]). Tracked per
    // session like playback: one deactivating must not hide another still
    // active.
    private val activatedMediaSessions = mutableSetOf<MediaSession>()
    private var focusRequest: AudioFocusRequest? = null

    /**
     * Per-media-session state consumed from the full delegate surface.
     * Keyed by [MediaSession] so one deactivating element cannot hide
     * another's state — the same correctness rule as playback tracking.
     */
    internal data class MediaSessionState(
        var features: Long = 0,
        var positionState: MediaSession.PositionState? = null,
        var artworkAvailable: Boolean = false,
        var fullscreen: Boolean = false,
        var elementMetadata: MediaSession.ElementMetadata? = null,
        var audioSessionType: String? = null
    )

    // Lives until the media session deactivates or the owning GeckoSession
    // closes: pause and stop are position-preserving transitions, not the end
    // of the element's capabilities or metadata.
    internal val mediaSessionStates = mutableMapOf<MediaSession, MediaSessionState>()

    private fun stateFor(mediaSession: MediaSession): MediaSessionState =
        mediaSessionStates.getOrPut(mediaSession) { MediaSessionState() }

    // Internal so tests can deliver focus changes.
    internal val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                GeckoLog.d(TAG, "Audio focus gained")
                endDuck()
            }
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                GeckoLog.d(TAG, "Audio focus lost")
                // Copy: a pause can re-enter this delegate through onPause.
                playingMediaSessions.toList().forEach { it.pause() }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                GeckoLog.d(TAG, "Audio focus ducked")
                playingMediaSessions.forEach {
                    it.muteAudio(true)
                    duckedMediaSessions.add(it)
                }
            }
        }
    }

    override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
        GeckoLog.d(TAG, "onPlay called for MediaSession")
        // GeckoView posts media events to the UI thread, and a closed session
        // keeps its delegates, so a play sent just before the library closes
        // the session (closeSession, shutdown, the playback gate) can run
        // after the close. Focus taken then would never be given back:
        // [release] has already run, and no pause or stop follows.
        if (!session.isOpen) return
        // Focus is requested on the transition into playing: the request is
        // held for as long as anything plays, and re-requesting for every
        // additional media element would interrupt other audio for nothing.
        val wasEmpty = playingMediaSessions.isEmpty()
        playingMediaSessions.add(mediaSession)
        // A duck in progress covers everything playing, including media that
        // only starts or resumes now: otherwise it would blast at full volume
        // over whatever the user is being ducked for.
        if (duckedMediaSessions.isNotEmpty()) {
            mediaSession.muteAudio(true)
            duckedMediaSessions.add(mediaSession)
        }

        if (handleAudioFocus && wasEmpty) {
            requestAudioFocus()
        }

        val params = Arguments.createMap().apply {
            putString("action", "play")
        }
        module?.sendViewEvent(viewId, "onMediaSessionAction", params)
    }

    override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
        GeckoLog.d(TAG, "onPause called for MediaSession")
        unplay(mediaSession)

        if (handleAudioFocus && playingMediaSessions.isEmpty()) {
            abandonAudioFocus()
        }

        val params = Arguments.createMap().apply {
            putString("action", "pause")
        }
        module?.sendViewEvent(viewId, "onMediaSessionAction", params)
    }

    override fun onStop(session: GeckoSession, mediaSession: MediaSession) {
        GeckoLog.d(TAG, "onStop called for MediaSession")
        unplay(mediaSession)

        if (handleAudioFocus && playingMediaSessions.isEmpty()) {
            abandonAudioFocus()
        }

        val params = Arguments.createMap().apply {
            putString("action", "stop")
        }
        module?.sendViewEvent(viewId, "onMediaSessionAction", params)
    }

    override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
        GeckoLog.d(TAG, "onActivated called for MediaSession")
        // Likewise for a late activation: the view still showing the closed
        // session would be told its media is active.
        if (!session.isOpen) return
        activatedMediaSessions.add(mediaSession)
        // Don't request focus on activation, wait for actual play event
        val params = Arguments.createMap().apply {
            putString("action", "activated")
        }
        module?.sendViewEvent(viewId, "onMediaSessionAction", params)
    }

    override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
        GeckoLog.d(TAG, "onDeactivated called for MediaSession")
        unplay(mediaSession)
        activatedMediaSessions.remove(mediaSession)
        mediaSessionStates.remove(mediaSession)

        if (handleAudioFocus && playingMediaSessions.isEmpty()) {
            abandonAudioFocus()
        }

        val params = Arguments.createMap().apply {
            putString("action", "deactivated")
        }
        module?.sendViewEvent(viewId, "onMediaSessionAction", params)
    }

    override fun onMetadata(
        session: GeckoSession,
        mediaSession: MediaSession,
        meta: MediaSession.Metadata
    ) {
        GeckoLog.d(TAG, "onMetadata called")
        // D2: the host is told whether the page published artwork rather than
        // left to guess from missing fields. The artwork image itself is not
        // bridged — conversion and transport are the artwork pipeline's job.
        stateFor(mediaSession).artworkAvailable = meta.artwork != null
        val params = Arguments.createMap().apply {
            putString("action", "metadata")
            putString("title", meta.title)
            putString("artist", meta.artist)
            putString("album", meta.album)
            putBoolean("artworkAvailable", meta.artwork != null)
        }
        module?.sendViewEvent(viewId, "onMediaSessionAction", params)
    }

    override fun onPositionState(
        session: GeckoSession,
        mediaSession: MediaSession,
        positionState: MediaSession.PositionState
    ) {
        // Evented, never polled: GeckoView emits on transitions, so position
        // reporting carries no idle cost (PRD F3).
        stateFor(mediaSession).positionState = positionState
        val params = Arguments.createMap().apply {
            putString("action", "positionstate")
            putDouble("position", positionState.position)
            putDouble("duration", positionState.duration)
            putDouble("playbackRate", positionState.playbackRate)
        }
        module?.sendViewEvent(viewId, "onMediaSessionAction", params)
    }

    override fun onFeatures(session: GeckoSession, mediaSession: MediaSession, features: Long) {
        stateFor(mediaSession).features = features
        // Decoded into booleans so hosts never touch the bitmask; the raw
        // mask rides along for forward compatibility with future features.
        val params = Arguments.createMap().apply {
            putString("action", "features")
            putDouble("features", features.toDouble())
            putBoolean("canPlay", features and MediaSession.Feature.PLAY != 0L)
            putBoolean("canPause", features and MediaSession.Feature.PAUSE != 0L)
            putBoolean("canStop", features and MediaSession.Feature.STOP != 0L)
            putBoolean("canSeekTo", features and MediaSession.Feature.SEEK_TO != 0L)
            putBoolean("canSeekForward", features and MediaSession.Feature.SEEK_FORWARD != 0L)
            putBoolean("canSeekBackward", features and MediaSession.Feature.SEEK_BACKWARD != 0L)
            putBoolean("canSkipAd", features and MediaSession.Feature.SKIP_AD != 0L)
            putBoolean("canNextTrack", features and MediaSession.Feature.NEXT_TRACK != 0L)
            putBoolean("canPreviousTrack", features and MediaSession.Feature.PREVIOUS_TRACK != 0L)
        }
        module?.sendViewEvent(viewId, "onMediaSessionAction", params)
    }

    override fun onFullscreen(
        session: GeckoSession,
        mediaSession: MediaSession,
        fullscreen: Boolean,
        elementMetadata: MediaSession.ElementMetadata?
    ) {
        // Consumed internally for now: the fullscreen surface design is v0.4
        // scope, and emitting a premature event shape would lock it in.
        stateFor(mediaSession).apply {
            this.fullscreen = fullscreen
            this.elementMetadata = elementMetadata
        }
    }

    override fun onAudioSessionTypeChanged(
        session: GeckoSession,
        mediaSession: MediaSession,
        audioSessionType: String
    ) {
        // Likewise internal-only: focus-policy refinement is v0.4 scope.
        stateFor(mediaSession).audioSessionType = audioSessionType
    }

    /**
     * Give up audio focus and forget the active media session. Called when the
     * session that owns this delegate closes mid-playback, including when
     * GeckoView closed it itself: no onPause/onStop is guaranteed to arrive
     * afterwards, so focus taken in [onPlay] would otherwise be held until the
     * process dies. A play or activation delivered after the close is ignored.
     */
    fun release() {
        playingMediaSessions.clear()
        duckedMediaSessions.clear()
        activatedMediaSessions.clear()
        mediaSessionStates.clear()
        if (handleAudioFocus) {
            abandonAudioFocus()
        }
        focusRequest = null
    }

    /**
     * Stop tracking [mediaSession] as playing. A session muted for a duck is
     * unmuted first: the mute is a property of the media session itself and
     * would otherwise survive into its next playback, long after the duck it
     * belonged to.
     */
    private fun unplay(mediaSession: MediaSession) {
        playingMediaSessions.remove(mediaSession)
        if (duckedMediaSessions.remove(mediaSession)) {
            mediaSession.muteAudio(false)
        }
    }

    /**
     * The view was dropped, but its pooled session stays open. Keep handling
     * the session's audio focus (hold it while the page plays, pause the page
     * on a loss) until the session closes ([release]) or another view binds it
     * ([attachToView]); stop sending events.
     */
    fun detachFromView() {
        module = null
    }

    /**
     * Report to the view that now binds this delegate's session, and tell it
     * what it missed: that the page's media session is active, and that it is
     * playing. Focus held for media still playing stays held, with no new
     * request that would interrupt other audio; [setHandleAudioFocus] applies
     * the view's own setting.
     */
    fun attachToView(module: GeckoViewModule, viewId: Int) {
        this.module = module
        this.viewId = viewId
        if (activatedMediaSessions.isNotEmpty()) sendAction("activated")
        if (playingMediaSessions.isNotEmpty()) sendAction("play")
    }

    /**
     * Apply the bound view's `handleAudioFocus`: take focus for media already
     * playing, or give it up. Nothing changes when the setting is the same.
     */
    fun setHandleAudioFocus(enabled: Boolean) {
        if (enabled == handleAudioFocus) return
        handleAudioFocus = enabled
        if (!enabled) {
            abandonAudioFocus()
            focusRequest = null
        } else if (playingMediaSessions.isNotEmpty()) {
            requestAudioFocus()
        }
    }

    private fun sendAction(action: String) {
        val params = Arguments.createMap().apply {
            putString("action", action)
        }
        module?.sendViewEvent(viewId, "onMediaSessionAction", params)
    }

    private fun requestAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Abandon any existing request to prevent leaks
            focusRequest?.let {
                endDuck()
                audioManager.abandonAudioFocusRequest(it)
            }

            val playbackAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            
            val newFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(playbackAttributes)
                // On the UI thread, where GeckoView calls this delegate. Without
                // a Handler, changes arrive on the looper of whichever thread
                // first created the application's AudioManager.
                .setOnAudioFocusChangeListener(audioFocusChangeListener, Handler(Looper.getMainLooper()))
                .build()
            
            focusRequest = newFocusRequest

            val result = audioManager.requestAudioFocus(newFocusRequest)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                GeckoLog.d(TAG, "Audio focus granted")
            } else {
                GeckoLog.w(TAG, "Audio focus request denied")
            }
        } else {
            @Suppress("DEPRECATION")
            val result = audioManager.requestAudioFocus(
                audioFocusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                GeckoLog.d(TAG, "Audio focus granted")
            } else {
                GeckoLog.w(TAG, "Audio focus request denied")
            }
        }
    }

    /**
     * Unmute media muted for a duck. A request that is given up never gets
     * the AUDIOFOCUS_GAIN that would, so the page would stay silent.
     */
    private fun endDuck() {
        duckedMediaSessions.forEach { it.muteAudio(false) }
        duckedMediaSessions.clear()
    }

    private fun abandonAudioFocus() {
        endDuck()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let {
                audioManager.abandonAudioFocusRequest(it)
                GeckoLog.d(TAG, "Audio focus abandoned")
            }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusChangeListener)
            GeckoLog.d(TAG, "Audio focus abandoned")
        }
    }

    companion object {
        private const val TAG = "MediaDelegate"

        /**
         * GeckoView closed [session] itself because its content process died;
         * no pause or stop follows, so give up the focus held for its media.
         */
        fun releaseFor(session: GeckoSession) {
            (session.mediaSessionDelegate as? MediaDelegate)?.release()
        }
    }
}
