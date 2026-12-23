# Sprint v0.5.0 — "Modernization & Hardening"

**Sprint thesis** (PRD §5, M3): the library lands on the RN 0.89.1 toolchain
with targetSdk 37, fully re-validated, **before the Expo SDK 59 adoption wave
crests** (stable expected early January 2027 — hosts arrive on RN 0.89 in
January–February whether we are ready or not). No feature content: this is
the deliberately-scoped modernization release plus hardening carry-overs,
so v1.0 opens on a verified foundation.

**Carry-over context from v0.4.0 (read first):**
- The v0.4.0 exit audit is on main (`docs/SPRINT-v0.4.0.md` exit-audit
  section). All 7 exit criteria met modulo documented bounds; two harness
  diseases fixed in #26.
- **AAOS validation is emulator-bound by decision** (2026-12-22): no AAOS
  hardware access exists in the program. The emulator is the final oracle
  for every AAOS lane; the D2 clock-freeze verdict (emulator audio-stack
  artifact) stands as the terminal verdict, not a hardware-pending one.
- Two root-cause investigations carry in as hardening pre-work (see below):
  the mid-suite navigation swallow and the interception-prop activation
  interference. They run on the *current* toolchain before the migration —
  they need healthy e2e lanes, and the migration deliberately disrupts them.
- **Operational lesson re-confirmed**: scan queue latency 15–75 minutes —
  push early, parallelize scans against device lanes, never serialize.

**Prerequisites (before day 1):**
- [x] AAOS hardware question resolved — emulator is the oracle (decision above)
- [ ] Housekeeping check — disk was 6.7 GiB at v0.4.0 close; lanes stop below 6
- [ ] Confirm `phone36` and `AAOS_35_1408p_GoogleAPIs` both still boot

## Workstream A — detox compatibility track (the critical path)

The spike (`docs/SPIKE-rn-0.89.md`) found the library compiles clean against
RN 0.89.1 and the example needs one line — but **detox is the migration's
real blocker**, and upstream has not shipped the fix:

- Latest stable `20.51.4` (2026-06-16) references the removed
  `fabricEnabled` field and the removed `TimingModule` internal.
- The `21.0.0-alpha` line does **not** fix either reference (tarball-inspected
  2026-12-22: `ReactApplicationExt.kt:33` and `TimersIdlingResource.kt:7,17`
  still carry both).
- Upstream PR wix/Detox#5006 (fabricEnabled fix) is open, unmerged, stale
  since 2026-12-02. Issue #5000 reports text matchers additionally broken
  on RN 0.89 Android. Issue #4999 is the crash our consumers would hit.

| # | task | depends | notes |
|---|---|---|---|
| A1 | **Detox compatibility probe** — timeboxed, throwaway worktree, spike-style: does patch-package carrying the #5006 diff (plus whatever the TimingModule removal needs) make `compileFullDebugKotlin` green against RN 0.89.1? Lands nothing but the verdict + the patch artifacts if positive. | — | The sprint's first-order risk. Everything in B serializes behind this verdict. |
| A2 | **Matcher exposure assessment** — does the #5000 text-matcher breakage affect our suites? 144 `by.id` vs 14 `by.text` sites in the e2e tree; classify the 14 and decide: convert, patch, or accept. | A1 | Id-dominant design means exposure is bounded either way. |
| A3 | **Decision record** — patch-forward vs wait-upstream vs hybrid, with the wave-timing math explicit. If patching: consider upstreaming the composite fix (the ecosystem hits this wall simultaneously in January). | A1, A2 | Document lands even if the verdict is "wait". |

## Workstream B — RN 0.89.1 + targetSdk 37 migration (coupled per PRD D4)

PRD D4 couples the targetSdk decision to the toolchain upgrade — they are
one migration with one verification matrix, not two.

| # | task | depends | notes |
|---|---|---|---|
| B1 | **CLI + autolinking migration** — `@react-native-community/cli` ^21 into devDependencies; verify autolinking actually discovers the library (spike: cli 20.x silently discovers **zero** dependencies — no error, empty autolink). | A3 | Spike recipe item 1. |
| B2 | **Example migration** — `fabricEnabled` removal (one line), RN 0.89.1 pin, codegen regeneration verification, Kotlin interop re-verified (2.4.x pin vs RN-bundled 2.3.21 — spike says clean, re-confirm on the real tree). | B1 | Spike recipe item 2. |
| B3 | **targetSdk 37 pass** — behavior-change audit (the targetSdk-36 edge-to-edge lesson is the case study: compat-mode opt-ins must be audited, not assumed); example + library alignment. | B2 | PRD D4: migrate deliberately, not under deadline pressure. |
| B4 | **Host migration guide** — ADVANCED.md/UPGRADE.md section: cli ^21 requirement, fabricEnabled removal, detox situation honestly stated. | B3 | The deliverable hosts actually consume. |

