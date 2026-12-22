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
      DefaultReactActivityDelegate(this, mainComponentName, fabricEnabled = true)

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
