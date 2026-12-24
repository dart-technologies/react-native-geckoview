# Advanced Usage Guide

This guide covers advanced features of `react-native-geckoview` including
Web Extensions, custom prompt handling, security configuration, and
performance optimization.

## 1. Web Extensions

GeckoView supports standard WebExtensions (similar to Chrome/Firefox
extensions). This allows you to inject scripts, modify content, and
communicate between the web page and React Native.

### Installation

Extensions must be packaged as `.xpi` files or a directory containing
`manifest.json`.

1.  **Place extension assets** in `android/app/src/main/assets/`.
2.  **Pass the relative asset path** to `installWebExtension`. The library
    resolves it against the APK's `assets/` via `resource://android/assets/<path>`.
3.  **Path validation applies**: `../`, URL-encoded traversal (`%2e`, `%2f`,
    `%5c`), null bytes, backslashes, and absolute paths are rejected — the
    promise rejects with `INVALID_ASSET_PATH`.

```javascript
import { useRef, useEffect } from 'react';
import GeckoView from 'react-native-geckoview';

function ExtensionBrowser() {
  const geckoRef = useRef(null);

  useEffect(() => {
    (async () => {
      try {
        // Relative to assets/ — the library prepends resource://android/assets/
        await geckoRef.current?.installWebExtension('extensions/my-extension');
      } catch (e) {
        console.warn('Extension install failed:', e); // INVALID_ASSET_PATH or native error
      }
    })();
  }, []);

  return <GeckoView ref={geckoRef} source={{ uri: 'https://example.com' }} />;
}
```

### Update-prompt gate

The runtime installs a `WebExtensionController.PromptDelegate` that:
- Denies installs of extension IDs not on the library's allowlist.
- Denies updates that request new permissions or origins (closes the
  "compromised-upstream-bump" attack).

If you need to add a new bundled extension, update `allowedExtensionIds`
in `GeckoRuntimeManager.kt` AND ship a signed update channel — the gate
does not accept arbitrary installed extensions by design.

### Messaging

Communication between the extension and React Native uses the `nativeMessaging` API.

**In Extension (`background.js` or content script):**
```javascript
const port = browser.runtime.connectNative('react_native_geckoview');

// Send message to React Native
browser.runtime.sendNativeMessage('react_native_geckoview', { type: 'greeting', content: 'Hello from Extension' });

// Receive message from React Native
port.onMessage.addListener((message) => {
  console.log('Received from RN:', message);
});
```

**In React Native:**
```javascript
<GeckoView
  ref={geckoRef}
  onWebExtensionMessage={(event) => {
    console.log('Extension says:', event.nativeEvent.message);
  }}
/>

// Send message to a connected extension port in this session
await geckoRef.current?.sendWebExtensionMessage(
  'my-extension@example.com',
  JSON.stringify({ type: 'update', data: 'New data' })
);
```

**Payload contract.** The message must serialize to a single JSON object —
the extension's `port.onMessage` observes exactly that object. Payloads are
validated before sending and invalid shapes reject with
`INVALID_WEB_EXTENSION_MESSAGE`; the constraint exists because GeckoView's
transport conversion is lossy for exactly these shapes, and the library
refuses them rather than deliver corrupted data:

- no trailing content after the closing brace (trailing whitespace is fine)
- arrays must be null-free — the transport *skips* null elements and
  primitive-array slots keep their zero default (`[1, null]` would arrive
  as `[1, 0]`: silent corruption)
- arrays must be homogeneous in element kind (all-numeric, all-boolean,
  all-string, or all-object) and non-nested
- numeric arrays must be uniformly integral or uniformly fractional —
  mixed precision is refused even where the transport could widen it,
  because which Java type a JSON number lexes to is a magnitude lottery
  the host cannot control; if you need mixed-precision numeric arrays,
  send strings and parse in the extension

### D-pad Media Transport (Android TV / AAOS remote control)

`transportKeyMap` makes remote-control transport keys work regardless of
where page focus sits: while media is active, mapped keys are consumed
before page dispatch and executed as media transport — the same path
platform media keys travel, so the playback-restriction gate applies
unchanged. While nothing plays, every key passes through untouched —
center stays the page's activation affordance exactly when it should.

```jsx
<GeckoView
  ref={geckoRef}
  source={{ uri: 'https://example.com' }}
  transportKeyMap={{
    dpadCenter: 'togglePlayPause',
    enter: 'togglePlayPause',
    dpadLeft: 'seekBack',
    dpadRight: 'seekForward',
  }}
/>
```

