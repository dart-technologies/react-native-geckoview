# Host migration guide — RN 0.89 + targetSdk 37

For hosts embedding react-native-geckoview and moving to React Native 0.89.
The library itself compiles unchanged against 0.89 — the migration cost is
host-side configuration. Every step below is validated end-to-end in the
example app (`example/`), which runs the full detox e2e matrix on exactly
this stack; the evidence chain is in `docs/PROBE-detox-rn089.md` and the
behavior audit in `docs/MIGRATION-targetsdk-37.md`.

## 1. Dependencies

```jsonc
{
  "dependencies": { "react-native": "0.89.1" },
  "devDependencies": {
    "@react-native-community/cli": "^21",          // autolinking moved here
    "@react-native/community-cli-plugin": "0.89.1", // NEW — the bundle command moved here; must match RN exactly
    "@react-native/babel-preset": "0.89.1"          // and the rest of the preset family
  }
}
```

Without the cli-plugin, bundling fails at
`createBundleReleaseJsAndAssets` with a missing-command error. cli 20.x
fails silently worse: autolinking discovers **zero** native dependencies
with no error — the app builds and then dies at runtime.

## 2. Native build alignment

- **`ndkVersion = "28.2.13676358"`** — load-bearing, not cosmetic. RN
  0.89's fbjni references `__cxa_init_primary_exception`; an older NDK's
  `libc++_shared.so` wins the apk merge and the process dies at startup
  with `dlopen failed: cannot locate symbol`. The symptom misleads (the
  DSO is present in the apk) — the real error is the symbol line in logcat.
- Remove `fabricEnabled = true` from your activity's
  `DefaultReactActivityDelegate` — the parameter is gone (New Architecture
  is the only architecture).
- **`gradlew clean` before the first post-migration build** — incremental
  outputs across the migration are poisoned (strip-task outputs do not
  re-key correctly across NDK changes).

## 3. The turbo-interop bridge pin — needed only if YOU ship legacy modules

RN 0.89 defaults `useTurboModuleInterop()` to **false** — legacy
(non-codegen) native modules no longer load. **As of library v0.7.0,
`GeckoViewModule` is a turbo module** (codegen spec +
`NativeGeckoViewModuleSpec`), so this library loads with no pin on either
architecture. You need the pin only if your own host (or another library
you ship) still carries legacy modules:

```kotlin
ReactNativeFeatureFlags.dangerouslyForceOverride(object : ReactNativeFeatureFlagsDefaults() {
  override fun useTurboModuleInterop(): Boolean = true
})
```

Notes:

- If you do pin: it must be `dangerouslyForceOverride`, not `override`:
  `load()` consumes the single override slot with the release-level
  provider, and a second `override()` call throws at startup. The force
  path is safe here because the flag is first read at module-load time,
  long after `onCreate`.
- **Hosts migrating off v0.6.x or earlier**: drop any library-specific
  wiring you added for the legacy module — the turbo module registers
  through the same package and the JS surface is unchanged. There is no
  host-facing migration step for the library itself beyond rebuilding.
- The wire types are unchanged; the turbo spec pins exactly the contract
  the legacy bridge carried (including `evaluateJavaScript`'s
  JSON-encoded string return).
- **Bridge removal timeline**: the interop flag is RN's migration
  surface, not a permanent feature — expect it to disappear in a future
  RN release the way `fabricEnabled` did in 0.89. Because the library's
  module is turbo-native as of v0.7.0, that removal is a non-event for
  hosts that ship no legacy modules of their own: nothing in this
  library's loading path touches the interop bridge. Hosts mid-migration
  with legacy modules of their own keep the pin until their own modules
  are ported — the pin is yours, not ours.

## 4. targetSdk 37

The full behavior audit is `docs/MIGRATION-targetsdk-37.md` — the short
version for hosts:

- **Declare `android.permission.ACCESS_LOCAL_NETWORK` if any content you
  load is on the LAN.** Mandatory runtime permission at target 37 —
  `http://192.168.x.x` signage endpoints, local control panels, device
  APIs. Gecko content loads run in your app's uid, so the permission gates
  gecko networking the same as app networking. It is a runtime permission:
  kiosk fleets should pre-grant via MDM (`pm grant`). The library does not
  declare it for you — remote-only hosts shouldn't carry it.
- **Background audio hardening** (all-apps, not target-gated): audio
  playback, focus and volume from the background now require a visible
  activity or a while-in-use foreground service, and **fail silently**
  otherwise. Foreground kiosk playback is unaffected. If your host plays
  audio screen-off, you need a `mediaPlayback` FGS (media3
  `MediaSessionService` handles the lifecycle for you). Test with
  `adb shell cmd audio set-enable-hardening throw` — loud-failure mode.
- **Memory limiter** (all-apps): Android 17 imposes per-app memory limits.
  GeckoView is memory-heavy; baseline your host and watch
  `ApplicationExitInfo` for `REASON_MEMORY_LIMITER` on long-uptime
  deployments.

## 5. If you e2e-test with detox

Detox older than the upstream RN-0.89 fix does not compile or idle
correctly against 0.89. The composite patch is small and proven — three
files, applied here via yarn-berry patching in `example/.yarn/patches/`
(copy the patch file and the dependency entry; patch-package works too).
Details and decision rationale: `docs/PROBE-detox-rn089.md`.

Additionally pin `enablePreparedTextLayout=false` in the same
feature-flag override if your tests match on text — RN 0.89 renders
`<Text>` as `PreparedLayoutTextView`, invisible to detox's TextView-based
matchers (upstream wix/Detox#5000). This is harness configuration only;
your app is free to ship the new renderer.

## Checklist

- [ ] cli ^21 + community-cli-plugin matching RN version
- [ ] ndkVersion 28.2.13676358
- [ ] fabricEnabled removed
- [ ] gradlew clean, then build
- [ ] useTurboModuleInterop pin — only if your host or another dependency ships legacy modules (not needed for this library ≥v0.7.0)
- [ ] ACCESS_LOCAL_NETWORK if loading LAN content (+ grant design)
- [ ] background-audio posture reviewed if playing screen-off
- [ ] detox patch + prepared-text pin if e2e-testing
