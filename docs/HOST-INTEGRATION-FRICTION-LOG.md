# the production host integration friction log (workstream A1)

The sprint's host-truth artifact: every friction point the production host hits
consuming the mainline library, logged with disposition — fixed
library-side or documented host-side. Append-only; newest entries at the
bottom of the table. `docs/MIGRATION-rn089.md` is the integration entry
doc; `docs/BETA-VERIFICATION.md` is the field instrument whose sections
4–5 feed this log.

## Entry format

| field | meaning |
|---|---|
| id | F-number, stable for cross-reference |
| source | `field` (host-reported) or `anticipated` (library-side knowledge ahead of contact) |
| surface | what the host was doing when friction appeared |
| friction | the gap, in the host's terms — not the library's internal vocabulary |
| disposition | `fixed library-side` (with PR), `documented host-side` (with doc ref), or `open` |

## Entries

| id | source | surface | friction | disposition |
|---|---|---|---|---|
| F1 | anticipated | first integration on RN 0.89 + targetSdk 37 | The legacy-bridge interop pin (`useTurboModuleInterop`) is required until the turbo migration lands — hosts integrating before then must carry it; hosts integrating after must drop it. The migration guide covers the pin; the migration itself removes the concern. | documented host-side (`docs/MIGRATION-rn089.md`); superseded by turbo migration in v0.7.0 |
| F2 | anticipated | media-app template onboarding | AAOS media-center visibility needs BOTH manifest meta-data keys (`com.google.android.gms.car.application` for phone-projection AND `com.android.automotive` for AAOS-native) pointing at an automotive_app_desc with `<uses name="media"/>` — the Android Auto key alone leaves the service invisible to the car media center with no error surface. | documented host-side (`docs/VERIFICATION-b4-voice-assistant.md` host responsibilities); example manifest carries both |
| F3 | anticipated | voice-assistant validation | Assistant callers arrive as legacy media clients: playFromSearch becomes a synthetic item with empty mediaId + query in requestMetadata.searchQuery. Hosts whose search contract only resolves mediaIds see voice initiation die silently. | fixed library-side (resolution shape in #44); host responsibility documented — search result ordering is the host's voice UX |
| F4 | anticipated | process-death recovery posture | SessionState capture/restore is host-choreographed (C1 ships capture/restore primitives, not policy): hosts decide capture cadence and restore timing. Under-documented cadence choices will look like library data loss in the field. | documented host-side (`docs/ADVANCED.md`, BETA-VERIFICATION §process-death) |
| F5 | anticipated | autoplay/media establishment on AAOS emulators | Emulator establishment is stochastic-environmental, not product — host QA on AAOS emulators will red-flag flake as regression unless they know the doctrine (same-binary control runs, cold boot discipline). | documented host-side (AGENTS.md lane doctrine + `docs/VERIFICATION-b4-voice-assistant.md` flake section); physical vehicles are not affected — this is an emulator-image artifact |
| F6 | anticipated | rotary input expectations | Rotary-mapped keyevents drive transport correctly, but car-service rotary injection on emulator images is RotaryController-accessibility-mediated and never reaches apps as keyevents — hosts testing rotary on emulators will see nothing move. Physical hardware behavior is OEM-input-configuration territory. | documented host-side (`docs/VERIFICATION-d2-aaos-media-transport.md` link B verdict) |

## Standing rules

- Friction interrupts jump the sprint queue (v0.6.0 operating note 4) —
  a field-reported entry is worked before planned tasks.
- Every entry closes either library-side (fix + regression pin) or
  host-side (documentation the host can act on). "Won't fix" is not a
  disposition; silence is not a disposition.
- Entries are never deleted — closed entries keep their row so the next
  host sees the shape of history.

*Log opened 2026-12-23 ahead of first host contact. Entries F1–F6 are
anticipated from library-side integration knowledge; field entries
supersede them in priority the moment contact lands.*