**Keys** (semantic names — Android keycodes never cross the bridge):
`dpadCenter`, `enter`, `dpadUp`/`Down`/`Left`/`Right`, `navigateNext`/
`navigatePrevious` (rotary rotation keycodes), `nudgeUp`/`Down`/`Left`/`Right`
(rotary nudges). Rotary note: the keycodes are correct and device-verified,
but whether rotation *delivers* them depends on the platform's input
configuration — stock AAOS consumes rotation for rotary focus navigation
rather than emitting keyevents. See `docs/DESIGN-dpad-transport.md`. **Verbs**: `togglePlayPause`, `play`, `pause`, `stop`,
`seekForward`, `seekBack`, `nextTrack`, `previousTrack`. Unknown keys or
verbs are dropped with a warning — a malformed map degrades to fewer
interceptions, never a crash. Empty/absent map disables the feature
entirely.

**Seek semantics**: `seekForward`/`seekBack` seek ±10 s relative to the
current position (the TV-platform convention). They are implemented over
the absolute-seek primitive because Gecko's native relative-seek dispatch
is a dead end — page-specific increments and chapter semantics are
unreachable through Gecko. Execution extrapolates the published position
with pause-aware anchoring, so seeks stay correct across long playback,
pause/resume cycles, and hold-to-seek repetition even when GeckoView's
position-state republication lags. See `docs/DESIGN-dpad-transport.md` §2a.

**Focus requirements — read this before it "doesn't work".** Interception
lives in the view's key dispatch, so keys must *reach* the view. In the
dominant TV/AAOS embedding (fullscreen or near-fullscreen browser surface)
the view holds Android focus and nothing further is needed. In
chrome-heavy layouts (toolbars, inputs), Android focus usually sits in the
chrome and keys never arrive — forward them at the activity instead:

```kotlin
override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    if (GeckoTransportView.dispatchKeyEventToActiveView(event)) return true
    return super.dispatchKeyEvent(event)
}
```

The forward evaluates only the interception half — unconsumed keys proceed
through normal dispatch exactly as if forwarding did not exist. The
example app wires this in its `MainActivity` as the reference integration.

**Spatial-navigation composition**: if you run the spatial-navigation
extension, prefer mapping `dpadCenter`/`enter` only and leaving the
directional cluster to navigation — seek keys and focus movement are a
product decision only the host can make.

### Spatial Navigation (Android TV / D-pad)

For Android TV, Automotive (AAOS), and other D-pad-driven surfaces, the
the spatial-navigation-geckoview extension provides
focus management, directional navigation, and D-pad-center activation
inside the rendered page. Use extension **3.2.0** — a security-hardening
release: budget-bounded DOM scans everywhere (no unbounded
`querySelectorAll` on page-controlled DOM), runtime schema validation of
the native IPC boundary, and the native-messaging content script limited
to top-level frames. Older pins expose exactly the attack surface a
hostile page would reach for.

**Bundling.** Place the extension's `manifest.json`, `spatial_navigation.js`,
and `background.js` under the host app's
`android/src/main/assets/spatial_navigation/`, then install it after mount:

```javascript
await geckoRef.current?.installWebExtension('spatial_navigation');
```

**Built-in bridge.** The extension relays to a native-messaging app id that
is pinned to `flutter_geckoview` and cannot be reconfigured from the host.
This library registers its message delegate under **both**
`react_native_geckoview` and `flutter_geckoview` (see
`WebExtensionController.NATIVE_APP_IDS`), so the extension's two host-facing
messages work out of the box with no glue code:

- `simulateClick` — D-pad center synthesizes a touch/click at the focused
  element's coordinates.
- `focusExit` — when focus leaves the page boundary, fires the
  `onFocusExit` prop (`{ direction: 'up' | 'down' | 'left' | 'right' }`) so
  the host can move focus to native UI.

```javascript
<GeckoView
  ref={geckoRef}
  source={{ uri: 'https://example.com' }}
  onFocusExit={(e) => moveNativeFocus(e.nativeEvent.direction)}
/>
```

**Runtime configuration without page injection.** Hosts configure the
extension at runtime over the trusted native-messaging channel — the same
channel `simulateClick`/`focusExit` arrive on — rather than by injecting
page scripts. Send a `configUpdate` through the library's extension-message
API once the extension is installed:

```javascript
await geckoRef.current?.sendWebExtensionMessage(
  'spatial-navigation@geckoview.dev', // the extension's manifest id, not the asset path
  JSON.stringify({
    type: 'configUpdate',
    config: { boundaryScrollBehavior: 'exit' },
  }),
);
```

Payloads are revalidated, deep-merged one level for nested objects, and
scan-affecting keys trigger a bounded focusables rescan, so updates take
effect immediately — there is no ordering race against page scripts,
because no page script is involved. This is the supported path;
`window.spatialNavConfig` injection remains only for pre-extension
initialization ordering edge cases described in the extension's own docs.

