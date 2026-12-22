# Design: live-stream semantics (C3)

**Status: analysis record — one hard upstream boundary, one implementable
fix class, one already-correct-by-construction surface.** Sprint v0.4.0
workstream C3 scoped three legs: `STATE_BUFFERING` propagation,
live-position edge cases, and no-seek streams hiding the scrubber. Each
leg verdicts differently, and each verdict is verified rather than
inferred.

## Leg 1 — buffering propagation: impossible upstream, documented

The geckoview `MediaSession.Delegate` surface (verified against the
geckoview 162 class files) exposes exactly these events: `onActivated`,
`onDeactivated`, `onMetadata`, `onAudioSessionTypeChanged`, `onFeatures`,
`onPlay`, `onPause`, `onStop`, `onPositionState`, `onFullscreen`. There is
**no buffering signal at any layer the library can touch** — no callback,
no state enumeration, nothing in `PositionState` (position/duration/
playbackRate only; playbackRate reflects the element's requested rate,
not effective throughput).

Inference is rejected: deriving buffering from position stalls while
playing is indistinguishable from a slow decoder, a backgrounded
compositor, or a genuinely stalled stream on a marginal device, and a
media-control surface that lies about buffering is worse than one that
admits ignorance. The platform surface therefore continues to report
`STATE_READY`/`STATE_IDLE` only. Hosts needing buffering fidelity should
take it up with the page (in-page elements know) or upstream — this is
the honest boundary, recorded so the next evaluation starts from evidence
rather than hope.

## Leg 2 — live-position edge cases: real defects, implementable

Gecko reports `duration = Infinity` for live streams. Current behavior,
traced through `GeckoMediaPlayer`:

- `(pos.duration * 1000).toLong()` clamps `Infinity` to `Long.MAX_VALUE`,
  and `setDurationMs` publishes it when `duration > 0` — Infinity passes.
  Launchers and AAOS media surfaces therefore display a live stream with
  a ~292-million-year duration and a fully interactive scrubber implying
  seekability that does not exist.
- Negative positions (live-window edges, DVR sliding windows) propagate
  raw.

The implementable contract:

- **Finite-only duration publishing** — `isFinite() && > 0` guards
  `setDurationMs`; media3 then reports duration unset, which is the
  correct platform signal for a live stream and is exactly what launcher
  surfaces use to hide scrubber UI.
- **Position clamping at zero** — negative live-edge positions clamp to
  0 for platform publication; the raw value still reaches JS hosts, who
  may legitimately render "behind live" semantics.
- **JS contract documentation** — `duration` in `positionstate` events
  is non-finite for live; the serialization behavior across the bridge
  is pinned in tests so hosts know exactly what arrives.

## Leg 3 — no-seek scrubber hiding: correct by construction, pin it

Command availability is feature-driven (`GeckoMediaPlayer.getState`):
`COMMAND_SEEK_*` is advertised only when gecko's feature bitmask carries
the matching capability or the host intercepts the command. Gecko does
not declare `SEEK_TO` for non-seekable live streams, so the platform
surface already hides seek controls for them. This leg needs no code —
it needs a regression pin so a future refactor cannot silently invert
the invariant, plus the hermetic live fixture (below) as the end-to-end
witness.

## The hermetic live fixture

The e2e origin gains a live endpoint: a looping stream with no content
length and no end — the closest hermetic shape to a live broadcast.
Witness assertions: no duration on the platform surface, seek commands
absent, position advancing. This fixture is the verification substrate
for both leg-2 fixes and the leg-3 pin.

### Empirical correction (D3 witness, e2e/live.test.ts)

The fixture's actual shape surprised the design's premise: gecko does not
report `Infinity` for sentinel-sized streaming WAV — it derives a
**huge-finite** duration (~268435s = the 0xffffffff sentinel size divided
by the container bitrate). The Infinity/NaN path of the leg-2 sanitization
is real but unreachable through this fixture shape; it stays Kotlin-pinned.
What the witness verifies end-to-end instead:

- `seekable` empty at the element — the stream's non-seekable truth
- position advancing in real time on the unbounded source
- raw huge duration rendered transparently at the JS contract surface
- **ACTION_SEEK_TO absent from the platform session's legacy action
  projection** (actions=128 during live playback), with the positive
  control that the same capture against the seekable fixture projects it
  (actions=1019) — absence-of-evidence made meaningful

A residual design gap the witness surfaced, recorded honestly rather than
solved silently: a huge-finite duration still *displays* on launcher
surfaces even with the scrubber correctly hidden — a live stream wearing a
74-hour duration. The distinguishing signal exists (seekability, not
magnitude) but suppressing duration for non-seekable streams is new
semantics, not C3's contract — candidate for a future workstream, not a
silent ride-along.

Harness finding recorded in the witness file: mid-suite chrome navigation
does not commit during/after media playback (neither espresso nor real
keyevents fire the submit; suite-start navigation is unaffected) — the
witness navigates mid-suite through eval, and the chrome-submission swallow
is a separate open observation.

## Sequencing

Implementation order: leg-2 finite-only publishing + clamping (small,
unit-testable), leg-3 pin (small), fixture + e2e witness (medium). The
leg-1 boundary is documentation-only and complete with this record.
