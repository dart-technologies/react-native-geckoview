# Changelog

All notable changes to `react-native-geckoview` are documented here.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/)
and this project adheres to [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Changed: GeckoView currency + pre-soak hardening

- GeckoView pin advanced to the latest stable respin
  `162.0.20261218144139` (from `…1214154921`). Channel audit confirmed the
  bare `geckoview` artifact is the release/stable channel — the library
  has never pinned nightlies; pin discipline now codified in
  `docs/GECKOVIEW-CURRENCY-POLICY.md` along with the v160–v164 changelog
  scan (v164 constructor deprecations do not expose the library).
- New docs: `docs/BETA-FIELD-EVIDENCE.md` — the capture recipe that makes
  beta field reports triageable (logcat tags, discriminator commands,
  known signatures); linked from the beta checklist.
- Test infrastructure: e2e establishment now sequences the autoplay
  permission grant ahead of the first real `play()` (throwaway-probe
  priming), removing the permission race from the flake surface; detox
  failure artifacts enabled (screenshots + view hierarchy, kept only for
  failed tests).

### Breaking: turbo-module migration (v0.7.0)

- **Kotlin signature changes** (affect direct Kotlin consumers only — the
  JS contract is unchanged): `setEnhancedTrackingProtectionLevel` and
  `removeListeners` now take `Double` where they took `Int`, because
  codegen `number` maps to primitive `double`. `GeckoViewModule` now
  extends the codegen-generated `NativeGeckoViewModuleSpec`.
- **New architecture native**: the module loads through the turbo path —
  hosts no longer need the `useTurboModuleInterop` pin *for this
  library* (keep it only if your own host or another dependency still
  ships legacy modules). Legacy-architecture hosts are unaffected — the
  module registers through RN's superclass-annotation walk either way.
  No host-facing migration step beyond rebuilding.

### Breaking: cookie-banner surface removed

- **Removed**: `cookieBannerMode` prop, `setCookieBannerMode()` imperative
  method, and the `CookieBannerMode` type. GeckoView 159 removed the
  underlying API upstream, so the surface was a zombie — every non-zero
  mode already threw `UnsupportedOperationException` natively, and the
  prop was documented as inert. Removed now so the v1.0 freeze never
  carries dead API. Hosts needing consent handling should use the
  website's own consent controls or a content-script approach.

### Media-library foreground-service contract fix

- **Fixed**: `GeckoMediaLibraryService` violated the Android
  foreground-service contract — media3's connect path starts the service
  with `startForegroundService()`, but the scaffold's indirect playback
  meant nothing foregrounded in the service-started-not-yet-playing
  window. The system's penalty cascade hung every controller connect
  after the first on AAOS and ANRed the process (`/data/anr/` traces
  named the service in the FGS-timeout subject). Every host subclassing
  the service on Android 12+ would inherit this. The service now sets
  `SHOW_NOTIFICATION_FOR_IDLE_PLAYER_ALWAYS` (media3's documented
  mechanism for services startable without immediate playback), and the
  library manifest carries `FOREGROUND_SERVICE_MEDIA_PLAYBACK` — at
  targetSdk 34+ the `startForeground` call itself throws
  `SecurityException` without it. Verified on AAOS-36.1: repeated
  connects through full service re-creation complete in tens of
  milliseconds with zero ANRs; evidence chain in
  `docs/VERIFICATION-b4-voice-assistant.md`.

### Runtime cache eviction (C2)

- **Added**: `clearCaches()` — evicts the shared runtime's network and
  image caches (`StorageController.ClearFlags.ALL_CACHES`). Kiosk-scoped
  by design: cookies, auth sessions, permissions, and site data survive,
  so a fleet stays enrolled and logged in while storage pressure is
  relieved — the periodic-hygiene primitive for long-lived kiosk sessions
  that accumulate cache across content rotations.

### Voice-assistant surface certification + search-resolution fix (B4)

- **Fixed**: voice initiation was dead on arrival — assistant queries
  arrive as synthetic items with an empty mediaId and the query in
  `requestMetadata.searchQuery` (media3 legacy-shim translation), but the
  scaffold's resolution keyed on mediaId alone, so voice searches
  dispatched a useless empty-string deep-link. Resolution now detects the
  request shape, runs the query through the provider's `search()`
  contract, and deep-links the top hit.
- **Fixed**: cold-start initiations no longer drop — a launcher or
  voice resolution completing before the JS listener attaches used to
  evaporate silently. The event bus now stashes the latest initiation
  (latest-wins) and replays it when `addMediaLibraryDeepLinkListener`
  signals listener attachment; reloads re-arm the handshake.
- **Fixed**: the reference integration was invisible to the AAOS media
  center — the car's templated-app media source skips services whose
  apps lack the `automotive_app_desc.xml` opt-in. The example now ships
  the documented declaration.
- **Certified**: the full voice matrix on device — initiation (query →
  resolution → deep-link → playback establishment) and transport (pause
  and resume through the library session composite reaching the gecko
  element). Certification method, the AAOS media-activation flake
  finding, and host responsibilities in
  `docs/VERIFICATION-b4-voice-assistant.md`.

### AAOS template alignment — browse root-hints pass-through (B3)

- **Fixed**: the browse-tree provider contract swallowed the connecting
  controller's root hints at the callback boundary, making the documented
  AAOS root-shape adaptation impossible for hosts. `rootItem()` now
  receives the `LibraryParams` verbatim — hosts with static conformant
  trees ignore them, hosts that adapt root shape per-controller read the
  standard hint keys. Pre-release interface change; full audit in
  `docs/VERIFICATION-b3-aaos-template-alignment.md`.
- **Fixed**: browse pagination edge case — a page request beyond the end
  now answers empty rather than repeating the whole list.

### Session-state save/restore (C1)

- **Added**: `captureSessionState()` / `restoreSessionState()` — GeckoView
  `SessionState` checkpointing for process-death recovery on kiosk and AAOS
  hosts. Capture flushes pending state first and serializes history, form
  data, and scroll position as an opaque string the host persists itself.
  Restore applies immediately to an open session or stashes for the
  session's next open — the recovery flow is restore-before-mount shaped.
  Follows Mozilla's cache-on-delivery pattern (android-components
  `GeckoEngineSession`): the latest state published through
  `onSessionStateChange` is cached write-through, so capture answers from
  the cache instead of racing asynchronous delivery. Empty states are
  never restored (the bug-1687523 guard) — `restoreSessionState` resolves
  false rather than clobbering a live session with nothing.

