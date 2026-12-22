# Design: host-supplied artwork override (A1)

**Status: implemented (A2/A3) — the contract below is the shipped behavior.**
Implementation notes where the build refined the design: pending supply is
one-shot at its first metadata event (the design's "applies the instant it
does" made precise — unbounded pending would be wrong-artwork by
coincidence); activation/deactivation drop applied artwork but pending
survives them (the pre-supply flow spans element activation by
construction); base64 `data` input is deferred per Q1; unguarded supply
with nothing active rejects `MEDIA_INACTIVE` rather than binding to
nothing. Media3 carries the bytes without a mime type, so validation is
decodability (bounds-probe), not format labeling.
Sprint v0.4.0 workstream A1. Completes the artwork story the v0.3.0 review
rounds left deliberately empty: page-published artwork is never decoded
(system-principal confused deputy — the decode is the only inspection the
`Image` API offers, and GeckoView constructs the wrapper unconditionally,
so even availability cannot be known honestly). What remains is artwork as
**host-supplied trusted input** — this document is the contract design.

## 1. The identity problem is the design

Artwork is per-track; tracks change asynchronously; the library learns of
track changes through publisher-controlled metadata strings. Every binding
shape is really an answer to one question: **how does artwork stay bound
to the right track across the async gaps?** The failure ordering is fixed
by doctrine: wrong artwork is worse than no artwork, and no artwork must
always be a reachable, honest state.

Three candidate keystone invariants:

### A. Invalidate-on-metadata-change (recommended as the base invariant)

The library drops platform artwork to none on **every** `onMetadata`
event (and on session deactivation/reactivation), regardless of content.
The host re-supplies after each track change. Wrong-artwork window:
**zero** — the moment metadata moves, the old artwork is gone. Residual
gap: publishers that don't update metadata across track boundaries (some
live streams, broken publishers) — documented, rare, and bounded by
session boundaries. Cost: artwork flickers absent for the metadata-event
→ host-round-trip window at each track start (subsecond in practice).

### B. Guarded application (optional refinement, recommended for inclusion)

The host may attach the expected metadata identity when supplying artwork:
`{ title?, artist?, album? }` — every supplied field must exact-match the
current metadata or the artwork is silently not applied (fail-to-none,
the safe direction). This kills the race in the other direction: artwork
can be supplied *before* the metadata event lands and applies the instant
it does — zero flicker for hosts that know their track metadata in advance
(launcher hosts driving their own catalog, the dominant product shape).
Publisher-controlled strings make matching brittle by nature — but
brittleness fails to no-artwork, never to wrong-artwork, so brittleness
is a cosmetic cost not a correctness risk.

### C. Unguarded imperative-only (rejected as the sole contract)

"Applies to whatever is playing, host's problem" — honest in the small,
but the race window is unbounded: a slow host round-trip after a track
change leaves the previous track's artwork displayed against the new
track for as long as the host takes. Wrong artwork by design, however
briefly. Rejected as the sole contract; note that A makes C's race
structurally impossible anyway, so hosts who don't care about guards
simply never set them and get A's behavior.

**Recommended contract: A mandatory + B optional.** C falls out for free.

## 2. The input contract — trusted means trusted

`setMediaArtwork(source)` where source is one of:

- **uri: string** — `content://`, `file://`, or `http(s)://`. The native
  side never assumes reachability; resolution failure degrades to none.
- **data: base64 string** (optional second shape, deferred to need) —
  bridge cost is acceptable at album-art sizes (tens of KB), and bytes
  remove every URI-reachability question. Not in v1 of the surface unless
  a host needs it — YAGNI until asked.

The trust clause, documented in screaming block capitals because it is
the entire security posture of the feature: **the input must be
host-controlled. A host that pipes page-derived artwork URLs into this
surface reconstructs the exact confused deputy the review rounds removed
— with the host process's principal behind the fetch.** The library will
document the clause; it cannot enforce it, and the design does not
pretend otherwise. This is the same shape as every trusted-input API in
the platform (WebView asset loading, intent extras) — the contract is
documented trust, honestly labeled.

Lifecycle: imperative method on the ref, not a prop — artwork is
per-track imperative state, and a prop would imply diffing semantics the
feature doesn't have. One method, one clearer: `setMediaArtwork(...)` /
`clearMediaArtwork()`. Applies to the *active media session of the bound
session* — no per-sessionKey multiplexing beyond what the existing
imperative API already does.

## 3. Platform integration notes (A2 preview, design-binding)

- Media3 `MediaMetadata` carries both `artworkUri` and `artworkData`.
  Prefer **artworkData** (decoded bytes) over artworkUri: platform
  surfaces run in other processes (car media center, SystemUI), where
  content:// grants don't reach and http fetches leak to surfaces the
  host doesn't control. Decoding host-supplied input in the library
  process is safe — the confused-deputy hazard was the *system principal
  fetching page-published URLs*, not decode itself. Decode off the UI
  thread, bounded (artworks are small; cap input size honestly).
- Invalidation rides the existing `invalidatePlatformState` path — the
  metadata event already rebuilds the platform metadata; artwork-drop is
  one more field in that rebuild.
- No artwork is ever fetched reactively: if the host supplies nothing,
  the platform surface carries no artwork, exactly as today.

## 4. What the surface deliberately never does

- No page-published artwork, ever, in any form — unchanged.
- No host-catalog matching service: the library does not maintain a
  keyed catalog or guess identities beyond the guard check. Hosts with
  catalogs key their own lookups; the library applies what it's given.
- No fallback synthesis (capture, placeholder, dominant-color) — the
  host owns fallback policy; the library reports absence honestly.
- No persistence across track changes (invariant A) or sessions.

## 5. Open questions for review

1. Is base64 `data` in the initial surface or deferred? (Recommendation:
   deferred — uri covers the launcher cases; bytes are additive later
   without breaking anything.)
2. Guard field semantics: exact-match case-sensitive on each supplied
   field? (Recommendation: yes — anything fuzzier is unbounded policy
   complexity for a publisher-controlled-string problem that correctly
   fails safe when strict.)
3. Should guards compare against the *current* metadata only, or latch:
   once applied, artwork survives until the next metadata event even if
   a duplicate metadata event for the same track arrives with strings
   that differ slightly? (Recommendation: no latching — duplicate
   metadata events re-clear and re-apply; simpler invariant, and
   publishers re-emitting identical metadata is the common case anyway.
   The flicker cost of re-clearing on a duplicate is one frame of a
   surface refresh, not a user-visible blank in practice since re-supply
   rides the same event the host already listens to.)

## 6. Test plan preview (A2)

Unit: guard matching exactness (each field, mismatch fails to none);
invariant A — metadata event drops artwork; deactivation drops artwork;
oversize/undecodable input degrades to none; URI resolution failure
degrades to none; **no fetch ever occurs against a page-published URL
even when a host override exists** (the review-round pinning test,
carried forward). E2e: example app supplies artwork for the hermetic
tone page; platform session dump carries artworkData; track-change
drops it.
