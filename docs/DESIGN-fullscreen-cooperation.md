# Design: fullscreen host cooperation (C1)

**Status: design for review — shapes the v1.0 freeze surface.**
Sprint v0.4.0 workstream C1. GeckoView's `ContentDelegate.onFullScreen`
exists since forever and this library never wired it (coverage audit).
The gap: a page that calls `element.requestFullscreen()` — every video
player's fullscreen button — produces a fullscreen compositor state in
Gecko with **no visible effect whatsoever** in a React Native host,
because nothing in the RN hierarchy resizes and no host chrome hides.
The user taps fullscreen and the video does not move. Silent dead UI is
the worst honesty failure mode: the control lies.

## 1. What fullscreen actually is here

Three layers, and the design only coheres when they stay separate:

1. **Gecko's compositor state.** `requestFullscreen()` puts the element
   into fullscreen presentation *inside the GeckoView surface*. Gecko
   notifies through `ContentDelegate.onFullScreen(session, bool)`. It
   does not resize anything, hide anything, or touch the window. The
   visual outcome without host cooperation: the element is rendered as
   fullscreen *within the existing view bounds* — usually indistinguishable
   from nothing happening.

2. **The host's layout.** In RN the library is one view in a hierarchy it
   does not control. Only the host can expand the view to cover the
   screen and hide its own chrome. This is a hard structural constraint,
   not a choice: **the library cannot implement visible fullscreen by
   itself.** Any design that pretends otherwise ships the lying control.

3. **System UI (status/navigation bars).** Immersive hiding is
   activity-window business. The library technically can reach the
   activity — and must not, by default: hosts have their own system-bar
   policies (edge-to-edge enforcement in modern Android, cutout handling,
   AAOS system-bar integration), and a library that grabs window flags
   uninvited creates exactly the fight-every-host failure mode the
   transport keymap doctrine already rejects.

The design consequence: this is a **cooperation contract**, not a
feature implementation. The library's job is to make the contract
truthful and complete — correct state emission, correct imperative
surface, correct interaction with the rest of the library's own
machinery — and to prove the contract in the example.

## 2. The state emission

`ContentDelegate.onFullScreen` delivers a boolean state, not an edge
event. The JS surface follows suit:

```
onGeckoFullScreen({ nativeEvent: { fullscreen: boolean } })
```

State-pair emission (enter and exit both surface) rather than separate
enter/exit events: the host's cooperation is itself a state (chrome
hidden or shown), and pairing states to states eliminates the missed-edge
hazard — a host that mounts mid-fullscreen reads the current state with
its next event rather than never knowing. (Same reasoning as the media
bar's state-driven rendering.)

Event naming follows the `onGecko*` convention.

## 3. The imperative surface

```
exitFullscreen(): void
```

`GeckoSession.exitFullScreen()` exists in GeckoView 162 and is the only
correct exit trigger — it reverts the compositor state, which makes
gecko fire the exit callback, which makes the emission pair complete.
Hosts wire their own exit paths to it:

- **BACK key** — the Android/AAOS convention. Host-side: the activity or
  a BackHandler subscription calls `exitFullscreen()` when fullscreen is
  active and consumes the key; otherwise normal back behavior. The
  library deliberately does not consume BACK itself: BACK is navigation
  chrome, and a library eating host navigation keys is the same
  trust-boundary violation as a page eating them.
- **D-pad/rotary** — no dedicated key. The host's product decision, same
  doctrine as the transport keymap: the library provides the primitive,
  the host composes the input policy.

Non-obvious contract point: because exit rides gecko's own callback,
**the host never needs to track fullscreen state itself beyond what the
events give** — calling `exitFullscreen()` when not fullscreen is a
harmless no-op, and the exit emission arrives through the same path
regardless of who initiated (user ESC in-page, page script, host
imperative, or enforcement). One state channel, no split brain.

## 4. Exit-on-gate-close: enforcement interaction

The playback-restriction contract pauses media when driving restriction
activates. Fullscreen interaction:

**When the gate closes, the library exits fullscreen** on every session
it holds open, unconditionally. Rationale, in order of weight:

1. The cooperation contract is the host hiding chrome *because the
   content owns the screen*. Enforcement pausing the content ends that
   ownership — the user now needs chrome back to do anything at all.
   Leaving a frozen fullscreen surface up is the lying-control failure
   again, one level up.
2. The restriction contract's honest-boundary carve-out (visual
   distraction from muted content is host/platform domain) does not
   apply: this is not the library judging content, it is the library
   unwinding a cooperation state whose purpose enforcement just ended.
3. Unconditional simplicity: no media-vs-nonmedia fullscreen taxonomy,
   no heuristics. Gate closes → fullscreen exits, always. A host that
   genuinely wants fullscreen non-media content through a driving gate
   is outside the enforcement contract's intent anyway.

## 5. What the media-element fullscreen callback is for

`MediaSession.onFullscreen` (already consumed internally since A1-era
tracking) is a *different signal*: the media element specifically is in
fullscreen. It exists in the state machine for future PiP/adjacent
decisions and is not part of this emission path. The authoritative
fullscreen surface is the content delegate's — it covers non-media
fullscreen uniformly and fires regardless of media-session integration.
Keeping the two separate in the design prevents the shape confusion of
v0.3's partial wiring.

## 6. The example reference implementation

The contract is only real if a host can actually implement it — the
example becomes the proof:

- `onGeckoFullScreen` handler: on enter, hide the toolbar/devtools/
  media bar and expand the GeckoView to absolute-fill; on exit, restore.
- BACK wiring: hardware back exits fullscreen when active, else default.
- The e2e: a fixture page with a fullscreen-able video element; drive
  `requestFullscreen()` through the eval bridge, assert the host chrome
  is gone (toolbar testIDs absent) and the view covers; exit, assert
  restoration. The assertion surface is the example's own chrome —
  exactly what the cooperation contract governs.

## 7. Honest boundaries

- **No system-bar management.** Documented as host domain with the
  reference pattern (WindowInsetsControllerCompat in the example, if the
  example needs it at all — AAOS/phone both render system bars outside
  the example's control in different ways).
- **No automatic BACK consumption.** Host composes.
- **Multi-view hosts**: two GeckoViews, one fullscreen — the events are
  per-view (`sessionKey`-scoped like everything else); the host's layout
  composition decides what covering means. The library does not arbitrate
  z-order across views it doesn't own.
- **The lying control without cooperation**: a host that wires nothing
  still gets the dead-button experience — the library cannot fix that by
  construction. What it CAN do is the opposite of silent: the event
  emission means the host always *knows*; docs state plainly that
  ignoring the event is shipping dead UI.

## 8. Test plan shape

- Kotlin: delegate event emission (enter/exit pair), imperative exit
  routing to `session.exitFullScreen()`, gate-close exit interaction
  (restriction activation triggers exit on open sessions), no-op safety
  of exit-when-not-fullscreen.
- e2e: the example cooperation proof — enter hides chrome, exit restores.
- The fixture: the existing hermetic media page gains a fullscreen
  control surface (or a dedicated fixture page — decide at implementation).
