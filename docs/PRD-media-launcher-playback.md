# PRD — Media Launcher Playback & Remote-Control Support

**Status:** draft for review · **Author:** engineering (Devin) · **Date:** 2026-12-21
**Audience:** product, engineering, QA · **Scope:** `react-native-geckoview` v0.3.0 (next sprint) plus the versioning roadmap through v1.0 and the v1.x line

> **Errata (post-v0.3.0, 2026-12-21).** Two positions in this document were reversed by implementation-time evidence; read with these amendments:
>
> 1. **Artwork-by-decoder is removed, not shipped.** The v0.3.0 adversarial review established that GeckoView's `Image` exposes only `getBitmap()` — a privileged system-principal decode of a web-controlled URL — with no non-decoding emptiness inspection (upstream-verified: `Metadata.fromBundle` wraps unconditionally, so `artwork != null` is always-true and no honest availability signal exists). The artwork decode pipeline was therefore removed entirely rather than shipped: no page-published artwork URL is ever fetched or decoded, and the `artworkAvailable` payload field does not exist. the artwork-conversion line in §4, §4.3 acceptance criterion 1, and the v0.3.0 milestone line in §6 read as written pre-review. The replacement contract is **host-supplied artwork** — the v0.4 workstream A design in `docs/SPRINT-v0.4.0.md`. Acceptance language expecting artwork in the platform surface applies only once that lands.
> 2. **The playback gate is pause-preserve, not destructive-close** (v0.4). The gate no longer closes sessions: media is paused and paused-back while restricted; navigation, eval, and session lifecycle are unaffected. The design contract is `docs/DESIGN-playback-restriction-contract.md`; the U1 sentence "the playback gate is closed and the platform session correctly reports nothing playing" remains accurate in effect — nothing plays — but the mechanism is enforcement pause, not closure.

**Scope — confirmed by product (2026-12-21).** Host apps that embed GeckoView as a **media playback surface inside launcher-style environments** — the AAOS car launcher, Android TV launchers, and kiosk/head-unit surfaces — where user input arrives through **remote-control modalities**: D-pad, rotary controllers, steering-wheel keys, hardware media buttons, voice-assistant media commands. Cross-device input support builds on the `@dart-technologies/spatial-navigation-geckoview` integration. **Remote media *playback* with bidirectional state sync is confirmed as a later roadmap item** (v1.x horizon, §5) — not in this program's near-term scope.

---

## 1. Background and problem statement

The library today renders web content in GeckoView with a hardened security posture, session pooling, and a solid media *foundation*:

- `MediaDelegate` implements GeckoView's `MediaSession.Delegate` and manages audio focus per playing media element — ducking, loss, multi-element correctness, focus carry-over across view remounts (`MediaDelegate.kt`).
- `onMediaSessionAction` surfaces `play | pause | stop | activated | deactivated | metadata` with `title`/`artist`/`album` (`src/NativeEventPayloads.ts`).
- An **AAOS playback gate** (`setPlaybackAllowed(false)`) closes every session — the distraction-safety primitive automotive hosts need.
- A D-pad spatial-navigation extension handles in-page focus for TV/automotive surfaces (`simulateClick`, `onFocusExit`).
- DRM/EME and autoplay are opt-in through `configureGeckoViewSecurity`, off by default.
- `android/versions.json` already pins **Media3 1.11.1** — the library that owns the modern Android media-platform stack — though nothing consumes it yet.

**Verified native API surface** (bytecode-inspected, GeckoView 162.0.20261214154921): the `MediaSession` object already exposes the full transport surface — `play/pause/stop`, **`seekTo(double, boolean)`**, `seekForward/seekBackward`, `nextTrack/previousTrack`, `skipAd`, `muteAudio` — plus evented state: `onPositionState` carrying `duration/position/playbackRate`, `onFeatures` carrying a capability bitmask (`PLAY, PAUSE, STOP, SEEK_TO, SEEK_FORWARD, SEEK_BACKWARD, SKIP_AD, NEXT_TRACK, PREVIOUS_TRACK, FOCUS`), `onMetadata` carrying `title/artist/album/artwork` (artwork as a GeckoView `Image`), `onFullscreen` with `ElementMetadata` (source/dimensions/track counts), and `onAudioSessionTypeChanged`. The library currently implements only a fraction of this delegate surface and exposes none of the control methods. **No JS injection or position polling is needed for the core design.**

