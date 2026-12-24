# v1.0 API-freeze surface — inventory and freeze-shape proposal (E1)

Nothing in this document is frozen. It inventories the surface as it exists
at v0.5.0, proposes what the v1.0 freeze commit pins, and names the
deprecation candidates whose cleanup window should close *before* the
freeze, not after. The freeze itself is a v1.0-scope decision.

## 1. The inventory as of v0.5.0

### TypeScript surface (the component)

**Configuration props (7):** `source`, `sessionKey`, `handleAudioFocus`,
`interceptedMediaCommands`, `transportKeyMap`, `contentBlockingEnabled`,
`desktopMode`.

**Event props (20):** prompts — `onGeckoAlert`, `onGeckoConfirm`,
`onGeckoPrompt`, `onGeckoPopup`, `onGeckoPopupBlocked`,
`onGeckoBeforeUnload`, `onGeckoAuth`; navigation — `onGeckoPageStart`,
`onGeckoPageStop`, `onGeckoProgressChange`, `onGeckoSecurityChange`,
`onGeckoLocationChange`, `onPageError`; media — `onMediaSessionAction`;
platform — `onPermissionRequest`, `onWebExtensionMessage`, `onTitleChange`,
`onFullScreen`, `onContextMenu`, `onFocusExit`, `onContentProcessGone`.

**Imperative surface (25 methods on `GeckoViewRef`):** navigation —
`reload`, `goBack`, `goForward`, `stop`, `loadUrl`; lifecycle —
`closeSession`, `shutdown`; extensions — `installWebExtension`,
`sendWebExtensionMessage`; capture/eval — `captureSnapshot`,
`evaluateJavaScript`; prompt resolution — `resolvePrompt`,
`resolvePermission`; runtime config — `setEnhancedTrackingProtectionLevel`,
`setUserAgent`; media transport — `mediaPlay`,
`mediaPause`, `mediaStop`, `mediaSeekTo`, `mediaSeekBy`, `mediaNextTrack`,
`mediaPreviousTrack`; artwork — `setMediaArtwork`, `clearMediaArtwork`;
fullscreen — `exitFullscreen`.

**Configuration types:** `EnhancedTrackingProtectionLevel` (0|1|2),
`GeckoSecurityOptions` (runtime-init options),
`MediaArtworkSource` (+ guard binding), `PlaybackRestrictionChangedEvent`.

**Event payloads (18 exported types)** in `NativeEventPayloads.ts` — the
wire shapes hosts deserialize against.

### Error taxonomy (the rejection contract)

`EVAL_BRIDGE_UNAVAILABLE`, `EVAL_TIMEOUT`, `EVAL_ERROR`,
`PLAYBACK_RESTRICTED`, `SESSION_NOT_FOUND`, `MEDIA_INACTIVE`,
`MEDIA_CAPABILITY_UNSUPPORTED`, `MEDIA_UNAVAILABLE`,
`INVALID_ETP_LEVEL`, `INVALID_COOKIE_BANNER_MODE`,
`INVALID_WEB_EXTENSION_MESSAGE`, `SNAPSHOT_TOO_LARGE`,
`ARTWORK_INVALID_INPUT`, `ARTWORK_INVALID_URI`, `ARTWORK_READ_FAILED`,
`ARTWORK_FETCH_FAILED`, `ARTWORK_TOO_LARGE`, `ARTWORK_NOT_AN_IMAGE`.

### Native module methods

The imperative surface is a legacy (non-codegen) native module — see §4.

## 2. Deprecation candidates — close before the freeze

| candidate | status | reasoning |
|---|---|---|
| `cookieBannerMode` prop | **dead API** | GeckoView 159 removed the cookie-banner API; the prop is documented as a logged no-op. Carrying a zombie prop into a freeze pins a lie. Remove at v0.x with a changelog major note; hosts currently passing it see only a type error at build. |
| `setCookieBannerMode` + `CookieBannerMode` type + `INVALID_COOKIE_BANNER_MODE` error | **dead API** | same reasoning — the entire cookie-banner cluster is one removal unit. |
| `allowLegacyTitleFocusExit` security option | explicit legacy shim | exists for spatial-navigation extensions older than 3.x, page-forgeable when enabled. Deprecate at the freeze with removal in v1.x; 3.x+ extensions use the trusted channel. |
| `shutdown()` | redesign, not removal | real functionality with a global blast radius wart. The freeze should pin its semantics explicitly (process-wide teardown) or replace it with an explicit runtime-lifecycle surface. Open design question — not a deprecation, a freeze-shape decision. |

## 3. What the freeze pins

The v1.0 freeze commit should pin, in priority order:

1. **Event payload shapes** — the highest-cost surface to change post-freeze:
   hosts build deserialization, storage, and analytics against them. Pin the
   18 payload types structurally (additive-only evolution after freeze —
   new optional fields allowed, renames/removals never).
2. **Error taxonomy** — hosts switch on these codes for recovery behavior.
   Pin the codes as a closed union; new codes may be added only for new
   methods. The taxonomy is already well-formed — the freeze is cheap.
