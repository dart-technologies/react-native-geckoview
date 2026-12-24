# react-native-geckoview

React Native library integrating Mozilla's GeckoView (Firefox's rendering engine) for Android.

## Quick Reference

```bash
# JavaScript tests (295 tests)
cd example && yarn test

# Kotlin tests (debug and release variants)
cd example/android && ./gradlew :react-native-geckoview:testDebugUnitTest
cd example/android && ./gradlew :react-native-geckoview:testReleaseUnitTest

# Build example app
cd example && yarn android
```

## Project Structure

```
├── android/src/main/kotlin/     # Native module (Kotlin)
│   ├── GeckoViewManager.kt      # View manager
│   ├── GeckoViewModule.kt       # Native commands
│   ├── GeckoSessionManager.kt   # Session lifecycle
│   └── [delegates]              # Navigation, Progress, Permission, etc.
├── example/__tests__/           # Jest tests (17 files)
│   ├── testUtils.ts             # Shared mock utilities
│   └── *-test.tsx               # Test files
├── src/                         # TypeScript source
│   ├── fabricDetection.ts       # Fabric runtime detection (error UX)
│   ├── GeckoViewNativeComponent.ts # Codegen spec
│   ├── NativeEventPayloads.ts   # Shared event payload types
│   └── types.ts                 # Type definitions
├── docs/                        # Documentation
│   ├── TESTING.md               # Test infrastructure
│   └── TROUBLESHOOTING.md       # Debugging + memory profiling
└── index.tsx                    # Main entry point
```

## Key APIs

### JavaScript
```typescript
import GeckoView, { GeckoViewRef } from 'react-native-geckoview';

<GeckoView
  ref={geckoRef}
  source={{ uri: 'https://example.com' }}
  sessionKey="my-session"
  handleAudioFocus={true}
  onGeckoPageStart={(e) => {}}
  onGeckoPageStop={(e) => {}}
  onGeckoLocationChange={(e) => {}}
/>

// Imperative methods
geckoRef.current?.reload();
geckoRef.current?.goBack();
await geckoRef.current?.evaluateJavaScript('1+1');
await geckoRef.current?.setEnhancedTrackingProtectionLevel(2); // rejects on invalid level
```

### Native Module Methods
- `reload(sessionKey)`, `goBack(sessionKey)`, `goForward(sessionKey)`, `stop(sessionKey)`
- `loadUrl(sessionKey, url)`, `evaluateJavaScript(sessionKey, script)`
- `setEnhancedTrackingProtectionLevel(level)`
- `installWebExtension(path)`, `sendWebExtensionMessage(extensionId, json)`
- `resolvePrompt(promptId, confirmed, text, auth)`
- `captureSnapshot(sessionKey)`
- `setPlaybackAllowed(allowed)`, `isPlaybackAllowed()` — playback-restriction
  control (pause-preserve: only playback is gated, never navigation or sessions);
  `onPlaybackRestrictionChanged` global event with `{allowed, source}`. Full
  contract in `docs/DESIGN-playback-restriction-contract.md`
- `mediaPlay/mediaPause/mediaStop(sessionKey)`, `mediaSeekTo(sessionKey, positionMs)`,
  `mediaSeekBy(sessionKey, deltaMs)`, `mediaNextTrack/mediaPreviousTrack(sessionKey)` —
  the imperative media API rides the same feature-gated control path as platform
  media keys; `interceptedMediaCommands` lets the host intercept platform
  transport. See docs/ADVANCED.md section 4.

## Test Utilities

All tests use shared utilities from `example/__tests__/testUtils.ts`:

```typescript
import { fixtures } from './testUtils';

jest.mock('react-native', () => require('./testUtils').setupReactNativeMock());

describe('Tests', () => {
    beforeEach(() => {
        jest.clearAllMocks();
    });

    it('uses fixtures', () => {
        render(<GeckoView source={{ uri: fixtures.urls.example }} />);
    });
});
```

`setEnhancedTrackingProtectionLevel`'s default mock returns
`Promise<void>` (via `.mockResolvedValue(undefined)`) — if you override
it, preserve the promise-returning contract or `instanceof Promise`
assertions in `Security-test.tsx` will fail.

