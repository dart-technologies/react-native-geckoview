# Design — Media library scaffold (browse trees + deep links)

**Status:** design record for the v0.6.0 B-workstream · **Depends on:**
PRD §5 v1.0 entry criteria (D3), E1 freeze discipline · **Audience:**
hosts exposing content to launchers (AAOS media surface, voice assistant)

## 1. Why this exists

The v0.3.0 platform bridge publishes playback *state* to the platform —
launchers see what is playing and can drive transport. What they cannot do
is **initiate** anything: there is no browse tree for a launcher to render,
and no path for a launcher tap or voice request to reach playback. PRD D3
makes both mandatory for v1.0. This document fixes the architecture before
the implementation, because the scaffold/host boundary is freeze-sensitive
surface (E1): once hosts subclass it, the shape is pinned.

## 2. The impedance mismatch that shapes everything

Media3's `MediaLibraryService` model assumes the session's **player renders
media items**: the launcher sends `setMediaItems`+`play`, the player loads
the item's URI, playback happens inside the player. Gecko playback does not
work that way — media plays inside a web page in a GeckoSession, and the
library's `GeckoMediaPlayer` is a *projection* of element state, not a
pipeline. No player in this library can "load a media item" in the Media3
sense.

So the scaffold does not pretend. The contract split:

- **The service is the discovery and initiation surface** — browse tree,
  search, deep-link reception.
- **Playback establishment stays where it always was** — the host navigates
  a GeckoView surface to the content, the page plays, the per-session
  platform projection publishes it (the v0.3.0 path, already
  launcher-visible and transport-verified by the uxr lanes).

## 3. The boundary

```
host provides                          library provides
─────────────                          ─────────────────
GeckoBrowseTreeProvider                GeckoMediaLibraryService (abstract)
  root item                              MediaLibrarySession wiring
  children(parentId)                     browse callback plumbing
  item(mediaId)                          deep-link resolution + dispatch
  search(query) [optional]               voice entry points
                                         GeckoLibraryPlayer (composite)
manifest declaration                   platform-player registry
onPlayMediaIdRequested(mediaId)        docs + reference integration
  → navigates GeckoView
```

### Host interface — `GeckoBrowseTreeProvider`

Synchronous-returning by design: Media3 expects `ListenableFuture` and the
scaffold wraps, so a host with an in-memory tree has zero async plumbing to
write, and a host with a slow backend overrides `async` naturally through
the future-returning variant if ever needed (v1 keeps it simple — the sync
interface is the freeze surface).

- `rootItem(params: LibraryParams?): MediaItem` — browsable root; params
  carry the connecting controller's root hints verbatim (AAOS root-structure
  keys in `extras` for legacy browsers, typed `isRecent`). Static conformant
  trees ignore them; the AAOS-adaptive pattern reads them here. Added in the
  B3 audit — see docs/VERIFICATION-b3-aaos-template-alignment.md.
- `childrenOf(parentId: String): List<MediaItem>` — empty list for leaves
- `item(mediaId: String): MediaItem?` — resolution for deep-links
- `search(query: String): List<MediaItem>` — default empty; implement for
  voice-search support

MediaItems the host marks *playable* are the deep-link targets; *browsable*
items are folders. Media3 idioms, no invention.

### Host callback — `onPlayMediaIdRequested(mediaId: String)`

The scaffold's single initiation contract. Fires when a launcher/voice path
resolves a playable mediaId. The host navigates its GeckoView surface to
the content — page playback and platform projection follow the normal path.
The scaffold deliberately does not model "playback succeeded/failed" back
into Media3 in v1: the deep-link is best-effort initiation, exactly like a
launcher tapping an app shortcut. Honest contract, documented, freeze-safe.

## 4. `GeckoLibraryPlayer` — the composite

`MediaLibraryService` cannot exist without a `Player` at construction. The
scaffold supplies a stable composite `SimpleBasePlayer` that:

- mirrors the state of the currently-active registered `GeckoMediaPlayer`
  (a process-wide registry tracks players as delegates create/release them;
  most-recently-state-changed wins — the same recency rule the per-session
  surface already uses), and
- forwards transport commands to it.

Why the composite matters rather than a dummy player: voice transport and
the launcher's now-playing surface bind to the *service* session. With a
dummy the voice path would control nothing. The composite makes the service
session a faithful mirror with correct command routing, while the
per-session projections remain exactly as they are.

What it deliberately does not do in v1: timeline/playlist fidelity beyond
the single active item, `onPlaybackResumption` (that is the C1 SessionState
intersection — the freeze doc cross-references it), and multi-item queues.

## 5. Voice entry points

- Voice *transport* ("pause", "resume") — works through the composite with
  no additional code: the assistant drives the active session, which is the
  mirror. B4 certifies it.
