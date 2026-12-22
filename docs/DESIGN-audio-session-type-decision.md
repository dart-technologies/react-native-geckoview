# Decision: `onAudioSessionTypeChanged` surfacing (C5)

**Status: decision record — documented deferral, design recorded.**
Sprint v0.4.0 workstream C5: decide whether audio-content typing reaches
hosts for focus-policy refinement. Verdict below; implementation cost if
the answer ever flips is small and fully designed here.

## Verified current state

- The library captures the type in `MediaDelegate.onAudioSessionTypeChanged`
  and stores it in per-session state — **and never reads it**. The v0.4
  sprint plan's note "the state is already consumed internally" is
  inaccurate: it is captured-but-unused. (Verified by grep across the
  Kotlin source: one write, zero reads.)
- The library's own focus requests hardcode `USAGE_MEDIA` /
  `CONTENT_TYPE_MUSIC` for every playback session regardless of type.
- GeckoView delivers the W3C Audio Session type as a raw string, defaulting
  to `"auto"` when the page declares nothing
  (`message.getString("type", "auto")` in GeckoView's handler).
- The type vocabulary is the W3C Audio Session spec's:
  `auto`, `playback`, `transient`, `transient-solo`, `ambient`,
  `play-and-record`. GeckoView's javadoc states the intended use:
  *"Embedders can use this to request the matching platform audio focus."*
- Mozilla's own android-components ships the reference mapping:
  `playback → USAGE_MEDIA`, `transient → USAGE_NOTIFICATION`,
  `transient-solo → USAGE_ASSISTANCE_SONIFICATION`-class handling,
  `play-and-record → USAGE_VOICE_COMMUNICATION`-class handling.

## The demand-side reality

The W3C Audio Session API is opt-in page infrastructure with minimal
deployment: pages declare a type by setting `navigator.audioSession.type`,
and outside conferencing/niche audio apps almost nothing does. For the
overwhelming majority of real playback the delegate receives `"auto"`,
which maps to exactly what the library already requests
(`USAGE_MEDIA`-class behavior). The refinement therefore changes behavior
only for the rare declaring page — meaning near-zero user-visible delta
today, rising if the ecosystem adopts the API.

## Options adjudicated

### 1. Type-aware internal focus mapping (deferred, design recorded)

Map the type into the library's own `AudioFocusRequest` following
android-components. Cost: ~40 lines plus tests. Benefit today: correct
focus semantics for the tiny population of declaring pages, invisible
everywhere else. Risk: non-zero — a mapping mistake *regresses* ducking
and focus-loss behavior for media that currently works, and the affected
surface (focus interactions with other apps) is exactly what unit tests
cannot fully pin. **Deferred**: adopt when either (a) a host reports a
real focus-interaction defect traceable to the hardcoded usage, or
(b) Audio Session deployment crosses the threshold where conferencing or
transient-audio pages are plausible embedded content. The reference
implementation is android-components' `AudioFocus` feature; copy its
mapping rather than inventing one.

### 2. Surface the type to hosts in the event payload (deferred, trivial)

Additive field on media events, consistent with the library's
report-honestly philosophy. Cost: trivial. Consumers: none exist — hosts
sophisticated enough to manage their own focus policy are exactly the
hosts that can already read the type implication from playback behavior,
and no host has asked. **Deferred as YAGNI**: the moment a host use case
appears, this is a one-line payload addition with no design risk, and
doing it now would freeze a field shape nobody has validated.

### 3. Do nothing and delete the captured state (rejected)

Tempting for hygiene — the state is write-only today — but the capture is
cheap, the delegate hook must exist anyway when either option activates,
and deleting it manufactures future work out of present tidiness.

## Decision

**Documented deferral of both surfaces, with activation triggers recorded.**
No code changes. The captured-but-unused state stays, now documented as
deliberate rather than accidental. Revisit triggers: a host focus-defect
report, evidence of Audio Session deployment in target embedded content,
or a direct host request — any one of the three flips option 1 and/or 2
to implementation, with the design above as the starting point.

## Verification trail

| claim | evidence |
|---|---|
| State captured, never read | grep of `audioSessionType` across library Kotlin: write at MediaDelegate.kt:409, zero reads |
| Hardcoded usage/content-type | `requestAudioFocus` — `USAGE_MEDIA` + `CONTENT_TYPE_MUSIC` unconditionally |
| W3C vocabulary + `"auto"` default | GeckoView 162 `MediaSession.java` handler; w3c.github.io/audio-session |
| Reference mapping exists | mozilla android-components `GeckoMediaSessionDelegate` / `AudioFocus` |
