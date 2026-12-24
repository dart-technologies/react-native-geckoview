# Sprint v0.7.0 — "Architecture Migration & Freeze Shape"

**Sprint thesis** (PRD §5, toward M4 — the last implementation sprint
before the v1.0 gate): execute the architecture cluster the release train
reserved for this window — the **turbo migration** that is v1.0-blocking
(the interop bridge is deprecated-direction machinery, and E1 §4 requires
the freeze to land on the codegen surface), the **freeze-shape cleanup**
that must settle before any freeze commit, and the **beta-soak readiness
package** that makes production-host field verification possible. Feature
surface is frozen-in-fact: v0.6.0 shipped everything the first production
beta needs; this sprint changes how the library is wired, not what it
does.

**Release-train decision (carried from v0.6.0, binding):**
- No intermediate npm releases — **v1.0 is the next published release**.
- Soak happens last, pre-release, in a host beta-track deployment on
  AAOS vehicles. This sprint's exit requires the soak *target* to exist
  and be instrumented, not the soak itself.
- Cluster map position: v0.6.0 (surface) done → **v0.7.0 = turbo
  migration + freeze-shape cleanup (this sprint)** → v1.0 = freeze +
  production-soak gate + LTS/policy docs + first release cut.

**Carry-over context from v0.6.0 (read first):**
- v0.6.0 exit audit on main — all ten PRs merged, matrix green on
  phone37 and the AAOS-36.1 subset, voice initiation certified 4/4 on
  cold boots, flake doctrine confirmed by controlled experiment.
- **The convergent harness fix landed post-audit** (closeout payload):
  devtools controls above the fold, eval input keyboard-suppressed —
  the AAOS voice lane's blindness was harness geometry, never product.
  Voice legs 1+2 jointly green in a single AAOS run for the first time.
- **AAOS voice play-resume is the one open certification cell**: pause
  reaches the element reliably (1.9 s measured), play-resume does not —
  decomposition evidence and ranked theories in
  `docs/VERIFICATION-b4-voice-assistant.md`. Candidates: car audio-focus
  policy on resume, page-feature gate timing. This is certification
  enhancement, not v1.0-blocking — voice transport capability is
  established — but the beta checklist should capture the field truth.
- H2 verdict stands: race-character at the gecko activation boundary,
  host guidance documented; emulator-visible mechanism unroot-caused and
  timeboxed-closed.
- **Operational lessons re-confirmed**: `-no-snapshot` is required for a
  genuine cold boot (a resumable snapshot restores guest uptime — the
  `-no-snapshot-save` flag alone does not prevent loading). Detox
  `tap()` on clipped elements does not throw — silent misdirected taps
  are the harness failure shape to suspect first on new form factors.

**Prerequisites (before day 1):**
- [x] v0.6.0 closeout merged (harness convergence + flake instrumentation)
- [x] phone37 + AAOS_36 lanes operational
- [ ] First production-host integration contact — the friction log
  opens at first contact with #46's checklist as the instrument
  (externally dependent item)

## Workstream T — turbo migration (the spine; v1.0-blocking)

E1 §4: the API freeze must land on the codegen surface, and the
`useTurboModuleInterop` bridge is deprecated-direction machinery. The
migration is mechanically transparent to hosts — the JS surface is
identical either way — so the cost is the migration itself, not a
surface redesign. Port surface: the v0.5.0 inventory plus the v0.6.0
additions (media-library family, `clearCaches`) — 37+ `@ReactMethod`
signatures enumerated in the closeout analysis.

| # | task | depends | notes |
|---|---|---|---|
| T1 | **Deprecation cleanup first: cookie-banner cluster removal** — GeckoView 159 removed the API upstream; the library surface is a zombie that throws `UnsupportedOperationException` for any non-zero mode. Remove across the 12-file cluster (types, index, component codegen spec, module, controller, both managers, test batteries, example) so the spec never carries dead API. | — | Precedes spec-writing by design: smaller spec, no zombie surface frozen. Breaking removal — changelogged as such. |
| T2 | **`NativeGeckoView` spec authoring** — full module surface in codegen TypeScript, `codegenConfig.type` broadened from `components` to cover modules. | T1 | The spec IS the future frozen surface — write it with E1's freeze discipline: every signature is a commitment. |
| T3 | **Kotlin module port** — `GeckoViewModule` extends the generated spec class, abstract-method implementations wired, both-arch parity maintained where the interop story requires. | T2 | Watch: promise-typed methods, event emission paths, initialize-time registration. |
| T4 | **`isTurboModule` flip + interop bridge removal** — example app drops the `useTurboModuleInterop` pin; migration doc updated for hosts. | T3 | Device-verified: the module must answer on both lanes with zero regression — the full matrix is the proof. |
| T5 | **Host migration documentation** — `docs/MIGRATION-rn089.md` updated: turbo-era host wiring, bridge removal timeline, fallback guidance for hosts mid-migration. | T4 | The friction log's first seeded content if host contact lands mid-sprint. |

