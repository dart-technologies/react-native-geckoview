# Beta-verification checklist — production-host field instrument

The library-side instrument for beta-track vehicle verification of the
modernized stack (RN 0.89 / targetSdk 37 / GeckoView 162 / media3 1.11).
Each item states what to measure, how, and the pass bar. Feeds the v1.0
soak gate: v0.6.0 produces the instrument, the soak reads it.

Scope discipline: this is verification of the *library's* contracts in
the field, not the integrating host's feature QA. Items are ordered by blast radius —
the first sections catch the failures that make every other measurement
moot.

**Before capturing anything in the field, read `docs/BETA-FIELD-EVIDENCE.md` — the capture recipe that makes reports triageable (logcat tags, discriminator commands, known signatures).**

## 1. Media session projection (platform surface — v1.0 hard requirement)

| # | Measure | How | Pass bar |
|---|---|---|---|
| 1.1 | Launcher/head-unit browse presents the host's tree | Cold-start the vehicle head unit; open the media browse surface | Host root and children render within 2s of service bind; no empty-tree flash persisting past first frame |
| 1.2 | Playback state projects to the platform session | Start playback in-app; read `dumpsys media_session` or the head-unit now-playing surface | State transitions (playing ↔ paused) reach the platform surface within 1s; position advances monotonically while playing |
| 1.3 | Metadata correctness | Compare now-playing title/artist/artwork against the playing content | No stale metadata across track boundaries — the regression shape is title lagging one track behind |
| 1.4 | Process-death recovery | Force-stop the app process mid-playback (`adb shell am kill`), relaunch | Session state restores per the host's checkpointing policy; no phantom playback resumption the host did not configure |

## 2. Transport latency (the lane the whole integration exists for)

| # | Measure | How | Pass bar |
|---|---|---|---|
| 2.1 | Platform-inbound transport → element | Steering-wheel/head-unit pause and play while timing against audible output | Pause audible within 500ms of the control event; resume within 1s |
| 2.2 | Voice initiation end-to-end | "Play <venue name>" through the vehicle assistant | Resolution reaches correct content (not a wrong-hit fallback) and playback starts without user intervention; failure mode to watch is the silent no-op |
| 2.3 | Repeated transport under uptime | 50 consecutive pause/resume cycles after 4+ hours of continuous uptime | No latency degradation trend — cycle 50 within 1.5x of cycle 1 |
| 2.4 | **Voice-transport play-resume (the open AAOS cell)** | After a voice or platform pause, issue play through the same transport surface | Lab evidence on the emulator image is asymmetric: pause reaches the element reliably post-FGS-fix (measured 1.7–1.9 s), but transport-*play* never actuates on AAOS even though element-level `play()` resumes fine — the break is in the transport-play delivery chain, not autoplay gating or audio focus (both eliminated). **Field measurement decides whether this is emulator fidelity or product**: if physical head units resume cleanly, the cell closes as emulator artifact; if they reproduce the asymmetry, it is a blocking v1.0 finding and the decomposition oracle (`handlersFired` in the lane) localizes which link dies in the field |

## 3. Background-audio posture (targetSdk-37 hardening)

| # | Measure | How | Pass bar |
|---|---|---|---|
| 3.1 | Foreground playback stability | Sustained playback with the activity visible, 30 minutes | No interruption — the restricted path is background-only, but this baseline must hold first |
| 3.2 | Screen-off behavior matches host design | If the host plays screen-off audio: verify the mediaPlayback FGS is declared and holds; if not: verify playback suspends cleanly rather than zombie-playing | Behavior matches the host's documented intent — the silent-failure shape (APIs fail without error) is the regression to catch, per `docs/MIGRATION-targetsdk-37.md` §2 |
| 3.3 | Focus interaction with vehicle audio | Navigation prompt or phone-call-class interruption during playback | Ducking/pause behavior per host policy; focus returns and playback resumes post-interruption |

## 4. Memory and long-uptime posture

| # | Measure | How | Pass bar |
|---|---|---|---|
| 4.1 | Memory baseline vs limiter | `adb shell dumpsys meminfo` at boot+1h/+4h/+8h; check `ApplicationExitInfo` for REASON_MEMORY_LIMITER | No limiter kills in a 24h soak; growth curve flattens rather than ramping |
| 4.2 | Cache pressure behavior | Inspect app data footprint across the soak | Cache growth bounded — the host should schedule `clearCaches()` hygiene if footprint climbs; the pass bar is a working hygiene loop, not zero growth |
| 4.3 | Process-death checkpointing | Drive the process-death flow (§1.4) after long uptime | `captureSessionState`/restore round-trip still correct — checkpoint staleness grows with uptime, which is exactly what this catches |

## 5. Modernization regression watchlist

| # | Measure | How | Pass bar |
|---|---|---|---|
| 5.1 | LAN/LAN-adjacent content reaches gecko | Any venue-content served from RFC1918 or mDNS origins | Loads succeed — the ACCESS_LOCAL_NETWORK grant is host-critical at target 37 (`docs/MIGRATION-targetsdk-37.md` §1); denial is silent in-release |
| 5.2 | Turbo-module integrity (post-migration) | Exercise every host-facing surface the integration uses | Imperative verbs resolve rather than hanging; no unlinked-module errors at startup — the module is turbo-native as of v0.7.0, so the legacy-interop failure shape (silent unlinked package) should be impossible; any sighting is a blocking migration regression |
| 5.3 | GeckoView 162 media pipeline | DRM-free and (if used) DRM media across the content catalog | No decode failures unique to the field fleet vs the lab matrix |

## Reading the instrument

- A failure in section 1 or 2 is a *blocking* finding for the v1.0 soak
  gate — the platform surface is the hard requirement.
- Section 3 failures are usually host-configuration (FGS declaration),
  not library defects — check the migration guide first.
- Sections 4–5 feed the friction log (workstream A1): even non-blocking
  anomalies are sprint input, not noise.

*Instrument version: v0.7.0 sprint — turbo-era refresh. The soak gate
reads the final v1.0 revision of this document.*
