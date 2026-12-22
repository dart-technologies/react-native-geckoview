# Design assessment — playback-restriction host contract

Input decision: host-wired contract shape, JS-facing control confirmed.
This document assesses what that contract concretely is — surface shapes,
semantics, costs, and the decision points that remain before implementation.

## Platform facts that shape the contract (verified)

1. **AAOS already enforces distraction at the platform level.** Activities
   not marked `distractionOptimized` are obscured by the OS while UX
   restrictions are active; the host activity transitions through Paused.
   For the common case the platform itself removes the app from the
   driver's view — the library gate is the *content-level* backstop for
   apps that remain visible (distraction-optimized media apps, PiP,
   multi-display), not the first line of defense.
   (source.android.com/docs/automotive/driver_distraction/consume,
   developer.android.com/training/cars/parked/automotive-os)
2. **Listening to `CarUxRestrictionsManager` is unprivileged.** Only
   *configuring* restrictions is signature|privileged. Third-party apps
   are expected to listen and react to restrictions — never to raw
   driving state, because the restriction mapping varies by OEM and market.
3. **Compile integration is clean since AGP 8.1**:
   `useLibrary 'android.car'` in the app module +
   `<uses-library android:name="android.car" android:required="false"/>`
   in the manifest. `required="false"` keeps one APK installable on phones;
   runtime detection is `FEATURE_AUTOMOTIVE` + car-service connection.
   No androidx dependency needed — the car jar ships in the SDK
   (`platforms/android-XX/optional/android.car.jar`, compileOnly).
4. **The lifecycle escape hatch is officially sanctioned**: "pausing
   playback during onPause() and tracking state to prevent playback
   resumption until onResume() is sufficient to meet driver distraction
   requirements" for most apps. Direct UXR listening is documented as the
   advanced path (PiP, audio-while-driving).
5. Emulator-verified: `CarDrivingStateService` runs on
   `AAOS_35_1408p_GoogleAPIs`, reports parked; `android.car.jar` present
   in `/system/framework/`.

## Contract shape

### Layer 0 — posture (unchanged, now documented)

Default-deny on `FEATURE_AUTOMOTIVE`, default-allow elsewhere. The
safety-critical default stays; what changes is that it stops being silent
and gains a real control path.

### Layer 1 — the control surface (library → host)

The gate is **runtime-global** (GeckoSessionManager singleton), so the
honest shapes are module-level, not per-view props:

| surface | shape | why |
|---|---|---|
| `setPlaybackAllowed(boolean)` | imperative module method, JS-facing + Kotlin `GeckoSessionManager` API (already exists natively) | global state can't honestly be a per-view prop — two views would fight |
| `isPlaybackAllowed(): Promise<boolean>` | queryable state | hosts need initial state without waiting for a transition |
| `onPlaybackRestrictionChanged` event | emitted on every transition, payload `{ allowed, source }` | hosts render "unavailable while driving" UX and know when to remount views |

`source` in the event payload distinguishes writer origin (`host-native`,
`host-js`, `system-init`) — debugging value when a host has both a native
car listener and JS policy logic writing the same gate, which is the
normal deployment shape this design encourages.

### Layer 2 — honesty when restricted (the defect D1 proved)

- Props/commands dropped due to restriction produce a **release-visible
  `Log.w` once per view per restriction episode** (throttled, not per
  keystroke) naming the prop dropped and the gate. The D1 failure mode —
  blank white surface, zero log lines — becomes impossible.
- Docs contract in README + ADVANCED.md: what the gate is, who must wire
  it, what the host sees when it bites, the exact integration snippet.

### Layer 3 — host wiring reference (example app)

The example app becomes the reference integration, wired natively in its
`MainActivity`/application layer:

```
if (packageManager.hasSystemFeature(FEATURE_AUTOMOTIVE)) {
    car = Car.createCar(context, serviceConnection)  // connect async
    uxRestrictionsManager = car.getCarManager(Car.UX_RESTRICTION_SERVICE)
    uxRestrictionsManager.registerListener { restrictions ->
        GeckoSessionManager.setPlaybackAllowed(
            !restrictions.isRequiresDistractionOptimization()
        )
    }
}
```

Semantics chosen here: playback allowed exactly when distraction
optimization is **not** required (parked). This is the conservative
reading — video is a visual distraction surface, so it follows the strict
signal rather than picking apart individual restriction flags. Hosts with
audio-only ambitions can inspect `getActiveRestrictions()` for finer
policy; the example models the strict posture because it plays video.

On the emulator: parked → no distraction optimization required → gate
lifts → the AAOS verification lane works **as correct behavior, not a
test hack**. On phones: no car service, connection never completes, gate
stays default-open — verified non-interference.

Cost: `useLibrary 'android.car'` + manifest uses-library + ~40 lines of
connection boilerplate in the example app. No new maven dependencies.

## Decision points remaining

