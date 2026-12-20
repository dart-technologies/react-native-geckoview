# Security Model

This document is the library's threat model, trust-boundary inventory, and
residual-risk register. It exists so that a reviewer — internal or external —
can check the code against stated intent rather than guessing at it. When the
two disagree, that is a finding; please report it (see the bottom).

## Principals and trust tiers

| Principal | Trust | Notes |
|---|---|---|
| Host React Native app | **Trusted** | Owns all policy decisions: navigation, prompts, permissions, extensions. |
| Internal eval bridge extension (`react-native-geckoview-bridge@geckoview.dev`) | **First-party, eval-only** | Ships inside the library AAR. The only principal that may settle `evaluateJavaScript` results, and only over the exact port the request went out on. It is **not** input-trusted: its content script never sends input messages, so eval-channel abuse cannot amplify into input injection. |
| Allowlisted extensions (`GeckoRuntimeManager.allowedExtensionIds` — currently the spatial-navigation extension) | **Input-trusted** | May request input injection (`simulateClick`) and focus steering (`focusExit`). Nothing else: they are a different principal from the eval bridge for result settling. |
| Host-installed extensions | **Semi-trusted** | Their events are forwarded to host JS as data. They get no input injection, no focus steering, no eval settling. |
| Web pages | **Hostile** | Everything a page can influence — titles, URLs, prompt text, redirect chains, gesture timing — is attacker-controlled input. |

## Trust boundaries and their enforcement

### Script evaluation (`evaluateJavaScript`)

- Execution happens in the internal bridge's content-script context: DOM
  access, no page-script globals.
- Results settle **only** when they arrive on the exact `WebExtension.Port`
  the request went out on, from the bridge extension. Results on any other
  port, from any other extension, or over the port-less message channel are
  dropped — fail-closed: a genuine transport regression surfaces as an
  `EVAL_TIMEOUT`, never as silent acceptance.
- In-flight evaluations reject when the session closes, when the playback
  gate closes (AAOS UX restriction), or on timeout. A promise settles exactly
  once.
- **Host duty — never interpolate untrusted data into evaluated code.** The
  evaluated string runs with content-script privileges, which include this
  extension's `nativeMessaging` capability: eval-injection would let page
  content message the native side *as the bridge*. What remains behind that
  channel is deliberately small — eval results it cannot settle (strict port
  identity), input primitives it does not hold (the bridge is not
  input-trusted), and data-only fan-out — but the correct posture is that
  evaluated code is always host-authored.
- The wire contract is always a JSON-encoded **string**; the library never
  parses page-influenced bytes into live objects (see `types.ts`).

### Page signals that steer the host

- `focusExit` is accepted only from input-trusted extensions, and its
  direction must be one of `up|down|left|right` — validated on every path.
- `simulateClick` is likewise input-trusted-only, with finite-coordinate
  validation.
- The legacy `__FOCUS_EXIT__:` document-title fallback is **off by default**
  because the title is fully page-controlled. `allowLegacyTitleFocusExit`
  re-enables it for hosts pinned to pre-3.x spatial-navigation; enabling it
  hands any web page the ability to forge the focus-exit signal.

### Navigation

- `loadUrl`/`setSource` accept only `http`, `https`, `about` (fail-closed on
  anything else, including scheme-less input).
- `onLoadRequest` gates top-frame and subframe loads: `javascript:`, `data:`,
  `file:`, `content:`, `blob:` and unknown schemes are denied; scheme-less
  URIs are denied (the contract says absolute URIs — anything else is outside
  it). Popup targets are filtered through the same scheme gate on **both**
  popup paths (`onNewSession` and the `onPopupPrompt` prompt twin).
- External launches (`intent:`, `market:`, `geo:`, Play Store / Maps deep
  links) never fire silently: they require a user gesture or direct host
  navigation, they rate-limit to one prompt per 5 seconds per view, and each
  one waits on a user-confirmed system dialog. `intent://` URIs are rebuilt
  rather than mutated: only the validated http(s) data survives as a plain
  `ACTION_VIEW` — no attacker extras, flags, package pinning, or component
  authority.
- Popup-style navigations (`target=_blank`, bare `window.open`) are denied
  unconditionally; the denial notification (`onGeckoPopupBlocked`) is
  rate-limited to one per 5 seconds per view so a looping page cannot mint an
  unbounded event stream or stacked host dialogs. Unanswered prompts and
  permission requests are additionally capped per session (32): popup prompts
  and permission requests do not block the caller, so without a cap a hostile
  page could mint parallel entries that each persist for the full timeout.
- Hosts receive every committed location via `onGeckoLocationChange`
  regardless of gestures, so custom deep-linking remains possible without
  weakening these gates.

### Permissions and prompts

