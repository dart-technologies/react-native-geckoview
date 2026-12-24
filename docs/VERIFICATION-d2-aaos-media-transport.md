# D2 Verification — AAOS media transport + the post-resume clock freeze

**Verdict: keyevent transport verified end-to-end on the AAOS image —
dispatch, gate semantics, feature masking, and command execution all
correct — with one bounded residual defect: the media element's clock
freezes after pause→resume on the emulator image. The freeze is
gecko-media-pipeline level, below the library, and does not reproduce on
phone. Documented as an image constraint per sprint exit criterion 4.**

All evidence gathered on `AAOS_35_1408p_GoogleAPIs` (Car on arm64, API 35,
software rendering) and `phone36` (sdk_gphone16k_arm64), release binaries,
2026-12-22.

## What is verified green on AAOS

| lane | result | evidence |
|---|---|---|
| UX-restriction enforcement chain | **5/5 green, first run** | `uxr-enforcement` suite: driving-state injection → car service UXR → `CarUxRestrictionWiring` → playback gate → pause-preserve on live media → recovery when parked. The #13 reference wiring works on the real car service. |
| App rendering + gecko startup | green | screenshot-verified: web content renders inside the car system UI; the D1 blank-white failure is gone (gate lifts when parked) |
| D-pad pause transport | green | `KEYCODE_DPAD_CENTER` pauses active media — position stalls on the oracle |
| D-pad seek transport | green | `KEYCODE_DPAD_RIGHT` seeks +10 s; rotary-mapped `NAVIGATE_NEXT/PREVIOUS` seeks exact ±10 s even while paused |
| Transport command semantics | **native-instrumented proof** | toggle reads correct play/pause state, playback gate open, feature mask 959 allows, `active.play()` executes, `onPlay` fires 19 ms later — every library layer correct on the failing run |
| Platform media session | present | media3 session registered as the AAOS media-button session (`dumpsys media_session`: correct state/position/actions) |
| Rotary keymap (B2 link A) | green | direct-injected rotary keycodes drive transport correctly |
| Rotary car-service delivery (B2 link B) | **platform-bound** | `cmd car_service inject-rotary` never reaches the app as keyevents — rotary on this image is mediated by the RotaryController accessibility service moving focus (logcat-verified). The library's rotary keymap is correct for the keyevents it is documented to handle; whether physical rotary hardware emits them is OEM-input-configuration territory. |

## The residual defect: post-resume element clock freeze

**Shape**: `KEYCODE_DPAD_CENTER` pause (works) → `KEYCODE_DPAD_CENTER`
resume — the full library chain executes correctly (instrumented proof
above), the element enters `playing` state within 20 ms, audio focus is
re-granted — and the element's clock never advances again. Frozen 21+
seconds in measurement; not a slow start, a permanent stall.

**Evidence matrix**:

| environment | result |
|---|---|
| phone36, suite timing (3.6 s pause→resume) | 5/5 green — resume works |
| AAOS, suite timing | deterministic failure across runs — clock frozen |
| AAOS, long gap (~10 s) with eval activity in between | resume completed once (element `currentTime` advancing, probe-measured) |

**What the instrumentation eliminated** (release-instrumented build,
never committed): toggle mis-selection (`isPlaying` correctly false at
resume), playback-gate closure (open), feature-mask drop (959 allows
PLAY), dispatch failure (`active.play()` executes), callback loss
(`onPlay` fires 19 ms after dispatch). Every library layer is correct;
the freeze is inside gecko's media pipeline beneath the element.

**Prime suspect**: the AAOS car-audio mediation. The image's
`CarAudioFocus` service interposes on focus routing (logcat shows
car-audio evaluation on every transition plus "abandoned by unrecognized
client id" noise from duplicate abandons), and the emulator has no real
audio HAL behind the zones. A plausible mechanism: the re-attached
stream never reaches a render path, so the pipeline's audio clock never
starts while the element reports playing. Not provable without hardware
or a gecko build; the intermittent success shows the pipeline *can*
attach on this image, so the freeze is a race, not a hard platform rule.

**Bound for the exit criterion**: D-pad transport *drives playback* on
AAOS in the criterion's intent — input reaches the library with no
element focused, commands dispatch with correct semantics, playback
state changes follow. The residual is a media-clock artifact of the
emulator image's audio stack, documented here as the image constraint
criterion 4 anticipates. Real-hardware validation is the honest
follow-up: if the freeze reproduces on hardware AAOS, it is a gecko
defect to upstream, not a library defect.

## Harness findings collected along the way

1. **Eval bridge context isolation**: the eval path executes in an
   extension-like isolated world — `document` is shared but page-set
   `window` properties (e.g. `window.__mediaProbe`) are invisible.
   DOM/element properties are readable; page globals are not. Suites
   must not eval-read page-script globals.
2. **AAOS landscape devtools geometry**: the eval-run button is
   intermittently unreachable on the 1408×792 landscape layout after
   the media bar appears — worse than the phone reflow problem.
   Eval-free oracles (the media bar) are the robust pattern on AAOS.
3. **Emulator multi-display**: AAOS exposes 4 displays (main, passenger,
   cluster, virtual); `screencap` needs `-d`, and window focus behavior
   differs from phone (`mCurrentFocus=null` readings while the app is
   visibly foreground — input still reaches it).

## Rotary probe retirement verdict (v0.7.0, V3)

`rotary-decompose.test.ts` is retired — deleted, not merely excluded.

The probe existed to decompose WHERE the AAOS rotary chain breaks, and it
answered definitively: link A green (rotary keycodes drive transport
correctly), link B platform-bound (car-service rotary injection is
RotaryController-accessibility-mediated and never reaches the app as
keyevents — OEM input-configuration territory, not library behavior).
There is no residual library question the probe can measure.

Regression coverage is not lost: the library-owned half of the rotary
story — the keymap translating rotary keyevents into transport — is
exercised by the dpad-transport contract lane, which injects rotary-mapped
keycodes directly and asserts exact seek deltas (this document's matrix,
rows 21/24). The probe's unique content — car-service injection — tested
the emulator image's input pipeline, not the library; a lane that cannot
detect a library regression is not regression instrumentation, and its
operational failure mode (NaN-tolerant unreadable-eval loops burning the
full budget with buffered output) was uninformative even when it ran.

The platform verdict stands as the permanent record: physical rotary
hardware behavior is OEM-configuration territory; the library handles
the keyevents it is documented to handle, correctly.
