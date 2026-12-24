# GeckoView currency policy

## Channel semantics (correct as of 2026-12-24 verification)

The library pins **`org.mozilla.geckoview:geckoview`** — the bare artifact,
which is the **release/stable channel**. Mozilla's maven layout, verified
against the merge-day documentation and the repository itself:

| Artifact | Channel | Cadence |
|---|---|---|
| `geckoview` | **Release/stable** — what we pin | Major every ~4 weeks, plus security/stability respins |
| `geckoview-beta` | Beta | Multiple builds per cycle |
| `geckoview-nightly` | Nightly | Daily-ish, aggressive maven retention |

The timestamps in version strings (`162.0.20261218144139`) are Mozilla's
build-identity scheme on **every** channel — a timestamped version is not
evidence of a nightly pin. The library has never pinned nightlies.

## Pin discipline

1. **Stable only.** Never pin beta or nightly artifacts — the freeze surface
   and the beta soak both need an engine whose behavior is a release contract,
   not a moving development edge.
2. **Respins: adopt promptly within a major.** Respin diffs are security and
   stability fixes only; staying behind accrues CVE exposure with zero
   compatibility benefit. Adopting is cheap: unit ladder + smoke lanes.
3. **Majors: deliberate adoption.** A new major is a behavior-change event.
   Scan the [GeckoView changelog](https://mozilla.github.io/geckoview/javadoc/mozilla-central/org/mozilla/geckoview/doc-files/CHANGELOG)
   for ⚠️-marked removals/deprecations touching our usage surface before
   adopting; run the full matrix on the new major before it ships to hosts.
4. **Cadence during the beta soak: check weekly, adopt respins as they land,
   adopt majors at soak checkpoints** (not mid-investigation — engine version
   must never be a confound in field-evidence analysis).
5. **Host override is supported** (`geckoviewVersion` ext) but hosts overriding
   forward take their own compatibility risk — the pin is the verified line.

## Changelog scan — roadmap input (v160–v164, scanned 2026-12-24)

**Exposure audit: clean.** The v164 deprecation wave (constructors of
`ContentBlocking.EtpLevel`, `ContentBlockingController`, `MediaSession.Feature`
et al. going non-public in **v167**, per Mozilla's 3-release deprecation
policy) does not touch the library: usage is constants-and-settings-accessor
throughout — `EtpLevel.NONE/DEFAULT/STRICT` constant references,
`MediaSession.Feature.*` bitmask reads, `geckoRuntime.settings.contentBlocking`
settings access. Nothing constructor-based. When v167 lands, nothing breaks.

Roadmap-relevant upstream movement:

- **Picture-in-picture is the active investment area** (v160–v163): PiP
  controller surface added experimental in v160 (`onEnterPictureInPicture`,
  `onExitPictureInPicture`, session-context cloning), `setKeepActive`
  return-value refinement in v162, `VideoDetails` aspect-ratio plumbing in
  v163. PiP is stabilizing toward non-experimental — a candidate feature
  surface for a post-1.0 minor, and **relevant to kiosk hosts** whose UX
  could float video while browsing. Not v1.0 scope; track.
- **Autofill/credit-card surface growing** (v161–v162): CVV capture controls.
  Irrelevant to fleet-kiosk hosts today.
- **IPProtectionController churn** (v160–v162, including breaking removals):
  Mozilla's VPN-ish surface moving fast — irrelevant to us, but a warning
  example of what experimental-surface adoption costs; validates the
  freeze-discipline of stable+released-only.
- `content-disposition` filename validation hardened in v160 — downloads
  behavior closer to desktop; neutral for the library.

**Watch item for the next scan**: PiP surface graduation from experimental —
if it stabilizes with the aspect-ratio contract, a `pictureInPicture` prop
becomes a coherent post-1.0 feature candidate rather than a custom build.