**The gap.** From the perspective of a launcher, a host app embedding this library is *silent*. Nothing publishes playback state to the platform: no `android.media.session.MediaSession`, no Media3 `MediaLibrarySession`, no media-button routing, no metadata/artwork channel, no transport control in either direction. The car launcher's media widget, the steering-wheel play/pause button, the voice assistant's "pause" command, and the TV remote's transport keys all have nothing to bind to. A user watching a video in a GeckoView-embedded surface cannot pause it from anything but the page's own touch UI — which on a D-pad surface is exactly the interaction model the product is trying to avoid.

In short: **the library hears media; the platform cannot hear the library, and the platform cannot steer it.**

## 2. Goals and non-goals

### 2.1 Goals (ranked)

1. **Platform-visible playback.** Every GeckoView playback session publishes correct state — playing/paused/stopped, metadata, artwork, position/duration, transport capabilities — to the Android media platform, so launchers and system UI render it without host glue code.
2. **Remote transport control.** Hardware media buttons (`KEYCODE_MEDIA_PLAY_PAUSE`, `NEXT`, `PREVIOUS`, `REWIND`, `FAST_FORWARD`, `STOP`), voice-assistant media commands, and launcher widget controls reach the playing page — play, pause, seek, stop, next/previous where the page supports them.
3. **Host-overridable defaults.** The host can intercept, extend, or replace any automatic control mapping (e.g. route "next" to its own playlist logic instead of the page).
4. **Launcher-grade metadata.** Title/artist/album/artwork/duration flow continuously, including live-update cases (radio streams, playlists advancing tracks).
5. **AAOS/TV correctness as a first-class target.** Everything verified on AAOS and D-pad surfaces, composing with the existing playback gate and spatial-navigation extension rather than bypassing them.
6. **Distraction-safety preserved.** The media-platform integration never resurrects playback the gate closed, never plays audio in a gate-closed state, and exposes the correct UX  suppressions while driving restrictions apply.

### 2.2 Non-goals (this program)

- Remote media playback / casting / remote display output with bidirectional sync — confirmed for a later roadmap phase (§5, v1.x), explicitly not in v0.3–v1.0 scope.
- Offline media download or DRM license management beyond the existing opt-in.
- A hosted media-browse catalog service — the library exposes the *controls*; catalog content belongs to host apps. (A browse-service *scaffold* enters scope at v0.5.0, see §5.)
- iOS (the library is Android-only by design).
- Replacing or wrapping GeckoView's media element pipeline itself.

## 3. Users and use cases

**U1 — AAOS head-unit host.** A React Native app embeds GeckoView to play web video/audio in a car. The driver presses the steering-wheel pause button; playback pauses. The launcher media widget shows the current track with artwork; tapping it returns to the app. While the vehicle is in a restricted state, the playback gate is closed and the platform session correctly reports nothing playing.

**U2 — Android TV launcher host.** A viewer navigates with the TV remote. Transport keys control playback without opening any in-page UI; D-pad navigation inside pages keeps working through the spatial-navigation extension; the TV home screen's media row reflects what is playing.

**U3 — Kiosk/head-unit commercial surface.** A fleet-controlled display loops signed media content; operators control playback through a remote management channel that drives the same imperative API the physical keys use, so behavior is identical across input paths.

**U4 — Voice assistant media control.** "Hey Google, pause" reaches the playing page through the platform media session with no host code.

**U5 — Multi-session host.** Two GeckoView instances exist (main content + picture-in-picture or background music). The platform session reflects the user-facing primary, and focus transitions do not strand audio — building on the per-session media-delegate correctness already shipped.

## 4. Next-sprint PRD — v0.3.0 "Platform Media Session"

**Sprint thesis:** one release that makes playback *platform-visible and remote-controllable* end to end for the core transport set, on phone form factors and AAOS, with TV as a verification target rather than a blocking one.

### 4.1 Functional requirements

**F1 — Platform MediaSession bridge (must).**
For every GeckoView session with active media, publish a Media3 `MediaSession` (in-process, not a separate service) owned by the library:
- Map GeckoView `MediaSession.Delegate` events to platform playback state (`STATE_PLAYING/PAUSED/STOPPED/NONE`), position, duration, playback speed, and the playing-paused-stopped transitions with correct timing.
- Metadata mapping: title/artist/album/artwork flow from the native `onMetadata` event — artwork arrives as a GeckoView `Image`; convert to `Bitmap` on a background thread with a documented fallback to host-provided artwork when the page publishes none.
- Transport-capability mapping: the native `onFeatures` bitmask maps 1:1 to platform session actions (`SEEK_TO`→`ACTION_SEEK_TO`, `NEXT_TRACK`→`ACTION_SKIP_TO_NEXT`, etc.) — the launcher never offers controls the page cannot honor.
- Exactly one platform session per GeckoView session; lifecycle follows the session, not the view — consistent with the existing media-delegate pooling model.
- A host-facing selector designates the *active* platform session when several play (default: most recently started audible playback).

