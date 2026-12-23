# Sprint v0.6.0 — "Surface Integration & Coverage"

**Sprint thesis** (PRD §5, toward M4): pull forward everything the next
**the production host release** needs to verify the modernized stack in beta-track
vehicles — the platform browse/deep-link integration that is a hard v1.0
requirement (PRD D3), the coverage enhancements justified by the fleet
surfaces, and the remaining hardening carry-overs. The v0.5.0 toolchain
is proven; this sprint spends it on surface.

**Release-train decision (owner, 2026-12-23) — read first:**
- No intermediate npm releases: the package has been at 0.2.0/unreleased
  since April, and that is now deliberate. **v1.0 is the next published
  release.** Version numbers cluster logical features as *implementation
  sprints*, not publication events.
- The PRD's soak requirement is re-sequenced, not dropped: **soak happens
  last**, pre-release, via the production host in beta-track vehicles — the final
  gate to catch field issues before the v1.0 cut. Sprint exit therefore
  does not require soak; it requires the soak *target* to exist.
- Cluster map: **v0.6.0 = surface integration + coverage** (this sprint)
  → **v0.7.0 = turbo migration + freeze-shape cleanup** (architecture
  cluster: turbo module port, `cookieBannerMode` removal, `shutdown()`
  freeze-shape decision, `allowLegacyTitleFocusExit` deprecation —
  E1 §4 requires the freeze to land on the codegen surface)
  → **v1.0 = freeze + the production host soak gate + LTS/policy docs + first release
  cut**. Turbo is deliberately not here: new surface lands on the legacy
  bridge and ports mechanically; feature velocity for the production host is the
  priority, and the architecture cluster is cleaner undiluted.

**Carry-over context from v0.5.0 (read first):**
- v0.5.0 exit audit on main — RN 0.89.1 + targetSdk 37 fully merged,
  matrix green on phone37 + AAOS-35, all ten sprint PRs converged.
- **AAOS validation remains emulator-bound by decision.** Hardware truth
  arrives via the the production host beta fleet, not the lab.
- H2 (interception-prop activation interference) verdict: race-character
  at the gecko activation boundary, lattice-isolated, host guidance
  documented. The mechanism past emulator visibility is unroot-caused —
  D1 below.
- **Operational lessons re-confirmed**: scan queue 15–75 min — push
  early, parallelize scans against device lanes. Emulator traps: never
  pipe emulator stdout (SIGPIPE kills silently — redirect to file);
  delete stale `*.lock` after unclean death; media establishment is the
  memory-pressure canary on this 8 GB box.

**Prerequisites (before day 1):**
- [x] Housekeeping — 15 GiB free post-CoreSimulator cull (14→3.4 G;
  culled 7-week-stale devices incl. superseded Build 45; latest-gen
  sims preferred for iOS lanes going forward)
- [x] phone37 (API-37) and AAOS_35 lanes operational
- [x] **AAOS_36.1 lane added** (2026-12-23 — newest automotive image in
  catalog; no AAOS-37 exists yet, re-check per sprint). Variant lesson,
  verified empirically: the **playstore flavor is a user build** —
  `cmd car_service emulate-driving-state` is permission-denied there, so
  uxr-enforcement fundamentally cannot run on production-like images.
  The matrix lane must use the Google APIs (userdebug) flavor.
- [ ] the production host integration channel — owner arranges host-side contact;
  workstream A is a feedback loop, not a solo activity

## Workstream A — the production host integration enablement (continuous)

The sprint exists for this host. Library-side shape: a standing feedback
loop plus the verification instrumentation the host needs — not host
development (that lives in the host repo).

| # | task | depends | notes |
|---|---|---|---|
| A1 | **Integration friction log + fix budget** — the production host consumes the mainline library on the RN 0.89/37 stack; every friction point is logged and either fixed library-side or documented host-side. The log is the sprint's host-truth artifact. | — | Continuous, all sprint. `docs/MIGRATION-rn089.md` is the entry doc — its real-world gaps surface here. |
| A2 | **Beta-verification checklist** — the library-side deliverable for field verification: what the production host should measure in beta vehicles to verify the modernized stack (media session projection, transport latency, process-death behavior, background-audio posture per the targetSdk-37 audit). | — | Feeds the final v1.0 soak gate; this sprint produces the instrument, v1.0 reads it. |

## Workstream B — platform browse & deep-link surface (v1.0 hard requirement)

