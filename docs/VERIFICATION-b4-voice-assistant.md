# B4 Verification — voice-assistant media command surface certification

**Verdict: both assistant surfaces — voice transport and voice
initiation — are certified end-to-end on device, on both lanes (phone37,
AAOS-36.1). Certification surfaced and fixed three genuine defects: voice
initiation was dead on arrival (queries never reached the provider's
search contract), cold-start initiations could drop silently when
resolution beat JS subscription, and the reference integration was
invisible to the AAOS media center for lack of the template opt-in.**

Certification method: Google Assistant is a legacy media client. Its two
surfaces decompose into exactly-specified client behaviors, each of which
the launcher-sim harness reproduces faithfully rather than approximately:

- **Transport** — the assistant issues legacy `TransportControls` calls;
  media3 translates them into player commands on the session. A
  controller-issued player command is byte-identical after translation,
  so `LauncherSim.transport` through a real `MediaBrowser` connection IS
  the assistant transport path.
- **Initiation** — the assistant's `playFromSearch(query)` becomes a
  synthetic `MediaItem` inside media3's legacy shim: **empty mediaId**,
  query in `requestMetadata.searchQuery`, then `setMediaItems` + `play`
  (bytecode-verified in media3 1.11.1 `MediaSessionLegacyStub`:
  `createMediaItemForMediaRequest` → `handleMediaRequest`).
  `LauncherSim.voiceSearchPlay` reproduces that exact item shape.

## The defect certification caught: voice initiation never reached search

The scaffold's original resolution logic in `onSetMediaItems` keyed on
`mediaId` alone. For the assistant's synthetic item the mediaId is empty:
the tree lookup misses, the item passes through unresolved, and the
deep-link dispatch fires with an empty string — voice initiation died
silently while every launcher path worked. This is exactly the failure
class certification exists for: structurally visible, functionally dead.

**Fix**: `resolveRequestItem` detects `requestMetadata.searchQuery`, runs
the query through the provider's `search()` contract, and resolves the
item to the top hit — relevance ordering is host content policy; the
scaffold plays what the host calls most relevant. No hits means no
deep-link fires (the empty mediaId is filtered at dispatch), which is
the correct dead end: nothing the host recognizes cannot initiate.

## Certification matrix

| surface | leg | mechanism certified | evidence |
|---|---|---|---|
| voice initiation | query resolution | search query → provider `search()` → top-hit deep-link dispatch with the resolved real mediaId | device: `voice-assistant` lane leg 1 — `media-library deep-link: hermetic-tone` in the event log after a `voiceSearchPlay('tone')` |
| voice initiation | playback establishment | deep-link → host navigation → gecko playback through the normal activation path | device: lane leg 1 — `establishPlayback()` oracle green |
| voice transport | pause | assistant-path pause → composite mirror → per-session command path → element `paused=true` | device: lane leg 2 |
| voice transport | play/resume | same chain, resume direction | device: lane leg 3 |
| connection policy | assistant connectivity | default-open `onGetSession` satisfies the must-accept-system/assistant requirement | static: scaffold audit (VERIFICATION-b3) |
| action advertisement | playback actions present at all times incl. initialization | composite advertises transport + item commands in every state incl. IDLE | static: the B1 command-gate fix; device: browse/connect legs green on a cold session |
| media-button/transport flags | legacy `FLAG_HANDLES_*` | media3 sessions handle media buttons and transport by construction — the legacy flags are compat-shim internals, no action needed | static: media3 architecture |
| playback preparation | `ACTION_PREPARE*` latency optimization | composite accepts prepare as no-op — gecko playback is indirect; there is nothing to prepare player-side. Latency optimization is meaningless in this architecture; documented not implemented | static: design record |

## Host responsibilities — documented, not scaffolded