## Workstream F — freeze-shape decisions (E1 §5 open questions)

Small design decisions that must settle before the freeze commit, each
a documented verdict rather than open-ended exploration:

| # | task | depends | notes |
|---|---|---|---|
| F1 | **`shutdown()` semantics decision** — pin as-is with documented process-wide blast radius, or redesign into an explicit runtime-lifecycle surface. Verdict documented in the freeze design. | — | Recommendation seeded in E1: pin as-is. |
| F2 | **`allowLegacyTitleFocusExit` deprecation executed** — deprecation notice + removal timeline (v1.x); 3.x+ extensions use the trusted channel. | — | Deprecation is additive — lands pre-freeze so the frozen surface carries the notice. |
| F3 | **Freeze-shape open questions adjudicated** — E1 §5 items 2–4: evaluateJavaScript wire contract (recommendation: freeze as-is), action open-union pinning, interception-shape unification decision (defer-or-design). | — | Each is a one-paragraph verdict appended to the freeze design doc. |

## Workstream V — verification & matrix re-proof

| # | task | depends | notes |
|---|---|---|---|
| V1 | **Full verification ladder on the turbo binary** — JS + Kotlin both variants + typecheck + coverage floors. | T4 | The interop-era ladder must pass unchanged — migration is behavior-preserving by definition. |
| V2 | **Device matrix re-verification** — phone37 full matrix + AAOS-36.1 subset on the turbo binary. The retry-economics runner (`e2e/run-lane.sh`) is the lane harness. | T4 | Migration-proof shape: identical binary behavior across the matrix. Any regression is migration-caused by construction — flake doctrine still applies to establishment legs. |
| V3 | **Rotary probe disposition** — hardening verified on-device or probe retired with the verdict documented. The fail-fast fix is in the v0.6.0 closeout; the probe's measurement value is already captured in B2's verdict. | — | Small. Decide and execute. |
| V4 | **AAOS media-center positive recognition probe** — capture the corrected manifest key producing launcher/media-center visibility on the emulator image. Partial evidence exists (launcher media-source listing); the formal probe closes it. | — | Small. Emulator-bound per standing decision. |

## Workstream R — beta-soak readiness package

| # | task | depends | notes |
|---|---|---|---|
| R1 | **Freeze-shape proposal finalized** — E1's inventory updated to the turbo-era surface; the freeze commit is prepared (not executed — the freeze lands in v1.0 after soak). | T4, F1–F3 | The readiness artifact: what v1.0 will freeze, exactly. |
| R2 | **Beta-verification checklist refresh** — the AAOS play-resume cell added as a field-measurement item; checklist validated end-to-end against the beta-shaped binary. | T4 | The instrument the beta deployment runs in the field. |
| R3 | **Version + release preparation** — versioning decision executed in-package (1.0.0 preparation), release-notes skeleton, LTS/policy doc skeleton per the v1.0 cluster map. | R1 | Everything short of the publish button. |
| R4 | **Friction log triage budget** — every host-integration entry logged through first contact is resolved-or-documented before sprint exit. | externally dependent | Continuous, all sprint. |

## Exit criteria

1. Turbo migration complete: spec authored, module ported, `isTurboModule`
   flipped, interop bridge removed — full matrix re-verified green on the
   turbo binary (phone37 full + AAOS-36.1 subset, flake-adjusted).
2. Cookie-banner cluster removed; freeze-shape decisions F1–F3 documented
   as verdicts in the freeze design.
3. v1.0 freeze proposal finalized to the exact surface; beta-soak package
   (checklist refresh, release skeleton, version prep) complete — the
   soak target exists and is instrumented.
4. Rotary + media-center recognition dispositions closed.
5. Friction log: every entry resolved-or-documented (externally dependent
   on first contact materializing).
6. Zero open review findings; all sprint PRs merged with converged scans.

## Explicitly out of scope

- The v1.0 freeze commit itself (post-soak, next window)
- New feature surface of any kind — the architecture cluster is cleaner
  undiluted
- AAOS voice play-resume root-cause beyond what beta field evidence
  requires (certification enhancement; capability already established)
- Hardware-matrix expansion beyond phone37 + AAOS-36.1

## Exit audit (evidence device-verified 2026-12-24 unless noted)

