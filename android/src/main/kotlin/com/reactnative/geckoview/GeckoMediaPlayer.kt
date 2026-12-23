package com.reactnative.geckoview

import android.os.Looper
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.mozilla.geckoview.MediaSession

/**
 * Publishes one GeckoSession's web media to the Android platform as a
 * Media3 [Player] — the surface launchers, media buttons, and voice
 * transport bind to. Gecko owns the actual playback pipeline; this player
 * is a projection: its state is derived entirely from the owning
 * [MediaDelegate]'s registry, and its control handles dispatch back into
 * the page through the GeckoView media control surface.
 *
 * One player exists per GeckoSession, created lazily on first media
 * activation and released with the session — never for sessions without
 * media, so idle cost stays zero.
 *
 * All methods run on the UI thread, where GeckoView posts media events
 * and where SimpleBasePlayer's constructor Looper confines them.
 */
@UnstableApi // SimpleBasePlayer is the supported custom-player base, marked unstable across 1.x
class GeckoMediaPlayer(
    looper: Looper,
    private val delegate: MediaDelegate,
    // Wall-clock seam for extrapolation tests — production always takes the
    // default; SystemClock is not controllable under Robolectric.
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }
) : SimpleBasePlayer(looper) {

    /**
     * Wall-clock anchor for position extrapolation. GeckoView emits
     * positionstate on transitions; between events the position advances
     * with playback, and a frozen snapshot would report stale positions to
     * the launcher scrubber. Anchored at the latest POSITION event — never
     * at unrelated invalidations: re-anchoring a stale position value at the
     * current time would drag the extrapolated position backwards whenever
     * metadata, features or artwork refresh mid-playback (review round 1).
     */
    @Volatile
    private var positionAnchorMs: Long = 0

    @Volatile
    private var positionAnchorRealtimeMs: Long = 0

    // The PositionState instance the anchor was taken from. PositionState
    // is immutable, so identity change is exactly the re-anchor condition:
    // a new object means a new position report (including page-initiated
    // seeks); the same object across unrelated invalidations means nothing
    // about the position has been re-reported and the anchor must stand.
    @Volatile
    private var anchoredPositionState: MediaSession.PositionState? = null

    // Whether playback was happening at the last anchoring decision. Playing
    // transitions re-anchor even without a new position object: GeckoView is
    // not contracted to emit positionstate on pause/resume, and without the
    // re-anchor a resume after a long pause would extrapolate across the
    // paused duration — the position jumping forward by exactly the time the
    // media was not playing.
    @Volatile
    private var anchoredPlaying: Boolean = false

    /** The delegate calls this whenever any registry state mutates. */
    fun onDelegateStateChanged() {
        val active = delegate.activeMediaSession()
        val pos = active?.let { delegate.mediaSessionStates[it]?.positionState }
        val playing = delegate.isAnythingPlaying()
        if (pos != null) {
            val durationMs = sanitizeDurationMs(pos.duration)
            when {
                pos !== anchoredPositionState -> {
                    positionAnchorMs = sanitizePositionMs(pos.position)
                    positionAnchorRealtimeMs = clock()
                    anchoredPositionState = pos
                }
                playing != anchoredPlaying -> {
                    // Same position object, but the clock-vs-playback
                    // relationship flipped: freeze at the position accurate
                    // for this moment (pausing), or restart the clock here
                    // (resuming) so paused time never counts as played.
                    val frozen = extrapolatedPositionMs(
                        positionAnchorMs, positionAnchorRealtimeMs,
                        durationMs, platformPlaybackSpeed(pos.playbackRate).toDouble(), anchoredPlaying
                    )
                    positionAnchorMs = frozen
                    positionAnchorRealtimeMs = clock()
                }
            }
            anchoredPlaying = playing
        }
        invalidateState()
        GeckoMediaPlatformRegistry.notifyStateChanged(this)
    }

    /**
     * Extrapolate from a snapshot-captured anchor. The parameters are the
     * immutable values their State was built with — reading the live
     * volatiles here instead would let a later re-anchor retroactively move
     * positions reported by snapshots Media3 already holds, and the platform
     * would never observe the jump as a discontinuity (review round 1).
     */
    private fun extrapolatedPositionMs(
        basePositionMs: Long,
        baseRealtimeMs: Long,
        durationMs: Long,
        playbackRate: Double,
        playing: Boolean
    ): Long {
        if (!playing || playbackRate <= 0.0) return basePositionMs
        val elapsed = clock() - baseRealtimeMs
        val extrapolated = basePositionMs + (elapsed * playbackRate).toLong()
        // Never extrapolate past the end — a stale playing signal would
        // otherwise scrub the launcher past the track duration.
        return if (durationMs > 0) minOf(extrapolated, durationMs) else extrapolated
    }

    override fun getState(): State {
        val active = delegate.activeMediaSession()
        val state = active?.let { delegate.mediaSessionStates[it] }
        val pos = state?.positionState
        val playing = delegate.isAnythingPlaying()
        val activated = delegate.hasActivatedMedia()

        val commands = Player.Commands.Builder()
        if (active != null && state != null) {
            val f = state.features
            // Host interception widens availability beyond page features:
            // an intercepted command is the HOST's to answer, not the
            // page's — Media3 drops keys for unavailable commands before
            // they ever reach dispatch, so a host-managed playlist would
            // otherwise lose its next/previous keys on pages that never
            // declared track support (review round 1).
            val intercepted = delegate.interceptedCommands
            commands.addIf(Player.COMMAND_PLAY_PAUSE,
                (f and MediaSession.Feature.PLAY != 0L) || (f and MediaSession.Feature.PAUSE != 0L)
                    || intercepted.contains("play") || intercepted.contains("pause"))
            commands.addIf(Player.COMMAND_STOP,
                f and MediaSession.Feature.STOP != 0L || intercepted.contains("stop"))
            commands.addIf(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                f and MediaSession.Feature.SEEK_TO != 0L || intercepted.contains("seekto"))
            commands.addIf(Player.COMMAND_SEEK_BACK,
                f and MediaSession.Feature.SEEK_BACKWARD != 0L || intercepted.contains("seekback"))
            commands.addIf(Player.COMMAND_SEEK_FORWARD,
                f and MediaSession.Feature.SEEK_FORWARD != 0L || intercepted.contains("seekforward"))
            commands.addIf(Player.COMMAND_SEEK_TO_NEXT,
                f and MediaSession.Feature.NEXT_TRACK != 0L || intercepted.contains("nexttrack"))
            commands.addIf(Player.COMMAND_SEEK_TO_PREVIOUS,
                f and MediaSession.Feature.PREVIOUS_TRACK != 0L || intercepted.contains("previoustrack"))
        }
        // Position/duration reporting needs the timeline regardless of
        // transport capabilities.
        commands.add(Player.COMMAND_GET_TIMELINE)
        commands.add(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
        // Metadata read access is unconditional: without it media3 strips
        // metadata (PlayerWrapper.getMediaMetadataWithCommandCheck) before
        // the framework bridge ever looks at artwork — the host-supplied
        // bytes would decode inside the player but reach no controller,
        // and even title/artist would stay invisible to platform consumers
        // (scan round 1 — the "dumpsys blindness" misattributed to media3
        // sparseness was this gate). Nothing here is sensitive: the values
        // are what the publisher already rendered into the page itself.
        commands.add(Player.COMMAND_GET_METADATA)

        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(state?.metadataTitle)
            .setArtist(state?.metadataArtist)
            .setAlbumTitle(state?.metadataAlbum)
        // Page-published artwork is never decoded (privileged load — see
        // MediaDelegate.onMetadata). The only artwork the surface carries is
        // the host's trusted supply, and only while applied: invariant A
        // drops it at every track-context boundary, so a stale supply can
        // never display against the wrong track.
        delegate.currentArtwork()?.let { metadataBuilder.setArtworkData(it) }
        pos?.let {
            // Finite-positive only: live streams report duration = Infinity,
            // which toLong() would clamp to Long.MAX_VALUE — publishing a
            // ~292-million-year duration against a live broadcast, scrubber
            // included. Left unset, media3 reports duration unknown, which is
            // exactly what launcher surfaces use to hide seek UI for live
            // content (C3 leg 2).
            val durationMs = sanitizeDurationMs(it.duration)
            if (durationMs > 0) metadataBuilder.setDurationMs(durationMs)
        }

        val mediaItemData = MediaItemData.Builder("gecko-media")
            .setMediaItem(
                androidx.media3.common.MediaItem.Builder()
                    .setMediaId("gecko-media")
                    .setMediaMetadata(metadataBuilder.build())
                    .build()
            )
            .setDurationUs(pos?.let { if (it.duration > 0) (it.duration * 1_000_000).toLong() else androidx.media3.common.C.TIME_UNSET } ?: androidx.media3.common.C.TIME_UNSET)
            .build()

        // Snapshot-stable extrapolation inputs: captured once per State so
        // the position supplier stays consistent with every other field of
        // the same snapshot, and later registry mutations only reach the
        // platform through the next invalidation — where Media3 can observe
        // the jump (page seeks included) as a discontinuity.
        val basePositionMs = positionAnchorMs
        val baseRealtimeMs = positionAnchorRealtimeMs
        val durationMs = pos?.let { sanitizeDurationMs(it.duration) } ?: 0L
        // One sanitization, both consumers: the scrubber and the supplier
        // must agree on the rate or their positions diverge for degenerate
        // input — sanitizing here keeps the snapshot internally consistent.
        val rate = pos?.let { platformPlaybackSpeed(it.playbackRate).toDouble() } ?: 1.0

        return State.Builder()
            .setAvailableCommands(commands.build())
            // Nothing activated means nothing to present: IDLE rather than
            // a paused-at-zero phantom track.
            .setPlaybackState(if (activated) Player.STATE_READY else Player.STATE_IDLE)
            .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            // The scrubber advances at the rate the page actually plays at —
            // left at the 1x default, a 2x page would drag the launcher
            // position behind at half speed between updates (review round 1).
            // The check runs on the CONVERTED float, not the source double:
            // a positive double small enough to round to 0.0f (or large
            // enough to round to infinity) would put an illegal speed into
            // PlaybackParameters and throw inside getState — a page-controlled
            // crash primitive, since playbackRate is page input (round 2).
            .setPlaybackParameters(
                androidx.media3.common.PlaybackParameters(platformPlaybackSpeed(rate))
            )
            .setPlaylist(listOf(mediaItemData))
            .setPlaylistMetadata(metadataBuilder.build())
            .setContentPositionMs {
                if (pos == null) 0L else extrapolatedPositionMs(basePositionMs, baseRealtimeMs, durationMs, rate, playing)
            }
            .setSeekBackIncrementMs(SEEK_INCREMENT_MS)
            .setSeekForwardIncrementMs(SEEK_INCREMENT_MS)
            .build()
    }

    // --- Inbound transport dispatch (A6) ---
    // Every command is feature-gated against the page-declared bitmask:
    // a control the page cannot honor is never dispatched into it. The
    // delegate performs host-interception consultation before these run.

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        delegate.dispatchTransportCommand(if (playWhenReady) TransportCommand.PLAY else TransportCommand.PAUSE)
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        delegate.dispatchTransportCommand(TransportCommand.STOP)
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val command = when (seekCommand) {
            Player.COMMAND_SEEK_FORWARD -> TransportCommand.SEEK_FORWARD
            Player.COMMAND_SEEK_BACK -> TransportCommand.SEEK_BACK
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> TransportCommand.NEXT_TRACK
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> TransportCommand.PREVIOUS_TRACK
            else -> TransportCommand.seekTo(positionMs)
        }
        delegate.dispatchTransportCommand(command)
        return Futures.immediateVoidFuture()
    }

    // --- Library-service seams (internal; not host surface) ---

    /** Whether the owning delegate currently has activated media. */
    internal fun hasActivatedMedia(): Boolean = delegate.hasActivatedMedia()

    /**
     * The current snapshot for the composite mirror. [getState] is protected
     * in SimpleBasePlayer — the composite lives in the same module but is not
     * a subclass, so the snapshot crosses through this internal accessor.
     */
    internal fun snapshotState(): State = getState()

    /**
     * Transport dispatch passthrough for the composite — rides the identical
     * feature-gated, host-interception-consulting path as direct commands.
     */
    internal fun forwardTransport(command: TransportCommand) {
        delegate.dispatchTransportCommand(command)
    }

    companion object {
        const val SEEK_INCREMENT_MS = 10_000L

        /**
         * Sanitize a page-reported playback rate for Media3: positive finite
         * floats pass through, everything else degrades to normal speed.
         * Zero, negative, NaN, and non-finite input is illegal in
         * PlaybackParameters — and a positive double can still land there
         * after conversion rounds it to zero or infinity.
         */
        internal fun platformPlaybackSpeed(rate: Double): Float {
            val speed = rate.toFloat()
            return if (speed > 0.0f && speed.isFinite()) speed else 1.0f
        }

        /**
         * Milliseconds for a finite positive duration, zero otherwise. Live
         * streams report Infinity (and a negative or NaN duration is page
         * garbage either way); zero is this class's unset convention — the
         * metadata publisher skips it and the extrapolator declines to
         * clamp, matching how fixed media with no reported duration behaves.
         */
        internal fun sanitizeDurationMs(durationSeconds: Double): Long {
            if (!durationSeconds.isFinite() || durationSeconds <= 0.0) return 0L
            return (durationSeconds * 1000).toLong()
        }

        /**
         * Positions never go negative on the platform surface. Live-edge
         * windows can report small negative positions while the sliding
         * window catches up; publishing them scrubs launchers backwards
         * past zero. JS hosts still receive the raw value — the negative
         * edge is meaningful "behind live" information there — this clamp
         * is the platform publication rule only (C3 leg 2).
         */
        internal fun sanitizePositionMs(positionSeconds: Double): Long {
            if (positionSeconds.isNaN()) return 0L
            return maxOf(0L, (positionSeconds * 1000).toLong())
        }
    }
}