3. **Imperative method signatures and rejection behavior** — including the
   promise-vs-void shape (`mediaPlay` rejects with taxonomy; `reload`
   fire-and-forget). The artwork guard semantics and binding lifecycle are
   part of the pin — they are subtle and host-visible.
4. **Configuration prop semantics** — including the read-once-at-mount
   semantics of `sessionKey` and the media-gated composition of
   `transportKeyMap`.
5. **Security defaults** — the frozen posture: scheme allowlists,
   no-eval-for-untrusted-input, artwork trust clauses. These are
   contractual; weakening them post-freeze is a security regression, not a
   feature change.

Explicitly **not** pinned: internal delegate architecture, session-pool
implementation, the eval bridge protocol version (an internal contract),
and AAOS wiring details behind `PlaybackRestrictionChangedEvent.source`.

## 4. The structural interaction: freeze after turbo, not before

The imperative surface is a legacy native module today, kept alive on
RN 0.89 by the consumer-facing `useTurboModuleInterop` bridge pin
(docs/MIGRATION-rn089.md). The bridge is deprecated-direction machinery —
upstream will remove it, and when it dies every unfrozen legacy surface
dies with it. Sequencing consequence:

**the v1.0 freeze must land on the codegen surface, not the legacy one.**
Freezing the legacy module's shape pins a surface whose runtime is
scheduled for demolition; hosts would be frozen onto a bridge they cannot
keep. The turbo migration (write the `NativeGeckoView` spec, extend the
generated class, flip `isTurboModule`) is therefore v1.0-blocking, not
just modernization. The good news: the migration is mechanically
transparent to hosts — the JS surface is identical either way — so the
freeze cost is the migration itself, not a surface redesign.

This also resolves the ordering question the sprint plan left open:
v1.0 = turbo migration → freeze on the codegen surface → deprecation
cleanup window closes (cookie-banner cluster out) → freeze commit.

## 5. Open questions for the v1.0 window

1. `shutdown()` semantics — pin as-is with documented blast radius, or
   redesign into an explicit runtime-lifecycle API?
2. `evaluateJavaScript`'s string-encoding wire contract — freeze the
   double-encoding exactly as documented, or take the one-time breaking
   cost of a parsed-object return before the freeze? (Recommendation:
   freeze as-is. The contract is ugly but documented, tested, and
   host-deployed; the improvement is not worth a breaking change.)
3. Additive-vs-closed evolution for `MediaSessionActionPayload.action` —
   hosts switch on action names; new actions post-freeze are additive
   events. Pin as open-union explicitly.
4. Whether `interceptedMediaCommands` and `transportKeyMap` overlap enough
   to unify at the freeze — two transport-interception shapes is one too
   many. They differ in focus-independence and key-vs-command addressing,
   so unification is a design exercise, not a merge. Defer to the v1.0
   window with a concrete proposal.

## 6. Freeze-shape verdicts (v0.7.0 — adjudicated)

The §5 open questions are settled. Each verdict is the shape the freeze
commit will pin.

**F1 — `shutdown()` semantics: pinned as-is, with the blast radius
documented.** The method tears down the process-wide GeckoRuntime: every
session closes, in-flight evaluations reject immediately rather than
waiting out their timeout, and the controller is released. The blast
radius is real but honest — the name says exactly what it does, and the
teardown is recoverable: the runtime re-creates on the next demand-driven
`getRuntime`. The redesign alternative (an explicit runtime-lifecycle
surface with scoped handles) solves a multiplicity problem no host has —
there is exactly one runtime per process and nothing to scope. What the
freeze pins is the *documentation*: process-wide, all-sessions,
recoverable, and never implicit — no library code path calls it on the
host's behalf.

**F2 — `allowLegacyTitleFocusExit`: deprecation executed pre-freeze.**
The option exists only for spatial-navigation extensions older than 3.x;
3.x and later signal over the trusted native-messaging channel and are
unaffected. Deprecation notice lands in the type documentation and the
security comment (the option lets page content forge a trusted focus
signal — its existence is a standing footgun). Removal is scheduled for
the v1.x window, after the freeze: the frozen surface carries the option
as deprecated, and its removal is the first post-freeze breaking change
the deprecation policy covers.

**F3 — the three remaining §5 items:**

- *evaluateJavaScript wire contract* — **frozen as-is.** The
  double-encoded string contract is ugly but documented, tested, and
  host-deployed; the turbo spec pins it as `Promise<string>` with the
  encoding contract in the wire documentation. The parsed-object
  improvement is not worth a breaking change, and hosts that want parsing
  are one `JSON.parse` away with the trust boundary exactly where the
  security model wants it — in host code.
- *`MediaSessionActionPayload.action`* — **pinned as open-union,
  explicitly.** New actions post-freeze are additive events; hosts must
  switch with a default arm. The freeze documentation states the
  open-union rule rather than leaving it implicit.
- *Interception-shape unification* — **deferred, with the decision
  recorded as a non-goal for v1.0.** `interceptedMediaCommands` and
  `transportKeyMap` differ in focus-independence and key-vs-command
  addressing; unification is a design exercise with real host cost and
  no host demand. Both shapes freeze as-is. If a unified shape emerges in
  the v1.x window it arrives additively, and the two legacy shapes
  deprecate under the standard policy.
