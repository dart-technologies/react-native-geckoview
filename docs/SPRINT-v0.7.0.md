# Sprint v0.7.0 — "Architecture Migration & Freeze Shape"

**Sprint thesis** (PRD §5, toward M4 — the last implementation sprint
before the v1.0 gate): execute the architecture cluster the release train
reserved for this window — the **turbo migration** that is v1.0-blocking
(the interop bridge is deprecated-direction machinery, and E1 §4 requires
the freeze to land on the codegen surface), the **freeze-shape cleanup**
that must settle before any freeze commit, and the **beta-soak readiness
package** that makes the production host field verification possible. Feature surface
is frozen-in-fact: v0.6.0 shipped everything the the production host beta needs; this
sprint changes how the library is wired, not what it does.

**Release-train decision (carried from v0.6.0, binding):**
- No intermediate npm releases — **v1.0 is the next published release**.
- Soak happens last, pre-release, via the production host in beta-track vehicles.
  This sprint's exit requires the soak *target* to exist and be
  instrumented, not the soak itself.
- Cluster map position: v0.6.0 (surface) done → **v0.7.0 = turbo
  migration + freeze-shape cleanup (this sprint)** → v1.0 = freeze +
  the production host soak gate + LTS/policy docs + first release cut.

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
- [ ] the production host integration channel — owner arranges host-side contact;
  the friction log opens at first contact with #46's checklist as the
  instrument (carried owner-dependent item)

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
| R2 | **Beta-verification checklist refresh** — the AAOS play-resume cell added as a field-measurement item; checklist validated end-to-end against the beta-shaped binary. | T4 | The instrument the production host runs in beta vehicles. |
| R3 | **Version + release preparation** — versioning decision executed in-package (1.0.0 preparation), release-notes skeleton, LTS/policy doc skeleton per the v1.0 cluster map. | R1 | Everything short of the publish button. |
| R4 | **Friction log triage budget** — every the production host entry logged through first contact is resolved-or-documented before sprint exit. | owner-dependent | Continuous, all sprint. |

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
5. Friction log: every entry resolved-or-documented (owner-dependent on
   first contact materializing).
6. Zero open review findings; all sprint PRs merged with converged scans.

## Explicitly out of scope

- The v1.0 freeze commit itself (post-soak, next window)
- New feature surface of any kind — the architecture cluster is cleaner
  undiluted
- AAOS voice play-resume root-cause beyond what beta field evidence
  requires (certification enhancement; capability already established)
- Hardware-matrix expansion beyond phone37 + AAOS-36.1
