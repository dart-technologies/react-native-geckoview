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
    private val delegate: MediaDelegate
) : SimpleBasePlayer(looper) {

    /**
     * Wall-clock anchor for position extrapolation. GeckoView emits
     * positionstate on transitions; between events the position advances
     * with playback, and a frozen snapshot would report stale positions to
     * the launcher scrubber. Anchored at the latest event.
     */
    @Volatile
    private var positionAnchorMs: Long = 0

    @Volatile
    private var positionAnchorRealtimeMs: Long = 0

    /** The delegate calls this whenever any registry state mutates. */
    fun onDelegateStateChanged() {
        val active = delegate.activeMediaSession()
        val pos = active?.let { delegate.mediaSessionStates[it]?.positionState }
        if (pos != null) {
            positionAnchorMs = (pos.position * 1000).toLong()
            positionAnchorRealtimeMs = android.os.SystemClock.elapsedRealtime()
        }
        invalidateState()
    }

    private fun extrapolatedPositionMs(pos: MediaSession.PositionState?): Long {
        if (pos == null) return 0
        val playing = delegate.isAnythingPlaying()
        if (!playing || pos.playbackRate <= 0.0) return (pos.position * 1000).toLong()
        val elapsed = android.os.SystemClock.elapsedRealtime() - positionAnchorRealtimeMs
        val extrapolated = positionAnchorMs + (elapsed * pos.playbackRate).toLong()
        val durationMs = (pos.duration * 1000).toLong()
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
            commands.addIf(Player.COMMAND_PLAY_PAUSE, (f and MediaSession.Feature.PLAY != 0L) || (f and MediaSession.Feature.PAUSE != 0L))
            commands.addIf(Player.COMMAND_STOP, f and MediaSession.Feature.STOP != 0L)
            commands.addIf(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, f and MediaSession.Feature.SEEK_TO != 0L)
            commands.addIf(Player.COMMAND_SEEK_BACK, f and MediaSession.Feature.SEEK_BACKWARD != 0L)
            commands.addIf(Player.COMMAND_SEEK_FORWARD, f and MediaSession.Feature.SEEK_FORWARD != 0L)
            commands.addIf(Player.COMMAND_SEEK_TO_NEXT, f and MediaSession.Feature.NEXT_TRACK != 0L)
            commands.addIf(Player.COMMAND_SEEK_TO_PREVIOUS, f and MediaSession.Feature.PREVIOUS_TRACK != 0L)
        }
        // Position/duration reporting needs the timeline regardless of
        // transport capabilities.
        commands.add(Player.COMMAND_GET_TIMELINE)
        commands.add(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)

        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(state?.metadataTitle)
            .setArtist(state?.metadataArtist)
            .setAlbumTitle(state?.metadataAlbum)
        state?.artworkData?.let { metadataBuilder.setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) }
        pos?.let {
            if (it.duration > 0) metadataBuilder.setDurationMs((it.duration * 1000).toLong())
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

        return State.Builder()
            .setAvailableCommands(commands.build())
            // Nothing activated means nothing to present: IDLE rather than
            // a paused-at-zero phantom track.
            .setPlaybackState(if (activated) Player.STATE_READY else Player.STATE_IDLE)
            .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setPlaylist(listOf(mediaItemData))
            .setPlaylistMetadata(metadataBuilder.build())
            .setContentPositionMs { extrapolatedPositionMs(pos) }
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

    companion object {
        const val SEEK_INCREMENT_MS = 10_000L
    }
}

/** The transport commands the platform can send into a page. */
enum class TransportCommandKind {
    PLAY, PAUSE, STOP, SEEK_FORWARD, SEEK_BACK, NEXT_TRACK, PREVIOUS_TRACK, SEEK_TO
}

class TransportCommand private constructor(val kind: TransportCommandKind, val positionMs: Long? = null) {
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
        }

    companion object {
        val PLAY = TransportCommand(TransportCommandKind.PLAY)
        val PAUSE = TransportCommand(TransportCommandKind.PAUSE)
        val STOP = TransportCommand(TransportCommandKind.STOP)
        val SEEK_FORWARD = TransportCommand(TransportCommandKind.SEEK_FORWARD)
        val SEEK_BACK = TransportCommand(TransportCommandKind.SEEK_BACK)
        val NEXT_TRACK = TransportCommand(TransportCommandKind.NEXT_TRACK)
        val PREVIOUS_TRACK = TransportCommand(TransportCommandKind.PREVIOUS_TRACK)
        fun seekTo(positionMs: Long) = TransportCommand(TransportCommandKind.SEEK_TO, positionMs)
    }
}