**3.0.x → 3.1.0 migration.** In 3.1.0, `boundaryScrollBehavior` defaults to
`'scroll'` (it was `'exit'` in 3.0.x). If you relied on boundary `onFocusExit`
events to hand focus back to native UI, restore the old behavior with a
`configUpdate` as above.

**Legacy title signal (pre-3.x extensions only).** spatial-navigation 3.x
signals focus exit over the trusted native-messaging channel above. Extensions
older than 3.x instead rewrote `document.title` with a `__FOCUS_EXIT__:`
prefix — a channel any web page can write to. That fallback is **off by
default**: a page could otherwise forge the trusted signal and steer host
focus at will. If you are pinned to a pre-3.x extension, opt in explicitly
before the first mount and plan the upgrade. **The option is deprecated and
removal is scheduled for the v1.x window** — migrate to a 3.x-or-later
extension rather than building new integrations on it:

```javascript
import { configureGeckoViewSecurity } from 'react-native-geckoview';

await configureGeckoViewSecurity({ allowLegacyTitleFocusExit: true });
```

**Retire any prior Expo config plugin.** The `simulateClick`/`focusExit`
bridge is now built into this library. If a host app previously patched the
library with an Expo config plugin that injected this behavior (or overwrote
`WebExtensionController.kt`), **retire that plugin** — leaving it enabled will
clobber the built-in bridge.

---

## 2. Custom Prompt Handling

By default, `react-native-geckoview` does not show native Android dialogs for `alert()`, `confirm()`, or `prompt()`. You must implement the UI in React Native.

### Implementation Pattern

Use a state-driven approach to show React Native Modals or Alerts.

```javascript
import { Alert } from 'react-native';

function Browser() {
  const geckoRef = useRef(null);

  const handleAlert = (event) => {
    const { promptId, message } = event.nativeEvent;
    Alert.alert('Page Alert', message, [
      { text: 'OK', onPress: () => geckoRef.current?.resolvePrompt(promptId, true) }
    ]);
  };

  const handleConfirm = (event) => {
    const { promptId, message } = event.nativeEvent;
    Alert.alert('Confirm', message, [
      { text: 'Cancel', onPress: () => geckoRef.current?.resolvePrompt(promptId, false) },
      { text: 'OK', onPress: () => geckoRef.current?.resolvePrompt(promptId, true) }
    ]);
  };

  return (
    <GeckoView
      ref={geckoRef}
      onGeckoAlert={handleAlert}
      onGeckoConfirm={handleConfirm}
      // ...
    />
  );
}
```

### HTTP Authentication

Handle `onGeckoAuth` to support Basic/Digest authentication. The username and
password are passed as the 4th and 5th positional arguments to `resolvePrompt`
— the signature is `resolvePrompt(promptId, confirm, text?, username?, password?)`.

```javascript
const handleAuth = (event) => {
  const { promptId, authOptions } = event.nativeEvent;
  // Show login modal...
  // On submit:
  geckoRef.current?.resolvePrompt(promptId, true, undefined, 'user', 'pass');
};
```

---

## 3. Security configuration

### URL allowlist on `loadUrl` / `setSource`

Only `http`, `https`, and `about` schemes reach the session. `javascript:`,
`data:`, `file:`, `content:`, and `blob:` are silently dropped. If your app
forwards any user-controlled URL (deep link, QR scan, paste handler) to
`loadUrl`, this protects you from trivial XSS — but you should NOT rely on
the drop being silent if UX requires notifying the user. Validate upstream.

### Navigation gate (`onLoadRequest`)

The library registers `onLoadRequest` and `onSubframeLoadRequest` handlers
that:
- Allow `http`, `https`, `about`.
- Deny `javascript:`, `data:`, `file:`, `content:`, `blob:` (all frames).
- Route `intent://` top-frame navigations to the sanitized dialog flow
  (subframes can never trigger `intent://` — attacker frames can't
  silently launch external apps).
- Deny top-frame `market:` and `geo:` navigations and ask before opening the
  Play Store or a maps app; Play Store and maps web URLs ask the same way.

No hook is currently exposed to override this from JS. If you need a
custom navigation policy, fork the library or file an issue.

### Intent-URI sanitization

When a page navigates to `intent://...`, the library parses via
`Intent.parseUri(URL, URI_INTENT_SCHEME)` and then:
- Clears `selector` and `component` (prevents hijacking to a specific receiver).
- Masks `FLAG_GRANT_{READ,WRITE,PERSISTABLE,PREFIX}_URI_PERMISSION` (prevents
  attacker-initiated URI grants).
