# Design: focus-independent D-pad media transport (B1)

**Status: design for review — implementation follows on this branch.**
Sprint v0.4.0 workstream B1, the sprint thesis: remote-control input works
without focus or touch — D-pad/rotary transport reaches playback regardless
of where page focus sits.

## 1. The actual gap — narrower than "input doesn't work"

Two input paths already work, verified in v0.3.0 and the contract work:

- **Dedicated media keys** (`KEYCODE_MEDIA_PLAY_PAUSE`, `KEYCODE_MEDIA_NEXT`,
  …) route through the OS to the platform media session regardless of
  focus — the v0.3.0 bridge. They need nothing.
- **Keys with unambiguous focus** reach web content through Android's
  normal focus dispatch, as in any browser.

The gap is exactly one class: **non-media keys on remotes that have no
dedicated transport keys** — the D-pad cluster (center/left/right as the
universal play-pause/seek affordances on TV) and rotary input — when page
focus is ambiguous. On TV and AAOS, focus inside web content is *usually*
ambiguous: focus may sit on a random page element, on nothing, or inside a
scrollable region, and the key either vanishes into the page or moves focus
the user never intended. The host's product expectation is the TV-app
universal: while media is playing, center toggles playback and left/right
seek — no matter where focus is.

## 2. Keystone decisions

### Interception point: the view, not the activity

The library subclasses `GeckoView` (`GeckoView` is a regular `ViewGroup`)
and overrides `dispatchKeyEvent`. Rationale: in the dominant embedding
(fullscreen or near-fullscreen browser surface), the GeckoView holds
Android focus even when *page* focus is ambiguous — so view-level
interception covers the standard case with zero host plumbing. Hosts with
complex multi-view layouts (rare on TV/AAOS) get an optional forwarding
helper for their activity's `dispatchKeyEvent`; documented, not required.

### Ordering: pre-dispatch, irrevocable, host-configured

An intercepted key is consumed before page dispatch — the page never sees
it. This is the only coherent semantics for focus-independence: consulting
the page first reintroduces exactly the ambiguity the feature exists to
kill. The consequence — intercepted keys cannot reach the page even when
the page might have used them — is managed by configuration and gating,
not by ordering cleverness.

### Ordering supplement: the editing-focus yield (forwarding path)

The ordering analysis above covers the page. A second ordering constraint
surfaced in practice (H1, root-caused 2026-12-23): the activity-forwarding
integration evaluates keys **ahead of the window's entire dispatch** — so
without a correction, a mapped `enter` is consumed as `togglePlayPause`
even when the window's focus is a native text field the user is typing in.
The visible failure: the url bar accepts typed text but submit toggles
playback instead of navigating, through both the IME and the hardware
input pipeline. Every chrome layout with a search/url field hits this the
moment media plays.

The resolution: **while any editable text field in the window holds focus,
forwarding yields completely** — every key belongs to the editor/IME, and
transport interception is invisible exactly as if media were inactive.
Typing is never the moment media transport is the surface's primary
function, so the yield loses nothing the feature is for. The natural focus
chain needs no equivalent guard: keys arrive at the view through it only
after the focused view has already declined them.

Two boundaries, deliberately unchanged: page-rendered inputs inside the
gecko surface do NOT yield (gecko exposes no native editable for them, so
the focus owner is the GeckoView itself, and the media-active page-keys
contract applies as designed); and the yield is window-scoped — focus in
another window (a dialog, the IME itself) does not engage it.

### Gating: interception exists only while media is active

The swallow risk concentrates in one fact: `DPAD_CENTER` is also the
click/activation key for page content. Unconditional interception would
make page interaction impossible. The resolution: keys are intercepted
**only while a media session is active** in the bound session — without
active media, transport commands would no-op anyway, so intercepting
would be pure loss. While nothing plays, every key passes through
untouched and the feature is invisible. This one rule dissolves most of
the ordering concern: the user only loses page keys at exactly the moment
media transport is the surface's primary function — the TV-app-correct
tradeoff.

### Key mapping: host-configured, semantic names, empty by default

The prop carries a semantic-key → transport-verb map:
`transportKeyMap={{ dpadCenter: 'togglePlayPause', dpadLeft: 'seekBack',
dpadRight: 'seekForward' }}` — semantic names (`dpadCenter`, `dpadUp`,
`dpadDown`, `dpadLeft`, `dpadRight`, `enter`, `navigateNext`,
`navigatePrevious`, `nudgeLeft`, `nudgeRight`, `nudgeUp`, `nudgeDown`)
because Android keycodes must never leak into the JS contract. Verbs:
`togglePlayPause`, `play`, `pause`, `seekForward`, `seekBack`, plus the
track verbs for completeness. `togglePlayPause` resolves against the
delegate's playback state at the interception point — platform-correct
(play/pause as separate verbs can't express the remote's single button).

