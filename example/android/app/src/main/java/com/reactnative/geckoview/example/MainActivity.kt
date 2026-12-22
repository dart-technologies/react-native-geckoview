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
    // The harness seam activates only when the launch itself carries the
    // harness signal — ordinary icon-tap and deep-link launches never get
    // the fullscreen gate lifted. The threat model is remote web content,
    // not a local actor who can already launch apps with custom intents.
    // Detox forwards user launch args as strings inside the intent's nested
    // "launchArgs" bundle (com.wix.detox.ActivityLaunchHelper); the flat
    // shapes are accepted too so a direct `am start` invocation works.
    val nested = intent?.getBundleExtra("launchArgs")?.getString(E2E_HARNESS_EXTRA)
    val harnessSignaled = nested == "true" ||
      intent?.getStringExtra(E2E_HARNESS_EXTRA) == "true" ||
      intent?.getBooleanExtra(E2E_HARNESS_EXTRA, false) == true
    if (harnessSignaled) {
      applyHarnessPrefs()
    }
  }

  /**
   * E2e harness seam, example-scope and deliberately NOT library behavior:
   * gecko's spec-compliant transient-activation gate for requestFullscreen
   * cannot be satisfied by synthetic input — measured empirically on this
   * harness (Dec 2026), neither espresso-injected taps nor `adb input tap`
   * register in gecko's activation model at all
   * (`navigator.userActivation.hasBeenActive` stays false through both).
   * The gate therefore makes the fullscreen cooperation chain downstream
   * of it untestable end to end, and the gate itself is gecko's spec
   * behavior, not the contract under test. This pref flips exactly that
   * one switch, on gecko's default branch so nothing persists.
   *
   * Production embedders should NOT copy this: real input — touch, and on
   * TV/AAOS the activation-capable keys — satisfies the gate naturally. If
   * a kiosk-class product genuinely needs activation-less fullscreen, that
   * is a library-surface conversation, not a copy-paste of a test seam.
   */
  private fun applyHarnessPrefs() {
    // The pref channel answers through the runtime's event listeners —
    // dispatching before they register is a silent no-op (the result never
    // completes, so no handler fires at all). Force creation first;
    // getRuntime is the library's own lazily-initialized entry point and
    // creation is legal here because onCreate runs on the UI thread. Native
    // bootstrap is still asynchronous after create() returns, so the write
    // retries on a bounded loop until gecko confirms it in the result map.
    com.reactnative.geckoview.GeckoRuntimeManager.getRuntime(applicationContext)
    attemptHarnessPrefWrite(HARNESS_PREF_ATTEMPTS)
  }

  @Volatile private var harnessPrefConfirmed = false

  /**
   * Writes are idempotent, so the loop schedules the next attempt up front
   * and stops once gecko confirms — crucially it does NOT wait on the result
   * to schedule, because a dispatch that lands before the runtime's
   * listeners register never completes either way, and handler-driven
   * retry would die with it.
   */
  private fun attemptHarnessPrefWrite(attemptsLeft: Int) {
    if (harnessPrefConfirmed || attemptsLeft < 1) return
    if (attemptsLeft > 1) {
      android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
        { attemptHarnessPrefWrite(attemptsLeft - 1) },
        HARNESS_PREF_RETRY_DELAY_MS,
      )
    }
    val prefName = "full-screen-api.allow-trusted-requests-only"
    try {
      val pref = org.mozilla.geckoview.GeckoPreferenceController.SetGeckoPreference.setBoolPref(
        prefName,
        false,
        org.mozilla.geckoview.GeckoPreferenceController.PREF_BRANCH_DEFAULT,
      )
      org.mozilla.geckoview.GeckoPreferenceController.setGeckoPrefs(listOf(pref)).accept(
        { result ->
          android.util.Log.i("MainActivity", "harness pref write result: $result")
          if (result?.get(prefName) == true) {
            harnessPrefConfirmed = true
          } else if (attemptsLeft <= 1) {
            android.util.Log.w("MainActivity", "harness pref never confirmed after $HARNESS_PREF_ATTEMPTS attempts")
          }
        },
        { e -> android.util.Log.w("MainActivity", "harness pref rejected", e) },
      )
    } catch (e: Throwable) {
      android.util.Log.w("MainActivity", "harness pref apply failed", e)
    }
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
    const val E2E_HARNESS_EXTRA = "e2eHarness"
    const val HARNESS_PREF_ATTEMPTS = 10
    const val HARNESS_PREF_RETRY_DELAY_MS = 500L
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