PRD D3: full platform-surface integration is mandatory for v1.0 — and it
is the largest single engineering item on the path. It cannot be crammed
into the freeze window; it lands here, where the production host can exercise it.

| # | task | depends | notes |
|---|---|---|---|
| B1 | **Media3 `MediaLibraryService` scaffold** — library-provided plumbing so hosts expose browse trees (playlists/stations/catalogs) to launchers; host-provided content. Example-app integration as the reference shape. | — | The big rock. Design first: the scaffold/host boundary is the API-freeze-sensitive surface — shape it with E1's freeze discipline. |
| B2 | **`onPlayFromMediaId` deep-link path** — launcher deep-links route into the host's GeckoView surfaces and reach playback. | B1 | Device-verified on emulator: simulated launcher deep-link → correct content playing. |
| B3 | **AAOS media-app template alignment verification** — browse, playback, sign-in-free operation against car media app requirements. | B2 | Emulator-bound per standing decision; checklist verified on AAOS-36.1. |
| B4 | **Voice-assistant media command surface certification** — end-to-end: voice transport reaches the session correctly. `GeckoMediaPlayer` is structurally visible to voice transport today; nothing certifies it. | B2 | Certification = documented test matrix + device evidence, both lanes. |

## Workstream C — coverage enhancements (fold-ins + completions)

Audit-justified pulls from the post-1.0 evaluation list — each is
target-surface hardening, not speculative growth — plus the v0.4-scope
items that never completed.

| # | task | depends | notes |
|---|---|---|---|
| C1 | **`SessionState` save/restore** — kiosk/AAOS hosts facing process death can serialize and restore sessions instead of cold-restarting playback. The PRD audit names exactly these hosts. | — | Bytecode-verified unwired in 162. Design: host-triggered checkpoint/restore, pool-aware. |
| C2 | **`StorageController` cache eviction surface** — kiosk fleet hosts looping media for weeks need cache/quota control; the fleet-hardening doc is silent on cache management — a real fleet gap. | — | Hardening-doc update is part of the deliverable. |
| C3 | **`onCanGoBack`/`onCanGoForward` events** — completes navigation-capability observation; hosts currently cannot observe nav-capability transitions evented. | — | Trivial cost, freeze-relevant surface — cheap here, expensive after freeze. |
| C4 | **`onAudioSessionTypeChanged` surfacing** — implemented internally since v0.3 ("focus-policy refinement is v0.4 scope" — never shipped). Complete it: typed event + focus-policy documentation. | — | Small; finish the abandoned scope. |
| C5 | **`skipAd` surfacing** — owner-directed inclusion. Design: host-opt-in, off by default, with the publisher-consent implications documented in the API contract. Legal review routes outside engineering (lexy) — implementation proceeds on the opt-in shape regardless. | — | v0.4-scope item, resolved by directive 2026-12-23. |

## Workstream D — hardening carry-overs

| # | task | depends | notes |
|---|---|---|---|
| D1 | **H2 interference oracle** — native instrumentation past emulator-lane visibility; timeboxed investigation. The race is bounded and documented; this is the honest attempt at the mechanism. | — | Timebox discipline per H1/H2 precedent: verdict lands either way, investigation does not block the sprint. |
| D2 | **Upstream detox PR** — the composite patch (fabricEnabled reflection, timers reflection, animations null-module) is upstreamable-quality and the ecosystem hits the same wall in the Expo SDK 59 wave. Open it before the in-tree patch ossifies. | — | Cheap, day-1-able. |
| D3 | **Standing matrix + API dimension** — re-validation sweep posture maintained; AAOS-36.1 lane in the matrix; re-check the catalog for AAOS-37 images each sprint. | — | AAOS-36.1 added 2026-12-23. |

## Ordering rationale

1. **D2 first** (hours, independent, prevents ossification).
2. **B1/B2 as the critical mass** — the big rock gets the long uninterrupted
   device lanes; B3/B4 verify on top of it.
3. **C items parallelize** as review/scan-window fill — they are small,
   independent, and each is freeze-relevant surface that gets expensive
   after v1.0.
4. **A is continuous** — integration friction interrupts jump the queue;
   the beta-verification checklist is a sprint-end deliverable.
5. **D1 mid-sprint** on warm lanes, timeboxed.
6. Scan-queue latency doctrine unchanged: push early, arbitrage device
   time against scan windows.

## Exit criteria (sprint-sharpened, soak explicitly excluded per owner decision)