- Removes `CATEGORY_DEFAULT`, adds `CATEGORY_BROWSABLE`.
- Rejects intents whose `data` scheme is anything other than `http` or `https`.

Custom-scheme intent payloads are denied by default. If your app needs one,
add a narrow allowlist in native code instead of forwarding arbitrary schemes.

### Runtime security options

Security-sensitive runtime features are off by default. Configure them before
the first `GeckoView` mount:

```typescript
import { configureGeckoViewSecurity } from 'react-native-geckoview';

await configureGeckoViewSecurity({
  allowDrm: false,
  allowAutoplay: false,
  enableConsoleOutput: false,
});
```

Set `allowDrm` only when the app needs Encrypted Media Extensions. Set
`allowAutoplay` only when drive-by playback is intended. `enableConsoleOutput`
only affects debug builds; release builds keep page console output out of
logcat.

When the runtime starts, the library sets these Gecko prefs through GeckoView's
`GeckoPreferenceController` (default branch, re-applied on every launch):

| Pref | Default | With opt-in |
|---|---|---|
| `media.autoplay.default` | `5` (block audible and inaudible) | `0` with `allowAutoplay` |
| `media.geckoview.autoplay.request` | `true` (blocked autoplay reaches `onPermissionRequest` as `autoplay_audible` / `autoplay_inaudible`) | `false` with `allowAutoplay` |
| `media.eme.enabled` | `false` | `true` with `allowDrm` |

Gecko has no command-line pref switch, so earlier builds that passed these as
`--setpref=` runtime arguments never applied them.

### Content-process sandbox

All builds run with GeckoView's default content-process sandbox. The library
passes no command-line arguments to Gecko, so no sandbox-disabling switch can
reach it.

Do NOT add sandbox-disable flags without understanding the trade-off: removing
the sandbox means any Gecko RCE gains full app-context code execution.

### Extension signature verification

Signature verification is ON by default at the runtime level. Bundled
extensions installed via `installWebExtension(<assetPath>)` use
`WebExtensionController.installBuiltIn`, which bypasses the signature check
for APK-packed `resource://` URIs by design. Do NOT re-enable
`xpinstall.signatures.required=false` — the library's current posture
assumes it stays ON.

---

## 4. Media playback and platform integration

The library bridges the page's [Media Session API](https://developer.mozilla.org/en-US/docs/Web/API/Media_Session_API) both ways: page state flows out to JavaScript and to a platform media session, and platform transport (media keys, launcher widgets, voice) flows back in, feature-gated by what the page declares.

### What the page publishes — `onMediaSessionAction`

Every media event arrives on the view's `onMediaSessionAction` with an `action` field:

| action | payload | when |
|---|---|---|
| `activated` / `deactivated` | — | a media session element comes up / goes away |
| `play` / `pause` / `stop` | — | playback state transitions |
| `metadata` | `title`, `artist`, `album` | the page publishes `MediaMetadata` |
| `positionstate` | `position`, `duration`, `playbackRate` (seconds) | position-state transitions — evented, never polled |
| `features` | `features` bitmask + `canPlay` … `canPreviousTrack` booleans | the page's declared action handlers change |
| `transportcommand` | `command`, `positionMs` (seekto only) | a platform-originated transport command arrived |

State is tracked per media session inside the page, not per view: a page with several media elements reports each element faithfully, and one element pausing can't hide another's state.

**Page-published artwork is never bridged, and no artwork signal exists — deliberately.** GeckoView decodes page-published artwork through `Image.getBitmap`, which fetches the artwork URL with the *system principal* — outside the page's network and local-resource restrictions. Invoking it would let any playing page use the host as a confused deputy for privileged loads, so the library never calls it. That decode is also the *only* inspection the `Image` API offers, and GeckoView constructs the artwork wrapper even for empty collections — which means no honest availability signal is implementable, and none is reported. Page-published artwork will only ever be bridged if GeckoView grows a document-principal fetch. What exists instead is the host-supplied override below.

### Host-supplied artwork — `setMediaArtwork` / `clearMediaArtwork`

Artwork for the platform surface (lock screen, launcher, car media center) is **host-supplied trusted input**:

```typescript
// Unguarded: applies to whatever is active now.
const { applied } = await geckoRef.current?.setMediaArtwork({
    uri: 'file:///path/to/catalog/artwork.png',
});

// Guarded: binds by track identity — the catalog-host flow.
await geckoRef.current?.setMediaArtwork({
    uri: 'https://cdn.myapp.com/art/8721.jpg',
    guard: { title: 'Track Title', artist: 'Artist' },
});

await geckoRef.current?.clearMediaArtwork();
```