**Empty default**: nothing is intercepted unless the host configures it.
The spatial-navigation composition is the reason: `dpadLeft`/`dpadRight`
as seek conflict with spatial navigation moving focus — a real product
decision only the host can make. Guidance documented: hosts running
spatial-navigation-geckoview typically map `dpadCenter` only (navigation
rarely needs center-as-click while media plays, and focus movement is
orthogonal) and leave left/right to navigation; hosts without spatial
navigation can map the full cluster. The library deliberately does not
duplicate spatial navigation — composition, per the D1 decision.

## 2a. Device-verified amendments (implementation complete, e2e green)

Three findings from device verification reshaped the implementation —
each verified by trace instrumentation, none visible in unit tests:

### The example's chrome layout defeats view-level interception — forwarding is the reference answer

The design's own caveat proved load-bearing: in the example's browser
chrome layout, Android focus sits in the toolbar chrome (the url input
after every navigation), so keys never travel the focus chain down to
the browser surface — trace-verified: the view's `dispatchKeyEvent`
never fired for injected keys at all. View-level interception covers
exactly what §2 claims: the dominant TV/AAOS embedding where the surface
holds focus. For chrome-heavy hosts the design promised "an optional
forwarding helper" — it is implemented as
`GeckoTransportView.dispatchKeyEventToActiveView(event)` and the example
app wires it in `MainActivity.dispatchKeyEvent`. The forward evaluates
**only the interception half** — never the view's full dispatch — so an
unconsumed forward cannot become a second path into page content. That
separation is the load-bearing honesty of the forwarding design.

### Gecko's native seekForward/seekBackward are dead ends — implemented as position-relative seekTo

Device-verified on 162.0.20261214154921: `MediaSession.seekForward()`
dispatches into Gecko's media-control glue (`GeckoViewMediaControl.sys.mjs`
→ `browsingContext.mediaController.seekForward()` — called with no offset
argument although the C++ signature requires one) and the element never
moves, through **both** entry paths (view-dispatched and the v0.3.0
platform-session path — comparative evidence, not single-path inference).
The command chain is correct up to the exact point the library hands off
to Gecko; the dead link is inside platform code the library cannot patch.
Since absolute `seekTo` is the proven-working primitive (the imperative
surface relies on it), the `seekForward`/`seekBack` verbs are implemented
as position-relative seeks against the delegate's tracked position state,
±10 s (the TV-platform convention). Consequences, honestly owned: page-
specific increments and chapter semantics are lost — Gecko never delivers
them anyway — and seek quality tracks how freshly the page publishes
position state. A page that never publishes position gets no relative
seek — a baseless relative seek is noise, not input.

### Scan round 1 amendments — three valid findings fixed

**Seek extrapolation.** `seekRelative` originally added the increment to
the last published position snapshot. GeckoView publishes position state
on transitions, not continuously, so after long playback the snapshot
lags real position — a forward seek could land *behind* the element,
rewinding instead of advancing. Execution now extrapolates the snapshot
to the present at playbackRate while playing (paused media stands
still), the same anchoring rule GeckoMediaPlayer uses for the launcher
scrubber. **Delta honoring.** The imperative `mediaSeekBy(deltaMs)`
contract dropped its magnitude even before this feature — execution now
carries the caller's delta through `TransportCommand.seekBy`, so the
example's ±5 s buttons seek ±5 s; key-driven verbs keep the ±10 s
default. **Key repeat.** The design's assumption that center/enter do
not auto-repeat was wrong — DPAD keys repeat when held, and a repeating
toggle oscillates playback within one press. Repeats are now honored
only for the seek verbs (hold-to-seek); every other verb consumes but
does not dispatch repeats, since the initial press was intercepted and
mid-gesture leakage would be the worse inconsistency.

**Pause-aware anchoring (scan round 2).** The round-1 extrapolation
measured elapsed wall-clock from the last snapshot whenever the session
was playing — but wall time spent paused is not playback. After a pause
and resume without a fresh position report, a backward seek measured
from a base inflated by the halted window and jumped forward. The
snapshot timestamp is generalized into an extrapolation anchor — a
position the element verifiably occupied and the time it occupied it —
maintained correct-by-construction at observed transitions: halting
freezes the extrapolated position into the anchor (all halting paths
funnel through one unplay), resuming re-anchors the clock at the resume
instant, and fresh snapshots refresh both. GeckoView's republish cadence
on transitions is gecko-internal and not contractual, so correctness
cannot rest on it in either direction.

**Duplicate-play guard and commanded-seek anchoring (scan round 3).**
Two findings in the anchor machinery, same defect class: the re-anchor
at play transitions originally fired for any onPlay, but a duplicate
play event while already playing carries no position guarantee —
re-anchoring then discards elapsed playback the extrapolation had
legitimately counted. It now fires only on a genuine halt-to-playing
transition. And seeks commanded through the delegate now update the
anchor to the commanded target: key-repeat hold-to-seek fires faster
than gecko's post-seek republication, and measuring every repeat from
the same pre-seek anchor would target the same position over and over —
a held key that never advances. The commanded target is where the
element is moving by definition; page-side deviation corrects at the
next publish.