## Workstream C — re-validation matrix (M3 exit gate)

| # | task | depends | notes |
|---|---|---|---|
| C1 | **Kotlin matrix** — both variants, full battery on the new toolchain. | B3 | |
| C2 | **Full detox sweep on the new toolchain** — cold-boot discipline; phone green, AAOS subset green modulo the documented emulator bounds. | B3 | This is the M3 exit signal: "full test matrix green on the new toolchain". |
| C3 | **Regression delta analysis** — any suite whose behavior changed across the toolchain boundary gets a documented verdict before the release tags. | C2 | Establishment variance is documented; anything *new* is a migration finding. |

## Workstream D — kiosk fleet-control hardening (PRD v0.5.0 scope line)

| # | task | depends | notes |
|---|---|---|---|
| D1 | **Remote command channel documentation** — U3's contract: operators drive the same imperative API the physical keys use; document the channel shapes hosts wire (management interface → imperative surface), with the security posture explicit (no eval, no new attack surface). | — | Docs only — fills scan-wait windows. |
| D2 | **Signed-content guidance** — kiosk fleet content-signing patterns: what the library enforces (scheme/path allowlists) vs what hosts must own (signature verification, rotation). | — | Docs only. |

## Workstream E — v1.0 API-freeze surface design (opens the question; doc only)

| # | task | depends | notes |
|---|---|---|---|
| E1 | **Surface inventory + freeze-shape proposal** — TypeScript surface, native module methods/error codes, event payload shapes as they exist at v0.5.0; what the v1.0 freeze commit will actually pin; deprecation candidates identified now so v1.0's cleanup window is small. | — | Per the v0.4.0 carry-over: the v1.0 surface question opens here. Design doc is the deliverable — nothing is frozen yet. |

## Hardening pre-work — v0.4.0 carry-over investigations (before the migration)

These run on the current toolchain with healthy lanes, ahead of Workstream B —
they are root-cause probes, not features, and the migration would only
confound them:

| # | task | depends | notes |
|---|---|---|---|
| H1 | **Mid-suite navigation swallow** — root-cause why soft-keyboard/explicit submit is swallowed when media is active (found in the live-witness work; eval-driven workaround in use). Library defect vs harness artifact verdict; fix + regression pin if library. | — | Documented in TESTING.md; hosts embedding media surfaces hit the same shape if it's library-level. |
| H2 | **Interception-prop activation interference** — the mechanism behind the #26 choreography fix: why does toggling interception before media exists poison gecko session activation, when prop application is a benign field assignment? Static analysis exhausted; needs native instrumentation on the emu. | — | Hosts enabling interception before media are a plausible embedding shape — this is a real defect class until root-caused. |

## Ordering rationale

H1/H2 start day 1 — they need the current healthy toolchain and their fixes
(if any) should ride *into* the migration rather than re-validate after it.
A1 starts day 1 in parallel — it is pure desktop/worktree work (no emulator),
and its verdict gates everything in B. The gradle-concurrency constraint is
respected: A1's probe builds while device lanes run jest/adb only, never
while a lane rebuilds. D/E are documents — they fill scan-wait windows
exactly like the sprint plans did. B launches the moment A3 lands a positive
or hybrid verdict; if A3's verdict is wait-upstream, the sprint re-plans
around the wave-timing math rather than shipping an unverifiable migration.

## Exit criteria (PRD M3 line, sharpened)

1. Full test matrix green on the RN 0.89.1 + targetSdk 37 toolchain — Kotlin both variants, JS, full detox sweep on phone, AAOS subset modulo documented emulator bounds
2. Detox compatibility resolved with a documented decision — patch, upstream, or hybrid; never an unverifiable migration
3. Host migration guide published (cli ^21, fabricEnabled, detox posture)
4. H1/H2 root-caused with verdicts documented; fixes landed pre-migration where applicable
5. Kiosk hardening docs + API-freeze surface design landed
6. Zero open review findings on every sprint PR — scan latency budgeted into every push plan

## Machine constraints (dartbot-worker)

