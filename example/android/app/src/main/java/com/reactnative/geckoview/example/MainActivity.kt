package com.reactnative.geckoview.example

import android.os.Bundle
import android.view.KeyEvent
import com.facebook.react.ReactActivity
import com.reactnative.geckoview.GeckoTransportView
import com.facebook.react.ReactActivityDelegate
import com.facebook.react.defaults.DefaultReactActivityDelegate

class MainActivity : ReactActivity() {

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Reference integration for the playback-restriction host contract:
    // on automotive, drive the library gate from the car's UX-restriction
    // state; a no-op everywhere else.
    CarUxRestrictionWiring.install(applicationContext)
    installReferenceArtwork()
  }

  /**
   * Reference host artwork (A2): a real catalog host ships artwork with the
   * app or fetches it from its own CDN — always host-controlled input,
   * never page-derived. This example embeds a small PNG and materializes
   * it in filesDir so the JS reference flow supplies a file:// uri; the
   * path is the stable filesDir location the app owns. Written once and
   * left in place — 99 bytes.
   */
  private fun installReferenceArtwork() {
    try {
      val file = java.io.File(filesDir, REFERENCE_ARTWORK_FILENAME)
      if (!file.exists()) {
        val bytes = android.util.Base64.decode(REFERENCE_ARTWORK_BASE64, android.util.Base64.DEFAULT)
        file.writeBytes(bytes)
      }
    } catch (e: Exception) {
      // Reference-materialization failure must never cost the app its
      // startup; the supply flow degrades to no artwork on its own.
      android.util.Log.w("MainActivity", "reference artwork install failed", e)
    }
  }

  companion object {
    const val REFERENCE_ARTWORK_FILENAME = "reference-artwork.png"
    // 32x32 solid-color PNG — valid image bytes, deliberately plain: the
    // reference demonstrates the supply contract, not graphic design.
    const val REFERENCE_ARTWORK_BASE64 =
      "iVBORw0KGgoAAAANSUhEUgAAACAAAAAgCAIAAAD8GO2jAAAAKklEQVR42mPgDl9CU8QwasGo" +
      "BaMWjFowasGoBaMWjFowasGoBaMWDBULAJxQGD0O5CA7AAAAAElFTkSuQmCC"
  }

  /**
   * Returns the name of the main component registered from JavaScript. This is used to schedule
   * rendering of the component.
   */
  override fun getMainComponentName(): String = "example"

  /**
   * Returns the instance of the [ReactActivityDelegate]. We use [DefaultReactActivityDelegate]
   * which allows you to enable New Architecture with a single boolean flags [fabricEnabled]
   */
  override fun createReactActivityDelegate(): ReactActivityDelegate =
      object : DefaultReactActivityDelegate(this, mainComponentName, fabricEnabled = true) {
        // The artwork path reaches JS as an initial prop rather than a
        // hardcoded constant: filesDir is per-user on multi-user devices,
        // so a compile-time /data/data path points at user zero's files
        // for every secondary user (scan round 1). Initial props ride the
        // standard launch-options channel — no extra native surface.
        override fun getLaunchOptions(): Bundle {
          return Bundle().apply {
            putString(
              "referenceArtworkUri",
              "file://" + java.io.File(this@MainActivity.filesDir, REFERENCE_ARTWORK_FILENAME).absolutePath
            )
          }
        }
      }

  /**
   * Reference integration for focus-independent transport in a chrome-heavy
   * layout — the documented activity-level forwarding. This activity keeps
   * Android focus in its toolbar chrome (the url input holds it after every
   * navigation), so keys never travel the focus chain down to the browser
   * surface; without this forward the feature is dead here, which is exactly
   * the boundary docs/DESIGN-dpad-transport.md §2 describes. In the dominant
   * TV/AAOS embedding the surface holds focus and no forwarding is needed.
   * Unconsumed keys fall through to normal dispatch unchanged.
   */
  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    if (GeckoTransportView.dispatchKeyEventToActiveView(event)) return true
    return super.dispatchKeyEvent(event)
  }
}
