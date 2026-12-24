package com.reactnative.geckoview

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * The media-library service's stable player — a composite mirror over
 * whichever per-session [GeckoMediaPlayer] the platform registry currently
 * marks active. MediaLibraryService cannot exist without a player at
 * construction, while GeckoSession-backed players are created lazily per
 * session and die with it: the composite is the stable identity that
 * survives those lifecycles, so the service session never has to be rebuilt
 * as media moves between sessions.
 *
 * Mirroring semantics: [getState] is the active player's own snapshot
 * verbatim — same commands, same metadata, same extrapolated positions —
 * so a controller binding the service session observes exactly what it
 * would observe binding the per-session session. With nothing activated
 * anywhere the composite presents an empty IDLE state.
 *
 * Transport forwarding is one-directional and total: every inbound command
 * is dispatched into the active player's own feature-gated,
 * host-interception-consulting path. When no player is active the command
 * is dropped — there is nothing to control, matching the per-session
 * surface's own behavior before first activation.
 *
 * Deep-link initiation is not this class's concern: items set by a launcher
 * resolve through the service callback, and playback establishment rides
 * the host's navigation response — see GeckoMediaLibraryService and
 * docs/DESIGN-media-library-scaffold.md §3.
 */
@UnstableApi
class GeckoLibraryPlayer(
    looper: Looper
) : SimpleBasePlayer(looper) {

    private companion object {
        const val TAG = "GeckoLibraryPlayer"
    }

    private val registryListener: () -> Unit = {
        // Any registration/state change may alter what the mirror presents.
        // invalidateState re-reads the registry through getState on this
        // same (main) looper, so no synchronization is needed beyond the
        // registry's own.
        invalidateState()
    }

    init {
        GeckoMediaPlatformRegistry.addListener(registryListener)
    }

    /**
     * Detach the registry subscription. Separate from [release] — which is
     * final in SimpleBasePlayer — so the service controls both teardowns
     * explicitly in its own destroy path.
     */
    fun detach() {
        GeckoMediaPlatformRegistry.removeListener(registryListener)
    }

    override fun getState(): State {
        val active = GeckoMediaPlatformRegistry.activePlayer()
        if (active != null) {
            val mirrored = active.snapshotState()
            // The active player's mirrored commands reflect transport —
            // union in the item-acceptance commands, since a launcher may
            // select new content while something already plays and the
            // resolution path must stay open in every state.
            val unioned = Player.Commands.Builder()
                .addAll(mirrored.availableCommands)
                .add(Player.COMMAND_SET_MEDIA_ITEM)
                .add(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                .add(Player.COMMAND_PREPARE)
                .build()
            return mirrored.buildUpon()
                .setAvailableCommands(unioned)
                .build()
        }
        // Nothing activated anywhere: transport commands stay absent —
        // offering play/pause here would accept input that routes nowhere,
        // which is worse than the controller correctly showing nothing
        // transportable. But media-item acceptance is NOT state-dependent:
        // a launcher selecting content before anything plays is the
        // canonical cold-start case, and the session gates the resolution
        // callback itself on COMMAND_CHANGE_MEDIA_ITEMS being advertised
        // (MediaSessionStub drops the task with ERROR_PERMISSION_DENIED
        // before onSetMediaItems ever fires). PREPARE rides along because
        // launcher flows are prepare-then-play shaped.
        return State.Builder()
            .setAvailableCommands(acceptanceCommands().build())
            .setPlaybackState(Player.STATE_IDLE)
            .setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .build()
    }

    private fun acceptanceCommands(): Player.Commands.Builder =
        Player.Commands.Builder()
            .add(Player.COMMAND_SET_MEDIA_ITEM)
            .add(Player.COMMAND_CHANGE_MEDIA_ITEMS)
            .add(Player.COMMAND_PREPARE)

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        val active = activeOrNull()
        if (active == null) {
            GeckoLog.w(TAG, "setPlayWhenReady=$playWhenReady dropped: no active player in registry")
        }
        active?.forwardTransport(if (playWhenReady) TransportCommand.PLAY else TransportCommand.PAUSE)
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        activeOrNull()?.forwardTransport(TransportCommand.STOP)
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
        activeOrNull()?.forwardTransport(command)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ): ListenableFuture<*> {
        // Acceptance IS the deep-link semantics: the session callback has
        // already resolved the selection and dispatched the initiation to
        // the host by the time this runs. The composite holds no playlist
        // of its own — playback establishment rides the host's navigation
        // response, after which the mirror shows the active player's real
        // current item. Reflecting the pre-establishment selection as
        // playlist state would be cosmetic machinery; controllers read
        // "now playing" after establishment and see the truth.
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        // No-op accept: preparation is the host navigation responding to
        // the deep-link, which the selection already initiated. Real
        // launcher flows (including the AAOS media template) are
        // prepare-then-play shaped and must not error here.
        return Futures.immediateVoidFuture()
    }

    private fun activeOrNull(): GeckoMediaPlayer? = GeckoMediaPlatformRegistry.activePlayer()
}