**F2 — Remote transport inbound (must).**
- Media-button events routed by the platform to the bridge are translated through the native control surface: play/pause/stop, `seekForward/seekBackward` (native; page-defined increments), absolute seek where the platform sends one, and next/previous/skip-ad. Commands are gated by the current `onFeatures` bitmask — a control the page has not declared is never dispatched into the page; it is forwarded to the host callback instead.
- `onMediaTransportCommand` host callback (new prop/imperative listener) receives every inbound command with the ability to consume it before the default mapping runs — the host override point.
- Voice-assistant commands ride the same platform channel by construction; no separate work, but verified explicitly (U4).

**F3 — Position/duration/state reporting outbound (must).**
- Extend `MediaSessionActionPayload` with `position`, `duration`, `playbackRate` from the **evented** `onPositionState` native callback — GeckoView emits it on state transitions; no polling loop exists anywhere in the design. Forward as a new `positionstate` action (additive to the payload union) so existing consumers are unaffected.

**F4 — Imperative control API (must).**
New ref methods, symmetric with the inbound commands so kiosk/remote-management hosts (U3) drive identical paths:
`mediaPlay()`, `mediaPause()`, `mediaStop()`, `mediaSeekTo(positionMs)`, `mediaSeekBy(deltaMs)`, `mediaNextTrack()`, `mediaPreviousTrack()`, each rejecting with the existing error taxonomy (`VIEW_NOT_FOUND`, `PLAYBACK_RESTRICTED`) when inapplicable, and rejecting with a capability error when the current `onFeatures` bitmask excludes the action. **Playback-rate control is excluded**: the native surface reports rate in `PositionState` but exposes no setter; setting rate requires page-side JS, which violates the no-new-eval-surface security posture. Rate control moves to the v0.4 backlog for a host-mediated design.

**F5 — Artwork pipeline (should).**
- Artwork arrives natively in `onMetadata` as a GeckoView `Image` — convert off the UI thread, bounded LRU cache, correct recycling.
- When the page publishes no artwork, the payload carries an explicit `artworkAvailable: false` signal rather than silence — the host chooses its own fallback (placeholder, catalog lookup, capture). The library reports; it does not guess. Rationale in §9, D2.
- Host-provided artwork override via the transport callback documented for pages that publish none.

**F6 — Gate interaction correctness (must).**
- `setPlaybackAllowed(false)`: platform sessions report `STATE_STOPPED` (or are destroyed) immediately; no transport command is accepted while closed, rejecting with `PLAYBACK_RESTRICTED` consistently with existing commands.
- Gate reopening never auto-resumes — consistent with current documented behavior.

**F7 — Multi-session behavior (should).**
- Correct active-session switching as playback starts/stops across sessions; audio focus semantics unchanged; no regression to the focus carry-over behavior shipped in v0.2.0.