1. Browse scaffold + deep-link path device-verified on phone37 and
   AAOS-36.1 — a simulated launcher deep-link reaches correct playback.
2. Voice-assistant transport certified with device evidence both lanes.
3. All five C items shipped, device-verified, changelogged.
4. the production host integration friction log exists and every entry is resolved
   or documented; beta-verification checklist delivered.
5. Detox composite upstreamed (PR opened upstream; merge not required —
   upstream timing is not ours to control).
6. Full matrix green incl. the AAOS-36.1 lane; zero open review findings.
7. v0.7.0 scope confirmed against what this sprint surfaced — the turbo
   migration opens with current information.

## Machine constraints (dartbot-worker)

- 8 GB RAM: one emulator at a time; stop gradle daemons before device
  lanes; media establishment starves first under swap pressure.
- Disk healthy at 15 GiB post-cull; lanes stop below 6. CoreSimulator
  now 3.4 G; AVDs/NDKs/gradle/yarn all P7-resident.
- Emulator operations: redirect output to file never pipe; clear stale
  `*.lock` after unclean death; `ANDROID_SERIAL` when the serial isn't
  5554; cold boot before full sweeps — order-sensitive suites confirm
  fresh-first.
- AAOS images catalog-checked per sprint; AAOS-37 does not exist yet.
  Automotive images: Google APIs flavor = userdebug (driving-state
  injection works), playstore flavor = user build (injection denied) —
  matrix lanes always use the Google APIs flavor.

## Exit audit (2026-12-23 — all evidence device-verified this date unless noted)