**THE TRUST CLAUSE — the entire security posture of the feature: the uri must be host-controlled.** Bytes are fetched and decoded with your app's principal. If you pipe page-derived artwork URLs into this surface you have rebuilt the exact confused deputy the page-artwork path was removed for — with your process's permissions behind the fetch. Source artwork from your own catalog, keyed by the text metadata, the same way you key everything else about the track.

The binding contract (full rationale in `docs/DESIGN-artwork-override.md`):

- **Artwork drops to none at every track boundary** — any `metadata` event, activation, or deactivation, no exceptions and no latching. Wrong artwork is worse than no artwork, and publisher-controlled strings cannot be diffed honestly. The intended flow is to re-supply riding the `metadata` action event, exactly what the example app does — the drop and the re-supply land in the same event turn, so the user never sees the gap.
- **The guard binds by identity.** Every supplied field must exact-match (case-sensitive) the current metadata or the artwork is not applied. Mismatch never means wrong artwork — it means no artwork.
- **Guards enable pre-supply.** If the guard doesn't match yet, the supply pends for exactly one metadata event: a catalog host advancing its own playlist can supply the next track's artwork before the publisher's metadata lands, and it applies the instant the matching event arrives — zero flicker. A mismatching event drops the pending supply entirely; supplies never wait longer than one event.
- **Unguarded supply requires active media** — it binds to "whatever is playing now", and with nothing playing there is no now (`MEDIA_INACTIVE`).
- **Unguarded supply expires with its track.** Resolution is async and the track context can move while bytes load. An unguarded supply whose track context changed before the load finished rejects with `ARTWORK_STALE` — applying it would install the old track's image on the new one, and wrong artwork is always worse than no artwork. Guarded supplies never expire this way: the guard re-evaluates fresh at apply time and is correct at any delay. In practice the reference re-supply flow is immune — the next `metadata` event is also the next re-supply trigger.
- **A failed supply is a no-op, never a clear.** If resolution or validation fails, previously applied or pending artwork is untouched — the rejection is the whole effect. This is deliberate: in the re-supply flow a transient network failure must not strip working artwork, and flicker-free failure beats fail-empty fidelity. If your product wants nothing rather than the previous artwork after a rejection, call `clearMediaArtwork()` yourself — the library provides the primitive, the host composes the policy.
- **Operations apply in submission order.** Supplies and clears serialize through one executor, so a clear can never be overtaken by a still-loading earlier supply — the end state is always what the host's last operation intended.
- Input is `content://`, `file://`, or `http(s)://`, bounded at 1 MiB compressed, dimension-capped at 2048px, and validated as an image whose pixels actually decode — corrupt or truncated bodies are rejected (`ARTWORK_NOT_AN_IMAGE`), not passed downstream as unrenderable successes. Redirects never follow an https→http downgrade. Every failure degrades to no artwork with a typed rejection (`ARTWORK_INVALID_URI` / `ARTWORK_READ_FAILED` / `ARTWORK_FETCH_FAILED` / `ARTWORK_TOO_LARGE` / `ARTWORK_DIMENSION_EXCEEDED` / `ARTWORK_NOT_AN_IMAGE` / `ARTWORK_STALE`). Resolution runs off both the UI and native-modules threads.
- The platform surface carries the artwork as **bytes** (`artworkData`), never a uri — car media centers and SystemUI run in other processes, where your content-provider grants don't reach and their fetches are outside your control.

### Imperative control — the ref API

```typescript
await geckoRef.current?.mediaPlay();
await geckoRef.current?.mediaPause();
await geckoRef.current?.mediaStop();
await geckoRef.current?.mediaSeekTo(15000);  // ms, absolute
await geckoRef.current?.mediaSeekBy(5000);   // ms, signed — negative seeks back
await geckoRef.current?.mediaNextTrack();
await geckoRef.current?.mediaPreviousTrack();
await geckoRef.current?.mediaSkipAd();
```

All eight reject when no media session is active, and ride the exact control path platform media keys use — including the page-feature gate: a command the page never declared a handler for does not execute (the promise still resolves; the command is a no-op). This is deliberate: kiosk and remote-management hosts drive paths identical to physical keys, so behavior can't diverge between input modes. GeckoView exposes no playback-rate setter — rate control is a page-side concern (`playbackRate` in the page, observable through `positionstate`).

`mediaSkipAd` deserves one paragraph of its own. The verb invokes **the publisher's own skip affordance** — the same "Skip Ad" action the page exposes to touch users — and the feature gate means it is inert for anything the publisher did not declare skippable. It is input parity for surfaces without precise pointing (D-pad, rotary, voice), never an ad blocker. The legal exposure lives entirely in *host automation patterns*, not the verb: invoking skip programmatically the instant `canSkipAd` flips true constructs an effective ad-stripper out of publisher-granted capability, and ad-network terms differ on whether automation-of-a-consented-action counts as circumvention. Hosts operating commercial ad-supported surfaces should review their network agreements before automating, and should log skip invocations for dispute auditability. The full mechanism analysis is in `docs/DESIGN-skipad-decision.md`.