### skipAd transport verb (C5)

- **Added**: `mediaSkipAd()` imperative verb — invokes the publisher's own
  skip affordance through the identical feature-gated control path every
  other transport command rides. Inert for media the publisher never
  declared skippable: input parity for surfaces without precise pointing
  (D-pad, rotary, voice), never an ad blocker. Mechanism analysis and host
  automation guidance in `docs/DESIGN-skipad-decision.md` and ADVANCED.md.

### Media-library scaffold (B1/B2)

- **Added**: `GeckoMediaLibraryService` — a Media3 `MediaLibraryService`
  scaffold hosts subclass to expose their browse tree to launchers and
  voice assistants. The composite `GeckoLibraryPlayer` mirrors the active
  gecko playback session through the new `GeckoMediaPlatformRegistry`, so
  transport controls (lock screen, launcher, voice) dispatch into the same
  per-session command path physical media keys use — feature-gated, UXR
  enforcement included.
- **Added**: deep-link initiation — a launcher tap on a browsable item
  (`onSetMediaItems` resolution) dispatches `mediaLibraryDeepLink` through
  the library bus by default, carrying the mediaId. Hosts subscribe in JS
  with `addMediaLibraryDeepLinkListener` and route into their surfaces;
  native-side overrides remain available for hosts that need them.
- **Added**: `media3-session` is now an `api` dependency — host service
  subclasses reference media3 types on their compile classpath.
- **Reference implementation**: the example app ships a reference service
  over the hermetic harness content plus an e2e lane that drives it
  through a real `MediaBrowser` client — the same binder path an AAOS
  launcher uses.


### Navigation-capability events + audio-session-type surfacing (C3/C4)

- **Added**: `onGeckoNavigationCapabilityChange` view event — the atomic
  `{canGoBack, canGoForward}` pair, emitted on either capability's
  transition. GeckoView reports the two through independent delegate
  callbacks that can disagree momentarily across a fast navigate-back;
  the event always carries the consistent snapshot pair so nav chrome
  never renders a torn state. Sessions start with both false.
- **Added**: `onMediaSessionAction` action `audiosessiontype` — gecko's
  verbatim audio-session type for the element (W3C vocabulary: 'auto',
  'playback', 'transient', ...). Focus-policy refinement input: hosts can
  treat transient-type elements as interruption-class. Completes the
  v0.4-scope item that was tracked internally but never surfaced.

### Editing-focus yield in transport forwarding

- **Fixed**: the activity-forwarding integration for focus-independent
  transport evaluated keys ahead of the window's entire dispatch, so with
  media active and `enter` transport-mapped, a focused text field's submit
  key was consumed as a play/pause toggle — through the IME and the
  hardware input pipeline alike — while unmapped characters typed
  normally. Any host with chrome inputs (url bars, search fields)
  following the documented forwarding pattern shipped the defect. The
  forwarding path now yields completely while any editable field in the
  window holds focus; the natural-dispatch path was never affected, and
  the media-active page-keys contract is unchanged. Root cause chain and
  ordering analysis in `docs/DESIGN-dpad-transport.md` (ordering
  supplement); regression pinned in unit (`GeckoTransportViewTest`) and
  e2e (dpad-transport suite) coverage.

### Live-stream platform semantics

- **Fixed**: live/unbounded streams no longer publish gecko's `Infinity`
  duration to the platform surface — `toLong()` clamped it to
  `Long.MAX_VALUE`, so launchers and AAOS media surfaces drew a
  ~292-million-year duration (scrubber included) against a live
  broadcast. Duration is published finite-positive-only (unknown when
  unset), positions are clamped to the valid range, and no-seek streams
  correctly project the absence of `ACTION_SEEK_TO` — device-verified
  end to end in the live witness suite (`live.test.ts`), including the
  platform-projection oracle (`actions=128` live vs `actions=1019`
  seekable control). Gecko empirically reports unbounded duration as a
  huge finite sentinel (~268435 s), not Infinity — see
  `docs/DESIGN-live-stream-semantics.md`.

### WebExtension messaging contract alignment (spatial-navigation 3.2.0)

- **Fixed**: `sendWebExtensionMessage` wrapped every payload in an
  undocumented `{type:"hostMessage", message:<string>}` envelope that no
  known extension consumes — including the spatial-navigation extension,
  whose strict inbound schema validation (3.2.0) silently drops it. The
  host's payload is now posted as the JSON object itself, matching the
  documented contract that an extension's `port.onMessage` observes what
  the host sent. This makes the spatial-navigation runtime-configuration
  channel (`configUpdate`) actually reachable from hosts.
