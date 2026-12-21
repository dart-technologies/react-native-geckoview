# Sprint v0.3.0 — "Platform Media Session"

**Sprint thesis** (PRD §4): make playback platform-visible and remote-controllable end to end for the core transport set — phone form factors and AAOS, TV as verification target. Additive only; zero breaking changes.

**Prerequisites (before day 1):**
- [ ] Merge `release/aaos-sdk58` → `main` (PR open — see below) so sprint branches target a truthful main
- [ ] **Apply branch protection to `main`** mirroring `release/aaos-sdk58` (strict required checks: JS + Kotlin). Currently unprotected — asymmetry is a liability once main is the integration line. *Repo-settings change — owner's action.*
- [ ] Verify or rebuild the AAOS emulator image: `AAOS_35*.ini` files linger in `~/.android/avd/` but the AAOS AVD was retired 2026-10-23 per machine records — confirm what boots before scheduling AAOS verification tasks
- [ ] Merge the PRD + this sprint plan (currently untracked working-tree drafts)

## Workstream A — native bridge core (Kotlin)

| # | task | depends | notes |
|---|---|---|---|
| A1 | **MediaSessionTracker** — extend `MediaDelegate` consumption to the full delegate surface: `onFeatures`, `onPositionState`, `onMetadata` (with artwork `Image`), `onFullscreen`, `onAudioSessionTypeChanged`. Registry of live `MediaSession` objects per GeckoSession. | — | Foundation everything else reads from. Existing audio-focus logic untouched — additive consumption only. |
| A2 | **Platform bridge** — Media3 `MediaSession` per GeckoSession-with-media, lifecycle following the session not the view. Playback-state machine mapping (`STATE_PLAYING/PAUSED/STOPPED/NONE`). **Includes adding the Media3 dependency to `android/build.gradle`** — the versions.json pin exists but nothing consumes it yet. | A1 | In-process session, not a service. Media3 1.11.1 per pin. |
| A3 | **Capability mapping** — `onFeatures` bitmask → platform session actions, dynamically updated. | A2 | 1:1 table per PRD F1. Launcher never offers what the page can't honor. |
| A4 | **Artwork pipeline** — GeckoView `Image` → `Bitmap` conversion off-UI-thread, bounded LRU, correct recycling. | A2 | Explicit `artworkAvailable` false-state per D2 — no guessing. |
| A5 | **Active-session selection** — default most-recently-audible + host-facing selector. | A2 | U5 multi-session semantics. |
| A6 | **Inbound transport dispatch** — platform callback → feature-gated native control call (`play/pause/stop/seekTo/seekForward/seekBackward/nextTrack/previousTrack`). Commands the bitmask excludes are never dispatched into the page. | A3 | UI-thread discipline per the v0.2.x threading contract. |
| A7 | **Gate interaction** — `PLAYBACK_RESTRICTED` rejection while closed, `STATE_STOPPED` propagation within 1s, no auto-resume on reopen. | A6 | Composes with existing `setPlaybackAllowed` semantics. |

## Workstream B — JS/TS API

| # | task | depends | notes |
|---|---|---|---|
| B1 | **Payload extension** — new `positionstate` action; `position`/`duration`/`playbackRate`/`artworkAvailable` fields in `MediaSessionActionPayload`. | A1 | Additive union member — existing consumers unaffected. |
| B2 | **Imperative methods** — `mediaPlay/mediaPause/mediaStop/mediaSeekTo/mediaSeekBy/mediaNextTrack/mediaPreviousTrack` through codegen + the module; error taxonomy: `VIEW_NOT_FOUND`, `PLAYBACK_RESTRICTED`, capability rejection. | A6 | Symmetric with inbound commands so kiosk/remote-management hosts (U3) drive identical paths. |
| B3 | **`onMediaTransportCommand` host callback** — consume-before-default semantics. | A6 | The host override point (PRD F2). |
| B4 | Type exports + ADVANCED.md media-integration section. | B1–B3 | |

## Workstream C — verification

| # | task | depends | notes |
|---|---|---|---|
| C1 | **Robolectric tests** — threading discipline, state machine, gate interaction, feature gating. Both variants. | continuous | Follow existing test style. |
| C2 | **Example media surface** — local HTML5 audio/video assets served by the hermetic e2e origin (`testServerChild.js` infrastructure); transport buttons driving the imperative API. | B2 | Asset licensing: generate tiny synthetic media locally, no external assets. |
| C3 | **Detox media suite** — `adb shell input keyevent KEYCODE_MEDIA_PLAY_PAUSE` et al. driving page playback; `positionstate` assertions; feature-gating assertions; gate interaction. | C2 | Joins the 10-suite sweep → 11. |
| C4 | **AAOS verification** — playback visible in platform media surface with correct metadata/artwork on the AAOS image. | C3 | Blocked on the AAOS-AVD prerequisite. Time-share the single-emulator lane with detox runs. |
| C5 | **Full sweep regression** — existing 10/10 suites green at sprint exit. | all | Cold-boot procedure per AGENTS.md. |

## Workstream D — parallel spike (investigation only, lands nothing)

| # | task | depends | notes |
|---|---|---|---|
| D1 | **RN 0.89.1 spike** — throwaway branch: the one-line `MainActivity.kt` fix (`fabricEnabled` arg removed), Kotlin pin alignment (repo 2.4.x vs RN-bundled 2.3.21), codegen regen verification, build + detox sweep. | — | Timeboxed. Deliverable: verified v0.5.0 cost estimate. Library is Kotlin-only (no `cpp/`) so the CMake `-Werror` change does not apply; codegen is build-time-generated, not committed, so no artifact hazard. |

## Ordering rationale

A1 is the data source for everything — it goes first, alone. A2–A4 parallelize after it. B1 can start once A1's event shapes stabilize; B2/B3 need A6's dispatch design. C runs continuously but C3/C4 are late-stage. D1 is independent — start day 1 so the v0.5.0 estimate is ready before sprint end.

## Exit criteria (PRD §4.3)

1. AAOS emulator: example playback appears in platform media surface with correct metadata/artwork
2. `keyevent` transport toggles/seeks web playback — e2e-verified
3. Voice-style platform commands produce identical effects to physical keys
4. Gate closure stops the platform session within 1s; transport rejects; reopening never auto-resumes
5. 11/11 detox suites green; zero open review findings on sprint PRs
6. ADVANCED.md media section shipped

## Machine constraints (dartbot-worker)

- One emulator at a time, software rendering, cold boot before full sweeps — AAOS verification and detox sweeps serialize through the same lane
- Wi-Fi only — long operations in `tmux`
- Disk at ~7 GiB free — run the `housekeeping` skill before the first heavy build lane