**F8 — Example app + e2e coverage (must).**
- Example app gains a media test surface: local HTML5 audio/video assets served by the hermetic e2e origin (the infrastructure merged this week exists precisely for this kind of determinism), plus transport buttons driven through the imperative API.
- Detox suites: inbound transport (imperative API driving page playback state, including seek assertions against `positionstate` events), outbound reporting (metadata/position assertions), feature-bitmask gating (controls absent when the page doesn't declare them), gate interaction. Platform-session visibility verified through a test-only shell command or instrumentation readback on the emulator.

### 4.2 Non-functional requirements

- **Threading discipline.** All GeckoView media control on the UI thread per the contract hardened in v0.2.x; platform-session callbacks marshalled consistently. Regression tests in the existing Robolectric style.
- **Security posture unchanged.** No new web-exposed surface: transport commands are host/platform-originated; the artwork fetch enforces the existing scheme allowlist; no new eval capability.
- **Battery/performance.** Position reporting is fully evented (`onPositionState`) — no polling anywhere; no platform sessions for sessions without media; total added idle cost zero.
- **API stability.** Additive only — no breaking changes in v0.3.0.

### 4.3 Acceptance criteria (sprint exit)

1. On the AAOS emulator image, the example app's playback appears in the platform media notification/launcher surface with correct metadata and artwork.
2. `adb shell input keyevent KEYCODE_MEDIA_PLAY_PAUSE` toggles web playback — verified in e2e; keyevent-seek commands move position verifiably (asserted through `positionstate` events).
3. Voice-style platform transport commands (dispatched through the test harness) produce the same effects as physical keys.
4. Gate closure during playback stops the platform session within 1s and rejects transport commands; reopening never auto-resumes.
5. 10/10 existing detox suites stay green; new media suites join the sweep; zero open review findings on the sprint PRs.
6. Docs: ADVANCED.md media-integration section, migration notes (none required — additive), updated e2e infrastructure notes.

## 5. Versioning roadmap

Semantic versioning per the changelog. The library is pre-1.0; minor bumps may carry small breaking changes, but the roadmap is shaped so that **v1.0 is the first API-stability commitment**.

### v0.3.0 — Platform Media Session (next sprint; §4)
Platform visibility + remote transport + imperative control + artwork. Additive.

### v0.4.0 — TV/AAOS input depth
- D-pad transport without focus dependency: global key-event interception option so transport keys work even when page focus is ambiguous.
- Rotary-controller mapping guidance + example integration (AAOS rotary input arrives as D-pad events; verify and document).
- Spatial-navigation extension coordinate work: version alignment, `boundaryScrollBehavior` host-side config surface so hosts stop injecting page scripts.
- Fullscreen video handling: proper fullscreen delegate support with host chrome cooperation, D-pad escape semantics.
- Picture-in-picture where the platform supports it in embedded contexts; document hard limits.
- Live-stream semantics: `STATE_BUFFERING`, live-position edge cases, no-seek streams.
- Playback-rate control design (host-mediated; no native setter exists — see F4).
- `skipAd` surfacing decision: whether/how hosts expose it given publisher-consent implications (legal review).
- `onAudioSessionTypeChanged` surfacing (audio-content typing for focus policy refinement).

### v0.5.0 — Modernization & hardening (Q1 2027)
- React Native 0.89.1 upgrade (Expo SDK 59 alignment — see §10): the breaking-change surface is small and already inventoried — `fabricEnabled` argument removal in the example's `MainActivity.kt` (one-line), codegen regeneration (generated at build time, not committed — no artifact hazard), Kotlin alignment (repo pins 2.4.x against RN's bundled 2.3.21 — verify). No C++ in the library, so the CMake `-Werror` change does not apply.
- targetSdk 37 migration as its own test pass — planned, not deadline-forced; rationale in §9, D4. The targetSdk-36 edge-to-edge enforcement lesson (status-bar overlap class of defect) is the case for migrating deliberately with a full verification matrix rather than under Play-deadline pressure.
- Full detox sweep + Kotlin matrix re-validation on the new toolchain before any feature work continues on top.
- Kiosk fleet-control hardening: remote command channel documentation, signed-content guidance.

### v1.0.0 — Full surface integration + stability commitment
Entry criteria: v0.3–v0.5 shipped and soaked in at least one production host per target surface (AAOS, TV, kiosk). **Full platform-surface integration is a hard v1.0 requirement** (product decision 2026-12-21), comprising:
- Media3 `MediaLibraryService` scaffold: hosts expose browse trees (playlists/stations/catalogs) so launchers can deep-link into playback — library-provided plumbing, host-provided content. Not needed near-term, but mandatory here.
- `onPlayFromMediaId` deep-link path into the host's GeckoView surfaces.
- AAOS media-app template alignment verified against car media app requirements (browse, playback, sign-in-free operation).
- Voice-assistant media command surface certified end to end.
Then the stability commitment:
- API freeze: TypeScript surface, native module method names/error codes, event payload shapes.
- Breaking-change cleanup window: deprecations from 0.x resolved (including anything accumulated in the security-config surface).
- GeckoView version policy documented: pin cadence, consumer override rules, support window.
- Long-term-support statement for the 1.x line.