- Payloads must be JSON objects — the only shape
  `WebExtension.Port.postMessage` can transport. Non-object payloads are
  rejected with `INVALID_WEB_EXTENSION_MESSAGE` at the module boundary,
  distinct from `WEB_EXTENSION_PORT_UNAVAILABLE` connectivity failures.
- ADVANCED.md pins spatial-navigation **3.2.0** (security hardening:
  bounded DOM scans, IPC schema validation, trusted-click hardening) and
  documents the no-injection runtime-configuration path.


### Fullscreen cooperation contract

- New state emission: `onFullScreen` fires on enter and exit with
  `{ fullscreen: boolean }` — one channel regardless of who initiated
  (page `requestFullscreen()`, the media-element control, the imperative
  exit, or gecko itself), so hosts never track split brain.
- New imperative method: `exitFullscreen()` — the host half of the exit
  contract; wire BACK and product-specific exit inputs here. No-op when
  the session is not fullscreen.
- Enforcement interaction: the vehicle playback gate closing now exits
  active fullscreen — a frozen fullscreen frame strands the user with
  hidden chrome, strictly worse than frozen inline.
- The contract is cooperation, not layout: gecko reports state and
  composes at the session's size; visual expansion (hiding chrome) is
  host work, with the example app as reference implementation. See
  docs/DESIGN-fullscreen-cooperation.md and the ADVANCED.md section.

### Host-supplied artwork override

- New imperative surface: `setMediaArtwork({ uri, guard? })` /
  `clearMediaArtwork()` on the ref — artwork for the platform media surface
  (lock screen, launcher, car media center) as host-controlled trusted
  input, completing the artwork story: page-published artwork remains
  never-bridged (system-principal confused deputy), and the host catalog
  path is now first-class instead of roadmaped.
- Binding contract (docs/DESIGN-artwork-override.md): artwork drops to none
  at every track boundary — any metadata event, activation, or
  deactivation, no latching — and hosts re-supply riding the `metadata`
  action event. Optional `guard` binds by track identity: exact-match,
  case-sensitive, fail-to-none always; a non-matching supply pends for
  exactly one metadata event, enabling zero-flicker pre-supply for catalog
  hosts. Unguarded supply requires active media.
- Resolution is bounded (1 MiB cap), validated as a decodable image,
  scheme-restricted (content/file/http/https), refuses https→http
  downgrade redirects, and runs off the UI and native-modules threads;
  every failure degrades to no artwork with a typed rejection. The
  platform surface receives bytes (`artworkData`), never a uri, so remote
  surfaces need no grants and no network path back into the host process.
- **Trust clause**: the uri must be host-controlled — piping page-derived
  artwork URLs into this surface reconstructs the confused deputy with the
  host's principal behind the fetch. Documented in ADVANCED.md §4; the
  library cannot enforce it and does not pretend otherwise.
- Example app: reference integration — embedded artwork materialized at
  startup, re-supplied riding each metadata event guarded by the event's
  own track identity (the zero-flicker catalog-host flow).

### Vehicle UX restrictions — pause-preserve contract (breaking)

- **BREAKING for automotive integrators**: the playback gate no longer
  closes sessions. Restriction now pauses active media (position preserved)
  and pauses back anything that starts while restricted — navigation, eval,
  snapshots, session binding, and page load are all unaffected, and lifting
  never requires a remount. Hosts relying on close-semantics for teardown
  must implement their own. See docs/DESIGN-playback-restriction-contract.md.
- New control surface: `setPlaybackAllowed(allowed)` and
  `isPlaybackAllowed()` module methods (the gate is runtime-global), plus
  `addPlaybackRestrictionListener` — transitions emit `{ allowed, source }`
  with the write attributed `host-native`/`host-js`, so JS can react to
  native car wiring it didn't write. Native integrators can keep writing
  `GeckoSessionManager.setPlaybackAllowed` directly.
- Failure honesty: enforcement pauses and swallowed transport commands log
  a throttled release-visible warning — the pre-v0.4 blank-white-silence on
  unwired automotive hosts is impossible by construction.
- Example app: reference CarUxRestrictions wiring (compile-time-only
  android.car, parked → playback allowed) — the integration automotive
  hosts copy. On the AAOS emulator the lane now passes as correct behavior.

### Focus-independent D-pad/rotary media transport

- New opt-in `transportKeyMap` prop: named keys map to transport verbs
  (`togglePlayPause`, `play`, `pause`, `stop`, `seekForward`, `seekBack`,
  `nextTrack`, `previousTrack`) and drive media regardless of where
  Android focus sits — the TV/automotive input reality where web content
  is never the focus owner. Interception gates on activated media,
  consumes symmetric down/up pairs when it fires, and falls through
  completely when it doesn't.
- Key vocabulary covers the AOSP rotary mapping: `navigateNext`/
  `navigatePrevious` (rotation), `nudgeUp/Down/Left/Right`, center.
  Device-verified exact on AAOS — keycode-injected rotation seeks at
  exactly ±10 s. Platform delivery is configuration-dependent: stock AAOS
  consumes rotation for rotary focus navigation rather than delivering
  keyevents — see docs/DESIGN-dpad-transport.md.
- Repeat policy: hold-to-seek steps per key repeat; every other verb
  treats a held key as one press.
- Relative seeks execute over absolute seekTo with pause-aware position
  anchoring — correct across long playback, pause/resume cycles, and
  hold-to-seek repetition even when GeckoView's position-state
  republication lags. The imperative mediaSeekBy(deltaMs) contract now
  honors its magnitude exactly rather than re-expanding to the default
  increment.
- Example app: transport toggle + reference keymap + activity-level
  forwarding for chrome-layout apps where focus never enters the
  GeckoView — the integration hosts copy. See docs/ADVANCED.md and
  docs/DESIGN-dpad-transport.md.

