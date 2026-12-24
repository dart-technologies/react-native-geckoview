# Support and deprecation policy (skeleton)

*Prepared in the v0.7.0 sprint (R3); ratified at the v1.0 freeze.*

## Versioning

Semantic versioning. Post-1.0: breaking changes are major, additive
surface is minor, fixes are patch. Pre-release builds use semver
prerelease tags (`-beta.N`, `-rc.N`).

## Deprecation policy

- A surface slated for removal carries `@deprecated` with the removal
  timeline for at least one minor release cycle before removal.
- Deprecations are additive — they never break a build; removal is the
  only breaking step and always lands in a major.
- First execution of this policy: `allowLegacyTitleFocusExit`, deprecated
  in v0.7.0, removal scheduled in the v1.x window.

## Support windows (skeleton — ratify at freeze)

- **Current major (1.x)**: full support — fixes, additive surface,
  platform-version tracking.
- **Prior major**: security and crash fixes only, for one year after the
  succeeding major's release.
- GeckoView/RN version support: each minor release pins the verified
  pairing (v1.0: RN 0.89 / GeckoView 162 / media3 1.11 / targetSdk 37);
  newer platform versions verify before they are declared supported.

## Reporting

Security reports: see SECURITY.md. Everything else: GitHub issues.