### D-a. Restriction-active semantics: pause-preserve (RATIFIED — pulled into v0.4)

The ratified semantics replace destructive close entirely:

**Enforcement primitive** (bytecode-verified in GeckoView 162):
`org.mozilla.geckoview.MediaSession` exposes `pause()`/`play()`/`stop()` —
direct playback control of the underlying media element, no injection, no
eval. Gecko surfaces a MediaSession for playing HTMLMediaElements, so
enforcement covers arbitrary audible page media, not just
media-session-integrated content.

**Enforcement scope — honest boundaries** (review round 1 sharpened this):
the primitive reaches exactly what Gecko represents as a media session.
- **Muted inline video escapes**: Gecko does not register inline video
  that started muted and stayed muted for media controls outside
  fullscreen or picture-in-picture — the autoplay-muted pattern every
  video-heavy page uses. No MediaSession exists, so there is nothing to
  pause. The only lever would be page-script injection, which the no-eval
  posture forbids. This is a hard boundary of the contract, not a bug:
  the enforceable domain is media-session-governed playback. Visual
  distraction from muted moving content is the host's
  distraction-optimization certification domain (app design) and the
  platform's domain for non-DO apps (activity obscuring), not the
  library's. Muted video that later unmutes crosses into coverage the
  moment it becomes audible.
- **WebAudio** (`AudioContext`) has no MediaSession representation and is
  outside enforcement reach for the same structural reason.

**Restriction activation**:
1. Every active/playing MediaSession across every pooled GeckoSession is
   paused — position preserved naturally (pause does not lose currentTime).
2. Enforcement arms: subsequent `onPlay`/`onActivated` delegate events
   while restricted pause the session immediately. A page pressing play
   while driving gets paused back — best-effort against adversarial
   re-play loops, documented as such (cooperative-compliance posture).
3. Media transport commands (the seven imperative methods + inbound
   platform keyevents) reject/no-op — already gated, stays gated.
4. **Everything else ungates**: navigation, session binding, page load,
   eval, reload. Pages render normally while restricted — frozen last
   frame is a static image, compliant; the library's enforceable domain
   is playback, and content motion beyond that (CSS animation, scrolling)
   is host-certification domain, not library-enforceable.
5. Sessions stay open, views stay bound — no remount dance, no dropped
   props, no queue ambiguity.

**Restriction lift**: enforcement disarms. **No auto-resume** — playback
resumption is user/host-initiated, because audio restarting unprompted in
a changed context (new passengers, active call) is worse than a press.
Hosts wanting auto-resume compose the event + transport commands.

**Event payload `source` attribution** (`system-init`, `host-native`,
`host-js`): the primary deployment shape is native car wiring + JS UI
reaction, so JS must observe writes it didn't make — the event is
load-bearing, not optional. Emitted through `RCTDeviceEventEmitter`
(existing module pattern), not view-scoped props, because the gate is
runtime-global.

**Why the blank-silence failure can't recur under these semantics**:
pages render even when restricted, so the D1 white-screen is gone by
construction; the remaining silent failure would be "media never plays,"
surfaced by throttled release-visible logs when enforcement pauses or
transport rejects, plus the queryable state.

### D-b. Per-display restrictions — honest limitation

The original kdoc says "per-display UX restriction listener" — real
automotive deployments have per-display policy (rear-seat screens
unrestricted while the driver display is restricted). The current gate
is global; this design keeps it global. Rear-seat entertainment is a
legitimate deployment this library does not yet serve correctly.
**Recommendation: document as a known limitation, v1.x evaluation.**

### D-c. Interaction with lifecycle-only hosts

Hosts that do nothing still get correct-ish behavior on AAOS through the
platform: activity obscured while driving, `onPause` fires, media in the
obscured activity... keeps playing audio unless the host pauses it —
because the library gate never lifts, sessions never existed, nothing to
enforce. Hmm — actually with default-deny, nothing ever plays in the
first place, so the unintegrated host is trivially compliant (at the cost
of a dead product). The honest failure surfacing (Layer 2) is what makes
this acceptable: the host immediately sees *why*.

## Implementation sequence (once ratified)

1. Library: JS-facing control + query + event + honest logging — small,
   fully unit-testable under Robolectric (no car dependency in the
   library itself — Layer 3 wiring lives entirely in the example app).
2. Example app: car wiring reference integration.
3. Detox: AAOS `launchReady` passes unmodified — the strongest possible
   regression proof that the contract is honestly satisfied. Then D2
   (media-key verification) unblocks.
4. Docs: README contract paragraph, ADVANCED.md integration guide,
   INVESTIGATION-d1 cross-references resolved.

**Library-side code touch estimate**: GeckoSessionManager (event
emission, source attribution), GeckoViewModule (three module methods +
event), view manager drop-path logging, NativeEventPayloads + types +
index.tsx surface. No changes to GeckoView consumption APIs. The car
dependency never enters the library — it is example-app-only, preserving
the general-purpose posture.
