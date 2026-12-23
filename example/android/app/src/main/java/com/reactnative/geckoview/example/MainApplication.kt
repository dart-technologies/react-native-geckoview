package com.reactnative.geckoview.example

import android.app.Application
import com.facebook.react.PackageList
import com.facebook.react.ReactApplication
import com.facebook.react.ReactHost
import com.facebook.react.ReactNativeApplicationEntryPoint.loadReactNative
import com.facebook.react.defaults.DefaultReactHost.getDefaultReactHost
import com.facebook.react.internal.featureflags.ReactNativeFeatureFlags
import com.facebook.react.internal.featureflags.ReactNativeFeatureFlagsDefaults

class MainApplication : Application(), ReactApplication {
  override val reactHost: ReactHost by lazy {
    getDefaultReactHost(
      context = applicationContext,
      packageList = PackageList(this).packages.apply {
        // e2e-only launcher simulation — drives the media-library service
        // through a real MediaBrowser client. Debug-and-test-surface only in
        // spirit; the release example keeps it because the detox matrix runs
        // release builds.
        add(LauncherSimPackage())
      },
      useDevSupport = BuildConfig.DEBUG,
    )
  }

  override fun onCreate() {
    super.onCreate()
    loadReactNative(this)
    // Two RN 0.89 feature-flag pins, both load-bearing for this app:
    //
    // useTurboModuleInterop: GeckoViewModule is a legacy (non-codegen)
    // native module, and 0.89 defaults the interop bridge off — without
    // this pin the JS runtime reports the package as unlinked. Consumer
    // hosts need the same pin until the library ships its turbo module;
    // see the migration guide in docs/ADVANCED.md.
    //
    // enablePreparedTextLayout: harness-only. RN 0.89 renders Text as
    // PreparedLayoutTextView, invisible to detox's TextView-based matchers
    // (upstream wix/Detox#5000); the e2e oracle layer reads event text
    // constantly. The library itself is indifferent to RN text rendering.
    //
    // The pin must go through dangerouslyForceOverride: load() consumes
    // the single override() slot with the release-level provider, and a
    // second override() call throws. Safe here because both flags are
    // first read at render/module-load time, long after onCreate.
    ReactNativeFeatureFlags.dangerouslyForceOverride(object : ReactNativeFeatureFlagsDefaults() {
      override fun enablePreparedTextLayout(): Boolean = false
      override fun useTurboModuleInterop(): Boolean = true
    })
  }
}
