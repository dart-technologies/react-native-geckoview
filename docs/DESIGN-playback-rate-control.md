# Design: playback-rate control — the honest boundary (C4)

**Status: decision record, no implementation.** Sprint v0.4.0 workstream C4
scoped this as "design doc only — implementation is v0.5+ or never." The
investigation converged further than that: the correct verdict is **never,
at the library layer** — the control surface does not exist at any layer
the library is permitted to touch, and every layer of that verdict is
verified rather than inferred. What the library owes hosts instead is
documented below: the feedback loop (already built) plus the delegation
pattern that makes host-side rate control real for the dominant product
shape.

## 1. The constraint stack — three independent layers, all verified

### Layer 1 — the web platform standard has no rate action

The Media Session API action enumeration (`play`, `pause`, `seekbackward`,
`seekforward`, `previoustrack`, `nexttrack`, `stop`, `seekto`, `skipad`)
contains no playback-rate action, and never has. The feature request is
[w3c/mediasession#361](https://github.com/w3c/mediasession/issues/361)
(open since 2025-04, tagged TPAC2025), whose text is precisely our use
case: *"Apps which don't rely on the MediaSession API often allow the
change of the playbackrate on lock screens or so but web based players
have no possibility to do that because of the lack of such an action
handler."* No browser implements one. This is not a GeckoView gap — it is
the platform state of the art.

### Layer 2 — GeckoView exposes no rate control surface

Bytecode-verified against `geckoview-162.0.20261214154921`: the entire
`MediaSession` control surface is `play / pause / stop / seekTo /
seekForward / seekBackward / nextTrack / previousTrack / skipAd /
muteAudio / notifySystemAudioFocusChange`. `playbackRate` exists only as
a final field of the immutable `PositionState` report — constructor
`protected`, no setter anywhere in the object graph. There is also no
pref path: rate is a per-element DOM property in Gecko
(`HTMLMediaElement.playbackRate`, engine-clamped to [1/16, 16] per
`dom/html/HTMLMediaElement.cpp`), no global pref exists, and GeckoView
has no programmatic pref API at all
([mozilla/geckoview#216](https://github.com/mozilla/geckoview/issues/216),
open since 2023).

### Layer 3 — the library's own posture forbids the only remaining lever

The one mechanism that could reach a media element's `playbackRate`
property today is page-script execution. The library's security posture
forbids eval-injection control paths (PRD §9: injection into arbitrary
pages is rejected outright — breakable by CSP, racy against SPA
navigation, observable and interferable by the page, and an injection
surface into content the host does not own). A posture-boundary escape
hatch "just for rate control" is exactly the shape that erodes a posture
into a suggestion.

## 2. What already exists — the feedback half of the loop

Rate *reporting* is complete and verified (v0.3.0, hardened through two
review rounds):

- `PositionState.playbackRate` flows to JS as the `positionstate` action
  of `onMediaSessionAction` — evented, never polled.
- The platform mirror applies the rate to Media3's `PlaybackParameters`
  after sanitization (`platformPlaybackSpeed`: positive finite floats
  pass through; zero/negative/NaN/infinite input degrades to 1.0 —
  including positive doubles that round to zero or infinity in float
  conversion, a page-controlled crash primitive closed in review round 2).
- Position extrapolation is rate-aware: the scrubber advances at the rate
  the page actually plays at, so the platform surface never lies about
  position regardless of rate.

A host UI can therefore *display* the live rate and *detect* rate changes
immediately. What it cannot do is command one.

## 3. Options adjudicated

### Option A — library does nothing beyond documentation (recommended)

**Verdict: adopt.** The honest boundary: rate control is not a feature
this library can ship, full stop. The cost of pretending otherwise is
either a posture violation (eval) or a dishonest mirror (Option D).
Documenting the boundary is not a concession — it is what lets hosts
design correctly instead of discovering the gap in production.

### Option B — upstream advocacy (adopt in parallel, zero cost)

Two feature requests, both worth filing/endorsing because they are the
only path by which real control can ever exist:

1. **GeckoView**: a `setPlaybackRate(double)` (or a Media Session
   `playbackrate` action bridge) on `MediaSession`, symmetric with the
   existing transport surface. The engine already supports live rate
   changes — the missing piece is purely the embedding API.
2. **w3c/mediasession#361**: the standards action. If the standard lands,
   every browser's embedded surface eventually follows, and the page-side
   handler pattern (Option C) becomes platform-mediated instead of
   host-private.

Neither gates anything in this library. If GeckoView ever ships the
surface, adoption is a small additive change riding the existing
transport dispatch — the design here does not close that door.

### Option C — host-owns-the-page delegation (documented pattern)

The dominant product shape for this library is a launcher/kiosk host
embedding *its own* frontend. The no-eval posture binds the **library's**
injection surface — it does not bind the host's own content. A host that
controls its page already possesses a legitimate rate-control channel:

- the page implements its own rate UI and calls
  `element.playbackRate = x` — trivially, as every video site does;
- the host's native UI (D-pad menus, voice commands) communicates with
  its page through the host's own channel — the host's own
  `evaluateJavaScript` calls into *its own* origin, URL-scheme signaling,
  or a WebExtension content script the host itself ships;
- the library's `positionstate` events close the loop: the native UI
  reflects the rate the page actually applied, including rejections
  (out-of-range rates clamped by the engine) and page-initiated changes.

The library's role in this pattern is exactly what v0.3.0 already ships.
The design work for the host is channel selection, and it is host
product design, not library design. **For third-party pages the host does
not control, no honest rate control exists for anyone** — not through
this library, not through any embedding API, anywhere.

### Option D — mirror-only rate manipulation (rejected as dishonest)

`GeckoMediaPlayer` is a `SimpleBasePlayer` *projection* — it decodes
nothing; Gecko renders the audio. Setting a rate on the mirror alone
would change only the platform scrubber's extrapolation speed while the
audible playback continued at the page's rate. The platform surface would
lie — position drifting from reality at exactly the rate delta. This is
the precise definition of a dishonest API and is rejected without a
test.

## 4. Decision

**Adopted: A + B + documented C.** The library will never ship a rate
setter. The JS contract gains nothing; the documentation (this file plus
the ADVANCED.md cross-reference) is the deliverable. Upstream requests
are filed when a natural touchpoint arises — they are advocacy, not
sprint commitments.

### Consequences

- Host product teams needing rate UI for their own content implement
  Option C; the loop closes through existing `positionstate` events.
- Hosts embedding third-party content cannot offer rate control, and now
  know so before designing it in.
- If GeckoView ships a rate setter, adoption is additive: a new transport
  verb through `dispatchTransportCommand`, capability-gated, reusing the
  v0.3.0 sanitization contract unchanged — estimated under 100 lines
  including tests, with no design revision needed.
- The v1.0 freeze surface is deliberately kept free of a rate API:
  freezing a control surface that cannot exist would be the worst outcome
  of the four.

## 5. Verification trail for this document

| claim | evidence |
|---|---|
| No rate action in the standard | w3c/mediasession#361, open, TPAC2025 |
| GeckoView 162 control surface enumeration | `javap` on `geckoview-162.0.20261214154921` classes.jar |
| `playbackRate` read-only | `PositionState` bytecode: final field, protected constructor |
| Engine rate domain [1/16, 16] | mozilla-central `dom/html/HTMLMediaElement.cpp` clamp constants |
| No programmatic pref API | mozilla/geckoview#216, open since 2023 |
| Mirror is a projection | `GeckoMediaPlayer extends SimpleBasePlayer`, no decoder wiring |
| Sanitization contract | `platformPlaybackSpeed` + review round-2 regression tests |
