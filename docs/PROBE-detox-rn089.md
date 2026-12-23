# Detox × RN 0.89 compatibility probe (v0.5.0 workstream A1)

Probe: example app migrated to `react-native` 0.89.1 in a throwaway branch,
detox 20.51.0 carried as a source-project dependency with a composite patch,
2026-12-23. Questions per sprint plan: does a patch-package-style composite
make the harness compile — and does it work at runtime?

## Verdict summary

| layer | outcome |
|---|---|
| `:detox:compileFullReleaseKotlin` vs RN 0.89.1 | **GREEN** with the composite patch (3 files, ~65 diff lines total) |
| example `assembleRelease` + androidTest | **GREEN** |
| standalone launch | **GREEN** — app renders, events flow |
| navigation suite (sync-enabled) | **5/5 GREEN** |
| media suite (establishment stress) | **6/6 GREEN** — establishment 13.2s, activation+transport+imperative API all pass |
| matcher exposure (A2) | **pervasive without mitigation** — see below |

## The composite patch

Three files (the third surfaced only at runtime) in `detox/android/detox/src/full/java/com/wix/detox/reactnative/`:

1. **`ReactApplicationExt.kt`** — `isFabricEnabled()` short-circuits on
   `ReactNativeInfo.isNewArchitectureOnlyVersion()` and otherwise reads
   `DefaultNewArchitectureEntryPoint.fabricEnabled` **reflectively**. Note:
   upstream PR #5006 as written (`isNewArchitectureOnlyVersion() || fabricEnabled`)
   cannot compile in the source-project integration — the removed symbol must
   still resolve at compile time. Reflection is the only shape that both
   compiles against 0.89 and runs correctly on older RN.
2. **`TimersIdlingResource.kt`** — `TimingModule` lookup and the
   `hasActiveTimersInRange` call go reflective. The class is only ever
   instantiated by the old-architecture factory strategy — dead code on
   RN ≥0.84 — so reflection costs nothing in practice.

3. **`AnimatedModuleIdlingResource.kt`** — the runtime blocker no compile
   inventory could see: `getNativeModule(NativeAnimatedModule::class.java)`
   returns null on 0.89 (the animated module lives behind the turbo/C++
   boundary), and the null path reported busy forever — espresso never
   idles, `isReady` never gets answered, `launchApp` hangs 100% of the time.
   The patch makes the null path report idle, agreeing with its own log
   line. Cost: tests no longer synchronize on RN animation completion —
   unobservable in the new architecture anyway.

Compile inventory beyond the first two files: **zero** — `ReactInstanceManager`,
`JavaTimerManager`, the rest of the surface all survive in 0.89.1. The
runtime inventory is what cost the third file.

## Runtime reflection walk — statically verified

`JavaTimersReflected` walks `reactContext.reactHost → .reactInstance →
.javaTimerManager` (unmangled names for minor>80). All three fields exist
in 0.89.1 (`BridgelessReactContext.kt:47`, `ReactHostImpl.kt:130`,
`ReactInstance.kt:101`).

## Migration traps found (host-relevant, independent of detox)

1. **NDK alignment is load-bearing.** RN 0.89 bumps to NDK r28c
   (`28.2.13676358`) — fbjni 0.8.1 references `__cxa_init_primary_exception`,
   absent from older libc++. The example pinned ndkVersion 27.1; the CMake
   glue build then contributes the NDK's own older `libc++_shared.so`, which
   **wins the apk merge** over react-android's aligned one →
   `SoLoaderDSONotFoundError`/`dlopen failed: cannot locate symbol` at
   process start. Diagnosis path: the DSO is present in the apk; the real
   error is the symbol line in logcat. Fix: align ndkVersion with the
   template (28.2.13676358) — no packaging hacks needed.
2. **`@react-native/community-cli-plugin` is a new required devDependency**
   (the bundle command moved there) — must match the RN version exactly.
3. Incremental builds across the migration produce poisoned apks — always
   `clean` (strip-task outputs are content-keyed badly across NDK changes).


## Library-level finding — bigger than detox (arm verdict: bridge works)

`useTurboModuleInterop()` defaults **false** in RN 0.89 — legacy
(non-codegen) native modules are dead. `GeckoViewModule` registers
`isTurboModule=false` and extends `ReactContextBaseJavaModule`; with the
flag at default the JS runtime reports "package doesn't seem to be linked"
despite correct autolinking (PackageList verified: `GeckoViewPackage`
present). The fabric component spec (`GeckoViewNativeComponent.ts`) exists,
but the imperative module has NO codegen spec — it is pure legacy.

**Arm verdict: pinning `useTurboModuleInterop=true` keeps the legacy module
fully alive on 0.89** — the example renders, page events flow, and the media
suite's imperative-API tests (pause/resume/seek through the module) pass.
Consequences:

1. Hosts gain a migration-bridge configuration: they can ship the RN bump
   against this library's current native surface by pinning the flag. The
   migration guide must say so explicitly, with the caveat that the flag is
   deprecated-direction machinery that upstream will remove.
2. The library's own turbo migration (write the `NativeGeckoView` module
   codegen spec, extend the generated spec class, flip `isTurboModule`)
   decouples from the RN bump — but only temporarily. It belongs in the
   v1.0 API-freeze surface either way: the bridge is a bridge, not a
   destination.

This also corrects the spike's "library compiles clean, cost is host-side":
compile-clean is not runtime-clean. The runtime cost is one flag pin today
and one codegen migration eventually.

## A2 — matcher exposure assessment

Upstream #5000: RN 0.89 flips `enablePreparedTextLayout` on; `<Text>` renders
as `PreparedLayoutTextView`, **not** an `android.widget.TextView` — invisible
to detox's `by.text`, `toHaveText`, `by.label`, and `getAttributes().text`.

Exposure is NOT bounded to the 14 `by.text` sites: the harness oracle layer
itself reads text — `helpers.ts:132` (eval-result), `helpers.ts:220` (the
media-info activation oracle). Every suite's establishment depends on text
reads. **Without mitigation the harness is wholesale broken on 0.89 even
with a perfect compile.**

Mitigation validated in this probe: the example pins
`enablePreparedTextLayout=false` in `MainApplication.onCreate`, AFTER
`loadReactNative`, via **`ReactNativeFeatureFlags.dangerouslyForceOverride`**
— the plain `override()` path is single-use and `load()` already consumes
the slot with the release-level provider (a second call throws "Feature
flags cannot be overridden more than once" at process start). The force
path is safe here because the flag is first read at render time, long after
onCreate. This is harness configuration, not product configuration — the
library is indifferent to RN text rendering. The same mechanism carries the
`useTurboModuleInterop=true` pin.

## Additional observation — 16 KB page-size compatibility

The 0.89-era apk triggered the emulator's "isn't 16 KB compatible — ELF
alignment check failed" dialog on first launch, yet objdump shows all 27
arm64 libs carrying 2**14-aligned LOAD segments. Unresolved whether the
warning was stale per-install state or a zip-alignment complaint; it did not
recur across later launches and did not obstruct suites. Watch item for the
B migration — Play requires 16 KB alignment for new-target-SDK uploads.

## Validated host-migration recipe (what B carries forward)

In the example, all of these were required simultaneously:

1. `react-native` 0.89.1, `@react-native-community/cli` ^21 (autolinking),
   `@react-native/community-cli-plugin` 0.89.1 (the bundle command moved
   there), `@react-native/*` presets/configs aligned to 0.89.1.
2. Remove `fabricEnabled = true` from the activity delegate — one line,
   the only application-code hit (as the spike predicted).
3. **`ndkVersion = "28.2.13676358"`** — load-bearing, see trap 1.
4. The three-file detox composite patch applied to
   `node_modules/detox/android` (patch-package, or the in-tree variant per
   the decision below).
5. Feature flags in `MainApplication.onCreate` after `loadReactNative`:
   `useTurboModuleInterop=true` (bridge — required for the library's legacy
   module), `enablePreparedTextLayout=false` (harness-only).
6. `gradlew clean` before the first post-migration build — incremental
   outputs across the migration are poisoned.

## A3 — decision record: patch-forward, upstream in parallel

**Decision: patch-forward.** The composite patch is small (3 files, ~65
diff lines), mechanical (reflection indirection + one semantics-preserving
idle-report fix), and proven end-to-end at suite level. Waiting for
upstream means serializing the entire modernization behind a PR that has
been stale since 2026-12-02 and — as written — does not even compile in
the source-project integration. The Expo SDK 59 wave (Jan–Feb 2027) will
force upstream movement, but the sprint cannot wait for it, and nothing
about patching precludes adopting the upstream release when it lands —
the patch is purely subtractive at that point.

**Upstream in parallel:** the composite fix is upstreamable-quality and the
ecosystem hits this wall simultaneously in January — open the PR against
wix/Detox during B rather than after, both for review latency and because
maintainer feedback may reshape the patch before it ossifies in-tree.

**Carry mechanism for B:** patch-package in the example app (the harness is
example-scoped; library consumers are unaffected). The artifacts in
`docs/probe-artifacts-detox-rn089/` carry the reference diffs and full
patched files; B regenerates the operational `.patch` against whatever
detox version the migration pins.

## Patch artifacts

`docs/probe-artifacts-detox-rn089/` — pristine-vs-patched diffs plus full
patched files for the three-file composite. Apply order irrelevant; all
three are independent.

## Disposition

Probe branch `chore/detox-rn089-probe` is throwaway per sprint plan — its
validated recipe is captured above; nothing else carries forward. A1/A2/A3
close with this document.