### Media session platform bridge

- Bridge the page's Media Session API both ways. Page state flows out to
  JavaScript and to a platform media session (lock screen, launcher widgets,
  voice transport); platform transport flows back in, feature-gated by what
  the page declares. `onMediaSessionAction` reports `activated`/`deactivated`,
  `play`/`pause`/`stop`, `metadata` (title/artist/album), `positionstate`
  (position/duration/playbackRate, evented — never polled), `features`
  (capability bitmask decoded to booleans), and `transportcommand` for
  platform-originated keys. State is tracked per media session inside the
  page: one element pausing can't hide another's state.
- Seven imperative methods — `mediaPlay/mediaPause/mediaStop`,
  `mediaSeekTo(positionMs)`, `mediaSeekBy(deltaMs)`,
  `mediaNextTrack/mediaPreviousTrack` — ride the identical feature-gated
  control path as physical media keys, so kiosk and remote-management hosts
  can't diverge from physical input. Absolute seeks are exact.
- `interceptedMediaCommands` view prop: host-registered transport commands
  are emitted to the host but their default execution is suppressed — the
  host drives the imperative API instead. Intercepted commands stay available
  on the platform surface even when the page never declares the feature, so
  host-managed playlists work on any page. Interception is view-scoped and
  dies with the view.
- The platform projection extrapolates position from the latest report at
  the page's real playback rate, re-anchoring only on new position reports
  and playback transitions — unrelated events never drag the scrubber, page
  seeks reach the launcher, and paused time never counts as playback.
- Artwork is deliberately not bridged: GeckoView decodes page-published
  artwork with the system principal — outside the page's network and
  local-resource restrictions — and that decode is the only inspection the
  API offers, so no honest availability signal exists either. Hosts should
  source artwork from their own catalog keyed by the text metadata. See
  `docs/ADVANCED.md` section 4.
- Page-reported playback rates are sanitized before reaching platform
  media code: values that would be illegal there (including tiny positive
  rates that round to zero in conversion) degrade to normal speed instead
  of throwing.

### SDK 58 / AAOS modernization

- Align the library and independently buildable example with React Native
  0.88, React 19.3, TypeScript 6, Gradle 9.4.1 and AGP 9.2.1.
- Pin GeckoView 162.0.20261214154921, Kotlin compiler 2.4.20, Kotlin stdlib
  2.4.21 and Media3 1.11.1 in
  `android/versions.json`. GeckoView requires Android compile SDK 37.2;
  the target remains API 36 and the minimum remains API 26.
- Keep the compiler and stdlib pins separate: Expo Modules v2 publishes its
  compiler plugin for Kotlin 2.4.20, while GeckoView 162 depends on stdlib
  2.4.21. Consuming apps should verify the resolved runtime graph in their own
  release builds; the library pins both coordinates in `android/versions.json`.
- Use public React Native component registration and host dependency alignment.
- Close native sessions when AAOS playback is disallowed, keep a manual resume
  authorization latch, and remove released views from the weak session registry.
- Install the trusted evaluation bridge using a canonical folder URI and bind
  content messaging to each session, including sessions opened before installation.
- GeckoView 159 removed the cookie-banner handling API. `cookieBannerHandling`
  modes 1 and 2 now report an unsupported-operation error; mode 0 remains a
  no-op. Consumers must not assume automatic consent handling is available.
- Migrate tests to awaited Testing Library 14 operations and verify both native
  build variants alongside standalone library and example checks.
- `onPermissionRequest` now reports `xr`, `tracking`, `storage_access`,
  `local_device_access` and `local_network_access` instead of `unknown` for
  those permission types. Local network and device access are
  permission-mediated on Android 17+; hosts can now tell those requests apart
  from unrecognized ones. Unmapped types still prompt and never auto-grant.

### Review fixes

- Confine session and runtime lifecycle to the UI thread, and close sessions
  before taking the runtime lock in `shutdown`, so the two managers always
  lock in the same order. Ref methods no longer rebuild a closed session:
  void methods do nothing, `evaluateJavaScript` rejects with
  `EVAL_BRIDGE_UNAVAILABLE` at once, and `captureSnapshot` rejects.
- Autoplay and EME defaults now take effect. The `--setpref=` runtime
  arguments were never a Gecko switch; the prefs are set through
  `GeckoPreferenceController`, so autoplay and DRM stay blocked unless the
  host opts in with `configureGeckoViewSecurity` before the first view mounts.
- Release audio focus when a playing session is closed. A view dropped
  mid-playback no longer gives up the focus its pooled session is still
  playing under: the session's media delegate stays, without events, holding
  focus while the page plays and pausing it on a focus loss, until the session
  closes or its content process dies. A view that binds the session reuses
  that delegate, so focus carries over without a new request, and it hears
  that the page's media is active and playing.
- **Breaking.** A view without a `sessionKey` closes its session when React
  Native drops the view; every session used to outlive its view. No view could
  bind that generated key again, yet the session stayed pooled and open, with
  its content process, until `shutdown()`, and each JS reload in development
  added more. With `handleAudioFocus` its hidden page kept handling audio
  focus, and could take it again with no UI left to stop it. The native view
  does the closing, through an internal `closeSessionOnDrop` prop the wrapper
  sets: an effect cleanup would also run for StrictMode's double invocation
  and Fast Refresh, while the view stays mounted. As with `closeSession()`,
  the page and its media stop and audio focus is given up. A snapshot still
  saving rejects and saved ones are deleted; an `evaluateJavaScript` still
  pending rejects too, with `EVAL_BRIDGE_UNAVAILABLE` when its port
  disconnects or `EVAL_TIMEOUT` after 10 s. A ref kept past the unmount gets
  no-ops and rejections. A view with a `sessionKey` keeps its session pooled
  across remounts, so pass one to keep a page alive after its view unmounts.
  Pass one too when React Native's `useTraitHiddenOnAndroid` or
  `enableViewCulling` flag is on: React Native can then recreate the native
  view of a component that stays mounted, and a view without a `sessionKey`
  restarts in a fresh session. Calling `closeSession()` on unmount as well
  stays harmless. The codegen props change, so rebuild the native app.