### v1.x line — depth and polish (post-1.0, additive)
- **Remote media playback with bidirectional state sync** (confirmed roadmap item): playback output to remote displays/devices with two-way transport and position synchronization. Separate discovery effort — the architecture (remote display/cast vs. platform media session) differs fundamentally from everything in v0.3–v1.0. Not started before the v1.0 freeze lands.
- Advanced DRM operations: license-renewal telemetry, offline-key integration guidance.
- Multi-window/multi-display automotive scenarios (rear-seat entertainment control surfaces).
- Performance program: cold-start-to-first-frame latency budget, memory ceiling under sustained playback.

### v2.0 horizon — re-architecture candidates (exploratory; no commitment)
- Process isolation options for hostile-content playback.
- Unified input abstraction if the spatial-navigation extension's capabilities merit folding into the library proper.

## 6. Milestones

| milestone | contents | exit signal |
|---|---|---|
| **M1** (sprint end) | v0.3.0 — platform session, transport, imperative API, artwork, e2e media suites | acceptance criteria §4.3; review scans zero-open; released to npm |
| **M2** | v0.4.0 — input depth, fullscreen, live semantics | TV + AAOS verification matrix green in host integration |
| **M3** | v0.5.0 — modernization: RN 0.89.1, targetSdk 37, toolchain re-validation | full test matrix green on the new toolchain; Expo SDK 59 consumer compatibility verified |
| **M4** | v1.0.0 — full surface integration + freeze + soak sign-off | AAOS launcher shows host browse tree and deep-links into playback; production soak reports; API freeze commit; LTS policy published |

## 7. Metrics

- Remote-control task success: transport action latency < 300ms key-to-effect on AAOS emulator.
- Metadata correctness: launcher display matches page state within 2s of track transitions.
- Stability: zero media-related native crashes in the e2e fleet across the sprint; media focus regression count zero.
- Adoption: at least one internal host integration per target surface by M3.

## 8. Risks

| risk | mitigation |
|---|---|
| ~~GeckoView media-controller API surface~~ **RESOLVED pre-sprint**: bytecode inspection confirms `seekTo/seekForward/seekBackward/next/previous/skipAd` plus evented `PositionState` and a capability bitmask — the v0.3 design needs no JS injection and no polling. Residual gap: no playback-rate setter (scoped out, see F4) |
| Artwork metadata absent for many pages | Host override path is the documented answer; do not block release on scrape heuristics |
| AAOS emulator fidelity gaps for launcher surfaces | Verify on the AAOS image early; track emulator-vs-device deltas in TESTING.md |
| Multi-session active-selection edge cases (two simultaneous audible sessions) | Explicit host selector + documented deterministic default; U5 acceptance covers it |
| RN 0.89 upgrade lands mid-feature-work and doubles the e2e validation matrix | Sequenced as v0.5.0, strictly after v0.3.0/v0.4.0 feature releases; modernization spike in parallel is investigation-only |
| Expo SDK 59 consumer wave (early Jan 2027 stable) arrives before the library is verified on RN 0.89 | v0.5.0 targeted for the same window; consumers on Expo SDK 58 remain supported on the v0.3/v0.4 line — no hard dependency break since the library is bare RN with zero Expo coupling |
| targetSdk 37 behavior changes interact with media playback (as edge-to-edge did with toolbar layout at 36) | Migration is its own test pass inside v0.5.0, never bundled into a feature release |

## 9. Decisions (resolved 2026-12-21)

- **D1 — "Remote" scope.** Remote-control *input* is the confirmed scope — cross-device input support built on the spatial-navigation-geckoview integration (D-pad, rotary, steering-wheel keys, media buttons, voice). Remote media *playback* with bidirectional sync is a confirmed later roadmap item (v1.x), deferred until after the v1.0 freeze.
- **D2 — Automatic artwork extraction: assessed, rejected as a product requirement.** The candidate extraction paths fail cost/benefit:
  - *DOM scraping* (`poster` attributes, `og:image`) requires evaluateJavaScript injection or content scripts into arbitrary pages — conflicts with the security posture, breakable by CSP, racy against SPA navigation, observable/interferable by the page. Rejected outright.
  - *Frame-grab via `captureSnapshot`* avoids injection but the failure modes produce *wrong* artwork rather than no artwork: web-chrome-included captures when video doesn't fill the view, letterbox bars, black/buffering frames at playback start, blank output for backgrounded or audio-only sessions, and — worst — DRM/EME content blacks out surface capture precisely for the premium content where presentation matters most. A launcher displaying a screenshot-with-UI-chrome as artwork looks broken, not degraded.
  - The correct ecosystem contract is the Media Session API: publishers who care about launcher presentation already publish artwork because Chrome/Android notifications depend on the same metadata.
  - **Resolution:** ship the native path + explicit `artworkAvailable: false` signaling + host override (F5). The library reports accurately; hosts implement domain-appropriate fallbacks. Collect metadata-coverage field data during v0.3.x; revisit opt-in frame-grab as a v1.x enhancement only if field data proves a coverage gap that matters.
  - **AMENDED in review round 1 (v0.3.0 pre-merge):** the resolution above did not survive contact with the privileged-decode finding. GeckoView's `Image.getBitmap` fetches page-published artwork with the system principal — invoking it is a confused-deputy primitive — and it is the *only* inspection the `Image` API offers, while GeckoView constructs the artwork wrapper even for empty collections. Therefore: no artwork decode, and no availability signal either (none can be implemented honestly). v0.3.0 ships text metadata only; the artwork story is host-supplied override, full stop. Revisit only if GeckoView grows a document-principal fetch.