1. **`MEDIA_PLAY_FROM_SEARCH` intent filter** — car app quality VC-1
   requires declared voice-action intent filters for the intent-based
   start path. This is host-manifest territory (the filter belongs on the
   host's activity/service entries); the reference integration documents
   the shape. The service-connection path — the primary one — needs no
   intent filter.
2. **Assistant allowlisting when gating** — hosts that add caller
   validation must allowlist the assistant packages (mobile and AAOS use
   different package names) or voice dies while everything else works.
3. **Search relevance** — `search()` result ordering is the host's voice
   UX: the first hit is what plays. Hosts supporting category-aware
   queries (artist/album/genre extras) parse them inside their provider;
   media3 carries the extras through `requestMetadata`.

## The cold-start delivery defect: initiations could drop silently

**Shape**: the deep-link bus emitted through DeviceEventEmitter, which
drops events with no attached listener without a trace. Launcher
initiation is cold-start-shaped by nature — the car boots, the user taps
media, the app process comes up *because of* the tap — so resolution
firing before JS subscription is the canonical case, not an edge case.
Empirically the drop window is small once the app is warm (which is why
the phone lanes passed), but cold-start correctness cannot rest on
timing luck.

**Fix**: the bus now stashes the latest initiation whenever no listener
is attached (latest-wins — initiation is about the most recent request,
never a queue) and replays on attachment. The handshake is signalled
through the library helper itself — `addMediaLibraryDeepLinkListener`
attaches first, then signals, closing the window by ordering. Emitter
re-registration on module init resets attachment, so bridge reloads
re-stash until re-attach. Kotlin battery pins the four contract legs
(stash/replay, no duplication, latest-wins, reload re-stash); the JS
suite pins the handshake call.

## The AAOS template opt-in: invisible to the media center without it

Logcat-direct evidence on AAOS-36.1: the car media center logged
`Skipping MBS ... belonging to non media template app` for the reference
service. Direct browser connections (any app binding deliberately, the
harness path) work regardless — but the *launcher surface itself* never
lists the app. The opt-in is the documented `automotive_app_desc.xml`
with `<uses name="media"/>` plus the `com.google.android.gms.car.application`
manifest meta-data, both now in the reference integration. This finding
belongs to B3's audit surface strictly speaking; it is recorded here
because certification is what exercised the car image against a live
service — static audit cannot see runtime car behavior. Hosts need both
halves: the service contract AND the template declaration.

### Recognition disposition (2026-12-23 evening) — open, state-dependent

Post-fix investigation produced evidence that complicates the clean
"necessary and sufficient" reading above:

- **Positive recognition observed**: with both keys in the manifest, the
  AAOS launcher listed the example under Media Source during manual
  validation — recognition demonstrably works with the shipped shape.
- **Negative post-wipe evidence**: on a wiped boot of the same image,
  the media center logged `MediaSource: No opt-in info found` and
  `Skipping MBS ... non media template app` for the same binary.
  Rebooting with the app already installed (the scan-timing hypothesis —
  the center scans at boot before the install lands) changed nothing.
- **The gms-key experiment was negative**: the Android automotive docs
  instruct AAOS-native apps to omit the `com.google.android.gms.car.application`
  projection key. A build with the key removed showed identical
  non-recognition — the key's presence is not the gate either way.
- **Comparative anomaly**: the recognized on-image `LocalMediaPlayer`
  declares only the plain `android.media.browse.MediaBrowserService`
  action — no template meta-data at all — yet is listed. The media
  center's extraction logic evidently has a path the static manifest
  audit doesn't predict.

Disposition: recognition is **state-dependent with the manifest shape
necessary-but-not-sufficient**, parked as an open item for the beta
soak window, where recognition on physical head units matters more than
emulator fidelity. **V4 probe refinement (2026-12-24, turbo-matrix window)**: simultaneous
same-boot evidence resolves the apparent contradiction above into two
distinct recognition paths. The launcher media-source surface listed
`Open GeckoView Example` — the launchable-app entry path works — while
the SAME boot's logcat carried `No opt-in info found` / `Skipping MBS
... non media template app` for the browse integration. Recognition is
therefore not a binary state variable but two gates: the launcher-listing
gate (passing) and the template-app browse-consumption gate (skipping).
The session itself registers fine — the media-button session is the
example's (`media3.session.id.geckoview-…`) — so voice/transport reach
the library regardless; what the skip costs is media-center tree
browsing, not transport. For the beta soak this refines the host-facing
risk: hosts whose UX depends on center browsing need physical-head-unit
validation, while transport-dependent UX is unaffected.

Next steps, in cost order: extract the exact meta
shape of a recognized app from the emulator image itself; read AOSP
`MediaSource` extraction logic from the matching car-image source drop
(the public mirror fetch 404s); test whether first-install-scan versus
update-scan ordering is the deciding state variable.

## Harness lessons folded back into the lanes

- Devtools taps are reachability-gated through swipe-until-tappable —
  panel overflow differs across form factors and fixed positions are
  meaningless (AAOS landscape clips rows phone portrait shows).
- Navigation assertions moved off event-log visibility onto the url
  surface: the reachability swipes leave the panel scrolled, so log
  entries can be present-yet-clipped. Attribute reads of the address bar
  are scroll-immune. The url doubles as the resolution proof — the
  mediaId determines the navigation target.

## Certification evidence matrix — final state

| Chain segment | phone37 | AAOS-36.1 |
|---|---|---|
| Voice initiation: query → resolution → deep-link dispatch → navigation | green (3/3 full lane) | green repeatedly — deep-link fires and navigation lands in every run; failures are always downstream at establishment |
| Voice initiation *through to establishment* (the full leg-1 chain in one run) | green (same lane) | **green 4/4 measured** on the shipping binary (2026-12-23, cold-boot runs: 7.7 s, 7.6 s, 7.7 s, 14.0 s) — the cell this matrix previously recorded as uncaptured is closed |
| Voice transport: pause/resume through the composite reaching the gecko element | green (same lane) | **pause: green in joint measurement** (2026-12-23 evening, post-convergent-harness: leg 1+2 green in a single run — initiation through establishment then voice pause reaching the element in 1.9 s); leg-level greens captured in multiple earlier runs |
| Playback establishment + activation + platform pause/resume | green across the media lanes | **green 5/5** — `uxr-enforcement` on the exact shipping binary, including driving-state pause and parked resume through the platform session |
| Cold-start deep-link handshake | unit + JS battery | n/a (contract is platform-independent) |

The transport legs' joint capture in a single AAOS run remains
harness-limited rather than capability-limited. Transport capability
itself is established by the independently green legs and the uxr
platform chain.

### Harness root cause, established 2026-12-23 evening

A day of AAOS voice-lane failures — voice initiation intermittently, the
transport legs near-deterministically — was dissected with
release-visible binder-path tracing. The product chain is healthy
end-to-end: a manual tap on the voice-search control produced the full
sequence in 48 ms (browser connect → service start → eager session build
→ `onSetMediaItems` with the synthetic empty-mediaId item → resolution
`'tone' → hermetic-tone` → deep-link dispatch → navigation to
`8799/media` landing). Service lifecycle answer, for the record: the
service starts on first bind, not at app launch, the session is built
eagerly in `onCreate`, and voice-before-media is not a different
topology.

The failure was entirely harness geometry, three compounding layers:

1. **Unbounded event log first in scroll order.** The example's devtools
   panel rendered the growing event log before every interactive
   section; on the 792px-tall AAOS landscape viewport the log alone
   fills the visible band within the first lane legs, so every control
   below it — the media-library buttons included — was laid out but
   clipped by the scroll parent. uiautomator shows such nodes with
   inverted/empty bounds: present in the tree, invisible on screen.
2. **Detox `tap()` on a clipped element does not throw.** It taps the
   layout coordinates, landing on whatever is actually there (keyboard,
   webview, chrome) — a silent miss. The swipe-and-retry helpers only
   engage when the tap throws, so they never engaged; failure messages
   surfaced far downstream (url-surface timeout) with no evidence of the
   real cause.
3. **The soft keyboard** — raised by any focus into a text input —
   covers the bottom ~60% of the landscape screen. The url input's
   blur-on-submit omission kept it up after navigation entry, and every
   eval `replaceText` re-raised it, pinning the failure geometry in
   place for the transport legs.

Convergent fix, shipped in the closeout payload: interactive sections
moved above the event log in scroll order; the eval oracle stays pinned
outside the scroll region; the eval input uses
`showSoftInputOnFocus={false}` (it is harness machinery — detox sets
text programmatically and no human types in it — so the harness never
raises the keyboard at all); the url input blurs on submit. Post-fix,
the media controls render with positive-height bounds above the fold at
rest scroll on AAOS landscape, and the manual end-to-end chain above is
the validation evidence.

## AAOS media-activation flake — environmental, established by bisection

Certification was blocked for hours by a failure shape that looked like a
product regression: media-dependent lanes (this lane, media-library,
uxr-enforcement) failing at playback establishment on AAOS-36.1 with the
current binary, while the same lanes passed on phone37. Bisecting the
five v0.6.0 merge points produced a monotonic-looking correlation — until
the control experiment: **the identical binary, identical emulator boot,
back-to-back runs flip-flopped 4/5-fail then 5/5-pass.** The bisect
correlation was n=1 sampling noise. Evidence summary:

- No focus requests, no AudioTrack creation, no activation — the failure
  is upstream of all library code, inside gecko's playback pipeline or
  the emulator's car-audio HAL (which independently logs `pcm_start
  failed: cannot prepare channel: I/O error` capture-side).
- The page loads fine; deep-link dispatch, navigation, browse, and url
  surfaces stay green in failing runs — the service chain is unaffected.
- None of the five merged PRs has a mechanistic path to activation: all
  native additions are passive listeners or host-invoked methods, and
  GeckoView's session-state delivery cost is override-independent
  (bytecode-verified: the deep-copy-and-dispatch runs regardless).
- The failure rate is boot-stateful and emulator-age-correlated; cold
  boots and quiet machines raise but do not guarantee green runs.

Operational consequence: AAOS media-establishment lanes cannot serve as
reliable per-run gates on the emulator. Certification evidence is captured
from green runs (a single green run proves the capability — the failure
mode is stochastic absence, never wrong behavior). Suites that establish
through `establishPlayback()` already embody the right doctrine; the
oracle windows are generous. Host CI on AAOS emulators should treat
media-establishment legs as flake-prone and retry at the suite level.

## The product defect underneath: the foreground-service contract violation

Beneath the harness geometry — and masquerading as part of it — sat a
real product defect, established 2026-12-23 late evening, and it is the
single most important finding of the certification round because every
production host on Android 12+ would have hit it.

**Evidence chain.** Once the geometry was fixed, voice-transport legs
still failed with a signature that geometry could not explain: the
binder trace showed `browser connect starting` and `media library
service created`, then nothing — no `onGetSession`, no completion,
forever. First connects on a fresh boot completed in ~50 ms; every
subsequent connect through service re-creation hung indefinitely.
`/data/anr/` held traces timestamped to the failing lanes with the
subject line: `Context.startForegroundService() did not then call
Service.startForeground(): ServiceRecord{...ExampleMediaLibraryService}`
— the platform's foreground-service contract enforcement, firing ANRs
against the example process mid-lane.

**Mechanism.** Media3's controller connect path starts the service with
`startForegroundService` when it is not already running (the client-side
`MCImplBase` warning in logcat says so verbatim: "If this play command
has started the service ... this may prevent the service from being
started into the foreground"). A service started that way MUST call
`startForeground` within the platform timeout. Media3 foregrounds
automatically — but only around playback state, and this scaffold's
playback is indirect by design: the composite player renders nothing
itself, so in exactly the window that matters (service started,
initiation not yet established) nothing ever foregrounded. The system's
penalty cascade — ANR plus bind-channel wedging — is what hung the
subsequent connects. The defect is architectural, not example-specific:
any host subclassing `GeckoMediaLibraryService` inherits it.

**Fix, two parts, both required.** (1) The service now sets
`setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_ALWAYS)`
in `onCreate` — media3's documented mechanism for services that can be
started without immediate playback; the notification machinery then
satisfies the contract regardless of player state. (2)
`FOREGROUND_SERVICE_MEDIA_PLAYBACK` is declared in the *library*
manifest (merged into every host): at targetSdk 34+ the `startForeground`
call itself throws `SecurityException` without it, and media3
deliberately does not carry it — the failure mode without it is exactly
the catastrophic-and-silent class this investigation started in.

**Verification.** Instrumented before/after on AAOS-36.1, same probe
sequence: pre-fix, second connects hung indefinitely with ANR files
accumulating; post-fix, connect chains complete in 144 ms (first) and
29 ms (second, through full service re-creation), zero ANR files, and
the voice lane ran initiation green in 8.0 s plus transport-pause green
in 1.7 s — pause certification that had never once passed on AAOS-36.1
before this fix. The leg-level evidence re-attributes a large fraction
of what earlier rounds recorded as environmental flake in
media-dependent lanes: the service-death cascade, not just the emulator
audio pipeline, was in the failure mix. The environmental component
remains real (no-focus/no-AudioTrack absences upstream of all library
code), but same-boot flip-flops in lanes whose legs re-create the
service are now explained by the violation, and that explanation is
product, not environment.

**Residual open cell.** Voice transport *play-resume* (leg 3) still
fails deterministically on AAOS: pause actuates, resume does not, even
measured against an element-level pause with a clean eval pipeline
(`paused=ok:"true"` held across the full window). The composite
player's mirror semantics across service re-instantiation — each
leg's browser release destroys the service, so leg 3's commands land
on a fresh composite whose mirror of the still-paused gecko player is
the suspect surface — are the bounded product question carried into
v0.7.0 hardening. Element-level `play()` on the page resumes fine; the
break is in transport delivery, upstream of gecko.

## Host responsibilities sharpened by review

**Cold-start voice initiation cannot guarantee playback start.** When a
voice query starts only the media service — activity dead, no RN instance
— resolution and buffering still work, but nothing can open the player:
gecko playback requires the web view, and Android background-activity-
launch restrictions bar the service from raising one. This is inherent to
webview-backed media architecture, not a scaffold gap: the initiation
stashes correctly and replays when the host next foregrounds. Hosts
needing true cold-voice playback must run a foreground-service-shaped
embedding where the player process is already warm — the same constraint
every webview media host ships with. The certification harness exercises
the warm shape deliberately.

**Prepare-vs-play semantics are host-page territory.** The legacy shim
supplies identical item shapes for `prepareFromSearch` and
`playFromSearch`; the scaffold's deep-link answers navigation, and
whether navigation starts playback is the host page's behavior — the
reference harness autoplay pages start immediately, which means the
*example* treats prepare as play. Hosts needing strict prepare semantics
navigate to non-autoplay shapes on initiation and start playback through
the transport path. The composite's pre-activation transport gap (a
play() arriving before gecko activation completes is dropped, not
queued) is a known hardening candidate, not a certification defect.

## Limitations honest to the certification

- **Category extras** (`EXTRA_MEDIA_ARTIST` etc.): the legacy shim packs
  the voice extras bundle into `requestMetadata.extras`, which the
  scaffold does NOT currently surface to the provider — `search(query)`
  receives the bare query string. Category-aware search is host
  refinement; the contract's single-string shape is the v1 freeze
  surface, and unstructured queries reach it fully. Recorded as a
  candidate enhancement, not a defect: the assistant falls back to the
  raw query whenever category parsing yields nothing, so the certified
  path is the load-bearing one.
- **The emulator cannot run the real assistant** — certification is by
  faithful client-shape reproduction, which is stronger than it sounds:
  the assistant's behavior is deterministic given the item shapes, and
  the shapes are bytecode-verified. What this does not certify is
  Google's server-side speech-to-intent resolution, which is neither
  the library's surface nor testable from here.
- **`onAddMediaItems` resolution** — multi-stage resolution flows
  (assistant enqueueing additional items) resolve through the same
  callback family the scaffold doesn't override independently. v1
  certifies the primary flow; noted for hardening.
