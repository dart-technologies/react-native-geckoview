# D1 Investigation — AAOS `launchReady` failure

**Verdict: root-caused. It was never timing, networking, or gecko — the
library's own automotive playback-restriction gate silently disables all
session/media activity on AAOS, and nothing in the repo can lift it.**

## The failure, as observed

On `AAOS_35_1408p_GoogleAPIs` (Car on arm64 emulator, API 35), the detox
harness passed its first gate (`url-input` visible — the RN UI renders
fine) and then timed out waiting for the address bar to reach exactly
`https://example.com/`. The v0.3.0 working hypothesis was harness-level
startup/navigation timing on the automotive image.

## Elimination chain (all verified on-device, 2026-12-21)

| hypothesis | evidence | verdict |
|---|---|---|
| No external networking on AAOS | `curl https://example.com/` from the emulator shell returns **200 in ~1.5 s**; `wlan0` configured with standard emulator NAT (`10.0.2.16/24`, DNS `10.0.2.3`). The shell `ping` failure that first suggested otherwise is an artifact: Android's per-network routing tables leave the main table empty, so naive shell probes report `Network is unreachable` while app networking is fine. | eliminated |
| Slow image / boot incomplete | `sys.boot_completed=1`; app displayed in 1.7 s | eliminated |
| SELinux / seccomp blocking gecko content processes | zero `avc: denied` entries in logcat during app run | eliminated |
| Gecko runtime crash | zero entries in `logcat -b crash`; no tombstones | eliminated |
| Gecko runtime never initializes | **confirmed**: no `Gecko`/`GeckoBackground`/`Compositor` threads in the app process, `libmozglue`/`libxul` never appear in nativeloader logs, content area blank white in screenshots | confirmed symptom |

## Root cause

`GeckoSessionManager.init` (android/src/main/kotlin/com/reactnative/geckoview/GeckoSessionManager.kt:76):

```kotlin
playbackAllowed = !appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)
```

The AAOS image advertises `feature:android.hardware.type.automotive`, so
`playbackAllowed` initializes to `false`. Every session/media entry point
then no-ops silently — `setSessionKey` returns before binding
(`GeckoViewManagerImpl`), all 25 `@ReactMethod`s gate on it
(`GeckoViewModule`). No session → no runtime → no threads, no native
library loads, no navigation, no error, no log line. The blank white
surface is the only symptom.

Three compounding contract failures turned a deliberate safety design
into a silent dead end:

1. **`setPlaybackAllowed` exists only as a Kotlin API on
   `GeckoSessionManager`** — no `@ReactMethod`, no JS surface, no prop.
   A pure-JS host cannot lift the restriction even deliberately.
2. **The example app never wires it** — so the AAOS verification lane
   can never pass, independent of harness correctness.
3. **The contract is undocumented** — no mention in README, ADVANCED.md,
   or the PRD. An automotive host integrating this library would hit
   exactly the blank-white-silent failure this investigation diagnosed.

The gate itself is a deliberate driver-distraction safety design from
the SDK-58 AAOS lineage (`281dfae Align Gecko bridge and native playback
lifecycle with SDK 58`): on automotive, playback is disallowed until the
host's UX-restriction listener says the vehicle state permits it. The
design intent is recorded in the `setPlaybackAllowed` kdoc — the wiring
path just doesn't exist yet.

## Counterfactual proof

Temporary probe (since reverted, never committed): example `MainActivity`
called `GeckoSessionManager.setPlaybackAllowed(true)` at startup. Result
on the same AAOS image, same APK otherwise:

- `Gecko`, `GeckoBackground`, `Compositor` threads present
- `libmozglue`/`libxul` load normally
- `https://example.com/` fully renders — screenshot-verified, including
  the address bar settling on the exact canonical form the harness waits
  for

Every layer of the stack — gecko init, networking, rendering, the
canonical URL signal — works on AAOS the moment the gate lifts. There is
no residual timing or image-quality defect behind it.

## Design-relevant platform facts

- The emulator's `CarDrivingStateService` is functional and reports
  **parked** (`Current Driving State: 0`), with a restriction model of
  1 restriction parked/idling, 2 moving. A correct CarUxRestrictions
  wiring on this image would allow playback — the lane does not need a
  test-only backdoor, it needs the real wiring.
- AAOS rotary input reaches the app (RotaryController engagement and
  accessibility focus events confirmed in logcat) — the B2 positive
  signal survives independent of this fix.

## Options for the fix (decision needed — shapes B2/D2)

### A. Host-wired contract, honestly surfaced (recommended)

- Document the contract: on automotive, playback starts disallowed; the
  host wires vehicle UX-restriction state into the library. This is the
  design the kdoc already intends.
- Kill the silence: when props/commands drop due to restriction, log a
  warning (release-visible) and surface state so hosts can detect it —
  blank-white-silent must never be the failure mode again.
- Example app implements the real wiring natively
  (CarUxRestrictionsManager or driving-state equivalent), becoming the
  reference integration hosts copy. On the emulator this yields
  playback-allowed-parked, which is correct behavior, not a test hack.
- Decide whether a JS-facing control is also warranted (host JS is
  trusted; it would aid prototyping/testing but real deployments wire
  natively anyway since the car listener itself is native-only).

### B. Library owns the car wiring

Library integrates `androidx.car`/platform `android.car` and auto-drives
`playbackAllowed` from UXR state. Correct out of the box, but adds an
automotive dependency to a general-purpose library, couples it to car
API versioning, and may conflict with OEM-specific restriction policies
the host is better positioned to own.

### C. Remove the gate

Argue distraction policy is the platform/OEM's domain (AAOS already
enforces interaction-level UXR on non-optimized apps). Simplest, but
drops a safety-critical default that hosts shipping video-capable car
apps may be relying on for compliance posture — and content-level
restriction is not redundant with AAOS interaction-level enforcement for
apps that remain visible while driving.

## Consequences for the sprint

- **D1 exit criterion met**: root-caused, documented.
- D2 (AAOS media-key verification) and every AAOS acceptance criterion
  serialize behind the fix decision — but the fix is small once decided.
- The B2 rotary positive signal is unaffected.
- The v0.3.0 retrospective note "AAOS failure was harness-level" is
  corrected here: the harness was fine; the library contract was the
  defect. The hermetic-origin discipline and `launchReady` synchronization
  remain correct as designed.