- **D3 — Browse depth.** MediaLibraryService browse is not required near-term, but **full platform-surface integration is a hard v1.0 requirement** — browse scaffold, deep links, and AAOS template alignment move into the v1.0 entry criteria rather than shipping as v0.5.0 features.
- **D4 — targetSdk policy: keep 36 now, migrate deliberately at v0.5.0 — do not wait for the Play deadline.** Assessment of staying on 36 until forced:
  - *The deadline math (verified against Play Console policy):* submissions must target an API within one year of the latest major Android release; Android 17 (API 37) released June 2026, and the pattern since 2023 puts the enforcement date at August 31, 2027 — though Google has not published the 2027 date as of this writing. The user's estimate is consistent with the pattern. Note the carve-outs: AAOS and Android TV apps carry *separate, more lenient* requirements (currently API 35 and 34 respectively where phones require 36) — pressure on this library's primary surfaces is lower than the phone headline suggests.
  - *Why waiting is nonetheless the wrong play:* behavior changes arrive with the OS regardless of targetSdk timing — targetSdk only controls the compat-mode opt-in. The targetSdk-36 edge-to-edge enforcement is the in-repo case study: it produced the status-bar-overlap defect class that cost days of the hardening effort, and it was discovered late precisely because the migration was reactive. Migrating at v0.5.0 with a dedicated test pass converts an unplanned deadline-driven scramble into a planned verification matrix.
  - *Also:* RN 0.89's template already defaults targetSdk to 37 — the modernization release must decide the question anyway; coupling the decision to the toolchain upgrade is the natural seam. The example app's targetSdk is guidance to hosts, not policy — host apps own their own targetSdk regardless.
- **D5 — Merge topology.** `release/aaos-sdk58` → `main` merges immediately: verified fast-forward (main is 0 ahead / 95 behind — strict ancestor), zero conflict surface, and the divergence is pure liability. Sequence and rationale in §10.

## 10. Modernization track — Expo SDK 59 / RN 0.89 evaluation and merge sequence

**Expo SDK 59 beta evaluation (outcome):** SDK 59 beta shipped December 16, 2026 (RN 0.89.1, React 19.3.0), stable expected early January 2027. **Direct applicability to this library: none** — zero Expo dependencies anywhere in the dependency tree; the library is bare React Native, and the only Expo reference in the docs is the instruction for consumers to retire legacy config plugins. The indirect coupling is real, though: host apps are Expo users, and the Expo stable release is the ecosystem's mass-upgrade wave. When consumers move to SDK 59 in January–February, they arrive on RN 0.89 — the library must be verified there before that wave crests. Expo Modules 2.0 (public beta in SDK 59) is irrelevant unless the library ever ships as an Expo module — not currently planned.

**RN 0.89.1 breaking-change inventory for this repo (verified against the tree):**
| breaking change | exposure | cost |
|---|---|---|
| `DefaultNewArchitectureEntryPoint` flags removed (bridgeless always on) | one hit: `MainActivity.kt` passes `fabricEnabled = true` | one-line fix |
| pre-generated JNI codegen must regenerate | none — codegen artifacts generated at build time, never committed | zero |
| codegen CMake `-Werror` | none — library is Kotlin-only, no `cpp/` tree | zero |
| Gradle plugin minimum Kotlin API 2.1 / bundled Kotlin 2.3.21 | repo pins 2.4.20/2.4.21 (newer) — verify compatibility, watch for downgrade pressure | spike item |
| template targetSdk 37, NDK r28c | example app decision — see D4 | planned test pass |