- A session GeckoView closed because its content process died reopens when a
  view binds its key again, instead of leaving that view blank.
- `handleAudioFocus` now takes effect whatever order React Native applies the
  view's props in (release builds tend to apply `sessionKey` first), and when
  it changes on a mounted view.
- A page the library muted for a duck is unmuted when it gives up that focus
  request: on a pause or stop, a new request, or `handleAudioFocus` turning
  off. The page used to stay silent, since no `AUDIOFOCUS_GAIN` reaches a
  request that was given up.
- A media play or activation that GeckoView delivers after its session closed
  is ignored. A play sent just before `closeSession`, shutdown or the AAOS
  playback gate used to request audio focus again, which nothing gave back,
  and a late play or activation still reached JS.
- View events are never coalesced, so two in a row for one view (such as the
  `activated` and `play` a view gets when it binds a playing session) both
  reach JS. React Native 0.88 already delivers them uncoalesced, since they
  carry no surface id, so nothing changes there; this keeps it so if that
  changes.
- Capture snapshots on the UI thread.
- Shutdown and the AAOS playback restriction now drop the snapshots of every
  session they close, as `closeSession` does: a save in flight rejects instead
  of writing and resolving a screenshot for a closed session, and saved
  snapshots are deleted. A save rejects with `PLAYBACK_RESTRICTED` from the
  moment the playback gate closes, as evaluations do, and with
  `VIEW_NOT_FOUND` when its session closes otherwise.
- Resolve alert, confirm and text prompts with GeckoView 159's typed API, so
  `resolvePrompt` completes them instead of leaving the page blocked.
- Ask before a page opens the maps app (`geo:` and maps links), as `intent:`
  and `market:` already did.
- Reject evaluations in flight with `PLAYBACK_RESTRICTED` when the playback
  gate closes, and scope a bridge disconnect to its own port.
- CI: install the Android SDK command-line tools on ubuntu-26.04 runners,
  give jobs a read-only token, and audit the library's shipped dependencies.

### Added — API

