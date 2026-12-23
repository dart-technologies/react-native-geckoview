package com.reactnative.geckoview.example

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.reactnative.geckoview.GeckoBrowseTreeProvider
import androidx.media3.session.MediaLibraryService
import com.reactnative.geckoview.GeckoMediaLibraryService

/**
 * Reference integration for the media-library scaffold — the shape hosts
 * copy. The tree here doubles as the e2e instrument: its playable items
 * are the hermetic harness pages, so a simulated launcher can browse and
 * deep-link entirely within the test origin.
 *
 * The tree is static native-side content by design; hosts with dynamic
 * catalogs implement the same interface over their cached catalog. The
 * mediaId→URL resolution happens host-side in JS (App.tsx), keyed on the
 * same mediaIds — the host owns that mapping wherever its source of truth
 * lives; the scaffold only passes mediaIds through verbatim.
 */
@UnstableApi
class ExampleMediaLibraryService : GeckoMediaLibraryService() {

    override fun createBrowseTree(): GeckoBrowseTreeProvider = ExampleTree()

    private class ExampleTree : GeckoBrowseTreeProvider {
        private fun browsable(id: String, title: String): MediaItem =
            MediaItem.Builder()
                .setMediaId(id)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(title)
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .build()
                )
                .build()

        private fun playable(id: String, title: String, subtitle: String): MediaItem =
            MediaItem.Builder()
                .setMediaId(id)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(title)
                        .setSubtitle(subtitle)
                        .setIsBrowsable(false)
                        .setIsPlayable(true)
                        .build()
                )
                .build()

        private val root = browsable("root", "GeckoView Example")
        private val mediaFolder = browsable("hermetic-media", "Hermetic Media")
        private val tone = playable("hermetic-tone", "Hermetic Tone", "looping test tone")
        private val live = playable("hermetic-live", "Hermetic Live", "unbounded test stream")

        // The static tree is already AAOS-conformant (one browsable root
        // child, well under the four-tab limit) — no hint adaptation needed.
        override fun rootItem(params: MediaLibraryService.LibraryParams?): MediaItem = root

        override fun childrenOf(parentId: String): List<MediaItem> = when (parentId) {
            "root" -> listOf(mediaFolder)
            "hermetic-media" -> listOf(tone, live)
            else -> emptyList()
        }

        override fun item(mediaId: String): MediaItem? = when (mediaId) {
            "root" -> root
            "hermetic-media" -> mediaFolder
            "hermetic-tone" -> tone
            "hermetic-live" -> live
            else -> null
        }

        override fun search(query: String): List<MediaItem> {
            val q = query.lowercase()
            return listOf(tone, live).filter {
                it.mediaMetadata.title?.toString()?.lowercase()?.contains(q) == true
            }
        }
    }
}