**Optimal merge/modernization sequence (recommendation D5):**
1. **Immediately** — merge `release/aaos-sdk58` → `main` (fast-forward, zero conflicts). The 95-commit divergence is pure liability: main is what contributors, consumers, and GitHub's default view present as reality.
2. **v0.3.0 sprint** branches off the merged main line (or a fresh release branch per repo convention) — media work proceeds on the current RN 0.88 toolchain. The media surface is RN-version-orthogonal: the work is Kotlin/Media3 against GeckoView plus additive JS APIs.
3. **In parallel, investigation-only** — timeboxed RN 0.89 spike on a throwaway branch: apply the one-line fix, align Kotlin, regenerate codegen, run the detox sweep. Produces the verified cost estimate; lands nothing.
4. **v0.4.0** — input-depth feature release, still on 0.88.
5. **v0.5.0** — modernization lands: RN 0.89.1 + targetSdk 37 + toolchain re-validation as its own release with no feature content. Timed inside the Expo SDK 59 adoption window but never rushed into a feature release.
6. **v1.0.0** — full surface integration + freeze.

**Why not modernize first:** RN 0.89 is twelve days old and already at .1 — patch maturity still shaking out; the media sprint is the product priority and is toolchain-orthogonal; and landing an RN upgrade mid-media-sprint doubles the e2e validation matrix on exactly the infrastructure that just cost a week to stabilize.

## 11. Appendix — current-state capability matrix (verified 2026-12-21)

| capability | state today |
|---|---|
| Audio focus management | shipped — per-session, duck/loss, carry-over across remounts |
| Page media events → JS | shipped — play/pause/stop/activated/deactivated/metadata |
| Platform MediaSession | absent |
| Hardware media buttons | absent |
| Native transport control (play/pause/stop/seek/track) | **present in GeckoView 162, unwired** — bytecode-verified |
| Native position/rate reporting | **present** — evented `onPositionState`, unconsumed |
| Native capability bitmask | **present** — `onFeatures`, unconsumed |
| Native artwork | **present** — `onMetadata` carries a GeckoView `Image`, unconsumed |
| Playback-rate setter | **absent from GeckoView** — v0.4 design problem |
| Seek/position/rate control in library API | absent |
| AAOS playback gate | shipped — closes all sessions, no auto-resume |
| D-pad in-page navigation | shipped — spatial-navigation extension bridge |
| DRM/EME | opt-in, off by default |
| Autoplay | blocked by default, opt-in |
| Fullscreen video delegate | absent/unverified |
| Media3 dependency pin | present (1.11.1), as yet unconsumed — the foundation for the v0.3 work |

## 12. Appendix — GeckoView 162 API coverage audit (bytecode-verified 2026-12-21)

**Methodology.** Measured against `geckoview-162.0.20261214154921.aar` bytecode: 71 top-level public classes in `org.mozilla.geckoview`, of which 58 domain elements (top-level classes plus key named nested delegate/type interfaces) were classified. Anonymous/lambda-generated classes excluded. Each element is classified **exposed** (host-reachable through the JS API, props, events, or security configuration), **consumed** (referenced internally with fixed behavior), or **unwired** (no references in the library). Within-interface depth measured separately for implemented delegates. This audit answers "what fraction of the GeckoView baseline surface does the library cover" — it is a fitness map, not a defect list: the library deliberately wraps a session/media/security-focused subset.

### Domain coverage matrix

| domain | elements | exposed | consumed | unwired | coverage |
|---|---|---|---|---|---|
| Core runtime & process | 9 | 0 | 3 | 6 | 0% exposed / 33% touched |
| Session core & navigation | 8 | 2 | 3 | 3 | 25% exposed / 62% touched |
| Progress & content events | 2 | 2 | 0 | 0 | 100% exposed / 100% touched |
| Permissions & prompts | 3 | 2 | 0 | 1 | 67% exposed / 67% touched |
| Media | 4 | 1 | 1 | 2 | 25% exposed / 50% touched |
| WebExtensions | 4 | 2 | 1 | 1 | 50% exposed / 75% touched |
| Content blocking & privacy | 4 | 2 | 1 | 1 | 50% exposed / 75% touched |
| Display & compositing | 5 | 1 | 0 | 4 | 20% exposed / 20% touched |
| Input, text & selection | 5 | 0 | 0 | 5 | 0% exposed / 0% touched |
| Storage & state | 3 | 0 | 1 | 2 | 0% exposed / 33% touched |
| Printing & PDF | 2 | 0 | 0 | 2 | 0% exposed / 0% touched |
| Notifications, push & misc | 9 | 0 | 1 | 8 | 0% exposed / 11% touched |
| **total** | **58** | **12** | **11** | **35** | **21% exposed / 40% touched** |

