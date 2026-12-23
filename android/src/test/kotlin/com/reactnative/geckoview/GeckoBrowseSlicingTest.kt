package com.reactnative.geckoview

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the browse-pagination courtesy slicing — the exact math a
 * media3-native controller observes when it pages. AAOS never paginates,
 * but a wrong slice corrupts every client that does.
 */
class GeckoBrowseSlicingTest {

    private val items = (1..10).toList()

    @Test
    fun `non-positive pageSize returns everything unpaged`() {
        assertEquals(items, GeckoMediaLibraryService.slicePage(items, 0, 0))
        assertEquals(items, GeckoMediaLibraryService.slicePage(items, 3, -1))
    }

    @Test
    fun `first page slices from the start`() {
        assertEquals(listOf(1, 2, 3, 4), GeckoMediaLibraryService.slicePage(items, 0, 4))
    }

    @Test
    fun `interior page slices the window`() {
        assertEquals(listOf(5, 6, 7, 8), GeckoMediaLibraryService.slicePage(items, 1, 4))
    }

    @Test
    fun `terminal partial page clips at the end`() {
        assertEquals(listOf(9, 10), GeckoMediaLibraryService.slicePage(items, 2, 4))
    }

    @Test
    fun `page beyond the end answers empty rather than repeating`() {
        assertEquals(emptyList<Int>(), GeckoMediaLibraryService.slicePage(items, 3, 4))
        assertEquals(emptyList<Int>(), GeckoMediaLibraryService.slicePage(items, 100, 4))
    }

    @Test
    fun `pageSize larger than the list returns everything on page zero`() {
        assertEquals(items, GeckoMediaLibraryService.slicePage(items, 0, 50))
    }

    @Test
    fun `pageSize larger than the list answers empty on page one`() {
        assertEquals(emptyList<Int>(), GeckoMediaLibraryService.slicePage(items, 1, 50))
    }
}