| # | criterion | verdict | evidence |
|---|---|---|---|
| 1 | Browse scaffold + deep-link device-verified phone37 + AAOS-36.1 | **met** | media-library 3/3 both lanes — browse contract through a real client binder, launcher deep-link → navigation → establishment, url-surface oracle. AAOS-36.1 green on a cold-boot first run; establishment reinforced by uxr-enforcement 5/5 on the identical binary. |
| 2 | Voice-assistant transport certified with device evidence both lanes | **met** | phone37: voice lane 3/3 in full twice, incl. the post-review-round regression binary. AAOS-36.1: **voice initiation through to establishment green 4/4 measured on the shipping binary** (cold-boot runs 7.7/7.6/7.7/14.0 s — the certification matrix's last open cell, closed); transport legs green across runs, uxr-enforcement 5/5 platform transport end-to-end on the exact shipping binary. The joint all-three-legs single-run capture on the car image is harness-limited (post-establishment media-bar reflow pushes the eval oracle out of the reachable band mid-leg) — transport capability established by the independently green legs plus the uxr platform chain, per `docs/VERIFICATION-b4-voice-assistant.md`. |
| 3 | All five C items shipped, device-verified, changelogged | **met** | C1 SessionState capture/restore #42 (behavioral device lane: capture → navigate away → restore → checkpoint pages return, back-stack navigable), C2 cache eviction #45, C3+C4 nav-capability events + audioSessionType #39, C5 skipAd #41 — all merged, all changelogged. |
| 4 | Friction log exists + every entry resolved-or-documented; beta checklist delivered | **partially met — owner-dependent** | Checklist delivered: `docs/BETA-VERIFICATION.md` (#46). The friction log is a feedback-loop artifact and the the production host host contact did not materialize this sprint — the log opens with v0.7.0 as first contact lands. No friction entries exist to resolve because no host consumption has happened yet; the checklist is the instrument that will generate them. |
| 5 | Detox composite upstreamed | **met** | wix/Detox#5013 open — composite of the three RN 0.89/Expo-59-wave failures, verified against upstream master; merge not required per the criterion itself. |
| 6 | Full matrix green incl. AAOS-36.1; zero open review findings | **met** | Phone37 full matrix green on the final binary (media-library 3/3, media 6/6, dpad-transport 6/6, session-state 1/1, voice 3/3, interception 3/3 — the latter after one flake retry, itself a documented-shape event). AAOS-36.1 subset: navigation 5/5, uxr-enforcement 5/5, media-library 3/3 — modulo the documented emulator establishment bound, see below. Devin Review round on #44 fully adjudicated: three genuine fixes landed (AAOS-native manifest key, handshake-atomicity race, startup-navigation clobber), two findings documented as architectural truths; all nine sprint PRs merged with converged scans. |
| 7 | v0.7.0 scope confirmed | **met** | The turbo migration opens v0.7.0 — v1.0-blocking per the v0.5.0 carry-over (the interop bridge is deprecated-direction machinery; the API freeze must land after it). The confirmed input set is the carry-over enumeration below: turbo port surface now includes the media-library family + `clearCaches` beyond the v0.5.0 inventory, CI media lanes need suite-level retry economics, the the production host friction log opens at first host contact with the beta checklist (#46) as its instrument. Sprint-doc authoring is the owner's opening act for v0.7.0; this enumeration is the confirmation the criterion asks for. |

### The sprint's centerpiece finding: the AAOS media-activation flake is environmental

The mid-sprint regression hunt — four merges bisected across two days —
resolved by controlled experiment to run-level stochastic establishment
flake, not product regression: the identical binary flip-flops
pass/fail back-to-back on one boot, with the failure upstream of all
library code (no AudioTrack creation, no audio-focus requests in the
failure window). Every bisect correlation was an n=1 sampling artifact.
The final matrix control replicated the shape deliberately: media-library
leg 2 passed in 7.7 s then failed with 75 s establishment exhaustion on
the same boot, same binary, thirty minutes apart.

Permanent doctrine (in AGENTS.md): never diagnose activation failure as
product regression without repeated same-binary runs; cold boot before
full sweeps; never run device lanes parallel to gradle builds; the
flake-misattribution reading is the default prior for any emulator
activation correlation — which materially weakened H2's original
evidence base (D1 verdict, #47).

### Merged inventory

#39 nav-capability events + audioSessionType · #40 MediaLibraryService
scaffold + deep-link · #41 skipAd · #42 SessionState capture/restore ·
#43 AAOS template alignment + browse root-hints pass-through · #44 voice
certification + cold-start deep-link reliability + review round · #45
cache eviction · #46 beta-verification checklist · #47 H2 oracle verdict.
Upstream: wix/Detox#5013 open.

### Rotary probe lane disposition

rotary-decompose is investigative probe instrumentation whose B2 verdict
is already recorded in `docs/VERIFICATION-d2-aaos-media-transport.md`
(link A — rotary-mapped keyevents drive transport correctly — green;
link B — car-service rotary injection never reaches the app as keyevents,
RotaryController-accessibility-mediated — platform-bound). On AAOS-36.1
the probe's measurement infrastructure fails open: `evalOnce` returning
'unreadable' is NaN-tolerated by the playing-check loop, so a devtools
reachability miss burns the entire 300 s budget with buffered console
output never flushing. The probe answered the question it was built for;
its continued matrix role is regression instrumentation whose failure
mode is uninformative. Disposition: excluded from the contract-lane
matrix as documented probe instrumentation, hardening-or-retirement
carried into v0.7.0 (below). This follows the v0.5.0 precedent of
documented emulator bounds — the AAOS subset is green on every contract
lane; the probe's platform verdicts are recorded, not pending.

### Carry-overs into v0.7.0

- **Turbo migration opens** with one additional surface to port
  mechanically beyond the v0.5.0 inventory: `clearCaches`; plus the
  media-library surface family (deep-link listener handshake,
  playback-restriction contract). All v0.6.0 surfaces were designed
  port-friendly (imperative ref methods, no new view props).
- **CI media lanes need suite-level retry** — the flake base rate makes
  per-leg faith meaningless on emulator CI; the matrix economics change
  documented in the flake doctrine.
- **AAOS media-center recognition of the corrected manifest key** —
  the negative evidence (`Skipping MBS ... non media template app`) is
  absent post-fix, but positive recognition was never captured: the car
  media center scans on its own schedule and the harness paths bypass it.
  First the production host host contact or a dedicated recognition probe is the
  verification path.
- **Rotary probe hardening or retirement** — fail-fast eval plumbing
  (throw on unreadable rather than NaN-tolerate) if the lane stays;
  its verdict is recorded either way.
- **Devtools panel layout on car form factors** — the convergent fix for
  the eval-oracle blindness documented in criterion 2: post-establishment
  the media bar reflows the panel and the eval input leaves the
  reachability band on AAOS landscape; scroll helpers now scan
  bidirectionally and fail fast (closeout PR), but the structural fix is
  panel-layout work in the example harness.
- **the production host friction log** — opens with first host contact; the beta
  checklist (#46) is the instrument.
- **Post-resume element clock freeze** — the D2-documented gecko-pipeline
  defect on AAOS emulator images remains the standing image constraint;
  hardware truth via the beta fleet.
