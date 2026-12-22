# Probe verdict: picture-in-picture (C2)

Timeboxed probe, 2026-12-22. Verdict: **documented no-go for v0.4.0** —
the mechanism exists and is coherent, but the platform reality and the
cooperation economics both argue against wiring it this sprint. Re-entry
criteria at the bottom.

## 1. What GeckoView 162 actually offers

`PictureInPictureController` (marked `@ExperimentalGeckoViewApi`) is not
what the name suggests to an Android developer. The upstream javadoc is
precise:

> Picture-in-picture clones a playing video into a window the application
> owns and hosts, so Gecko can only ask for one and be told when it is
> gone.

The architecture is a **video-clone protocol**, not a PiP-mode helper:

1. The page (or the host, via `request()`) initiates PiP for a playing
   video.
2. Gecko fires the delegate's `onEnterPictureInPicture(session,
   placementToken, videoDetails)`. The token is single-use and short-lived.
3. **The host creates a second `GeckoSession`** whose settings carry
   `pictureInPictureToken(token)`, plus a second `GeckoView` to display
   it, inside whatever window the host owns — a system PiP activity, an
   in-app floating surface, anything.
4. Gecko renders a clone of the playing video into that second session.
   Playback continues seamlessly — same underlying media pipeline.
5. The delegate pair completes through `onExitPictureInPicture`;
   `onPictureInPictureAvailable` signals per page load when a video first
   becomes PiP-able; `onPictureInPictureResized` tracks mid-stream size
   changes. `setKeepActive` coordinates deactivation so the backgrounded
   main view doesn't pause the cloned video.

Verified against the GeckoView 162 bytecode in the repo's dependency
(`geckoview-162.0.20261214154921`): the full surface — `request()`,
`exit()`, `setKeepActive()`, the four-event delegate, and
`GeckoSessionSettings.Builder.pictureInPictureToken` — is present and
matches upstream mozilla-central as of 2026-12-21.

## 2. The platform reality on the target form factors

**AAOS**: `FEATURE_PICTURE_IN_PICTURE` is explicitly listed by Google's
own documentation among features "not available on many Android
Automotive OS vehicles". AOSP automotive disables the standard
multi-window modes besides TaskView by default; OEM multi-window support
is bespoke and divergent. The canonical use — a system PiP window
floating over the launcher — is platform-dead on the form factor this
library leads with. What survives is the in-app floating surface use
(mini-player inside the host's own activity) — real but niche, and
achievable without any library surface at all (the host resizes its own
webview or re-navigates a second one).

**Phone/TV**: system PiP exists on phones (and is rare-but-present on
Android TV). Here the mechanism could deliver the canonical experience —
but the phone form factor is not where this library's thesis lives.

## 3. The cooperation economics

Compare against fullscreen (C1, shipped this sprint): the delegate pair
plus `exitFullscreen` is the bulk of the library value, because the host
cooperation is small — hide chrome, wire BACK. PiP inverts that ratio.
The library-side wiring (emit four events, expose request/exit/
keepActive) is perhaps 15% of a working integration; the host must:

- spawn and lifecycle-manage a second session/view pair per PiP request,
- own the window itself (system PiP params, aspect ratio, or in-app
  floating container),
- handle token expiry, single-use semantics, and session superseding,
- coordinate `keepActive` against view-detach races,
- wire close/exit in both directions.

A library that wires the events but cannot demonstrate the integration
ships an unverifiable surface — and this repository's doctrine is that
shipped surfaces are device-verified. A reference implementation in the
example app would be the largest example feature by a wide margin, for a
form factor where the platform mostly cannot use it.

## 4. What was not probed, honestly

- Whether the clone-token mechanism actually renders on-device in 162
  (the API is `@ExperimentalGeckoViewApi`; the events may be present but
  the rendering path unexercised in embedded contexts). Moot for the
  verdict — even a perfectly working mechanism doesn't change the
  platform and economics analysis — but noted so a future re-entry knows
  the first experiment: wire the delegate, `request()` on the hermetic
  media page, observe whether LAUNCH fires with a non-empty token and
  whether a token-session composes pixels.
- TV-form-factor system PiP behavior specifically (no TV image in the
  current verification matrix).

## 5. Verdict and re-entry criteria

**No-go for v0.4.0.** Documented here, satisfying the sprint's "probe
first, implement only if positive; honesty mandatory" requirement.

Re-enter when ANY of these becomes true:

1. A concrete host integrator asks for PiP with a described product
   surface — the cooperation cost only makes sense amortized against a
   real product, never speculatively.
2. AAOS ships `FEATURE_PICTURE_IN_PICTURE` broadly (watch the upstream
   automotive multi-window work), changing the platform side of the
   ledger.
3. The API leaves `@ExperimentalGeckoViewApi` — signaling upstream
   considers the contract stable enough to build a reference
   integration against.

If re-entered: implement in the order probe → library emission surface →
example reference integration, and expect the third step to dominate the
cost. The first device experiment is enumerated in §4.