### Platform transport inbound — and intercepting it

While media is active the library publishes a platform media session, so hardware media keys, steering-wheel controls, and voice transport route into the page automatically. Every inbound command is first emitted as `transportcommand`, then executed — unless the host intercepts it:

```tsx
<GeckoView
  interceptedMediaCommands={['nexttrack', 'previoustrack']}
  onMediaSessionAction={(e) => {
    const { action, command } = e.nativeEvent;
    if (action === 'transportcommand' && command === 'nexttrack') {
      myPlaylist.advance();               // host-owned queue
      geckoRef.current?.mediaPlay();      // same control path as the key
    }
  }}
/>
```

An intercepted command never executes by default. Use this when the transport meaning belongs to the host (playlists, livestreams where "next" means a channel change) rather than the page.

### Audio focus

`handleAudioFocus` (see Session Management) interacts with the media bridge as expected: focus loss pauses playing media at the GeckoView layer, ducking mutes instead of pausing, and the platform session's state reflects the pause so lock-screen and launcher surfaces stay truthful. The library never auto-resumes after a focus loss — resumption is the page's or the host's explicit choice, matching the no-auto-resume rule of the AAOS playback gate.

### Vehicle UX restrictions (automotive)

On devices with `FEATURE_AUTOMOTIVE`, **playback starts disallowed** — a driver-distraction safety default. Enforcement is pause-preserve:

