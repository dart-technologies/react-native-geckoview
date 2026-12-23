package com.reactnative.geckoview

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Library-provided plumbing for platform browse + deep-link integration —
 * the surface launchers (AAOS media pane, voice assistants) connect to for
 * discovery and initiation. Architecture and contract rationale:
 * docs/DESIGN-media-library-scaffold.md.
 *
 * Host integration:
 * 1. Subclass and implement [createBrowseTree] (content) and
 *    [onPlayMediaIdRequested] (initiation routing — navigate a GeckoView
 *    surface to the content; playback then establishes through the normal
 *    gecko activation path and appears on the platform surface exactly as
 *    it always has).
 * 2. Declare the subclass in the manifest with the MediaLibraryService
 *    intent action — see the example app's reference integration.
 *
 * The scaffold deliberately does not emulate in-player rendering: gecko
 * playback is indirect by nature, and the deep-link contract is
 * best-effort initiation. What the service session additionally provides
 * is a faithful transport mirror (via [GeckoLibraryPlayer]) so voice
 * transport and now-playing surfaces bound to this session behave
 * correctly.
 */
@UnstableApi
abstract class GeckoMediaLibraryService : MediaLibraryService() {

    /** Host-provided browse content. Called once at service creation. */
    abstract fun createBrowseTree(): GeckoBrowseTreeProvider

    /**
     * Initiation contract: a launcher tap or voice resolution selected this
     * playable mediaId. Default dispatches through [GeckoMediaLibraryEvents]
     * to host JS — where navigation decisions live in every supported
     * embedding. Override only for native-side handling (and consider
     * calling super to keep the JS channel informed). Best-effort by
     * design: the scaffold does not report success/failure back into
     * Media3 in v1.
     */
    protected open fun onPlayMediaIdRequested(mediaId: String) {
        val delivered = GeckoMediaLibraryEvents.dispatchDeepLink(mediaId)
        if (!delivered) {
            GeckoLog.w(TAG, "Deep-link for $mediaId arrived with no JS endpoint registered — host missing the onGeckoMediaLibraryDeepLink subscription?")
        }
    }

    private var librarySession: MediaLibrarySession? = null
    private var libraryPlayer: GeckoLibraryPlayer? = null
    private var provider: GeckoBrowseTreeProvider? = null

    // Voice-search results cache: onSearch computes and stashes, the
    // platform then calls onGetSearchResult for pages. Main-thread confined
    // like the rest of the service.
    private var lastSearchQuery: String? = null
    private var lastSearchResults: List<MediaItem> = emptyList()

    override fun onCreate() {
        super.onCreate()
        val tree = createBrowseTree()
        provider = tree
        val player = GeckoLibraryPlayer(Looper.getMainLooper())
        libraryPlayer = player
        librarySession = MediaLibrarySession.Builder(this, player, LibraryCallback(tree))
            // Process-wide unique like the per-session surfaces — a host
            // running both must never collide with them.
            .setId("geckoview-library-" + packageName)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        return librarySession
    }

    override fun onDestroy() {
        libraryPlayer?.detach()
        librarySession?.release()
        librarySession = null
        libraryPlayer = null
        provider = null
        super.onDestroy()
    }

    private inner class LibraryCallback(
        private val tree: GeckoBrowseTreeProvider
    ) : MediaLibrarySession.Callback {

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> = guard { errorItem ->
            Futures.immediateFuture(LibraryResult.ofItem(tree.rootItem(params), params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val children = try {
                tree.childrenOf(parentId)
            } catch (t: Throwable) {
                GeckoLog.w(TAG, "Browse tree threw in childrenOf($parentId)", t)
                emptyList()
            }
            val sliced = slicePage(children, page, pageSize)
            return Futures.immediateFuture(
                LibraryResult.ofItemList(ImmutableList.copyOf(sliced), params)
            )
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val item = try {
                tree.item(mediaId)
            } catch (t: Throwable) {
                GeckoLog.w(TAG, "Browse tree threw in item($mediaId)", t)
                null
            }
            return Futures.immediateFuture(
                if (item != null) LibraryResult.ofItem(item, null)
                else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            )
        }

        /**
         * The deep-link resolution point. A launcher browse-tap (or a voice
         * result selection) arrives here as the items the controller wants
         * played. The scaffold resolves them against the tree and dispatches
         * initiation to the host — playback itself never renders inside any
         * player in this library; the contract is documented in the design
         * record. The returned items are the tree-enriched versions so
         * controllers display correct metadata during establishment.
         */
        override fun onSetMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            GeckoLog.d(TAG, "onSetMediaItems: ${mediaItems.size} items, first=${mediaItems.firstOrNull()?.mediaId}, startIndex=$startIndex")
            val resolved = mediaItems.map { item ->
                if (item.mediaId != null) {
                    (try { tree.item(item.mediaId) } catch (t: Throwable) { null }) ?: item
                } else item
            }
            val focusedIndex = if (startIndex in resolved.indices) startIndex else 0
            val focused = resolved.getOrNull(focusedIndex)
            focused?.mediaId?.let { mediaId ->
                GeckoLog.d(TAG, "deep-link resolution firing for $mediaId")
                try {
                    onPlayMediaIdRequested(mediaId)
                } catch (t: Throwable) {
                    // A throwing host callback must not break the binder
                    // surface — launchers would otherwise see a dead service
                    // because the host's navigation code had a bad day.
                    GeckoLog.w(TAG, "onPlayMediaIdRequested threw for $mediaId", t)
                }
            }
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(resolved, focusedIndex, startPositionMs)
            )
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            val results = try {
                tree.search(query)
            } catch (t: Throwable) {
                GeckoLog.w(TAG, "Browse tree threw in search($query)", t)
                emptyList()
            }
            lastSearchQuery = query
            lastSearchResults = results
            session.notifySearchResultChanged(browser, query, results.size, params)
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val results = if (query == lastSearchQuery) lastSearchResults else emptyList()
            val sliced = slicePage(results, page, pageSize)
            return Futures.immediateFuture(
                LibraryResult.ofItemList(ImmutableList.copyOf(sliced), params)
            )
        }

        // Small helper shape for uniform error handling where applied.
        private inline fun guard(block: (Unit) -> ListenableFuture<LibraryResult<MediaItem>>): ListenableFuture<LibraryResult<MediaItem>> {
            return try {
                block(Unit)
            } catch (t: Throwable) {
                GeckoLog.w(TAG, "Browse tree threw", t)
                Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_UNKNOWN))
            }
        }
    }

    companion object {
        private const val TAG = "GeckoMediaLibrarySvc"

        /**
         * Media3 page semantics: AAOS/Auto never paginate (documented — the
         * page/pageSize params must not be load-bearing), but a controller
         * that does ask gets a correct slice: a page beyond the end answers
         * empty, never the whole list repeated. Non-positive pageSize means
         * the controller didn't ask for paging at all.
         */
        internal fun <T> slicePage(items: List<T>, page: Int, pageSize: Int): List<T> {
            if (pageSize <= 0) return items
            val from = (page * pageSize).coerceAtMost(items.size)
            val to = (from + pageSize).coerceAtMost(items.size)
            return items.subList(from, to)
        }
    }
}
