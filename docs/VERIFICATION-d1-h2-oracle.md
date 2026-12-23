# D1 — H2 interference oracle: timeboxed verdict (v0.6.0)

H2 (v0.5.0): toggling `interceptedMediaCommands` before media exists
appeared to poison gecko session activation, race-character, lattice-
isolated in #30, mitigated by constant-at-mount host guidance. v0.6.0
timeboxed the mechanism hunt. Verdict: **the oracle question is refined
but open — and the v0.6.0 activation-flake root-cause materially weakens
the original correlation.**

## What the timebox established

**1. The static mechanism space is genuinely empty.** Re-reading the
interception path with v0.6.0 knowledge confirms the v0.5.0 analysis:
the `interceptedCommands` setter is a field assignment plus
`invalidatePlatformState()`, and the invalidation is a *no-op* while no
platform player exists (`platformPlayer?.onDelegateStateChanged()` —
null-safe). Before media activation there is no player, no session, no
path by which the write can reach gecko. The interception check itself
lives on the transport dispatch path, downstream of activation. No
statically-reachable mechanism connects the prop write to activation.

**2. Today's activation-flake root-cause rewrites the evidentiary
context.** The v0.6.0 certification investigation (documented in
`docs/VERIFICATION-b4-voice-assistant.md`) established that media
activation fails stochastically on emulators *independent of any binary
or configuration* — the identical binary flip-flops pass/fail
back-to-back on one boot, with the failure upstream of all library code
(no AudioTrack creation, no focus requests). The H2-era correlation —
"interception toggled, activation poisoned" — was assembled from
n-of-few runs in exactly the failure regime now proven to be
environmentally noisy. The lattice isolation in #30 controls *some* of
this, but the base-rate knowledge did not exist then: any experiment
measuring activation outcomes on emulators without same-binary control
runs is measuring noise plus signal in unknown proportion.

**3. The oracle therefore cannot honestly confirm H2 as a product
defect.** Three readings remain live, in order of parsimony:
   - **H2 was environmental flake misattributed** — the simplest reading
     given the flake's proven existence and the absence of any static
     mechanism. The constant-at-mount guidance cost nothing and remains
     harmless.
   - **H2 is real but gecko-internal** — prop application timing shifts
     the main-thread choreography around session bind, and activation is
     timing-sensitive at the gecko boundary. Indistinguishable from
     flake without native instrumentation inside gecko's media pipeline
     (beyond emulator-lane visibility, as scoped).
   - **H2 is real and library-side but invisible to static analysis** —
     excluded to the extent static analysis can exclude: the write path
     provably cannot reach gecko before media exists.

## What would settle it

Native instrumentation of gecko's activation bookkeeping (media element
→ audible-frame detection → controller activation) across controlled
interception-toggle A/B runs, with same-boot control runs interleaved —
the experiment design lesson of the flake investigation. That is a
gecko-internals project, not an emulator-lane project, and correctly
stays out of library sprint scope.

## Disposition

- Host guidance **unchanged**: set `interceptedMediaCommands` constant
  at mount. It costs nothing, it is the safer embedding shape under
  every live reading, and constant props are better React hygiene anyway.
- No library defect is open here. If field evidence ever reproduces
  activation interference with a same-binary control that stays green,
  the experiment design above is the reopening path.
- The flake-misattribution reading is now the default prior for *any*
  emulator activation correlation — recorded in AGENTS.md lane doctrine.

*Timebox verdict: investigation closed, oracle refined, mechanism
verdict open-by-design per the sprint's timebox discipline.*