- `onContentProcessGone` view event, `{ reason: 'crash' | 'kill' }`. GeckoView
  closes a session itself when its content process crashes or is killed, and
  the library only gave up the session's audio focus: nothing reached JS, so a
  mounted view stayed blank, and a media UI still showed "playing", until the
  host happened to remount it. The view showing the session now gets the event
  once that focus is given up, so the host can show an error and remount the
  view, with the same `sessionKey` (the pool reopens the session) or a fresh
  one. See [docs/ADVANCED.md](docs/ADVANCED.md#content-process-crashes).

### Security

Security audit and hardening pass. 24 findings across 5 severity tiers
(2 CRITICAL, 6 HIGH, 9 MEDIUM, 6 LOW + 3 defensible) all remediated with
regression tests.

**CRITICAL — Runtime hardening** ([GeckoRuntimeManager.kt](android/src/main/kotlin/com/reactnative/geckoview/GeckoRuntimeManager.kt)):
- Sandbox-disabling flags (`--no-sandbox`, `--disable-gpu-sandbox`) are now
  removed entirely. Debug and release builds run with GeckoView's default
  content-process sandbox.
- Extension signature verification re-enabled: removed
  `xpinstall.signatures.required=false` and
  `extensions.install.requireSecureOrigin=false`. Any unsigned-extension
  install via web APIs is now rejected. `installBuiltIn` is used for the
  bundled `spatial_navigation` extension and bypasses the check by design.
- `WebExtensionController.PromptDelegate` now installed at runtime init
  (previously unset). Denies installs of unlisted extension IDs; denies
  updates requesting new permissions or origins (closes the
  "compromised-upstream-bump" attack class). Uses a version-tolerant
  `java.lang.reflect.Proxy` shim to handle the signature change in
  GeckoView 128→150.
- `consoleOutput(true)` is now off by default and available only when
  `configureGeckoViewSecurity({ enableConsoleOutput: true })` is called
  before runtime init in a debug build.
- Autoplay defaults to BLOCKED (`media.autoplay.default=5`); the
  `media.autoplay.enabled=true` override was removed.
- EME/DRM defaults to disabled (`media.eme.enabled=false`) and must be
  explicitly enabled via `configureGeckoViewSecurity({ allowDrm: true })`.

**HIGH — Navigation gate** ([GeckoViewNavigationDelegate.kt](android/src/main/kotlin/com/reactnative/geckoview/GeckoViewNavigationDelegate.kt)):
- Added `onLoadRequest` / `onSubframeLoadRequest` overrides that deny
  `javascript:`, `data:`, `file:`, `content:`, and `blob:` schemes (top-frame
  and subframe). `intent:` is intercepted and routed to the dialog flow with
  sanitization; the original navigation is always denied so Gecko never
  renders the `intent://` URL itself.
- `Intent.parseUri(url, URI_INTENT_SCHEME)` output is sanitized before
  launch: `selector` and `component` cleared,
  `FLAG_GRANT_{READ,WRITE,PERSISTABLE,PREFIX}_URI_PERMISSION` masked off,
  `CATEGORY_DEFAULT` removed, `CATEGORY_BROWSABLE` required. Intent data
  schemes are restricted to `http` and `https`; custom schemes are denied
  unless a host app adds a narrow native allowlist.
- `handlePlayStore` validates the extracted `appId` against
  `^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$` before building the
  `market://` URI. URL-encoded traversal, empty IDs, and IDs with slashes
  are rejected.
- `onNewSession` pre-filters popup URIs: popups with scheme ∉ `{http,
  https, about}` no longer fire `onGeckoPopup`, preventing host apps from
  accidentally feeding `javascript:` URIs back into `loadUrl`.

**HIGH — Module-surface validation** ([GeckoViewModule.kt](android/src/main/kotlin/com/reactnative/geckoview/GeckoViewModule.kt)):
- **Breaking.** `loadUrl(sessionKey, url)` now rejects URLs whose scheme is
  not in `{http, https, about}` (case-insensitive). Host apps that
  previously forwarded user-controlled URLs (deep links, QR scans, paste
  handlers) are protected from trivial XSS via `javascript:`.
- **Breaking.** `setSource({uri})` applies the same scheme allowlist.
- **Breaking.** `evaluateJavaScript(sessionKey, code)` now uses the trusted
  internal WebExtension bridge instead of the page-observable alert result
  channel. It rejects with `EVAL_BRIDGE_UNAVAILABLE` until the bridge content
  script connects for the session.
- `captureSnapshot` now writes PNGs to `context.noBackupFilesDir` instead
  of `cacheDir`, caps bitmap size at 16 MP, calls `File.deleteOnExit()`,
  evicts snapshots older than 5 minutes on each capture, and cleans up all
  on-disk snapshots when `closeSession` is called. Snapshots no longer
  sync to cloud backup, and private-mode page content doesn't persist.
- **Breaking.** `setEnhancedTrackingProtectionLevel(level)` and
  `setCookieBannerMode(mode)` now return `Promise<void>` and reject with
  `INVALID_ETP_LEVEL` / `INVALID_COOKIE_BANNER_MODE` on out-of-range input.
  Silent fallback to DEFAULT / DISABLED is removed — a caller passing `99`
  expecting "strictest" would have previously gotten DEFAULT, weaker than
  intended.

**HIGH — WebExtension message hardening** ([WebExtensionController.kt](android/src/main/kotlin/com/reactnative/geckoview/WebExtensionController.kt)):
- `installExtension(assetPath)` now validates the path against
  `^[a-zA-Z0-9_\-./]+$` and rejects `..`, URL-encoded traversal (`%2e`,
  `%2f`, `%5c`), null bytes, backslashes, and absolute paths. Throws
  `IllegalArgumentException` on unsafe input, which the JS bridge surfaces
  as `INVALID_ASSET_PATH`.
- Raw extension messages are capped at 1 MB during serialization; oversized
  payloads are truncated with a `…[truncated]` marker to prevent UI-thread
  OOM from a misbehaving extension.
- WebExtension messages with blank `type` are dropped before dispatch,
  closing an empty-string bypass pattern on JS consumers that whitelist
  events by truthiness.
- `sendWebExtensionMessage` now routes by extension ID and session instead
  of a single last-connected port. It rejects with
  `WEB_EXTENSION_PORT_UNAVAILABLE` when the requested extension/session port
  is not connected, and emitted message payloads include `extensionId`.

**HIGH — Supply chain** ([android/build.gradle](android/build.gradle)):
- `react-android` dependency pinned to `0.83.+` (was `+`). The
  `//noinspection GradleDynamicVersion` comment was removed so Gradle's own
  supply-chain warning is restored. Consumers can override via
  `rootProject.ext.reactNativeVersion`.

**MEDIUM — Concurrency** ([GeckoSessionManager.kt](android/src/main/kotlin/com/reactnative/geckoview/GeckoSessionManager.kt)):
- `sessions` map migrated from `mutableMapOf` to `ConcurrentHashMap`;
  `init()` is now `@Synchronized`. Eliminates the
  `ConcurrentModificationException` race where `init()` iterated while
  `getOrCreateSession` mutated concurrently.

**LOW — Permission defaults** ([GeckoViewPermissionDelegate.kt](android/src/main/kotlin/com/reactnative/geckoview/GeckoViewPermissionDelegate.kt)):
- DRM (`PERMISSION_MEDIA_KEY_SYSTEM_ACCESS`) and autoplay
  (`PERMISSION_AUTOPLAY_AUDIBLE`/`INAUDIBLE`) now route through the standard
  `onPermissionRequest` event by default. Host apps can opt in before first
  mount with `configureGeckoViewSecurity({ allowDrm, allowAutoplay })`.

**Additional hardening (MEDIUM/LOW)**:
- Release-build log gating: URL and payload logging in navigation delegate,
  view manager, view module, package, and extension controller now flows
  through `GeckoLog`. Release builds no longer emit URLs, extension messages,
  promptIds, or view IDs to logcat.

### Added — Test coverage
- New Kotlin coverage for the security hardening: new `GeckoViewModuleTest`
  (`isSafeLoadUrl` + `jsonEncodeString`), extended
  `GeckoViewNavigationDelegateTest` (`onLoadRequest`, `sanitizeParsedIntent`,
  Play Store `appId`, `onNewSession`), extended `GeckoRuntimeManagerTest`
  (banned-pref assertions for release variant), extended
  `ContentBlockingControllerTest` (fail-fast assertions),
  `GeckoSessionManagerTest` (concurrent init/release stress),
  `GeckoViewPermissionDelegateTest` (DRM opt-out path), and
  `WebExtensionTest` (`isSafeAssetPath` adversarial matrix +
  `safeSerialize` truncation + install rejection).
- New JS coverage: `Security-test.tsx` covering `loadUrl` scheme
  forwarding, `setEnhancedTrackingProtectionLevel` / `setCookieBannerMode`
  Promise returns + rejection propagation, `installWebExtension`
  asset-path rejection, runtime security config, and `evaluateJavaScript`
  payload forwarding.
- Release-variant test invocation added to verification: all Kotlin
  security assertions run under both `testDebugUnitTest` and
  `testReleaseUnitTest`. See [docs/TESTING.md](docs/TESTING.md) for the
  current per-file breakdown.

### Changed
- **Breaking.** `GeckoViewRef.setEnhancedTrackingProtectionLevel` and
  `setCookieBannerMode` now return `Promise<void>` instead of `void`. TS
  types updated in [src/types.ts](src/types.ts). Callers that relied on
  silent-default behavior on invalid input must now handle the rejection.
- `android/build.gradle` opts into `buildFeatures.buildConfig = true`
  (required by AGP 8+ for `BuildConfig.DEBUG` access in Kotlin).
- Autoplay default flipped from ALLOWED (0) to BLOCKED (5). Pages now need
  a gesture or explicit permission grant before media plays.
- Added `configureGeckoViewSecurity(options)` for pre-runtime opt-ins to DRM,
  autoplay, and debug console output.
- **Breaking.** `GeckoViewRef.sendWebExtensionMessage` now takes
  `(extensionId, message)` and returns `Promise<void>`.

## [0.2.0] - 2026-04-22

### Streamlining
- **Kotlin tests unified on MockK.** Dropped `mockito-core`, `mockito-inline`,
  and `mockito-kotlin` dependencies. Shared `TestHelpers.setField()`
  reflection helper replaces per-file copies in Permission and Prompt
  delegate tests.
- **Deleted dead Fabric-era tests.** `FabricRegistry-test.ts` (201 LOC)
  and most of `FabricHardening-test.tsx` (113 LOC) verified Paper
  fallback paths that no longer exist. Kept only the runtime detection
  used by the error-boundary UI.
- **Merged overlapping JS test files.** Removed `ContentBlocking-test.tsx`
  (covered by `Settings-test.tsx`) and `CookieBanner-test.tsx` (overlap
  with Settings + new Kotlin-level coverage). Net test count: 249 → 203
  (still covers every prop and ref method).
- **Centralized Jest setup.** 16 copies of
  `jest.mock('react-native', …)` replaced with a single `setupFiles`
  entry pointing to `example/setup.ts`.
- **Dropped three redundant Fabric mock factories** from `testUtils.ts`
  (`createMockFabricRegistry`, `createMockFabricUIManager`,
  `createMockHermesFabricUIManager`) and the now-unused
  `clearFabricGlobals` helper.
- **Silenced library dev logs in test environments** via a shared
  `devLog()` gate on `NODE_ENV !== 'test'`.
- **Simplified `fabricDetection.ts`** from 86 LOC to 39 LOC — kept only
  `hasFabricRuntime()` for the error-boundary UX; deleted the Paper
  detection / Hermes proxy / component-provider lookup.
- **Consolidated docs.** Merged `DEBUGGING.md`, `MEMORY_PROFILING.md`,
  and `FABRIC.md` into a single `docs/TROUBLESHOOTING.md`. Fabric
  essentials moved to `README.md`.
- **Deleted dead repo scaffolding.** Removed `example/android/app/BUCK`
  (Facebook's unused Buck build file), the 15-line GeckoView version
  comment block from `android/build.gradle`, the commented-out
  `installArchives` task, and stale `src/main/java` source-set entries.
- **Dropped dead library dependencies:** `@babel/runtime` (TSC emit
  doesn't use Babel helpers), explicit `kotlin-stdlib` pin (pulled
  transitively by the Kotlin plugin), `mockito-inline` (merged into
  mockito-core 5+ and now removed entirely), JaCoCo plugin and the
  unused `jacocoTestReport` task, and the meaningless
  `versionCode 28` / `versionName "1.0"` on the library artifact.
- **Introduced a shared `tsconfig.base.json`** that `tsconfig.build.json`
  and `example/tsconfig.json` extend; the two configs previously
  duplicated ~80% of their compiler options.
- **Set `engines.node: ">=22"`** on the library and added `.nvmrc`.
- **Shared ESLint config** at the repo root, extended by the example.
- **Dependabot** (`.github/dependabot.yml`) — weekly npm PRs (grouped
  by area), monthly Gradle + GitHub Actions PRs.
- **CI overhaul:** composite `setup` action removes four copies of the
  Node/Java install steps; Android SDK + Gradle caches wired up;
  library build artifact uploaded per PR.

### Changed — Expo SDK 55 / RN 0.83 alignment
- **Breaking:** peer dependencies bumped to React `^19.2.0` and React Native
  `>=0.83.0`. Consumers on older RN must stay on `0.1.x`.
- **Breaking:** Paper (Legacy Architecture) support removed. RN 0.83 is
  New-Architecture-only and the RN Gradle Plugin no longer honors the
  `newArchEnabled` flag. Deleted `android/src/paper/` and the
  `isNewArchitectureEnabled()` gate; codegen always runs.
- GeckoView bumped **143.0.20250908174027 → 150.0.20260415192539**
  (seven Firefox major versions; no API breakage on the surfaces this
  library uses — full audit in
  [docs/UPGRADE.md](docs/UPGRADE.md)).
- `GeckoRuntime` now calls `warmUp()` explicitly after creation — v150
  stopped pre-starting the child process eagerly, so the first session
  would otherwise block on cold start.
- `GeckoGenericEvent` constructor switched to the explicit
  `Event(surfaceId, viewTag)` form (RN 0.83 deprecated the single-arg
  variant).
- `GeckoViewPackage` now extends `BaseReactPackage` (formerly
  `TurboReactPackage`, deprecated in RN 0.82+).
- `ReactModuleInfo` now uses the 6-parameter constructor (dropped
  `isCxxModule`).
- `GeckoViewManager.getExportedCustomDirectEventTypeConstants` returns
  a Kotlin `mapOf(...)` instead of `MapBuilder.builder()` (deprecated).
- Android tooling: AGP **8.9.1 → 8.12.0**, Kotlin **2.2.10 → 2.2.20**,
  `compileSdk`/`targetSdk` **35 → 36**, `buildToolsVersion` **35 → 36**.
- Test tooling bumped: Mockito **5.11.0 → 5.14.2**, mockito-kotlin
  **5.2.1 → 5.4.0**, MockK **1.13.8 → 1.13.13**, Robolectric
  **4.11.1 → 4.14.1**, JaCoCo **0.8.10 → 0.8.12**.
- Example app: RN **0.81.5 → 0.83.6**, React **19.1.0 → 19.2.0**,
  TypeScript **^5.0.0 → ~5.9.2**, `@babel/core`
  **^7.8.3 → ^7.26.0**, `@testing-library/react-native`
  **^12.8.1 → ^13.3.0**, dropped the legacy
  `metro-react-native-babel-preset`, switched the
  `react-native-geckoview` dependency from `file:../` to `link:../` to
  avoid yarn copying Android build artifacts.

### Fixed
- `WebExtensionController` used `flutter_geckoview` as its native app id,
  silently breaking message routing for extensions that filter by
  `react_native_geckoview` ([WebExtensionController.kt](android/src/main/kotlin/com/reactnative/geckoview/WebExtensionController.kt)).
- Navigation delegate lambdas re-read `context.currentActivity` after the
  `?.` gate, risking `NullPointerException` during activity transitions.
  Activities are now captured before the lambda runs
  ([GeckoViewNavigationDelegate.kt](android/src/main/kotlin/com/reactnative/geckoview/GeckoViewNavigationDelegate.kt)).
- `pendingPrompts` / `pendingPermissions` in `GeckoViewModule` are now
  `Collections.synchronizedMap` and guarded by a 60-second timeout cleanup
  so unresolved prompts no longer leak for the life of the process.
- `GeckoRuntimeManager.shutdown()` now closes pooled sessions via
  `GeckoSessionManager.closeAllSessions()` before tearing down the runtime.
- `WebExtensionController` tracks connected ports by extension ID and
  session, preventing cross-extension message routing.
- Content-blocking toggle is now wired through to
  `ContentBlockingController.setEnhancedTrackingProtectionLevel` instead
  of being a TODO.

### Added
- `onDropViewInstance` on both Paper and New Architecture view managers:
  releases the session reference, clears delegates, and purges tracking
  maps. Previously cleanup relied entirely on `WeakHashMap` GC.
- TypeScript build pipeline: `tsc` emits CommonJS, ES modules, and
  declaration files to `lib/`. `package.json` now exposes `main`,
  `module`, `types`, `react-native`, and `exports` correctly.
- CI workflow now runs JS tests + typecheck + build, Kotlin unit tests,
  the Android example build, and a dependency audit — in addition to
  the existing `assembleRelease` job.
- Shared event payload types in
  [src/NativeEventPayloads.ts](src/NativeEventPayloads.ts) imported by
  `types.ts` (the codegen spec `GeckoViewNativeComponent.ts` re-declares the
  same shapes inline, kept in sync by hand).
- JSDoc on all public props, ref methods, and type aliases.
- Additional Kotlin tests for `GeckoViewPermissionDelegate` (auto-grant
  and user-prompt paths) and `GeckoViewPromptDelegate` (popup,
  before-unload, auth, and `evaluateJavaScript` alert fast-path).
- `CONTRIBUTING.md` and this `CHANGELOG.md`.

### Changed
- `GeckoViewProps` / `GeckoViewRef` typing tightened: `any` replaced with
  `unknown` or concrete shapes; `NativeSyntheticEvent<T>` wrappers used
  for event callbacks. Removed the `props as any` cast in the component
  renderer.
- Jest coverage threshold raised from 60% branches / 70% statements to
  75% / 80% to match the actual suite.
- Example app no longer double-dispatches the initial URL load on mount.

### Deprecated
- None.

### Removed
- None.

## [0.1.0] - 2026-04-10

### Added
- Initial Kotlin rewrite with Fabric codegen support.
- Session pooling keyed by `sessionKey`.
- Bridgeless-compatible event dispatch via
  `UIManagerHelper.getEventDispatcherForReactTag`.
- `installWebExtension`, `sendWebExtensionMessage`, `evaluateJavaScript`,
  `captureSnapshot`.
- Documentation suite under `docs/`: `TESTING.md`, `FABRIC.md`,
  `DEBUGGING.md`, `MEMORY_PROFILING.md`, `ADVANCED.md`, `UPGRADE.md`.

[Unreleased]: https://github.com/dart-technologies/react-native-geckoview/compare/v0.2.0...HEAD
[0.2.0]: https://github.com/dart-technologies/react-native-geckoview/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/dart-technologies/react-native-geckoview/releases/tag/v0.1.0
