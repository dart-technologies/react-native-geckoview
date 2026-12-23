package com.reactnative.geckoview

import androidx.media3.common.MediaItem

/**
 * Host-provided browse content for [GeckoMediaLibraryService] — the tree
 * launchers render and deep-link into. The library owns all plumbing; the
 * host owns only content. Design record: docs/DESIGN-media-library-scaffold.md.
 *
 * Contract:
 * - Items are either *browsable* (folders — children resolve through
 *   [childrenOf]) or *playable* (deep-link targets — taps/searches resolve
 *   through [item] and dispatch to the host's play callback). Media3 idioms;
 *   an item may technically be both but hosts should not need that.
 * - Everything is synchronous: implementations are expected to hold their
 *   tree in memory or cache it — the scaffold calls these on the main
 *   thread inside Media3 binder callbacks, so a blocking network read here
 *   is an ANR-shaped bug the host owns. Keep trees small and cached.
 * - mediaIds are the host's own stable identifiers — the library never
 *   interprets them, only passes them back.
 */
interface GeckoBrowseTreeProvider {
    /** The browsable root item the launcher starts from. */
    fun rootItem(): MediaItem

    /** Children of a browsable parent; empty list for leaves or unknown ids. */
    fun childrenOf(parentId: String): List<MediaItem>

    /**
     * Full resolution of a mediaId — used to enrich deep-link items and to
     * answer direct item lookups. Null when the id is unknown: the scaffold
     * reports lookup failure to the controller rather than fabricating.
     */
    fun item(mediaId: String): MediaItem?

    /**
     * Voice-search entry point — results are playable items matching the
     * query. Default empty: a host that does not implement search simply
     * offers no voice-initiation surface; voice *transport* works regardless
     * through the composite player.
     */
    fun search(query: String): List<MediaItem> = emptyList()
}
