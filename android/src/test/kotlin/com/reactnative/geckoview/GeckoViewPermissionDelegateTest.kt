package com.reactnative.geckoview

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoSession
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests for [GeckoViewPermissionDelegate].
 *
 * GeckoView's `ContentPermission` exposes `permission` and `uri` as public
 * final fields, which MockK cannot stub directly. Values are set via
 * [TestHelpers.setField] after creating the mock.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GeckoViewPermissionDelegateTest {

    private val module: GeckoViewModule = mockk(relaxed = true)
    private val session: GeckoSession = mockk(relaxed = true)
    private lateinit var permissionDelegate: GeckoViewPermissionDelegate
    private val testViewId = 101

    @Before
    fun setUp() {
        TestHelpers.mockArguments()
        GeckoViewPermissionDelegate.autoGrantDrm = false
        GeckoViewPermissionDelegate.autoGrantAutoplay = false
        permissionDelegate = GeckoViewPermissionDelegate(module, testViewId)
        // The store reports whether the request was attributable to a pooled
        // session; the default in tests is the ordinary stored-path.
        every { module.storePendingPermission(any(), any(), any()) } returns true
    }

    @After
    fun tearDown() {
        TestHelpers.unmockArguments()
        GeckoViewPermissionDelegate.autoGrantDrm = false
        GeckoViewPermissionDelegate.autoGrantAutoplay = false
    }

    private fun mockPermission(
        permissionType: Int,
        uri: String = "https://example.com",
    ): GeckoSession.PermissionDelegate.ContentPermission {
        val perm = mockk<GeckoSession.PermissionDelegate.ContentPermission>(relaxed = true)
        TestHelpers.setField(perm, "permission", permissionType)
        TestHelpers.setField(perm, "uri", uri)
        return perm
    }

    @Test
    fun `permission delegate can be instantiated`() {
        assertNotNull(permissionDelegate)
    }

    @Test
    fun `onContentPermissionRequest prompts for media key system access by default`() {
        val perm = mockPermission(GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS)

        val result = permissionDelegate.onContentPermissionRequest(session, perm)

        assertNotNull(result)
        verify(exactly = 1) { module.sendViewEvent(testViewId, "onPermissionRequest", any()) }
        verify(exactly = 1) { module.storePendingPermission(any(), any(), any()) }
    }

    @Test
    fun `onContentPermissionRequest emits no event when the request could not be attributed`() {
        // Same contract as the prompt twin: an unattributable request is
        // already denied inside the store, so no host event may invite an
        // answer to it.
        every { module.storePendingPermission(any(), any(), any()) } returns false
        val perm = mockPermission(GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS)

        val result = permissionDelegate.onContentPermissionRequest(session, perm)

        assertNotNull(result)
        verify(exactly = 0) { module.sendViewEvent(any(), any(), any()) }
    }

    @Test
    fun `onContentPermissionRequest prompts for autoplay audible by default`() {
        val perm = mockPermission(GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE)

        val result = permissionDelegate.onContentPermissionRequest(session, perm)

        assertNotNull(result)
        verify(exactly = 1) { module.sendViewEvent(testViewId, "onPermissionRequest", any()) }
    }

    @Test
    fun `onContentPermissionRequest prompts for autoplay inaudible by default`() {
        val perm = mockPermission(GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE)

        val result = permissionDelegate.onContentPermissionRequest(session, perm)

        assertNotNull(result)
        verify(exactly = 1) { module.sendViewEvent(testViewId, "onPermissionRequest", any()) }
    }

    @Test
    fun `onContentPermissionRequest prompts for geolocation`() {
        val perm = mockPermission(GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION)

        val result = permissionDelegate.onContentPermissionRequest(session, perm)

        assertNotNull(result)
        verify { module.sendViewEvent(testViewId, "onPermissionRequest", any()) }
        verify { module.storePendingPermission(any(), any(), any()) }
    }

    @Test
    fun `onContentPermissionRequest prompts for notifications`() {
        val perm = mockPermission(GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION)

        val result = permissionDelegate.onContentPermissionRequest(session, perm)

        assertNotNull(result)
        verify { module.sendViewEvent(testViewId, "onPermissionRequest", any()) }
    }

    @Test
    fun `onContentPermissionRequest prompts for persistent storage`() {
        val perm = mockPermission(GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE)

        val result = permissionDelegate.onContentPermissionRequest(session, perm)

        assertNotNull(result)
        verify { module.sendViewEvent(testViewId, "onPermissionRequest", any()) }
    }

    @Test
    fun `onContentPermissionRequest emits for unknown permission types`() {
        val perm = mockPermission(Int.MAX_VALUE)

        val result = permissionDelegate.onContentPermissionRequest(session, perm)

        assertNotNull(result)
        verify { module.sendViewEvent(testViewId, "onPermissionRequest", any()) }
    }

    @Test
    fun `each prompted request registers a distinct pending result`() {
        val perm1 = mockPermission(GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION, "https://a.com")
        val perm2 = mockPermission(GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION, "https://b.com")

        val first = permissionDelegate.onContentPermissionRequest(session, perm1)
        val second = permissionDelegate.onContentPermissionRequest(session, perm2)

        assertNotNull(first)
        assertNotNull(second)
        verify(exactly = 2) { module.sendViewEvent(testViewId, "onPermissionRequest", any()) }
        verify(exactly = 2) { module.storePendingPermission(any(), any(), any()) }
    }

    // ========== explicit DRM/autoplay opt-in ==========

    @Test
    fun `autoGrantDrm=true auto-grants DRM`() {
        GeckoViewPermissionDelegate.autoGrantDrm = true
        try {
            val perm = mockPermission(GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS)
            permissionDelegate.onContentPermissionRequest(session, perm)
            verify(exactly = 0) { module.sendViewEvent(any(), any(), any()) }
            verify(exactly = 0) { module.storePendingPermission(any(), any(), any()) }
        } finally {
            GeckoViewPermissionDelegate.autoGrantDrm = false
        }
    }

    @Test
    fun `autoGrantAutoplay=true auto-grants autoplay`() {
        GeckoViewPermissionDelegate.autoGrantAutoplay = true
        try {
            val audible = mockPermission(GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE)
            val inaudible = mockPermission(GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE)
            permissionDelegate.onContentPermissionRequest(session, audible)
            permissionDelegate.onContentPermissionRequest(session, inaudible)
            verify(exactly = 0) { module.sendViewEvent(any(), any(), any()) }
        } finally {
            GeckoViewPermissionDelegate.autoGrantAutoplay = false
        }
    }

    @Test
    fun `autoGrant flags default to false`() {
        assert(!GeckoViewPermissionDelegate.autoGrantDrm)
        assert(!GeckoViewPermissionDelegate.autoGrantAutoplay)
        val perm = mockPermission(GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS)
        permissionDelegate.onContentPermissionRequest(session, perm)
        verify(exactly = 1) { module.sendViewEvent(testViewId, "onPermissionRequest", any()) }
    }

    // ========== getPermissionString — full constant mapping ==========

    @Test
    fun `getPermissionString maps geolocation`() {
        assertEquals(
            "geolocation",
            permissionDelegate.getPermissionString(GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION),
        )
    }

    @Test
    fun `getPermissionString maps desktop notification`() {
        assertEquals(
            "notification",
            permissionDelegate.getPermissionString(GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION),
        )
    }

    @Test
    fun `getPermissionString maps persistent storage`() {
        assertEquals(
            "persistent_storage",
            permissionDelegate.getPermissionString(GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE),
        )
    }

    @Test
    fun `getPermissionString maps media key system access`() {
        assertEquals(
            "media_key_system_access",
            permissionDelegate.getPermissionString(GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS),
        )
    }

    @Test
    fun `getPermissionString maps autoplay audible`() {
        assertEquals(
            "autoplay_audible",
            permissionDelegate.getPermissionString(GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE),
        )
    }

    @Test
    fun `getPermissionString maps autoplay inaudible`() {
        assertEquals(
            "autoplay_inaudible",
            permissionDelegate.getPermissionString(GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE),
        )
    }

    @Test
    fun `getPermissionString maps xr`() {
        assertEquals(
            "xr",
            permissionDelegate.getPermissionString(GeckoSession.PermissionDelegate.PERMISSION_XR),
        )
    }

    @Test
    fun `getPermissionString maps tracking`() {
        assertEquals(
            "tracking",
            permissionDelegate.getPermissionString(GeckoSession.PermissionDelegate.PERMISSION_TRACKING),
        )
    }

    @Test
    fun `getPermissionString maps storage access`() {
        assertEquals(
            "storage_access",
            permissionDelegate.getPermissionString(GeckoSession.PermissionDelegate.PERMISSION_STORAGE_ACCESS),
        )
    }

    @Test
    fun `getPermissionString maps local device access`() {
        assertEquals(
            "local_device_access",
            permissionDelegate.getPermissionString(GeckoSession.PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS),
        )
    }

    @Test
    fun `getPermissionString maps local network access`() {
        assertEquals(
            "local_network_access",
            permissionDelegate.getPermissionString(GeckoSession.PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS),
        )
    }

    @Test
    fun `every mapped permission type reaches the host with its distinct permission string`() {
        // End-to-end wiring check across ALL mapped types, not just a sample
        // (Class G4 — asymmetric twins): the payload the host receives must
        // carry each distinct string, never "unknown". Before the mappings
        // this test fails — the delegate prompted, but with the generic string.
        val cases = listOf(
            GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION to "geolocation",
            GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION to "notification",
            GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE to "persistent_storage",
            GeckoSession.PermissionDelegate.PERMISSION_XR to "xr",
            GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE to "autoplay_audible",
            GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE to "autoplay_inaudible",
            GeckoSession.PermissionDelegate.PERMISSION_TRACKING to "tracking",
            GeckoSession.PermissionDelegate.PERMISSION_STORAGE_ACCESS to "storage_access",
            GeckoSession.PermissionDelegate.PERMISSION_LOCAL_DEVICE_ACCESS to "local_device_access",
            GeckoSession.PermissionDelegate.PERMISSION_LOCAL_NETWORK_ACCESS to "local_network_access",
        )
        // Autoplay/DRM types auto-grant only when the host opts in; force the
        // secure defaults so the case never depends on test-class ordering.
        GeckoViewPermissionDelegate.autoGrantDrm = false
        GeckoViewPermissionDelegate.autoGrantAutoplay = false
        val capturedParams = mutableListOf<com.facebook.react.bridge.WritableMap>()

        for ((constant, _) in cases) {
            val perm = mockPermission(constant)
            assertNotNull(permissionDelegate.onContentPermissionRequest(session, perm))
        }

        verify(exactly = cases.size) {
            module.sendViewEvent(testViewId, "onPermissionRequest", capture(capturedParams))
        }
        for ((index, entry) in cases.withIndex()) {
            assertEquals(
                "permission string mismatch for constant ${entry.first}",
                entry.second,
                capturedParams[index].getString("permission"),
            )
        }
    }

    @Test
    fun `getPermissionString maps unknown constant to unknown`() {
        assertEquals("unknown", permissionDelegate.getPermissionString(Int.MAX_VALUE))
        assertEquals("unknown", permissionDelegate.getPermissionString(-999))
    }
}