- Active media pauses when restriction activates; media that starts or resumes while restricted is paused straight back, through the same `MediaSession` control the transport commands use. Nothing injected, nothing evaluated.
- **Only playback is restricted.** Navigation, session binding, page load, eval, snapshots — all unaffected. Pages render normally; the frozen last frame is a static image. Sessions never close, views never unbind, no remount dance.
- Transport commands while restricted: platform-inbound (media keys, launcher) is swallowed; the imperative methods reject `PLAYBACK_RESTRICTED`.
- Lifting never auto-resumes. Compose the change event with `mediaPlay` if your deployment wants it.
- Enforcement is best-effort cooperative compliance: a page fighting the pause in a re-play loop wins eventually. WebAudio (`AudioContext`) has no media-session representation and is outside enforcement reach. **Muted inline video is too**: Gecko does not register inline video that started muted and stayed muted as a media session outside fullscreen or picture-in-picture, so the autoplay-muted pattern common on video-heavy pages has nothing for enforcement to pause. Visual distraction from muted moving content is your distraction-optimization certification domain (and the platform's activity-obscuring domain for non-DO apps), not the library's; video that later unmutes crosses into coverage the moment it becomes audible.

**The host contract**: on automotive, *you* wire the vehicle's UX-restriction state into the gate. Listening to `CarUxRestrictionsManager` is unprivileged; never read raw driving state — the restriction mapping varies by OEM and market. The example app is the reference integration (`CarUxRestrictionWiring.kt`): compile-time-only `useLibrary 'android.car'`, manifest `required="false"`, playback allowed exactly when distraction optimization is not required. Note AAOS already obscures non-distraction-optimized activities while driving — the gate is the content-level backstop for apps that remain visible, not the first line of defense.

```kotlin
// Native wiring (the normal deployment shape):
GeckoSessionManager.setPlaybackAllowed(allowed, GeckoSessionManager.SOURCE_HOST_NATIVE)
```

```typescript
// Or from JS — writes are attributed `host-js`:
import { setPlaybackAllowed, isPlaybackAllowed, addPlaybackRestrictionListener } from 'react-native-geckoview';

setPlaybackAllowed(true);
const allowed = await isPlaybackAllowed();
const unsubscribe = addPlaybackRestrictionListener(({ allowed, source }) => {
    // `source` attributes the write: 'host-native' | 'host-js' — the event
    // exists primarily so JS can react to native car wiring it didn't write.
});
```

The failure-honesty guarantee: when enforcement pauses media or swallows a transport command, a throttled release-visible warning logs — blank-white-silence is impossible by construction (pages render even while restricted). Per-display restriction policy (rear-seat screens unrestricted while the driver display restricts) is **not supported**: the gate is runtime-global, documented as a v1.x evaluation.

### Fullscreen — the cooperation contract

Fullscreen on GeckoView is **presentation, not layout**: gecko composes the fullscreen element at the session's own size and reports the state transition — it cannot resize your view hierarchy. The library's half is the truthful state pair plus the imperative exit; the visual expansion is host cooperation, and it is deliberately yours (design rationale in `docs/DESIGN-fullscreen-cooperation.md`).

```typescript
<GeckoView
    onFullScreen={(e) => setFullscreenActive(e.nativeEvent.fullscreen)}
    // ...
/>

// Imperative exit — wire BACK and any product-specific exit input here:
geckoRef.current?.exitFullscreen();
```

- **`onFullScreen`** fires on enter and on exit, with `fullscreen: true/false`. Enter can originate from the page (`element.requestFullscreen()` — subject to the platform's transient-user-activation requirement) or the media-element fullscreen control. Exits complete through the same event regardless of who initiated — page script, the imperative method, or gecko itself (e.g. media end) — so the host never tracks split brain.
- **`exitFullscreen()`** is a no-op when the session is not fullscreen; wire it without state bookkeeping if you prefer.
- The example app is the reference implementation: chrome hides when `fullscreenActive`, the flex layout expands the view naturally, and `BackHandler` exits fullscreen *before* any other back behavior — the Android/AAOS convention.

**Enforcement interaction**: when the vehicle playback gate closes (see above), active fullscreen exits — a frozen fullscreen frame is strictly worse than a frozen inline one, because the host chrome is hidden and the user has no visible escape. Exit uses gecko's own path, so the exit event pair completes normally.

**Honest boundaries**: immersive system-bar hiding is *not* part of this contract — it is activity-level chrome and belongs to the host regardless of what the library does. Picture-in-picture is a separate feature surface (C2 evaluation). And if your product wants fullscreen *without* visual expansion (kiosk layouts where the webview already fills the screen), the correct integration is to do nothing at all — the state pair is informational.

---

## 5. Performance Optimization

### Session Management

*   **Reuse Sessions**: Use `sessionKey` to persist state (cookies, history, cache) across component unmounts. This avoids expensive re-initialization. A page with a `sessionKey` keeps playing after its view unmounts. With `handleAudioFocus`, the library keeps handling the session's audio focus while no view shows it, until the session closes (`closeSession()`, `shutdown()` or the AAOS playback gate) or its content process dies: it holds focus while the page plays (taking it again if the page starts playing later) and pauses the page on a focus loss. A view that binds the same `sessionKey` carries that focus on without requesting it again, and gets `onMediaSessionAction` events `activated` and `play` for media already active or playing (not `metadata`, which isn't repeated). The carry-over is short when the remount also passes `source`: the view loads that URI into the pooled session, which stops the page's media, and the focus is given up as for any stop.
*   **Views without a `sessionKey`**: each gets a session of its own, under a key the library generates and no other view can bind. That session closes when React Native removes the view, as `closeSession()` would close it: the page and its media stop, its audio focus is given up, a `captureSnapshot` still saving rejects with `VIEW_NOT_FOUND`, and the snapshots saved for it are deleted. An `evaluateJavaScript` still pending rejects too: with `EVAL_BRIDGE_UNAVAILABLE` when its port disconnects, or `EVAL_TIMEOUT` after 10 s. StrictMode's double-invoked effects and a Fast Refresh that keeps state leave the view in place, so they don't close the session; a Fast Refresh that remounts the component closes it, and the remount gets a session of its own. A host that also calls `closeSession()` when the view unmounts needs no change: closing the same session twice is harmless, in either order. The close relies on React Native removing a native view only when its component unmounts, which is what React Native 0.88 does on Android with its default feature flags. With `useTraitHiddenOnAndroid` (which removes `display: none` views) or `enableViewCulling` turned on, React Native can remove and recreate the view of a component that stays mounted, and a view without a `sessionKey` then starts over in a new session: give such a view a `sessionKey`.
*   **Limit Concurrent Sessions**: Each `GeckoSession` consumes significant memory. Close a view's session with `ref.closeSession()`; `ref.shutdown()` tears down the runtime and every session in the process.
*   **Closed sessions stay closed**: sessions are created and opened only when a mounted view binds its `sessionKey`. After `closeSession()`, or once a view without a `sessionKey` unmounts, ref methods on that view never rebuild the session: `reload`, `goBack`, `goForward`, `stop`, `loadUrl` and `setUserAgent` do nothing, `evaluateJavaScript` rejects with `EVAL_BRIDGE_UNAVAILABLE` and `captureSnapshot` rejects with `VIEW_NOT_FOUND`. Remount the `GeckoView` (for example by changing its React `key`) to get a fresh session. A session GeckoView closed itself because its content process died is reopened when a view binds its `sessionKey` again, and loads that view's `source` afresh; see [Content-process crashes](#content-process-crashes).
*   **AAOS playback gate**: while the host has called `GeckoSessionManager.setPlaybackAllowed(false)`, every session is closed and the `sessionKey` and `source` props are dropped, not queued. `setPlaybackAllowed(true)` never reopens a session or resumes media, so remount the `GeckoView` once playback is allowed again.

### Content-process crashes

GeckoView closes a session itself when its content process crashes, or when the system kills it, often to reclaim memory. The view showing the session goes blank, and media that was playing stops; no `onMediaSessionAction` `pause` or `stop` is guaranteed to follow. The library gives up any audio focus it held for the session, then fires `onContentProcessGone` on that view, with `reason` `'crash'` or `'kill'`. A pooled session that no view shows fires nothing; the next view to bind its `sessionKey` reopens it.

The mounted view keeps the closed session, and `ref.reload()` doesn't bring the page back, because it goes to that closed session. Remount the view to recover, for example by changing its React `key`:

*   **Same `sessionKey`**: the pool reopens the session GeckoView closed (`GeckoSessionManager.ensureSessionOpen`), and the view loads its `source` afresh. The page's history and in-memory state are lost; cookies and the cache belong to the runtime, so they survive.
*   **Fresh `sessionKey`**: the view gets a new session. A view reads `sessionKey` only when it mounts, so this takes a remount too. A view mounted without a `sessionKey` gets a new generated key each time it mounts, so remounting it is always this case. Call `closeSession()` on the old view first, so the dead session doesn't stay pooled under the old key.

Don't call `closeSession()` and remount with the same `sessionKey` together. `closeSession()` reaches the UI thread by way of the native-modules thread, so it can close the reopened session after the new view has bound it: the view stays blank, and no event fires. The same goes for a `closeSession()` in an unmount cleanup, such as a `useEffect` cleanup, that runs during the remount.

A page that crashes its content process each time it loads fires the event again after every remount, so cap the deaths that come in a row, not those over the view's lifetime: an app that runs for days, as on a TV or in a car, sees the occasional low-memory kill.

```javascript
const MAX_IN_A_ROW = 3;
const IN_A_ROW_MS = 60_000; // a death later than this after the last starts a new count

function ResilientBrowser() {
  const [deaths, setDeaths] = useState({ mount: 0, inARow: 0, last: 0 });

  if (deaths.inARow > MAX_IN_A_ROW) {
    return <ErrorBanner message="This page keeps crashing." />;
  }

  return (
    <GeckoView
      key={deaths.mount} // a new key remounts the view
      sessionKey="main"
      source={{ uri: 'https://example.com' }}
      onContentProcessGone={(e) => {
        console.warn('Content process gone:', e.nativeEvent.reason); // 'crash' | 'kill'
        const now = Date.now();
        setDeaths((d) => ({
          mount: d.mount + 1, // the pool reopens "main" for the new view
          inARow: now - d.last < IN_A_ROW_MS ? d.inARow + 1 : 1,
          last: now,
        }));
      }}
      style={{ flex: 1 }}
    />
  );
}
```

### Rendering

*   **Hardware Acceleration**: Ensure your Android manifest enables hardware acceleration.
*   **Layer Types**: In some cases, setting `renderToHardwareTextureAndroid` on the container View can help with compositing.

### Memory Leaks

*   **Event Listeners**: Ensure you are not creating closures that hold onto `GeckoView` refs unnecessarily.
*   **Large Snapshots**: Avoid frequent calls to `captureSnapshot()` with high resolutions, as this creates large Bitmaps in memory. The capture runs on the UI thread and the PNG encode on a background thread; one save runs while one more waits, and a capture beyond that rejects with `SNAPSHOT_BUSY`. A save still in flight when its session closes rejects with `VIEW_NOT_FOUND`, or with `PLAYBACK_RESTRICTED` once the AAOS playback gate closes, and leaves no file behind. Closing a session, through `closeSession()`, `shutdown()`, the gate or the unmount of a view without a `sessionKey`, also deletes the snapshots saved for it: copy a snapshot you still need after its view unmounts.

---

## 6. Fabric (New Architecture)

`react-native-geckoview` **requires** the New Architecture (Fabric) on
React Native 0.85+. Paper is not supported.

### Verification

1.  Run the app (`yarn android`).
2.  Metro logs should include `Running "example" with {"fabric":true}`.
3.  If the component renders a red "GeckoView failed to render" panel,
    the codegen library didn't load — rebuild with `./gradlew clean`
    and ensure `newArchEnabled=true` is set in the consumer app (the
    flag is ignored by the RN Gradle Plugin but some downstream tools
    still read it).

### Troubleshooting

If you see "View config getter callback... must be a function":
*   Ensure the C++ library `libreact_codegen_geckoviewspec.so` is loading.
*   Check that `GeckoViewPackage` is added to your `MainApplication.kt` (though autolinking usually handles this).
