# Beta field-evidence capture

The beta soak's value is decided by whether field reports arrive triageable.
This page is the capture recipe: what to collect when behavior deviates, in
the order that maximizes diagnostic value per minute of effort. Paste the
result into the host friction log (or the issue tracker) verbatim — raw
captures beat narrated recollection every time.

## 1. The always-capture baseline

Any deviation report should include:

```
adb shell getprop ro.build.version.release    # OS version
adb shell getprop ro.product.model            # head-unit identity
adb shell dumpsys package <host.package> | grep versionName   # host build
```

plus the library version from the host's `package.json` lockfile entry for
`react-native-geckoview` and — if known — the GeckoView version pin in effect
(`versions.json` or the host's `geckoviewVersion` override).

## 2. Logcat capture — the core instrument

The library emits release-visible warnings through stable logcat tags. Debug
output is compiled out of release builds, but every *drop-path* — a command
that could not be delivered, a permission decision, a lifecycle anomaly —
logs at warn level exactly so field diagnosis survives release builds.

Capture with a wide net, then trim:

```
adb logcat -d -v threadtime \
  GeckoMediaLibrarySvc:W MediaDelegate:W GeckoSessionManager:W \
  GeckoViewModule:W GeckoRuntimeManager:W GeckoNavDelegate:W \
  WebExtensionController:W GeckoLibraryPlayer:W GeckoViewManager:W \
  AndroidRuntime:E \*:S > capture.txt
```

For transport-class issues (media buttons, voice commands not landing),
add the platform's own media routing:

```
adb logcat -d | grep -iE "MediaSession|MediaButton|MediaBrowser|MediaController" > transport.txt
```

**Capture promptly.** Logcat is a ring buffer — on a busy head unit the
evidence window is minutes, not hours. Capture first, reproduce second.

**Review before posting.** Captures can carry user data — voice queries,
URLs with embedded session state, the host's own logging. The library
redacts user utterances from its own release-visible warnings, but the
host app and the platform owe no such guarantee. Read the capture once
with fresh eyes before it goes anywhere public; redact what identifies
users, then post. A capture with holes is still evidence; a privacy leak
is not repairable.

## 3. Symptom-specific evidence

| Symptom | What matters most | Capture |
|---|---|---|
| Voice/platform transport ignored | Whether the command reached the library at all | `MediaDelegate` drop-path warnings — `transport <verb> dropped: no active media session` means the session never activated; silence means it never arrived (platform routing problem, not library) |
| Playback won't start | Autoplay gating vs pipeline failure | Permission events in the host's own log + whether the element's `play()` promise rejected with `NotAllowedError` |
| Media center doesn't list/browse the app | Recognition state | `adb logcat -d \| grep -i MediaSource` — `Skipping MBS` / `No opt-in info found` lines name the exact gate that rejected the service |
| Session state lost across process death | Capture/restore cadence mismatch | The host's own capture-cadence log; library-side there's nothing to capture — the primitives are host-choreographed by design |
| ANR / frozen UI | Main-thread contention | `adb shell ls /data/anr/` then pull the matching `traces` file — the FGS-contract class of failure is only visible there |

## 4. The playback-state snapshot

For anything media-shaped, the platform's view of the session is decisive
ground truth about what actually registered:

```
adb shell dumpsys media_session | grep -A 6 <host.package>
```

A session that exists here but ignores transport localizes downstream of
registration. A session absent here while audio is audible localizes to
activation never completing — the single most valuable one-line discriminator
in the field.

## 5. What makes a report triageable

- **The discriminator answer, not just the symptom.** "Voice play doesn't
  resume" is a symptom; "voice play doesn't resume AND `dumpsys media_session`
  shows the session active AND no `MediaDelegate` drop warning appears" is a
  localization.
- **Timing anchors.** Even approximate — "started within a minute of boot" vs
  "after hours of uptime" separates cold-start races from decay-class issues.
- **Reproducibility honesty.** "Happens every time" vs "seen twice in a week"
  changes the investigation shape completely; intermittent is data, not an
  admission of weakness.

## 6. Known-signatures appendix — check here first

Before writing up a report, check it isn't a documented shape:

- **Play-resume asymmetry** (beta item 2.4): pause reaches playback but
  transport-play doesn't resume — this is the known open cell the soak is
  measuring. Report the *physical-unit* observation (works / reproduces) —
  that single bit is the decision input.
- **Media-center browse skipping on emulators** is documented emulator
  behavior; physical-head-unit observations are the missing evidence, same
  shape as above.
- Emulator establishment flake (autoplay racing) does not apply to physical
  hardware — if playback establishment is flaky on a physical unit, that IS
  reportable product evidence, not noise.
