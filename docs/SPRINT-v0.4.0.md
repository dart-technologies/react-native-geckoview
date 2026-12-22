# Sprint v0.4.0 — "Input Depth"

**Sprint thesis** (PRD v0.4.0): remote-control input works without focus or
touch — D-pad/rotary/voice transport reaches playback regardless of where
page focus sits — and the media surface deepens on what v0.3.0 deliberately
deferred: host-supplied artwork, fullscreen, live-stream semantics. AAOS is
the primary verification surface, not an afterthought.

**Carry-over context from v0.3.0 (read first):**
- Devin Review rounds 1–2 are the shipped posture: no page-published artwork
  decode ever (system-principal confused deputy); artwork is host-supplied
  input only. Interception is view-scoped, invalidates on assignment, and
  widens platform availability. Playback rates are sanitized floats end to
  end.
- **Operational lesson**: the review queue latency on the trial tier is
  15–75 minutes push-to-results. Push fix-round commits as early as local
  verification allows — never serialize the scan behind e2e sweeps; run
  them in parallel.
- Interception (`interceptedMediaCommands`) is unit-verified but has no e2e
  surface — deliberate v0.3.0 scope line, closed here in B3.
- AAOS media-suite failure was harness-level (startup navigation timing on
  the automotive image), before any media logic — D1 is the investigation.

**Prerequisites (before day 1):**
- [ ] Housekeeping pass — disk was at ~4.7 GiB at v0.3.0 merge; lanes stop below 6
- [ ] Confirm `phone36` and `AAOS_35_1408p_GoogleAPIs` both boot (both did at v0.3.0 end — the `Disco_*` AVDs are empty shells; machine docs wrong again, corrected in AGENTS.md candidate notes)

## Workstream A — host-supplied artwork (completes the amended D2 artwork story)

| # | task | depends | notes |
|---|---|---|---|
| A1 | **Artwork override API design** — prop vs imperative method vs per-event callback; host trust model documented (input is host-controlled, never page-fetched). Decide binding shape: artwork is per-track, so it must key against metadata identity, not the view. | — | Design doc in PR first — this shapes the v1.0 freeze surface. |
| A2 | **Platform integration** — host-supplied artwork bytes (or host-local URI resolved host-side) into Media3 metadata; correct invalidation on track change; no artwork ever fetched from page-published URLs. | A1 | Unit tests pin: page-published artwork URLs are never loaded, even when a host override exists. |
| A3 | **JS surface + docs** — TypeScript surface, ADVANCED.md §4 update replacing the "no artwork exists" paragraph with the override contract. | A2 | |

## Workstream B — remote-control input depth (the thesis)

| # | task | depends | notes |
|---|---|---|---|
| B1 | **Focus-independent D-pad transport** — opt-in global key-event interception at the view level so transport keys reach the media bridge even when page focus is ambiguous (TV/AAOS normal state). Design constraint: interception must not swallow keys the page legitimately consumes — ordering contract documented. | — | The focus-independent shape is what makes the v0.3.0 bridge real on TVs. Compose with spatial-navigation-geckoview, don't duplicate it (D1 decision). |
| B2 | **Rotary verification** — AAOS rotary input arrives as D-pad/rotate events; verify against the example app on the AAOS image, document the mapping guidance in ADVANCED.md. | D1 | Positive signal already recorded: RotaryController engagement visible in v0.3.0 probe. |
| B3 | **Interception e2e surface** — example app gains interception toggles; detox coverage for intercept-emit-suppress-resume through real keyevents. Closes the v0.3.0 verification gap. | B1 | |
| B4 | **spatial-navigation alignment** — version alignment check + `boundaryScrollBehavior` host-side config surface, so hosts stop injecting page scripts. | — | Coordination with the sibling repo; may land as version pin + docs only. |

## Workstream C — playback semantics depth

| # | task | depends | notes |
|---|---|---|---|
| C1 | **Fullscreen delegate** — `ContentDelegate.onFullScreen` exists unwired (coverage audit): host chrome cooperation contract, D-pad escape semantics, exit-on-gate-close. | — | The delegate hook is confirmed in GeckoView 162 — no upstream dependency. |
| C2 | **PiP feasibility probe** — `PictureInPictureController` exists in 162 unwired. Timeboxed probe: what does embedded-context PiP actually do on phone vs AAOS; document hard limits honestly even if the answer is "nothing". | — | Probe first, implement only if the probe is positive. |
| C3 | **Live-stream semantics** — `STATE_BUFFERING` propagation, live-position edge cases (no duration, negative-position live windows), no-seek streams hiding scrubber. | — | Hermetic live-stream fixture in the e2e origin (looping endpoint). |
| C4 | **Playback-rate control design** — host-mediated design doc only: no native setter exists, page-side control violates the no-eval posture. Evaluate `PositionState` rate reporting as the control loop's feedback. Lands nothing but the design. | — | Design doc is the deliverable; implementation is v0.5+ or never. |
| C5 | **`onAudioSessionTypeChanged` surfacing decision** — the state is already consumed internally (v0.3.0); decide whether audio-content typing reaches hosts for focus-policy refinement. | — | Small; decision + either implementation or documented deferral. |
| C6 | **`skipAd` decision** — legal/consent review outcome documented; no implementation without it. | — | Decision record only. |

## Workstream D — AAOS + verification infrastructure

| # | task | depends | notes |
|---|---|---|---|
| D1 | **AAOS navigation-timing investigation** — why hermetic/external navigation stalls at `launchReady` on the automotive image when the same harness passes on `phone36`. Timeboxed; findings documented either way. | — | The carry-over blocker. Everything AAOS-serializes behind this. |
| D2 | **AAOS media-key verification** — the v0.3.0 acceptance criterion deferred by D1: keyevent transport on the automotive surface, media notification presence. | D1 | |
| D3 | **e2e additions** — interception suite (B3), fullscreen surface (C1), live-stream fixture (C3) join the sweep. | B3, C1, C3 | Sweep grows 11 → 13+ suites; cold-boot discipline unchanged. |
| D4 | **Full sweep regression** — all suites green at sprint exit on phone; AAOS subset green modulo documented image constraints. | all | |

## Ordering rationale

D1 starts day 1 — it is the critical path for everything AAOS and pure investigation (no dependencies). A1's design doc shapes the v1.0 freeze surface and should not be rushed; A2/A3 follow within the sprint only if the design converges early. B1 is the thesis and independent — start immediately after D1 is launched. C2 is a probe: timebox hard, never let it crowd B. C4/C6 are documents — they fill review-wait windows, exactly like this sprint plan did.

## Exit criteria (PRD v0.4.0 line, sharpened)

1. D-pad transport drives playback on the AAOS image with no element focused — e2e-verified
2. Host-supplied artwork appears in the platform surface; page-published artwork URLs are never loaded (pinned by test)
3. Interception covered end-to-end through real keyevents
4. AAOS navigation timing root-caused or bounded with a documented workaround; media keys verified on AAOS modulo that bound
5. Fullscreen enter/exit correct with host chrome cooperation — e2e-verified
6. PiP and rate-control verdicts documented (implementation optional, honesty mandatory)
7. Full sweep green; zero open review findings on every sprint PR — scan-queue latency budgeted into every push plan

## Machine constraints (dartbot-worker)

- One emulator at a time, software rendering — AAOS and phone lanes serialize; never run concurrent gradle builds (they kill each other's tmux sessions silently)
- Wi-Fi only — everything long in tmux with output to files
- Disk pressure is chronic: gradle-clean the repo's own build output before heavy lanes (5+ GB regenerable); housekeeping skill, never memory-cleanup