- Voice *initiation* ("play X") — routes through `onSearch` →
  provider results → the same deep-link dispatch as a launcher tap.

## 6. Reference integration (example app)

The example ships a small static tree (the harness media pages as playable
items) — this is simultaneously the host reference shape and the e2e
instrument: the harness connects a `MediaBrowser` client, browses, taps,
and asserts playback establishment — the B2 device verification.

## 7. Explicitly not in v1

- Playback-resumption after process death — C1 SessionState intersection,
  designed there.
- Async tree loading callbacks — the sync interface covers the reference
  and kiosk catalog shapes; async is an additive v1.x evolution.
- Multi-window/multi-display routing — v1.x per PRD.
- Any emulation of in-player rendering. The impedance mismatch is a fact,
  not a problem to hide.

## §7 Implementation verdict — the resolution-gate trap (device-verified)

The scaffold landed with one non-obvious Media3 integration trap that every
host implementing this pattern will hit, recorded here because the failure
mode is silent:

**`MediaSessionStub` gates the resolution callback itself on player
commands.** `queueSessionTaskWithPlayerCommand` checks
`isPlayerCommandAvailable(controller, COMMAND_CHANGE_MEDIA_ITEMS)` and
drops the task with `ERROR_PERMISSION_DENIED` *before*
`Callback.onSetMediaItems` ever runs (media3 1.11.1,
MediaSessionStub.java:347). A composite player advertising only transport
commands — or an empty command set, the natural first implementation of a
mirror — produces a service where browsing works perfectly and launcher
taps vanish without a log line anywhere. The session even goes active
(play crosses independently), so the evidence shape is "everything
connects, nothing resolves."

The fix is semantic, not ceremonial: item acceptance must be advertised in
**every** composite state — including the nothing-playing IDLE state —
because launcher-selection-before-anything-plays is the canonical
cold-start case. `COMMAND_SET_MEDIA_ITEM`, `COMMAND_CHANGE_MEDIA_ITEMS`,
and `COMMAND_PREPARE` (launcher flows are prepare-then-play shaped,
including the AAOS template) union into both the empty state and the
mirrored active state. `handleSetMediaItems`/`handlePrepare` accept as
no-ops: acceptance *is* the deep-link semantics, since the session callback
dispatches initiation before the player application runs.

Verified on phone37 (API 37) with the example reference service driven by a
real in-process `MediaBrowser` client — the same binder path an AAOS
launcher uses:

| leg | result |
|---|---|
| browse tree contract through real client | green |
| launcher tap → deep-link dispatch → JS navigation → playback establishment | green |
| url surface reflects deep-link navigation | green |

Auxiliary harness trap recorded for future lane authors: every
`MediaController`/`MediaBrowser` method — including `release()` — is
main-thread-confined, *including the builder connection itself*.
`@ReactMethod` entry points run on the native-modules thread, and
`MoreExecutors.directExecutor` fires callbacks on binder threads; both
must hop to the main looper or the wrong-thread enforcement throws inside
callback chains.

## §8 Known residual — foreground promotion while playback is idle

Bytecode-verified against media3 1.11.1 (MediaNotificationManager): the
service is promoted to foreground **only while a session reports
`playWhenReady` with playback state READY or BUFFERING**
(`isAnySessionUserEngaged` — `shouldRunInForeground` derives from it).
`setShowNotificationForIdlePlayer` governs notification *visibility* only;
it never promotes an idle service, and `updateNotificationInternal` with a
disengaged session actively calls `stopForeground`.

Consequence: if the service is *started* (as opposed to bound) while
playback is idle — GeckoLibraryPlayer presents STATE_IDLE with an empty
timeline before first establishment — `startForeground` is never called
within the platform's foreground-service-start timeout and the host can
ANR with "did not then call Service.startForeground", the same failure
class the original FGS-contract fix eliminated for the playback-active
paths. The residual exposure is narrower than it sounds: media3's own
internal `startForegroundService` calls sit inside its promotion path and
are self-satisfying, and browser/voice connects bind rather than start.
The residual trigger set is platform-initiated service starts with idle
playback — media-button restarts and head-unit boot-resume behaviors —
which emulators exercise weakly and physical units may exercise for real.

Disposition: **soak-observable watch item**, not a pre-emptive product
change. The candidate mitigation — the composite reporting STATE_BUFFERING
while a deep-link establishment is in flight, semantically true and
engagement-satisfying — is a player-state-semantics design decision that
warrants field evidence first: if physical-unit captures show the timeout
signature, the evidence also disambiguates which initiation flow triggers
it. Capture instructions: the ANR anatomy is `ActivityManager: Background
crash` / `did not then call Service.startForeground` adjacent to a
media-button or boot-completed event in the field-evidence recipe's
tag set.
