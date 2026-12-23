package com.reactnative.geckoview

import android.view.KeyEvent
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.Runs
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoSession
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * B1 regression suite — focus-independent D-pad transport. The decision
 * surface under test: which keys are swallowed into transport commands
 * versus falling through to the page, gated on media activation.
 * `dispatchKeyEvent` returning true means the key was consumed (the page
 * never sees it); false means it fell through. See
 * docs/DESIGN-dpad-transport.md.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GeckoTransportViewTest {

    private lateinit var view: GeckoTransportView
    private lateinit var session: GeckoSession
    private lateinit var delegate: MediaDelegate

    @Before
    fun setUp() {
        mockkObject(GeckoSessionManager)
        GeckoSessionManager.setPlaybackAllowed(true)

        view = GeckoTransportView(RuntimeEnvironment.getApplication())
        session = mockk(relaxed = true)
        delegate = mockk(relaxed = true)
        every { session.isOpen } returns true
        every { session.mediaSessionDelegate } returns delegate
    }

    @After
    fun tearDown() {
        GeckoTransportView.clearActiveViewsForTesting()
        unmockkAll()
    }

    private fun bindSession() {
        view.setSession(session)
    }

    private fun pressKey(keyCode: Int): Boolean =
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))

    @Test
    fun `mapped center key with active media is consumed and dispatches play-pause`() {
        bindSession()
        every { delegate.hasActivatedMedia() } returns true
        every { delegate.isAnythingPlaying() } returns true
        every { delegate.dispatchTransportCommand(any()) } just Runs
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to "togglePlayPause")

        assertTrue(pressKey(KeyEvent.KEYCODE_DPAD_CENTER))
        verify { delegate.dispatchTransportCommand(TransportCommand.PAUSE) }
    }

    @Test
    fun `toggle resolves to play when media is active but paused`() {
        bindSession()
        every { delegate.hasActivatedMedia() } returns true
        every { delegate.isAnythingPlaying() } returns false
        every { delegate.dispatchTransportCommand(any()) } just Runs
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to "togglePlayPause")

        assertTrue(pressKey(KeyEvent.KEYCODE_DPAD_CENTER))
        verify { delegate.dispatchTransportCommand(TransportCommand.PLAY) }
    }

    @Test
    fun `mapped key with NO active media falls through to the page`() {
        // The gating non-vacuity pair: identical setup to the interception
        // tests minus activation — the key must reach the page so center
        // stays usable as the activation affordance.
        bindSession()
        every { delegate.hasActivatedMedia() } returns false
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to "togglePlayPause")

        assertFalse(pressKey(KeyEvent.KEYCODE_DPAD_CENTER))
        verify(exactly = 0) { delegate.dispatchTransportCommand(any()) }
    }

    @Test
    fun `unmapped key falls through even with active media`() {
        bindSession()
        every { delegate.hasActivatedMedia() } returns true
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to "togglePlayPause")

        assertFalse(pressKey(KeyEvent.KEYCODE_DPAD_LEFT))
        verify(exactly = 0) { delegate.dispatchTransportCommand(any()) }
    }

    @Test
    fun `null keymap intercepts nothing`() {
        bindSession()
        every { delegate.hasActivatedMedia() } returns true
        view.transportKeyCodes = null

        assertFalse(pressKey(KeyEvent.KEYCODE_DPAD_CENTER))
        verify(exactly = 0) { delegate.dispatchTransportCommand(any()) }
    }

    @Test
    fun `no bound session intercepts nothing`() {
        // No setSession — the view is fresh. Even with a keymap, there is
        // no delegate to gate or dispatch through.
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to "togglePlayPause")

        assertFalse(pressKey(KeyEvent.KEYCODE_DPAD_CENTER))
    }

    @Test
    fun `key up for a mapped key is consumed while media is active but dispatches nothing`() {
        // Symmetric consumption hygiene: the press was consumed, so the
        // release must not strays into the page either — but it must never
        // dispatch a second command.
        bindSession()
        every { delegate.hasActivatedMedia() } returns true
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to "togglePlayPause")

        assertTrue(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)))
        verify(exactly = 0) { delegate.dispatchTransportCommand(any()) }
    }

    @Test
    fun `key up falls through when media is inactive`() {
        // The pairing boundary: with nothing active the press went to the
        // page, so the release must too.
        bindSession()
        every { delegate.hasActivatedMedia() } returns false
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to "togglePlayPause")

        assertFalse(view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)))
    }

    @Test
    fun `seek verbs map to their transport commands`() {
        bindSession()
        every { delegate.hasActivatedMedia() } returns true
        every { delegate.isAnythingPlaying() } returns true
        every { delegate.dispatchTransportCommand(any()) } just Runs
        view.transportKeyCodes = mapOf(
            KeyEvent.KEYCODE_DPAD_LEFT to "seekBack",
            KeyEvent.KEYCODE_DPAD_RIGHT to "seekForward",
            KeyEvent.KEYCODE_NAVIGATE_NEXT to "nextTrack",
            KeyEvent.KEYCODE_NAVIGATE_PREVIOUS to "previousTrack"
        )

        assertTrue(pressKey(KeyEvent.KEYCODE_DPAD_LEFT))
        assertTrue(pressKey(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertTrue(pressKey(KeyEvent.KEYCODE_NAVIGATE_NEXT))
        assertTrue(pressKey(KeyEvent.KEYCODE_NAVIGATE_PREVIOUS))
        verify { delegate.dispatchTransportCommand(TransportCommand.SEEK_BACK) }
        verify { delegate.dispatchTransportCommand(TransportCommand.SEEK_FORWARD) }
        verify { delegate.dispatchTransportCommand(TransportCommand.NEXT_TRACK) }
        verify { delegate.dispatchTransportCommand(TransportCommand.PREVIOUS_TRACK) }
    }

    @Test
    fun `intercepted keys dispatch regardless of gate state — the gate lives downstream`() {
        // Composition invariant, pinned honestly at both layers: this test
        // pins that the view consumes and dispatches the key irrespective of
        // restriction state (media is active, so the key must not reach the
        // page); MediaDelegateTest pins that dispatchTransportCommand itself
        // swallows execution while restricted. The mock here means gate
        // behavior is NOT under test in this class — do not strengthen this
        // test's name beyond what it verifies.
        bindSession()
        every { delegate.hasActivatedMedia() } returns true
        every { delegate.isAnythingPlaying() } returns true
        every { delegate.dispatchTransportCommand(any()) } just Runs
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to "togglePlayPause")

        // Gate closed: the view still consumes (dispatch happens; the gate
        // inside the delegate swallows execution) — the key never falls
        // through to the page either way.
        GeckoSessionManager.setPlaybackAllowed(false, GeckoSessionManager.SOURCE_HOST_NATIVE)
        assertTrue(pressKey(KeyEvent.KEYCODE_DPAD_CENTER))
        verify { delegate.dispatchTransportCommand(any()) }
        GeckoSessionManager.setPlaybackAllowed(true, GeckoSessionManager.SOURCE_HOST_NATIVE)
    }

    @Test
    fun `prop parsing drops unknown keys and verbs`() {
        val manager = GeckoViewManagerImpl()
        val map = com.facebook.react.bridge.JavaOnlyMap.of(
            "dpadCenter", "togglePlayPause",
            "notAKey", "play",
            "dpadLeft", "notAVerb"
        )
        manager.setTransportKeyMap(view, map)

        val codes = view.transportKeyCodes!!
        assertTrue(codes.size == 1)
        assertTrue(codes[KeyEvent.KEYCODE_DPAD_CENTER] == "togglePlayPause")
    }

    @Test
    fun `prop parsing null clears the map`() {
        val manager = GeckoViewManagerImpl()
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to "togglePlayPause")
        manager.setTransportKeyMap(view, null)
        assertTrue(view.transportKeyCodes == null)
    }

    @Test
    fun `forwarding returns false when no views are registered`() {
        assertFalse(
            GeckoTransportView.dispatchKeyEventToActiveView(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
            )
        )
    }

    @Test
    fun `forwarded key reaches interception on an attached view`() {
        // The chrome-layout contract: keys the activity forwards are
        // evaluated for transport exactly as if they had arrived through
        // the focus chain.
        bindSession()
        every { delegate.hasActivatedMedia() } returns true
        every { delegate.isAnythingPlaying() } returns true
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to "togglePlayPause")
        view.registerForForwarding()

        assertTrue(
            GeckoTransportView.dispatchKeyEventToActiveView(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
            )
        )
        verify { delegate.dispatchTransportCommand(TransportCommand.PAUSE) }
    }

    @Test
    fun `forwarded key with inactive media is untouched — never a second path into content`() {
        // The load-bearing honesty of the forwarding design: an unconsumed
        // forward must not deliver the key anywhere — normal dispatch owns
        // unconsumed keys exactly as if forwarding did not exist. Returning
        // false is the whole contract; the view's page-facing dispatch is
        // structurally unreachable because forwarding evaluates only the
        // interception half.
        bindSession()
        every { delegate.hasActivatedMedia() } returns false
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to "togglePlayPause")
        view.registerForForwarding()

        assertFalse(
            GeckoTransportView.dispatchKeyEventToActiveView(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
            )
        )
        verify(exactly = 0) { delegate.dispatchTransportCommand(any()) }
    }

    @Test
    fun `forwarding skips views with empty keymaps`() {
        bindSession()
        every { delegate.hasActivatedMedia() } returns true
        view.transportKeyCodes = emptyMap()
        view.registerForForwarding()

        assertFalse(
            GeckoTransportView.dispatchKeyEventToActiveView(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
            )
        )
    }


    @Test
    fun `editing focus decision — editables own keys, everything else does not`() {
        // The pure half of the yield contract: only editable text fields
        // qualify. Null (nothing focused — the TV normal), chrome buttons,
        // and the browser surface itself all leave transport interception
        // live.
        val editText = android.widget.EditText(RuntimeEnvironment.getApplication())
        val plainView = android.view.View(RuntimeEnvironment.getApplication())
        assertTrue(GeckoTransportView.isEditingFocus(editText))
        assertFalse(GeckoTransportView.isEditingFocus(plainView))
        assertFalse(GeckoTransportView.isEditingFocus(null))
    }

    @Test
    fun `forwarded enter with a focused text field in the window is never intercepted`() {
        // Regression pin for the navigation-swallow defect (H1): activity
        // forwarding evaluates ahead of normal dispatch, so without the
        // yield a media-active transport map eats the url bar's submit key —
        // the user watches playback toggle instead of navigating. With any
        // editable focused in the window the forward must fall through,
        // even with active media and a mapped enter.
        bindSession()
        every { delegate.hasActivatedMedia() } returns true
        every { delegate.isAnythingPlaying() } returns true
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_ENTER to "togglePlayPause")

        val root = android.widget.FrameLayout(RuntimeEnvironment.getApplication())
        val editText = android.widget.EditText(RuntimeEnvironment.getApplication())
        root.addView(view)
        root.addView(editText)
        editText.isFocusable = true
        editText.isFocusableInTouchMode = true
        editText.requestFocus()
        assertTrue("robolectric focus plumbing must grant the field focus", editText.isFocused)
        view.registerForForwarding()

        assertFalse(
            GeckoTransportView.dispatchKeyEventToActiveView(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
            )
        )
        verify(exactly = 0) { delegate.dispatchTransportCommand(any()) }
    }

    @Test
    fun `forwarded enter with non-editing focus in the window is intercepted`() {
        // The yield is scoped, not a blanket disable: focus on anything
        // non-editable — the TV steady state — leaves transport primary.
        bindSession()
        every { delegate.hasActivatedMedia() } returns true
        every { delegate.isAnythingPlaying() } returns true
        every { delegate.dispatchTransportCommand(any()) } just Runs
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_ENTER to "togglePlayPause")

        val root = android.widget.FrameLayout(RuntimeEnvironment.getApplication())
        val button = android.widget.Button(RuntimeEnvironment.getApplication())
        root.addView(view)
        root.addView(button)
        button.isFocusable = true
        button.isFocusableInTouchMode = true
        button.requestFocus()
        assertTrue(button.isFocused)
        view.registerForForwarding()

        assertTrue(
            GeckoTransportView.dispatchKeyEventToActiveView(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
            )
        )
        verify { delegate.dispatchTransportCommand(TransportCommand.PAUSE) }
    }

    @Test
    fun `held toggle key repeats are consumed but never re-dispatched`() {
        // Scan round 1: DPAD keys auto-repeat when held — a repeating
        // toggle would oscillate playback within one press.
        bindSession()
        every { delegate.hasActivatedMedia() } returns true
        every { delegate.isAnythingPlaying() } returns true
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to "togglePlayPause")

        val repeatPress = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 3)
        assertTrue(view.dispatchKeyEvent(repeatPress))
        verify(exactly = 0) { delegate.dispatchTransportCommand(any()) }
    }

    @Test
    fun `held seek key repeats do dispatch — hold-to-seek is the intended behavior`() {
        bindSession()
        every { delegate.hasActivatedMedia() } returns true
        every { delegate.isAnythingPlaying() } returns true
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_RIGHT to "seekForward")

        val repeatPress = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 3)
        assertTrue(view.dispatchKeyEvent(repeatPress))
        verify { delegate.dispatchTransportCommand(TransportCommand.SEEK_FORWARD) }
    }

    @Test
    fun `repeat of a toggle falls through when media is inactive — nothing was ever intercepted`() {
        bindSession()
        every { delegate.hasActivatedMedia() } returns false
        view.transportKeyCodes = mapOf(KeyEvent.KEYCODE_DPAD_CENTER to "togglePlayPause")

        val repeatPress = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 3)
        assertFalse(view.dispatchKeyEvent(repeatPress))
    }

}
