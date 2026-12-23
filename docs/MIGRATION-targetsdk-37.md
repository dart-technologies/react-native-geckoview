# targetSdk 37 audit (v0.5.0 workstream B3)

PRD D4 couples the targetSdk bump to the RN 0.89 toolchain migration — one
verification matrix. This document is the behavior-change audit behind the
bump: every Android 17 change inspected against the library, the example
harness, and the kiosk host population the library serves.

## Audited — no action needed

| change | verdict | evidence |
|---|---|---|
| Lock-free MessageQueue (target-gated) | **safe** | detox 20.51.0 pins espresso 3.7.0 — the TestLooperManager-based release the platform documentation requires. Zero `mMessages` reflection in detox; `MQThreadsReflector` reflects on RN legacy-arch thread fields (`mJSMessageQueueThread`), already inert no-ops on bridgeless. RN itself uses public Looper APIs. Compat toggle for empirical verification: `adb shell am compat enable USE_NEW_MESSAGEQUEUE <pkg>`. |
| Static final fields unmodifiable (target-gated) | **safe** | zero reflection field-writes in detox (`MethodUtilsExt`, `InstrumentsReflected` are method-invocation only), zero static-final write patterns in RN 0.89.1 sources. The feature-flag override mechanism the migration itself relies on (`dangerouslyForceOverride`) is plain assignment to a `private var` — no reflection. |
| ECH / certificate transparency by default | n/a | GeckoView content networking uses Gecko's own Necko TLS stack, not platform networking; CT/ECH enforcement applies to platform HTTP stacks. Host OkHttp/platform-networking use is out of library scope but worth a host audit note. |
| Safer native DCL | n/a | GeckoView libraries load through standard apk extraction; no writable-path `System.load()`. |
| RemoteViews widget memory limit | n/a | no widgets. |
| Contacts CP2 / SMS OTP / IME accessibility | n/a | no contacts, SMS, or custom-IME surface. |
| `usesCleartextTraffic` deprecation plan | already aligned | the example already uses `networkSecurityConfig` exclusively; the deprecation is a future-release plan, not a 17 behavior. |

## Action items

### 1. ACCESS_LOCAL_NETWORK — harness-required, host-critical

Android 17 makes local-network access a runtime permission (`NEARBY_DEVICES`
group) for apps targeting 37. Enforcement is mandatory — no opt-out.

- **Harness impact**: the e2e hermetic origin is `10.0.2.2:8799` — squarely
  RFC1918. The example manifest must declare the permission or every
  navigation assertion loses its origin. Detox installs with `-g` (grant
  all), so no runtime-prompt choreography is needed in tests.
- **Host impact — kiosk-critical**: the library's primary host population
  (TV kiosks, signage, embedded panels) disproportionately loads content
  from LAN endpoints — local signage servers, device-control panels,
  `http://192.168.x.x` appliance UIs. Gecko content loads run in app-uid
  processes, so the permission gates gecko networking exactly as it gates
  app networking. Hosts targeting 37 with LAN content must declare the
  permission AND design the runtime-grant flow — kiosk deployments
  typically pre-grant via MDM (`pm grant`).
- **Library decision**: the library does NOT declare the permission in its
  own manifest. Manifest merger would force it on every consumer including
  remote-only hosts, and runtime permissions are a UX decision the host
  must own. Documented in the migration guide instead.

### 2. Background audio hardening — host documentation item

All-apps change (not target-gated): background audio interactions —
playback, audio focus, volume — require a visible activity or a
non-SHORT_SERVICE foreground service. At target 37 the FGS additionally
needs while-in-use capability. **Failure mode is silent** — playback and
volume APIs fail without error; focus returns AUDIOFOCUS_REQUEST_FAILED.

Library assessment: foreground media playback (the dominant kiosk shape)
is unaffected — and the harness's media suites are foreground-only, so
nothing in the validation matrix exercises the restricted path. Hosts
doing screen-off audio (music signage) need the media3 `MediaSessionService`
or a manually-managed `mediaPlayback` FGS — documented in the migration
guide with the platform's test lever:
`adb shell cmd audio set-enable-hardening <enable|disable|throw>`.

### 3. App memory limiter — kiosk operational note

All-apps change: Android 17 imposes per-app memory limits scaled to device
RAM. GeckoView is memory-heavy by nature; long-uptime kiosk hosts should
baseline memory and watch `ApplicationExitInfo` for REASON_MEMORY_LIMITER
(37.2+) or the "MemoryLimiter:AnonSwap" description on 37.0/37.1.
Operational note in the migration guide; no code action.

## The bump

`targetSdkVersion` 36 → 37 in the example, plus the manifest permission.
The library takes the host's targetSdk via `safeExtGet` — no library-side
pin.

## Empirical verdicts (API-37 device probe, phone37 AVD, 2026-12-23)

targetSdk-37 apk on an Android 17 emulator:

1. **Full harness function confirmed** — navigation 5/5 green. Since the
   lock-free MessageQueue and static-final restrictions are target-gated
   and active on this combination, both audit verdicts are now empirical,
   not analytical: espresso 3.7.0 idles correctly against DeliQueue, and
   the feature-flag override mechanism survives the static-final
   restriction (the app renders — the interop bridge is live).
2. **ACCESS_LOCAL_NETWORK enforcement is NOT observable on the emulator**:
   with the permission revoked (`granted=false` verified in pm dump),
   navigation to the 10.0.2.2 hermetic origin still passed 5/5. The
   emulator's NAT alias apparently is not LAN-classified — traffic routes
   over the virtual radio interface, not a real LAN broadcast domain.
   **This does not weaken the host guidance**: on physical hardware, LAN
   content is genuinely LAN-routed and enforcement will apply. The
   permission declaration stays — correct on real devices, harmless on
   emulators — but enforcement behavior for kiosk fleets can only be
   validated on hardware or through the platform's compat tooling, and the
   harness cannot regression-test it.
3. Install-time forward-compat confirmed both directions: the API-36
   device installs and runs the apk with the unknown permission ignored;
   the API-37 device grants it via `install -g` (`granted=true` verified).
