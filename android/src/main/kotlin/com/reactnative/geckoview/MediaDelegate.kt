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
    viewId: Int = 0,
    // Null disables the platform bridge. Injectable because Robolectric
    // cannot construct framework media sessions — production always takes
    // the default.
    private val platformSessionFactory: ((Context, GeckoMediaPlayer) -> androidx.media3.session.MediaSession)? = DEFAULT_PLATFORM_SESSION_FACTORY,
    // Wall-clock seam for position extrapolation — production always takes
    // the default; SystemClock is not controllable under Robolectric. Same
    // pattern as GeckoMediaPlayer's clock.
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }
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
        // Extrapolation anchor: a position the element verifiably occupied,
        // and the wall-clock time it occupied it. Seeks measure their delta
        // from the anchor advanced through playing time only — the snapshot
        // alone is a lagging position (scan round 1), and wall time spent
        // paused is not playback (scan round 2). GeckoView's republish
        // cadence on transitions is not contractual, so the anchor is
        // maintained correct-by-construction at every transition the
        // delegate can see rather than assumed fresh.
        var anchorPositionS: Double = 0.0,
        var anchorRealtimeMs: Long = 0,
        var fullscreen: Boolean = false,
        var elementMetadata: MediaSession.ElementMetadata? = null,
        var audioSessionType: String? = null,
        var metadataTitle: String? = null,
        var metadataArtist: String? = null,
        var metadataAlbum: String? = null
    )

    // Lives until the media session deactivates or the owning GeckoSession
    // closes: pause and stop are position-preserving transitions, not the end
    // of the element's capabilities or metadata.
    internal val mediaSessionStates = mutableMapOf<MediaSession, MediaSessionState>()

    // --- Host-supplied artwork (A2 — docs/DESIGN-artwork-override.md) ---

    /**
     * Optional identity constraint attached to a supply: every non-null
     * field must exact-match (case-sensitive) the metadata it is evaluated
     * against, or the artwork is not applied. Mismatch always fails to
     * no-artwork — brittleness against publisher-controlled strings is a
     * cosmetic cost, never a wrong-artwork risk. An all-null guard is no
     * constraint at all, indistinguishable from unguarded supply.
     */
    internal data class ArtworkGuard(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null
    ) {
        fun matches(title: String?, artist: String?, album: String?): Boolean =
            (this.title == null || this.title == title) &&
                (this.artist == null || this.artist == artist) &&
                (this.album == null || this.album == album)
    }

    internal data class ArtworkSupply(
        val bytes: ByteArray,
        val guard: ArtworkGuard?
    ) {
        override fun equals(other: Any?): Boolean =
            other is ArtworkSupply && bytes.contentEquals(other.bytes) && guard == other.guard
        override fun hashCode(): Int = bytes.contentHashCode() * 31 + (guard?.hashCode() ?: 0)
    }

    // One supply slot — latest supply wins, replacing applied and pending
    // alike. [artworkApplied] distinguishes the two states of the slot:
    // applied means the platform surface carries the bytes now; pending
    // means the guard did not match at supply time and the supply waits
    // for exactly one metadata event (the pre-supply flow: a launcher host
    // driving its own catalog knows the upcoming track's identity before
    // the publisher's metadata event lands). Pending never survives its
    // one evaluation — a supply held across unbounded events would be a
    // wrong-artwork risk keyed to coincidence.
    private var artworkSupply: ArtworkSupply? = null
    private var artworkApplied: Boolean = false

    /**
     * Identity of the track an unguarded supply binds to at supply time:
     * the active session plus its metadata triple. Unguarded semantics are
     * "whatever is current NOW", and NOW ends the moment the track context
     * moves — a resolution that outlives the context must not apply, or
     * invariant A is silently violated across the async boundary (scan
     * round 1). Session identity is part of the equality so a session
     * swap can never coincide into a false match. Guarded supply needs no
     * binding: the guard is re-evaluated fresh at apply time and carries
     * its own correctness across arbitrary delays.
     */
    internal data class ArtworkBinding(
        val session: MediaSession,
        val title: String?,
        val artist: String?,
        val album: String?,
        val boundaryGeneration: Long
    )

    /** The current binding context, or null when nothing is active. */
    internal fun activeArtworkBinding(): ArtworkBinding? {
        val active = activeMediaSession() ?: return null
        val state = mediaSessionStates[active]
        return ArtworkBinding(
            active,
            state?.metadataTitle,
            state?.metadataArtist,
            state?.metadataAlbum,
            artworkBoundaryGeneration
        )
    }

    // Invariant-A boundary counter. The metadata triple alone cannot
    // identity a track context: a track change — or a duplicate metadata
    // event, which invariant A treats as a boundary equally — can carry
    // metadata identical to what preceded it, and a coincidence-blind
    // binding would let a late load install artwork the boundary already
    // invalidated (scan round 2). The counter makes every boundary
    // visible to the equality regardless of what the publisher strings
    // happen to be. Guarded supplies never consult it — the guard is
    // their binding, correct across arbitrary boundaries by design.
    private var artworkBoundaryGeneration: Long = 0

    /** True while the captured binding still describes the live context.
     * Checked on the completion hop immediately before application — both
     * run inside the same UI-thread task, so check-and-apply are atomic
     * with respect to every track-boundary mutation. */
    internal fun isArtworkBindingCurrent(binding: ArtworkBinding): Boolean =
        activeArtworkBinding() == binding

    /**
     * Records a host artwork supply and evaluates it immediately against
     * the active session's current metadata. Returns true when the artwork
     * applied (is displayed from this invalidation onward), false when it
     * is pending its one metadata event. Unguarded supply always applies
     * here — the module rejects unguarded supply while nothing is active,
     * so applying-to-nothing is unreachable from the public surface.
     * UI-thread confined with the rest of the delegate state.
     */
    internal fun setMediaArtwork(bytes: ByteArray, guard: ArtworkGuard?): Boolean {
        artworkSupply = ArtworkSupply(bytes, guard)
        artworkApplied = guard == null || activeMetadataMatches(guard)
        invalidatePlatformState()
        return artworkApplied
    }

    internal fun clearMediaArtwork() {
        artworkSupply = null
        artworkApplied = false
        invalidatePlatformState()
    }

    /** The bytes the platform surface should carry, or null — the only
     * read the player needs. Never applied means never displayed. */
    internal fun currentArtwork(): ByteArray? =
        if (artworkApplied) artworkSupply?.bytes else null

    private fun activeMetadataMatches(guard: ArtworkGuard): Boolean {
        val active = activeMediaSession() ?: return false
        val state = mediaSessionStates[active] ?: return false
        return guard.matches(state.metadataTitle, state.metadataArtist, state.metadataAlbum)
    }

    /** Invariant A maintenance at track-context boundaries. Every metadata
     * event, activation, and deactivation drops applied artwork
     * unconditionally — no latching, because publisher strings cannot be
     * diffed honestly and the host re-supply rides the same event stream.
     * Pending supply instead gets its one evaluation at metadata events:
     * match promotes to applied, mismatch drops the supply entirely. */
    private fun onArtworkTrackBoundary(
        eventTitle: String? = null,
        eventArtist: String? = null,
        eventAlbum: String? = null,
        metadataEvent: Boolean = false
    ) {
        artworkBoundaryGeneration++
        val supply = artworkSupply ?: return
        if (artworkApplied) {
            artworkSupply = null
            artworkApplied = false
        } else if (metadataEvent) {
            if (supply.guard?.matches(eventTitle, eventArtist, eventAlbum) == true) {
                artworkApplied = true
            } else {
                artworkSupply = null
            }
        }
    }

    private fun stateFor(mediaSession: MediaSession): MediaSessionState =
        mediaSessionStates.getOrPut(mediaSession) { MediaSessionState() }

    // Monotonic play counter backing active-session selection (A5): the
    // platform session reflects the element whose playback started most
    // recently — the same recency rule the OS applies across apps.
    private var playSequence: Long = 0
    private val playSequences = mutableMapOf<MediaSession, Long>()
    private var activationSequence: Long = 0
    private val activationSequences = mutableMapOf<MediaSession, Long>()

    /** The media session the platform surface reflects, or null when none play. */
    internal fun activeMediaSession(): MediaSession? {
        // Most recently started audible playback wins; among paused/none
        // playing, fall back to the most recently activated so the surface
        // follows the element the user most recently brought up.
        val playing = playingMediaSessions.maxByOrNull { playSequences[it] ?: 0L }
        if (playing != null) return playing
        return activatedMediaSessions.maxByOrNull { activationSequences[it] ?: 0L }
    }

    internal fun isAnythingPlaying(): Boolean = playingMediaSessions.isNotEmpty()
    internal fun hasActivatedMedia(): Boolean = activatedMediaSessions.isNotEmpty()

    // The platform bridge: lazily created on first activation so sessions
    // without media never publish one, released with [release]. Both fields
    // are UI-thread confined like the rest of the delegate.
    internal var platformPlayer: GeckoMediaPlayer? = null
    internal var platformSession: androidx.media3.session.MediaSession? = null
    private val applicationContext: Context = context.applicationContext

    private fun ensurePlatformBridge() {
        if (platformSession != null) return
        val factory = platformSessionFactory ?: return
        try {
            val player = GeckoMediaPlayer(Looper.getMainLooper(), this)
            platformPlayer = player
            platformSession = factory(applicationContext, player)
            GeckoMediaPlatformRegistry.register(player)
            GeckoLog.d(TAG, "Platform media session published")
        } catch (t: Throwable) {
            // The platform bridge is additive: media playback, events, and
            // the imperative API must survive its absence. Publication can
            // fail on OEMs with broken media session services, when the
            // process exceeds session limits — and in Robolectric, where
            // MediaSessionManager does not exist. Bridgeless operation
            // degrades remote-control input and lock-screen presence, never
            // in-page playback.
            platformPlayer = null
            platformSession = null
            GeckoLog.w(TAG, "Platform media session unavailable — continuing bridgeless", t)
        }
    }

    private fun invalidatePlatformState() {
        // Unconditional: the transition into EMPTY is exactly the update that
        // clears ended media from the launcher — the player's state already
        // degrades to IDLE for an empty registry, so skipping this once the
        // last item deactivates would strand the stale track on the platform
        // surface until new media or session death (review round 1).
        platformPlayer?.onDelegateStateChanged()
    }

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

    // Throttle for the enforcement log: one warning per restriction episode
    // per delegate, reset when playback is allowed again. Benign-race tolerant —
    // a double log is harmless, the episode boundary is not exact science.
    @Volatile private var enforcementLogged = false

    /**
     * Vehicle UX-restriction enforcement (pause-preserve): media that starts
     * or resumes while playback is disallowed is paused straight back. The
     * session and page are untouched — enforcement reaches only playback,
     * through the same MediaSession control the transport commands use.
     * Returns true when the event was suppressed so callers skip the playing
     * bookkeeping (audio focus, platform surface) for a play that never stood.
     */
    private fun enforceRestriction(mediaSession: MediaSession): Boolean {
        if (GeckoSessionManager.isPlaybackAllowed()) {
            enforcementLogged = false
            return false
        }
        try {
            mediaSession.pause()
        } catch (e: Exception) {
            GeckoLog.w(TAG, "Restriction enforcement pause failed", e)
        }
        if (!enforcementLogged) {
            enforcementLogged = true
            GeckoLog.w(TAG, "Media playback paused by vehicle UX restrictions — " +
                "wire the host UX-restriction listener to setPlaybackAllowed (see ADVANCED.md)")
        }
        return true
    }

    /**
     * Pause everything currently active or playing in this delegate. Called
     * on the UI thread by the session manager when restriction activates.
     * Pausing a paused session is a no-op, so activation-only sessions are
     * covered without playback-state bookkeeping.
     */
    fun pauseActiveMedia() {
        (playingMediaSessions + activatedMediaSessions).forEach {
            try {
                it.pause()
            } catch (e: Exception) {
                GeckoLog.w(TAG, "Failed to pause media session", e)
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
        if (enforceRestriction(mediaSession)) return
        // Focus is requested on the transition into playing: the request is
        // held for as long as anything plays, and re-requesting for every
        // additional media element would interrupt other audio for nothing.
        val wasEmpty = playingMediaSessions.isEmpty()
        // Only a genuine halt-to-playing transition re-anchors the clock:
        // the element is exactly at the frozen position at that instant. A
        // duplicate play event while already playing carries no such
        // guarantee — re-anchoring then would discard the elapsed playback
        // the extrapolation has been legitimately counting, and the next
        // forward seek could land behind the element (scan round 3).
        if (playingMediaSessions.add(mediaSession)) {
            mediaSessionStates[mediaSession]?.let { it.anchorRealtimeMs = clock() }
        }
        playSequences[mediaSession] = ++playSequence
        invalidatePlatformState()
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
        invalidatePlatformState()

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
        invalidatePlatformState()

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
        // Autoplaying media can activate already playing; whether it did is
        // not queryable, and pausing a paused session is a harmless no-op —
        // enforce at activation too rather than reason about the race. The
        // activation bookkeeping itself is playback-neutral and proceeds:
        // a paused-but-active session may still publish position/metadata.
        enforceRestriction(mediaSession)
        activatedMediaSessions.add(mediaSession)
        activationSequences[mediaSession] = ++activationSequence
        // First media in the session: publish the platform surface. Never
        // earlier — a session without media keeps the launcher clean.
        ensurePlatformBridge()
        onArtworkTrackBoundary()
        invalidatePlatformState()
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
        playSequences.remove(mediaSession)
        activationSequences.remove(mediaSession)
        onArtworkTrackBoundary()
        invalidatePlatformState()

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
        // Text metadata only. Page-published artwork is deliberately never
        // decoded: GeckoView's Image.getBitmap fetches the artwork URL with
        // the system principal — outside the page's network and local-resource
        // restrictions — so a playing page could use it as a confused deputy
        // for privileged loads (review round 1, critical). The decode is also
        // the only inspection the Image API offers, which makes even the
        // availability signal unimplementable honestly: GeckoView constructs
        // the artwork wrapper unconditionally, so `artwork != null` cannot
        // distinguish real artwork from an empty collection. The artwork
        // story is host-supplied override (trusted input), deferred until
        // that surface exists.
        stateFor(mediaSession).apply {
            metadataTitle = meta.title
            metadataArtist = meta.artist
            metadataAlbum = meta.album
        }
        onArtworkTrackBoundary(meta.title, meta.artist, meta.album, metadataEvent = true)
        invalidatePlatformState()
        val params = Arguments.createMap().apply {
            putString("action", "metadata")
            putString("title", meta.title)
            putString("artist", meta.artist)
            putString("album", meta.album)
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
        stateFor(mediaSession).anchorPositionS = positionState.position
        stateFor(mediaSession).anchorRealtimeMs = clock()
        invalidatePlatformState()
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
        invalidatePlatformState()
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
        stateFor(mediaSession).audioSessionType = audioSessionType
        // Pass-through surface: the type string is gecko's verbatim report
        // (the W3C audio-session vocabulary — 'auto', 'playback',
        // 'transient', ...). Hosts use it to refine focus policy — e.g. a
        // kiosk can treat transient-type elements as interruption-class and
        // skip pause-resume bookkeeping for them. The delegate keeps its own
        // copy regardless, so a host that never subscribes loses nothing.
        val params = Arguments.createMap().apply {
            putString("action", "audiosessiontype")
            putString("audioSessionType", audioSessionType)
        }
        module?.sendViewEvent(viewId, "onMediaSessionAction", params)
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
        playSequences.clear()
        activationSequences.clear()
        // The platform surface dies with the GeckoSession — the launcher
        // stops presenting playback within a frame of the gate closing or
        // the session going away (A7).
        platformPlayer?.let { GeckoMediaPlatformRegistry.unregister(it) }
        platformSession?.release()
        platformSession = null
        platformPlayer = null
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
    /**
     * Playback halting is where extrapolation must stop advancing: without
     * a freeze at the transition, the wall clock keeps counting through
     * the halted window and a post-resume seek measures its delta from a
     * position the element never reached — a backward seek that jumps
     * forward once the halt outlasts the rewind (scan round 2). Frozen
     * here rather than trusting a fresh snapshot to arrive: the republish
     * cadence on transitions is gecko-internal and not contractual.
     */
    private fun freezePositionAnchor(mediaSession: MediaSession) {
        val state = mediaSessionStates[mediaSession] ?: return
        val ps = state.positionState ?: return
        if (!playingMediaSessions.contains(mediaSession)) return
        val elapsedS = (clock() - state.anchorRealtimeMs) / 1000.0
        if (elapsedS > 0) {
            state.anchorPositionS += elapsedS * ps.playbackRate
        }
        state.anchorRealtimeMs = clock()
    }

    private fun unplay(mediaSession: MediaSession) {
        freezePositionAnchor(mediaSession)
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
        // Interception is view-scoped — gone with the view, as documented at
        // the field. Leaving it in place after unmount would suppress the
        // default execution of intercepted keys while the host that was
        // supposed to handle them no longer exists: the keys would be
        // swallowed entirely (review round 1).
        interceptedCommands = emptySet()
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

    /**
     * Inbound transport dispatch (A6/A7): every platform-originated command
     * arrives here. The order of operations is the host-override contract:
     * emit to the host first, then execute the default mapping — unless the
     * command is gated off by the page-declared feature bitmask, in which
     * case it is never dispatched into the page at all. Playback-gate
     * closure is enforced upstream: a closed session has no platform
     * session to route commands through.
     */
    internal fun dispatchTransportCommand(command: TransportCommand) {
        // Vehicle UX restriction: a media key pressed while driving must not
        // restart playback. Not emitted to the host either — the command never
        // happened, and a host reacting to it would fight the enforcement.
        if (!GeckoSessionManager.isPlaybackAllowed()) {
            if (!enforcementLogged) {
                enforcementLogged = true
                GeckoLog.w(TAG, "Media transport blocked by vehicle UX restrictions")
            }
            return
        }
        val active = activeMediaSession() ?: run {
            GeckoLog.w(TAG, "transport ${command.wireName} dropped: no active media session")
            return
        }

        val params = Arguments.createMap().apply {
            putString("action", "transportcommand")
            putString("command", command.wireName)
            command.positionMs?.let { putDouble("positionMs", it.toDouble()) }
        }
        module?.sendViewEvent(viewId, "onMediaSessionAction", params)

        // Host interception (B3): a command the host registered for is
        // emitted but never executed by default — the host drives the
        // imperative API, which rides the identical control path.
        if (interceptedCommands.contains(command.wireName)) {
            GeckoLog.d(TAG, "Transport command ${command.wireName} intercepted by host")
            return
        }
        executeTransportControl(command)
    }

    /**
     * Execute a transport command against the active media session, gated
     * by the page-declared feature bitmask. Shared by platform-inbound
     * dispatch and the host imperative API, so kiosk/remote-management
     * hosts drive paths identical to physical keys. Returns false when the
     * page has not declared the capability.
     */
    internal fun executeTransportControl(command: TransportCommand): Boolean {
        val active = activeMediaSession() ?: run {
            GeckoLog.w(TAG, "transport ${command.wireName} exec dropped: no active media session")
            return false
        }
        val features = mediaSessionStates[active]?.features ?: 0L

        val allowed = when (command.kind) {
            TransportCommandKind.PLAY -> features and MediaSession.Feature.PLAY != 0L
            TransportCommandKind.PAUSE -> features and MediaSession.Feature.PAUSE != 0L
            TransportCommandKind.STOP -> features and MediaSession.Feature.STOP != 0L
            TransportCommandKind.SEEK_FORWARD -> features and MediaSession.Feature.SEEK_FORWARD != 0L
            TransportCommandKind.SEEK_BACK -> features and MediaSession.Feature.SEEK_BACKWARD != 0L
            TransportCommandKind.NEXT_TRACK -> features and MediaSession.Feature.NEXT_TRACK != 0L
            TransportCommandKind.PREVIOUS_TRACK -> features and MediaSession.Feature.PREVIOUS_TRACK != 0L
            TransportCommandKind.SEEK_TO -> features and MediaSession.Feature.SEEK_TO != 0L
            TransportCommandKind.SKIP_AD -> features and MediaSession.Feature.SKIP_AD != 0L
        }
        if (!allowed) {
            GeckoLog.d(TAG, "transport ${command.wireName} gated off by page features (bitmask=$features)")
            return false
        }
        when (command.kind) {
            TransportCommandKind.PLAY -> active.play()
            TransportCommandKind.PAUSE -> active.pause()
            TransportCommandKind.STOP -> active.stop()
            // Relative seeks do NOT use MediaSession.seekForward/seekBackward:
            // device verification (B1, v0.4) proved those calls dead-end inside
            // Gecko's media-control glue — the command dispatches, the native
            // chain executes, and the element never moves, through both the
            // view and the platform-session entry paths. The working primitive
            // is absolute seekTo (the imperative surface relies on it), so the
            // verbs are implemented as position-relative seeks against the
            // delegate's tracked position state. Consequence, documented in
            // the design: page-specific increments and chapter semantics are
            // lost — Gecko never delivers them anyway — and seek quality
            // tracks how freshly the page publishes position state.
            TransportCommandKind.SEEK_FORWARD ->
                if (!seekRelative(active, (command.deltaMs ?: (SEEK_RELATIVE_INCREMENT_S * 1000).toLong()) / 1000.0)) return false
            TransportCommandKind.SEEK_BACK ->
                if (!seekRelative(active, (command.deltaMs ?: (-SEEK_RELATIVE_INCREMENT_S * 1000).toLong()) / 1000.0)) return false
            TransportCommandKind.NEXT_TRACK -> active.nextTrack()
            TransportCommandKind.PREVIOUS_TRACK -> active.previousTrack()
            // Exact, never fast: a one-shot absolute seek is the user naming
            // a position — pages honoring the fast flag may land at a nearby
            // keyframe instead of the requested time (review round 1). The
            // platform's own seek-back/forward increments are the relative
            // shape; absolute scrubs pay for precision.
            TransportCommandKind.SEEK_TO -> {
                val targetS = (command.positionMs ?: 0L) / 1000.0
                active.seekTo(targetS, false)
                mediaSessionStates[active]?.let {
                    it.anchorPositionS = targetS
                    it.anchorRealtimeMs = clock()
                }
            }
            // The publisher's own skip affordance, remote-controlled: the
            // feature bit exists only while the publisher's skip UI is
            // available, so this can never skip anything the publisher did
            // not declare skippable — input parity for surfaces without a
            // precise pointing device (docs/DESIGN-skipad-decision.md).
            TransportCommandKind.SKIP_AD -> active.skipAd()
        }
        return true
    }

    /**
     * Position-relative seek against the delegate's tracked position state.
     * Returns false — the command did not happen — when no position has ever
     * been published, because a relative seek without a base position is
     * noise, not input. The target clamps into [0, duration] when duration
     * is finite; live/unbounded streams clamp only the lower end.
     */
    private fun seekRelative(active: MediaSession, deltaSeconds: Double): Boolean {
        val state = mediaSessionStates[active] ?: return false
        val ps = state.positionState ?: return false
        // Extrapolate to NOW before adding the delta: the snapshot is a
        // lagging position, and gecko publishes on transitions rather than
        // continuously. Playing media advances at playbackRate; paused media
        // stands still — the same anchoring rule GeckoMediaPlayer uses for
        // the launcher scrubber, for the same reason.
        val base = if (playingMediaSessions.contains(active)) {
            val elapsedS = (clock() - state.anchorRealtimeMs) / 1000.0
            state.anchorPositionS + elapsedS * ps.playbackRate
        } else {
            state.anchorPositionS
        }
        val duration = ps.duration
        var target = base + deltaSeconds
        if (target < 0.0) target = 0.0
        if (duration.isFinite() && duration > 0.0 && target > duration) target = duration
        active.seekTo(target, false)
        state.anchorPositionS = target
        state.anchorRealtimeMs = clock()
        return true
    }

    // Commands the bound view's host intercepts (wire names). View-scoped
    // like handleAudioFocus: applied on bind, gone with the view. The
    // platform surface reads this set when computing available commands,
    // so every mutation invalidates — otherwise a prop change mid-playback
    // would leave the launcher showing the stale command set until the
    // next media event happened to arrive (review round 2).
    internal var interceptedCommands: Set<String> = emptySet()
        set(value) {
            if (field == value) return
            field = value
            invalidatePlatformState()
        }

    companion object {
        private const val TAG = "MediaDelegate"

        // TV-platform seek increment: 10 s is the near-universal convention
        // (Netflix/YouTube/Android TV). The W3C leaves the offset to the UA;
        // page-handler increments are unreachable through Gecko regardless.
        private const val SEEK_RELATIVE_INCREMENT_S = 10.0

        // Media3 enforces process-wide unique session IDs: each GeckoSession's
        // surface gets its own, or the second page with media would crash the
        // bridge on creation.
        private val DEFAULT_PLATFORM_SESSION_FACTORY: (Context, GeckoMediaPlayer) -> androidx.media3.session.MediaSession = { ctx, player ->
            androidx.media3.session.MediaSession.Builder(ctx, player)
                .setId("geckoview-" + java.util.UUID.randomUUID().toString())
                .build()
        }

        /**
         * GeckoView closed [session] itself because its content process died;
         * no pause or stop follows, so give up the focus held for its media.
         */
        fun releaseFor(session: GeckoSession) {
            (session.mediaSessionDelegate as? MediaDelegate)?.release()
        }
    }
}