A fourth finding — the example's transport toggle being unreachable by
remote while media plays, since center/enter are intercepted — is the
documented host tradeoff, not a defect: interception is total by design,
and which keys a host surrenders is exactly the product decision the
keymap exists to express. The composition guidance already steers real
hosts (map center only, leave directions to spatial navigation); the
example keeps the full cluster precisely to demonstrate the feature.

### Rotary delivery is platform-configured, not platform-guaranteed (B2 device evidence)

The rotary keymap entries verified exact on device (AAOS 35):
KEYCODE_NAVIGATE_NEXT/PREVIOUS injected into the input pipeline seek at
exactly ±10.00 s through the standard interception chain — pause-latched
activation, verb resolution, and execution all firing. But stock AAOS
never delivers rotation as those keyevents: the car RotaryController
consumes rotary input for accessibility focus navigation (observed in
logcat moving its focused node across the example's WebView rather than
injecting keys). The keymap is correct for platforms whose input
configuration delivers rotation as keyevents — the AOSP keycode mapping
exists for exactly that configuration. Integrating rotation on stock
AAOS needs a different seam — composing with rotary focus navigation or
the car rotary direct-manipulation mode — which is integration design
beyond this feature's scope. The honest capability statement: this
feature transports rotary-mapped keys correctly end to end; whether
rotation produces those keys is the vehicle platform's input
configuration, not the library's.

### First-press absorption is platform reality, not a defect

The first DPAD DOWN after any touch interaction is absorbed by Android's
touch-mode exit — only its UP reaches the app. Real TV/rotary users know
this as the first-press focus wake. The e2e harness primes with a
sacrificial unmapped press before each key under test; production users
are unaffected because physical-remote usage is exactly the non-touch
modality.

## 3. Non-goals and boundaries

- **No synthetic focus manipulation.** The library never tries to "fix"
  page focus or inject focus-dependent behavior — interception replaces
  the need, it doesn't patch the cause.
- **No long-press/chorded gestures** in v1 of the surface. The map is
  keydown-only; long-press seek-repeat is a later refinement if hosts ask.
- **Media keys stay on the platform path.** Keys the OS routes to the
  media session never need this feature; the prop does not re-intercept
  them, and hosts should not map keycodes the platform already delivers.
- **No interception while restricted.** Intercepted transport rides the
  identical execution path as every other transport command — the
  playback-restriction gate applies unchanged (a D-pad press while
  driving is exactly a media key press while driving).

## 4. Implementation shape preview

- `GeckoTransportView : GeckoView` overriding `dispatchKeyEvent`:
  resolve semantic key → verb against the prop-supplied map; if unmapped
  or media inactive, `super`. Intercepted: resolve toggle against
  delegate state, dispatch through the *same* `executeTransportControl`
  path platform keys ride (identical semantics, identical gate).
- Prop plumbing through the codegen spec (`transportKeyMap` as a
  string-keyed map — codegen-compatible shape verified at implementation
  time; worst case it degenerates to parallel arrays, documented).
- Example app: mapping toggle in the UI so the e2e suite can exercise
  both states; detox coverage: inject `KEYCODE_DPAD_CENTER` with media
  playing while page focus sits on an input element — playback pauses,
  and the input element never receives a character/click (the
  non-vacuity pair: with the prop off, the same keypress reaches the
  page).
- Rotary mapping is AOSP-grounded, not speculative: rotation arrives as
  `KEYCODE_NAVIGATE_NEXT` (clockwise, 261) / `KEYCODE_NAVIGATE_PREVIOUS`
  (260) and nudges as `KEYCODE_SYSTEM_NAVIGATION_UP/DOWN/LEFT/RIGHT`
  (280–283) — verified against both the SDK constants and
  `CarInputService.java`. What B2 still verifies on-device: whether these
  events actually reach the app view or are consumed upstream by the car
  rotary service for focus navigation — the injection commands exist on
  the emulator (`cmd car_service inject-rotary`). There are no
  `KEYCODE_ROTATE_*` constants in Android; an earlier draft of this
  document assumed them and was wrong.

## 5. Open questions for review

1. Should interception require *playing* rather than *active* media?
   (Recommendation: active — a paused stream is exactly when the user
   reaches for the remote; requiring playing would make resume
   impossible, the worst of both worlds.)
2. Is view-level enough, or must the activity helper ship in the same
   version? (Recommendation: ship both — the helper is ~20 lines and the
   multi-view-layout host exists today in the kiosk segment.)
3. Should `togglePlayPause` when nothing has ever played be a no-op or a
   play? (Recommendation: no-op — media inactive means no interception at
   all per the gating rule, so the question never arises in practice;
   documented for the edge where activation races the keypress.)
