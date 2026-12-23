# Kiosk fleet-control hardening (D1/D2)

Guidance for U3-shaped hosts: fleet-controlled displays looping signed
content, operated through a remote management channel. Two contracts —
the command channel and the content-trust boundary — with the security
posture explicit in both.

## D1 — Remote command channel

**The contract:** operators drive the same imperative API the physical
keys use. There is no second control plane. Every transport surface
converges on the same code path:

```
dpad/rotary keys ──┐
platform media keys ├─→ media transport dispatch ─→ GeckoMediaSessionController
voice transport ───┤        (one implementation)
remote operator ───┘         imperative ref API: mediaPlay/Pause/Stop/
   (management channel)      mediaSeekTo/SeekBy/Next/PreviousTrack
```

Because the remote path and the physical path are the same methods with
the same rejection taxonomy, operator behavior is identical across input
paths — including failure shape. A `PLAYBACK_RESTRICTED` rejection reaches
the remote operator exactly as it swallows a physical key.

### Channel shapes hosts wire

The library terminates at the imperative surface; the transport between
your management plane and the device is yours. Observed shapes:

1. **MDM-pushed command files / polling** — the kiosk app polls its
   management endpoint on an interval and maps received commands onto ref
   calls. Simple, firewall-friendly, seconds-scale latency. Command
   acknowledgement matters: log the resolution/rejection of each
   imperative call back to the management plane or you are flying blind.
2. **Persistent socket (WebSocket / MQTT)** — sub-second latency for
   interactive operation. Keep the socket client in a separate process or
   isolate its lifecycle from the GeckoView process: a management-channel
   crash must not take playback down, and vice versa.
3. **Platform media session as the channel** — for head-unit shapes,
   transport can arrive over the car's media center without any custom
   channel at all. `interceptedMediaCommands` is the host override point
   when the platform default is wrong for the product.

### Security posture — explicit

- **No eval.** The command channel must never carry JavaScript.
  `evaluateJavaScript` exists for trusted host logic, not for transporting
  operator commands — a management-plane compromise must not become
  arbitrary script execution inside every kiosk in the fleet. Everything
  an operator legitimately needs exists as a typed imperative method.
- **No new attack surface.** The library adds no listener, no open port,
  no IPC endpoint for remote control. Hosts wire their own channel inside
  their own trust boundary; the library's surface stays exactly as large
  as it was. Audit the channel you add, not the library — but also: the
  command surface your channel exposes is only as safe as your
  authentication. An unauthenticated fleet-command socket is a
  remote-content-defacement vulnerability with extra steps.
- **Validate at the boundary.** Imperative methods reject inapplicable
  calls with typed errors (`MEDIA_INACTIVE`, `PLAYBACK_RESTRICTED`, …).
  The correct channel design forwards commands verbatim and reports
  rejections verbatim — do not pre-filter by caching playback state in the
  management plane. State cached at a distance is state that lies.

## D2 — Signed-content guidance

### What the library enforces (and will keep enforcing)

- **Scheme allowlists** on `loadUrl`/`setSource`: only `http`, `https`,
  `about`. `javascript:`, `data:`, `file:`, `content:`, `blob:` are
  silently dropped — a command channel or QR-scan path cannot smuggle a
  `javascript:` URL into the view.
- **Path/scheme validation** in the `onLoadRequest` navigation gate.
- **WebExtension install path validation** — extension assets must be
  packaged, not fetched.
- Runtime flags locked at init: the sandbox posture is not mutable
  after runtime start.

These are *transport and injection* controls. They decide what may load.
They say nothing about *whether the content that loaded is the content
you intended*. That is the host's job.

### What hosts must own

**Signature verification is content policy, not transport security.**
TLS authenticates the server, not the content version. The kiosk threat
model that matters is usually: content-management-system compromise or
operator error pushes wrong/malicious media to the fleet, validly signed
at the transport layer. Defenses, in increasing order of fleet-worthiness:

1. **Manifest-pinning** — the fleet does not browse; it plays what the
   signed content manifest says. The manifest (URL list + content hashes +
   expiry + monotonic version) is signed with the fleet key; the device
   verifies signature and version before loading anything. Compromised
   CMS can at worst withhold updates.
2. **Key rotation design up front** — rotation is where fleet crypto
   dies. Publish the next key inside the currently-signed manifest
   (key-chain-of-trust), keep the old key valid for exactly one rotation
   window, and treat devices that miss two consecutive rotations as
   requiring re-provisioning — not as silently-updatable. Never implement
   "download the new key from the same channel the old key protects"
   without the chain-of-trust wrapper: that is the single most common
   fleet-crypto self-own.
3. **Expiry and fail-closed behavior** — content manifests expire; an
   expired manifest means loop the last-known-good or blank, never
   "keep playing whatever is there". Decide the failure aesthetic per
   deployment, but decide it: the worst outcome is stale branded content
   playing forever because the update channel died silently.
4. **Fetch path** — GeckoWebExecutor-style off-session fetch is a v1.x
   evaluation item (PRD §9); until then, verification happens at manifest
   level and content loads go through the normal navigation path with its
   existing allowlists. Do not bolt a parallel fetcher onto the view.

### The boundary in one sentence

The library guarantees *how* content loads; the host must guarantee
*what* loads — and the moment a fleet signs its manifest and verifies it
before every load, the CMS-compromise blast radius collapses to a
withheld update rather than a fleet-wide defacement.