- Content permissions surface to host JS and time out to **deny**. Nothing
  auto-grants except DRM/autoplay when the host explicitly opts in before the
  first mount.
- `tracking` and `storage_access` requests weaken privacy beyond the
  prompting user (they disable tracking protection / lift storage
  partitioning for the grantee). Hosts should default them to deny.
- Pending prompts/permissions are keyed to their session and settle
  immediately when that session closes — fail-closed, exactly once. A
  prompt or permission request whose session cannot be attributed to the
  pool (e.g. it arrives while the session is closing) is never stored:
  it settles fail-closed at arrival instead.
- Camera/microphone (`onMediaPermissionRequest`) and Android runtime
  permission (`onAndroidPermissionRequest`) requests are **not** mediated by
  this library: they fall to GeckoView's defaults, which deny. Hosts needing
  camera/mic must extend the permission delegate deliberately.

### WebExtensions

- `installWebExtension` validates asset paths against traversal, encoding
  tricks, separators, null bytes, and absolute paths.
- The internal bridge binds its session-level message delegate only for
  itself; user extensions never receive it.
- Extension update prompts deny new permissions/origins and unlisted ids.
- Message attribution never falls back to a "probably this one" extension:
  unresolvable senders are `unknown`, which carries no privileges.

### Process and supply chain

- Dependency audits gate CI for the shipped (root) tree at high severity.
  The example tree is reported informationally — it is never published and
  its advisories come from the RN toolchain it pins.
- `mavenLocal()` is ordered below authoritative repositories everywhere so a
  poisoned `~/.m2` cannot shadow pinned artifacts. The example no longer
  resolves from `jitpack.io`.
- jest coverage is measured with the v8 provider and ratcheted (the previous
  configuration silently measured nothing — files outside jest's `rootDir`
  were never instrumented, and the zero thresholds hid that).

## Host integration contract

Hosts MUST, for the model above to hold:

1. Treat every event payload (`onPermissionRequest`, `onGeckoPopup`,
   `onWebExtensionMessage`, titles, URLs) as untrusted data. Never pass them
   to `Linking.openURL`, `eval`, or navigation without their own validation.
2. Answer prompts deliberately — a blanket "allow" host callback reintroduces
   every gate this library enforces, one layer up.
3. Pin the spatial-navigation extension to 3.x+ and leave
   `allowLegacyTitleFocusExit` off.
4. Keep `allowDrm`/`allowAutoplay` off unless the product requires them.

## Residual risks and deferred items

Honesty about what is *not* closed, with rationale:

1. **GeckoView version override** (`geckoviewVersion` ext property): hosts can
   substitute a different engine build at consumption time. Intended
   flexibility; nothing validates provenance of the substituted artifact.
   Hosts should pin deliberately and verify their own release dependency
   graph.
2. **Media permission mediation** (camera/mic/screen-capture) is absent —
   requests deny by default rather than reaching host JS. Closing this is a
   feature addition, not a security gap (fail-closed today), tracked as
   follow-up work.
3. **Session-agnostic input injection**: `focusExit`/`simulateClick` from a
   sender attributable to a session target that session's view or nothing —
   never another session's view. Background-script senders, which carry no
   session, fall back to the focused/attached/first view heuristic; the host
   owns all views, so nothing crosses a trust boundary there either.
4. **`captureFullPage`**, `ContentPermission.notifyShown` and other post-160
   engine capabilities are not yet surfaced — capability gaps, not
   vulnerabilities.
5. **E2E coverage in CI** is pending (detox requires an emulator); see
   `docs/UPGRADE.md` for the loopback-fixture plan. The navigation scheme
   gates deny `file:` by design, so fixtures must serve over loopback or use
   a direct-navigation-scoped allowance.
6. **Detached pooled sessions run with a stripped-down gate, not no gate.**
   When the last view bound to a host-keyed session unmounts, the session
   stays alive (by design — hosts can remount it, or preload it viewless).
   Its prompts/permissions/media events end with the view, but navigation
   stays gated: `DetachedNavigationDelegate` re-applies the scheme policy
   with everything interactive removed — external launches are denied
   outright (no view exists to host the confirmation funnel), and only
   http/https/about loads pass, which is what host-driven `loadUrl()` into a
   pooled session needs. The residual: a hostile page already running in a
   detached session can still navigate it within those schemes invisibly —
   the same class of navigation it could perform while visible.
7. **Extension-message fan-out is view-unscoped by design for background
   senders.** Content-script messages carry `sessionKey` when the pool can
   attribute them; background-script messages are session-agnostic and fan
   out to every view — the host owns all views, so nothing crosses a trust
   boundary, but multi-view hosts should use the `sessionKey` when present.

## Reporting

Report vulnerabilities privately to the maintainers via GitHub's private
vulnerability reporting on this repository. Please do not file public issues
for unmitigated vulnerabilities.