## Test Coverage

| Platform | Tests | Est. Coverage |
|----------|-------|---------------|
| JavaScript | 295 | ~85% |
| Kotlin | 664 per variant | ~80% |
| E2E | 21 suites; uxr-enforcement + voice-assistant target AAOS (rotary-decompose retired in v0.7.0 — verdict in the D2 doc) | Integration |

Kotlin suite runs under both `testDebugUnitTest` and `testReleaseUnitTest`;
the release-variant assertion pass is where the runtime-config regression
guards live (sandbox flags, signature verification, autoplay default).

E2E notes: suites run serially (`maxWorkers: 1`) against an attached
emulator via `yarn detox test --configuration android.att.release` from
`example/`. Navigation assertions use a hermetic origin — a jest
globalSetup-managed child process serving two pages on `10.0.2.2:8799`
(cleartext permitted by the example's network security config) — because
external origins fast-fail intermittently under espresso on
software-rendered emulators, and the app's error recovery then rewrites
the address bar mid-assertion. Emulator lifecycle: software rendering
(`-gpu swiftshader_indirect`), one at a time; long runs decay the
emulator's virtual network stack, so a cold boot before a full sweep is
the reliable procedure.
Never boot an emulator concurrently with a gradle compile on this
memory-pressured machine: RAM contention ANRs the emulator's own
systemui, its "Application Not Responding" dialog holds window focus,
and every lane then fails at `launchReady` with `has-window-focus=false`
— infrastructure masquerading as product red. Boot clean, then compile. Media-dependent suites establish playback through
`establishPlayback()` (eval-driven, deterministic): autoplay races the
permission grant round-trip under espresso instrumentation, and the race
is run-level stochastic — never diagnose it as product regression without
the manual-playback check. Never run device lanes parallel to gradle
builds or test suites: the host load perturbs establishment timing into
exactly this failure shape (observed in the B3 lane, Dec 2026 — red under
parallel load, 3/3 green on the identical binary once the machine was
quiet). The hermetic server lifecycle is self-healing:
a listener already on 8799 is killed by port, never reused, because a
reused zombie serves fixture content frozen at its spawn time.
AAOS-specific establishment flake (bisected Dec 2026): media-activation
legs fail stochastically on the AAOS emulator regardless of binary — the
identical binary flip-flops 4/5-fail to 5/5-pass back-to-back on one boot.
The failure is upstream of library code (no AudioTrack creation, no focus
requests; the car-audio HAL independently logs pcm I/O errors), so treat
AAOS media-establishment legs as flake-prone environment, never as
regression signal without a same-binary control run: rerun before
believing red, and capture certification evidence from green runs.
AAOS form-factor lane trap: the car landscape layout clips devtools panel
controls below the fold — espresso taps on clipped elements fail with
visibility-constraint errors and `evalOnce`'s `replaceText` propagates.
Every panel interaction goes through `tapDevtoolsControl` /
`ensureEvalInputReachable` (swipe-to-reach helpers), and control taps
themselves re-scroll the panel, so reachability must be re-established
*after* a control tap before resuming eval driving. Assertion windows on
the car image need 2-3x phone budgets: D2 measured multi-second transport
latencies and each eval cycle costs ~2 s of the window, so an 8 s window
holds only ~4 measurements and converts slow-but-correct behavior into
false negatives.

Oracle doctrine, learned twice in the v0.7.0 matrix: visibility gates
(`waitFor(...).toBeVisible()`) on always-rendered elements inside the
scrollable devtools panel never gate anything meaningful and are
scroll-settle stochastic — espresso's 75% visible-rect threshold depends
on where the harness's scroll fling happens to land, which is
surface-dependent (phone vs wide-screen AAOS) and run-dependent. The
attribute-poll loop reading `getAttributes().text` is the correct oracle:
it works on any attached view regardless of scroll geometry. Both
oracle-class reds in the matrix (devtools-surface captureSnapshot,
media-library browse) were this defect class; neither implicated product.

`uxr-enforcement.test.ts` is AAOS-only by construction: it injects
driving state via `adb shell cmd car_service emulate-driving-state
[drive|park]` (a live emulator capability, undocumented in the machine
docs) and self-skips through `describe.skip` on devices without the
automotive characteristic. The AAOS lane requires the example's
`distractionOptimized` manifest declaration — without it the OS suspends
the activity the moment driving starts and nothing underneath is
observable.

## Documentation

- `docs/TESTING.md` - Test utilities, patterns, file list
- `docs/TROUBLESHOOTING.md` - Debugging + memory profiling
- `docs/ADVANCED.md` - Advanced configuration

## Notes for AI Assistants

0. **OSS vocabulary rule (hard)**: this is a public open-source repo —
   never name internal consumer products or internal program machinery in
   docs, comments, tests, or commit messages. Frame consumers by
   deployment surface (`AAOS host`, `ATV host`, `smartphone host`) when a
   surface matters, or as `integrating host` / `the host` when it
   doesn't. Internal codenames and org-scoped package names
   (`@dart-technologies/*`) do not belong in the tree; the GitHub org in
   URLs is fine — the repo lives there.


1. **Run tests after changes**: `yarn test --ci --coverage` (JS — CI runs jest
   with coverage floors: functions 99%, lines/statements 97%, branches 94%;
   bare `yarn test` passes while CI fails, learned the hard way in #40) and
   `./gradlew testDebugUnitTest` + `testReleaseUnitTest` (Kotlin)
2. **Use shared mocks**: All test files use `setupReactNativeMock()` from testUtils.ts
3. **Use fixtures**: Prefer `fixtures.urls.example` over hardcoded URLs
4. **Android-only**: No iOS support (GeckoView is Android-specific)
5. **Check builds**: Test with `cd example && yarn android`
6. **Security-sensitive paths**: `loadUrl`, `setSource`, `evaluateJavaScript`,
   `installWebExtension`, and the `onLoadRequest` navigation gate enforce
   scheme/path allowlists. Any change that relaxes a validator, removes a
   runtime-arg guard, or reintroduces a banned pref should fail
   `GeckoRuntimeManagerTest` / `GeckoViewModuleTest` /
   `GeckoViewNavigationDelegateTest` — if a security test fails, fix the
   code, don't weaken the test.
7. **Pre-push junction review** (distilled from the v0.7.0 post-mortem —
   every sprint-escaped defect lived at a boundary, not in diff logic):
   before pushing, apply three horizontal lenses the diff cannot show.
   (a) *Process compliance* — does this change class trigger semver /
   CHANGELOG / release-checklist obligations? A `feat!` commit message
   without a CHANGELOG breaking entry is a defect. (b) *Downstream
   consequence* — trace each artifact through its consumption mechanism:
   a version string is only correct once `npm publish` dist-tag semantics
   are traced through it. (c) *Data exposure* — every log line, capture
   recipe, or report template flowing outward: user-derived strings
   (voice queries, URLs with credentials, tokens) are PII in
   release-visible output regardless of log level — log structure,
   length, type, never content.
8. **Defect-class trigger enumeration**: when fixing a defect, enumerate
   ALL trigger paths of the class, not just the reproduced one — verify
   or explicitly park each with rationale. The FGS-contract fix verified
   the bind-connect and playback-active paths while the started-while-idle
   path retained the same failure class for two weeks (see
   DESIGN-media-library-scaffold.md §8).
9. **Empirical green ≠ contract complete**: device-pass evidence is
   path-specific; platform-contract completeness (permissions, lifecycle,
   declarations) is universal and must be verified statically against
   platform docs or source, independently — emulators enforce leniently,
   and beta fleets are physical. Never let comfortable analysis harden
   into doc-comments; wrong documentation inoculates readers against
   re-checking.
10. **Review-findings ledger survives merge**: second-reviewer findings
    can arrive after a PR merges. Sprint/milestone closeout includes a
    re-scan of all milestone PRs for findings dated after their merge
    commits (`gh api repos/.../pulls/N/comments`) — point-in-time "zero
    open findings" at merge cannot see them.