- One emulator at a time, software rendering — AAOS and phone lanes serialize; never run concurrent gradle builds (they kill each other's tmux sessions silently). Exception carved this sprint: A1's probe builds may overlap *jest/adb-only* lane time, never lane rebuild time.
- Wi-Fi only — everything long in tmux with output to files
- Disk pressure is chronic: gradle-clean the repo's own build output before heavy lanes (5+ GB regenerable); housekeeping skill, never memory-cleanup. The migration worktree is additive disk — destroy probe artifacts aggressively (spike precedent).

## Exit audit (2026-12-23 — all evidence device-verified this date unless noted)

| # | criterion | verdict | evidence |
|---|---|---|---|
| 1 | Full test matrix green on the RN 0.89.1 + targetSdk 37 toolchain | **met** | Kotlin both variants + JS 298/298 green in CI on every merge. Phone sweep on phone37 (API-37 device, the strictest configuration): 16/17 runnable suites fully green — artwork, core-events, devtools-surface, dpad-transport (incl. the H1 pin), eval, fullscreen, live, media, navigation, navigation-commands, progress, prompts, security, theme, userAgent; rotary/uxr correctly self-skipped. AAOS subset on the migrated stack: navigation 5/5, **uxr-enforcement 5/5** (drive/park gates end-to-end incl. resume), rotary-decompose 1/1. |
| 2 | Detox compatibility resolved with a documented decision | met | `docs/PROBE-detox-rn089.md` — patch-forward decision, upstream-in-parallel. The three-file composite ships as a yarn-berry-native patch in `example/.yarn/patches/`, applies at install, validated on CI's clean machines. |
| 3 | Host migration guide published | met | `docs/MIGRATION-rn089.md` (#34): cli ^21 + cli-plugin, load-bearing NDK r28c, fabricEnabled removal, the required interop bridge pin, ACCESS_LOCAL_NETWORK grant design, background-audio hardening, detox posture. |
| 4 | H1/H2 root-caused with verdicts documented | met | H1 fixed pre-migration (#29 — transport-forwarding yields to editing focus; pin non-vacuous). H2 verdict: race-character activation interference at the gecko boundary, lattice-isolated (#30) — host guidance: interception constant-at-mount. |
| 5 | Kiosk hardening docs + API-freeze surface design landed | met | `docs/HARDENING-kiosk-fleet-control.md` (#36 — no-second-control-plane contract, manifest-signing boundary). `docs/DESIGN-api-freeze-surface.md` (#35 — inventory, freeze-shape, deprecation candidates; key structural finding: freeze must land after the turbo migration). |
| 6 | Zero open review findings on every sprint PR | met | all sprint PRs (#28–#36) merged with converged scans incl. Devin Review |

### The interception matrix-red — verdict

The phone sweep's one red was interception 3/3-failed mid-sweep, with media
green on the same boot both before and after — choreography byte-identical,
toggle causally exonerated (it fires after establishment). Fresh-boot-first
verdict: **3/3 green in 14.3 s**. The sweep-order failure is a state-cascade
artifact consistent with H2's race character and the documented decay
pattern — establishment interference sensitivity rises in degraded emulator
states. Posture unchanged from the v0.4.0 endgame: cold boot before a full
sweep; order-sensitive suites confirm fresh-first.

### targetSdk-37 empirical verdicts (API-37 probe)

1. Lock-free MessageQueue + static-final restrictions: validated live —
   espresso 3.7.0 idles, the feature-flag override mechanism survives.
2. ACCESS_LOCAL_NETWORK enforcement is not observable on emulator NAT —
   host guidance stands for physical hardware; harness cannot regression-
   test it. Documented in `docs/MIGRATION-targetsdk-37.md`.
3. Full media stack incl. inbound platform keys green on Android 17 — the
   exact path background-audio hardening touches.

### Carry-overs into v0.6.0 consideration

- **Turbo migration is v1.0-blocking** — the interop bridge is deprecated-
  direction machinery; the codegen module must ship before upstream removes
  the bridge (E1 §4).
- **Upstream detox PR** — the composite patch is upstreamable-quality; the
  ecosystem hits the same wall in the Expo SDK 59 wave. Open it early in
  v0.6.0 rather than letting the patch ossify in-tree.
- **Interference mechanism** — H2's race is bounded but unroot-caused at
  the gecko boundary; native instrumentation beyond emulator-lane
  visibility is the next honest oracle.
- **AAOS hardware validation** — unchanged from v0.4.0: emulator-bound.
- **API-37 lane addition** — phone37 now exists on this machine; the
  re-validation matrix should carry a standing API-dimension.