| # | Criterion | Verdict | Evidence |
|---|---|---|---|
| 1 | Turbo migration complete — spec, port, `isTurboModule` flip, matrix re-verified green (phone37 full + AAOS subset, flake-adjusted) | **met** | spec `src/NativeGeckoViewModule.ts` (35/35 methods, verified correspondence both directions); module extends generated `NativeGeckoViewModuleSpec`; both-arch parity verified in RN framework source (legacy introspection walks the superclass for inherited `@ReactMethod`). **phone37 matrix: 18/18 flake-adjusted** — 16/18 green in the sweep including every heavy lane (eval, media, media-library, session-state, navigation, dpad-transport, interception, live); artwork red was the documented establishment race (green on rerun attempt 2/2); devtools-surface red was a harness oracle race, not product — the oracle read a bare-ellipsis mid-layout state, repaired to poll for the `ok:`/`err:` prefix like the eval oracle already did, then 3/3 green with captureSnapshot verified end-to-end through the turbo path. **AAOS-36.1 subset: all 4 lanes at pre-turbo signatures or better** (tally below). |
| 2 | Cookie-banner cluster removed; F1–F3 verdicts documented | **met** | removal swept 23 files / 406 deletions in T1 with the verification ladder green throughout; verdicts appended to `docs/DESIGN-api-freeze-surface.md` §5/§6 — F1 `shutdown()` pinned as-is (process-wide, recoverable on next demand), F2 `allowLegacyTitleFocusExit` deprecated with v1.x removal timeline, F3 settled. |
| 3 | v1.0 freeze proposal finalized; beta-soak package complete | **met** | R1 freeze inventory rebased to the turbo-era surface (7 props, spec is the wire truth); R2 beta checklist refreshed with the AAOS play-resume asymmetry as field item 2.4; R3 version `1.0.0-beta.0` set, `docs/RELEASE-NOTES-1.0.0.md` + `docs/SUPPORT-POLICY.md` skeletons written; review-driven addition: CONTRIBUTING release checklist now mandates `--tag beta` for pre-release publishes so the soak build never lands on `latest`. |
| 4 | Rotary + media-center recognition dispositions closed | **met** | rotary probe retired with verdict (`b2f514c`) — library-side coverage already carried by contract lanes; recognition disposition written into `docs/VERIFICATION-b4-voice-assistant.md` — gms-key experiment negative, evidence more complicated than the narrative, honestly documented; V4 probe evidence below. |
| 5 | Friction log — every entry resolved-or-documented | **met** | F1–F6 all carry dispositions in `docs/HOST-INTEGRATION-FRICTION-LOG.md`; F1 (interop pin) superseded by this sprint's turbo migration; no first-contact entries materialized — the anticipated-entry set is the complete instrument until host contact. |
| 6 | Zero open review findings; sprint PRs merged with converged scans | **pending merge** | both Devin Review findings adjudicated and fixed (CHANGELOG breaking entry, publish-tag guidance); CI converged green on every push; PR #51 merge is the closing act. |

### Matrix tallies

**phone37 (API 37, full sweep, turbo binary):** 16/18 green in one pass —
artwork, core-events, dpad-transport, eval, fullscreen, interception, live,
media, media-library, navigation, navigation-commands, progress, prompts,
security, session-state, theme green in-sweep; the two reds both resolved
non-product (artwork = establishment flake, green on rerun; devtools-surface
= harness oracle race, repaired and green). Flake-adjusted: **18/18**.

**AAOS-36.1 (subset, turbo binary):** navigation green, uxr-enforcement
green (attempt 1 — the driving-state lane on the turbo binary), media-library
3/3 green after oracle repair, voice-assistant 2/3 with the red leg being
exactly the documented pre-turbo open cell. Flake-adjusted and
open-cell-adjusted: **4/4 lanes at their pre-turbo signatures or better** —
the migration is behavior-preserving on the car image.

The media-library red repaid investigation twice over. The browse test's
visibility oracle timed out deterministically on AAOS while the element was
visibly rendered on screen — uiautomator clip-chain math said 100% visible,
screenshots showed the populated tree mid-screen, the sibling button passed
espresso visibility in the same panel state. The discriminator probe
settled it: espresso computes the element as 10–75% visible because its
populated height (the tree JSON wraps tall) is clipped by the scroll
viewport to a fraction that depends on where the harness's scroll fling
settles — surface-dependent, run-dependent, nothing to do with product.
The connect itself completes in ~80ms and the tree populates correctly
through the real binder path on the turbo binary. Oracle repaired to the
attribute-poll doctrine (same as devtools-surface); lane then 3/3 green on
attempt 1 with the browse contract proven in 501ms. Doctrine codified in
AGENTS.md — visibility gates on always-rendered in-panel elements never
gate anything meaningful.

The voice-assistant leg-3 red is the documented play-resume asymmetry —
verbatim the pre-turbo open cell (`paused=true` while transport-play never
actuates the element), explicitly scoped out of this sprint and carried as
beta field item 2.4. Legs 1+2 green in-lane on the turbo binary: voice
initiation resolves and playback establishes (12.7s), voice transport pause
reaches the gecko element in 1.9s — the FGS contract fix holding under the
turbo path. The turbo binary reproduces the pre-turbo lane signature
exactly; nothing regressed, nothing silently fixed.
