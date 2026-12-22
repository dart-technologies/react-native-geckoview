# RN 0.89 spike findings (v0.3.0 workstream D, timeboxed probe)

Probe: example app + library assembled against `react-native` 0.89.1 in a
throwaway worktree, build-only (assembleDebug), 2026-12-21. Findings feed
the v0.5.0 modernization release planning (PRD §10).

## Result: the library compiles clean; the migration cost is host-side + detox

| component | outcome |
|---|---|
| `:react-native-geckoview` compile + assemble | **clean** — Kotlin pin 2.4.20 against RN-bundled 2.3.21 artifacts interops without a single warning-as-error |
| example app compile | clean after the one-line `fabricEnabled` removal below |
| detox harness (`:detox:compileFullDebugKotlin`) | **FAILS** — upstream incompatibility, the migration's real blocker |
| autolinking | **silently broken** until the CLI migration below — zero dependencies discovered, no warning |

## Migration recipe for hosts (v0.5.0 scope)

1. **Add `@react-native-community/cli` ^21 to devDependencies.** RN 0.89
   removes platform registration from the `react-native` package and stops
   auto-detecting the CLI (breaking changes b26baaeba0 / be9fbdd0d5). With
   the 0.88-era CLI 20.x still pinned, `react-native config` returns
   **empty dependencies with no error** — autolinking silently produces
   nothing and the build fails later in unrelated places
   (`Project with path ':<library>' could not be found`). Validated: cli
   20.1.3 → zero autolinked deps; cli ^21 → 2/2 deps including this library.
2. **Remove `fabricEnabled = true` from `DefaultReactActivityDelegate`**
   (example MainActivity.kt:20) — Fabric is unconditional in 0.89; the
   constructor parameter is gone. One line, the only application-code hit.
3. **Detox must reach an RN-0.89-compatible release before the migration.**
   20.51.4 (latest stable) references the removed `fabricEnabled` field and
   the removed `TimingModule` internal in its idling resources
   (`ReactApplicationExt.kt`, `TimersIdlingResource.kt`). A 21.0.0-alpha
   line exists; track upstream. This blocks the e2e lane, not app code —
   and it's the kind of breakage every host with detox coverage will hit
   simultaneously, so a compatible release is likely to materialize with
   the Expo SDK 59 wave.

## Non-findings (checked, clean)

- Kotlin pin alignment: repo pins 2.4.20, RN 0.89 bundles 2.3.21 — forward
  interop confirmed in practice, no metadata-version errors.
- targetSdk: RN 0.89 defaults targetSdk 37; the repo already compiles at
  compileSdk 37 (+minor 2) — no additional exposure.
- CMake `-Werror` change: inert here, the library is Kotlin-only.
- Codegen artifacts: build-time generated, no checked-in hazard.

## Disposition

Probe artifacts (worktrees, branches) destroyed; no code carried forward —
per sprint plan the spike lands nothing. The v0.5.0 modernization release
should sequence: detox-compatible release watch → cli-21 migration +
fabricEnabled removal in the example → host migration guide in ADVANCED.md.