/** The transport commands the platform can send into a page. */
enum class TransportCommandKind {
    PLAY, PAUSE, STOP, SEEK_FORWARD, SEEK_BACK, NEXT_TRACK, PREVIOUS_TRACK, SEEK_TO, SKIP_AD
}

class TransportCommand private constructor(
    val kind: TransportCommandKind,
    val positionMs: Long? = null,
    val deltaMs: Long? = null
) {
    val wireName: String
        get() = when (kind) {
            TransportCommandKind.PLAY -> "play"
            TransportCommandKind.PAUSE -> "pause"
            TransportCommandKind.STOP -> "stop"
            TransportCommandKind.SEEK_FORWARD -> "seekforward"
            TransportCommandKind.SEEK_BACK -> "seekback"
            TransportCommandKind.NEXT_TRACK -> "nexttrack"
            TransportCommandKind.PREVIOUS_TRACK -> "previoustrack"
            TransportCommandKind.SEEK_TO -> "seekto"
            TransportCommandKind.SKIP_AD -> "skipad"
        }

    companion object {
        val PLAY = TransportCommand(TransportCommandKind.PLAY)
        val PAUSE = TransportCommand(TransportCommandKind.PAUSE)
        val STOP = TransportCommand(TransportCommandKind.STOP)
        val SEEK_FORWARD = TransportCommand(TransportCommandKind.SEEK_FORWARD)
        val SEEK_BACK = TransportCommand(TransportCommandKind.SEEK_BACK)
        val NEXT_TRACK = TransportCommand(TransportCommandKind.NEXT_TRACK)
        val PREVIOUS_TRACK = TransportCommand(TransportCommandKind.PREVIOUS_TRACK)
        val SKIP_AD = TransportCommand(TransportCommandKind.SKIP_AD)
        fun seekTo(positionMs: Long) = TransportCommand(TransportCommandKind.SEEK_TO, positionMs)

        /**
         * A relative seek carrying its magnitude: the imperative mediaSeekBy
         * contract passes the caller's delta through — direction alone would
         * silently re-expand every request to the default increment (scan
         * round 1). Key-driven seeks keep using the parameterless constants,
         * which resolve to the default at execution.
         */
        fun seekBy(deltaMs: Long) = TransportCommand(
            if (deltaMs >= 0) TransportCommandKind.SEEK_FORWARD else TransportCommandKind.SEEK_BACK,
            null,
            deltaMs
        )
    }
}