### Within-interface depth (implemented delegates)

| delegate | methods implemented | notable gaps |
|---|---|---|
| `GeckoSession.NavigationDelegate` | 5/7 | `onCanGoBack`/`onCanGoForward` unconsumed — hosts cannot observe nav-capability transitions evented |
| `GeckoSession.ProgressDelegate` | 4/5 | `onSessionStateChange` unconsumed |
| `GeckoSession.ContentDelegate` | 4/18 | **`onFullScreen` present but unwired — the v0.4 fullscreen item is confirmed feasible at the native layer**; also missing `onFirstContentfulPaint` (perf telemetry), `onSlowScript`, `onWebAppManifest` (PWA), dynamic-toolbar show/hide (media chrome cooperation), `onCloseRequest`, `onPreviewImage`, `onPointerIconChange`, `onMetaViewportFitChange`, `onFocusRequest`, `onExternalResponse`, `onPaintStatusReset`, `onFirstComposite` |
| `GeckoSession.PermissionDelegate` | 1/3 | **`onMediaPermissionRequest` (camera/microphone) unwired** — WebRTC-adjacent media hosts cannot grant capture; `onAndroidPermissionsRequest` unwired |
| `GeckoSession.PromptDelegate` | 6/~16 types | choice, color, date-time, file, folder-upload, share, repost-confirm, redirect, WebAuthn-related-origin prompts all unwired |
| `MediaSession.Delegate` | 6/10 | `onFeatures`, `onPositionState`, `onFullscreen`, `onAudioSessionTypeChanged` — precisely the v0.3.0 sprint surface |
| `GeckoSession.HistoryDelegate` | 0/4 | no history-list or visit observation |
| `GeckoSession.TextInputDelegate` | 0/6 | no IME composition events |
| `GeckoSession.SelectionActionDelegate` | 0/4 | no selection control |

### Roadmap-relevant discoveries from the audit

1. **`PictureInPictureController` exists in GeckoView 162** — the v0.4 PiP item is not speculative; native backing is confirmed present and unwired.
2. **`onFullScreen` in `ContentDelegate`** — v0.4 fullscreen-video work has its native hook already; no GeckoView upgrade needed.
3. **Media-permission gap** — camera/microphone capture permission flow is entirely unwired. Out of v0.3 scope (playback, not capture) but a hard prerequisite if any host ever does WebRTC-style media — candidate for the v1.x evaluation list.
4. **`GeckoWebExecutor`** — off-session network fetch capability exists upstream; potential foundation for host-controlled prefetch/signed-content validation (U3 kiosk) — v1.x evaluation.
5. **`SessionState` save/restore unwired** — the library's pooling preserves live sessions but cannot serialize/restore across process death. Kiosk and AAOS hosts facing process restarts would benefit; v1.x evaluation.
6. **`StorageController`** — no cache/quota management; kiosk hosts looping media for weeks may need cache eviction control; v1.x evaluation.
7. **`AIFeaturesController`, `TranslationsController`, `IPProtectionController`, `PdfViewerController`, `PageExtractionController`** — all present in 162, all unwired, all out of program scope. Documented as deliberate exclusions, not oversights.
8. **Autofill/Autocomplete (32 nested classes)** — entirely unwired; login-heavy media hosts (subscription services) currently implement credential UX wholly in RN or the page. Not in the media program, but worth a standalone evaluation — it is the largest single unwired subdomain.

### How the program moves the numbers

| release | coverage delta |
|---|---|
| v0.3.0 | Media domain 25%→100% exposed (all four elements); `MediaSession.Delegate` depth 6/10→10/10 |
| v0.4.0 | ContentDelegate +`onFullScreen` +dynamic-toolbar (4/18→~7/18); PiP controller wired; input-depth items |
| v0.5.0 | no coverage delta — toolchain release by design |
| v1.0.0 | browse/deep-link additions; permission-delegate decision point for media capture |
| post-1.0 evaluation list | SessionState restore, WebExecutor prefetch, StorageController, media capture permissions, autofill — each gated on demonstrated host demand, not speculative surface growth |
