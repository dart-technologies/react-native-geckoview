# Release notes — v1.0.0 (skeleton)

*Prepared in the v0.7.0 sprint (R3); sections fill as the beta soak reads
out. Publish order: `1.0.0-beta.0` (soak binary) → `1.0.0` (post-soak,
freeze landed).*

## Headline

The first frozen-surface release: turbo-native module, media-library
integration surface, and the v1.0 API freeze — every signature a
commitment with a deprecation policy behind it.

## Breaking changes (draft — finalize at freeze)

- **Cookie-banner surface removed** (v0.7.0): `cookieBannerMode` prop,
  `setCookieBannerMode()`, `CookieBannerMode` type — zombie API since
  GeckoView 159.
- **Turbo-module migration** (v0.7.0): hosts on the new architecture need
  no interop pin for this library; hosts with legacy modules of their own
  keep theirs. JS surface unchanged.
- **`allowLegacyTitleFocusExit` removal** (scheduled v1.x — first
  post-freeze breaking change under the deprecation policy): migrate to
  spatial-navigation 3.x+ before upgrading past the removal release.

## New in 1.0 (draft)

- Media-library scaffold: media3 `MediaLibraryService` base, voice-assistant
  initiation + transport certification, foreground-service-contract
  compliance.
- Playback-restriction control (pause-preserve contract).
- Session-state capture/restore for checkpointing policies.
- Imperative media API including ad-skip and bounded artwork supply.
- AAOS/ATV/phone surface verification matrix behind every contract.

## Migration

See `docs/MIGRATION-rn089.md` (toolchain) and the deprecation table in
`docs/DESIGN-api-freeze-surface.md` (surface).

## Verification evidence

*To fill at release: the device-matrix readout, the beta-soak instrument
results, and the freeze-commit reference.*
