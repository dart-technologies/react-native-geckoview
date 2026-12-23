# B3 Verification — AAOS media-app template alignment

**Verdict: the scaffold conforms on every statically-checkable AAOS
template dimension, with one genuine gap found and fixed — the
root-hints seam — plus one honest deferral (playback resumption) whose
shape is host-product territory, not library plumbing.**

Audit method: the AAOS/Auto content-hierarchy contract
(developer.android.com/training/cars/media — content hierarchy, root-menu
structure, service declaration) audited clause-by-clause against
`GeckoMediaLibraryService`, the `GeckoBrowseTreeProvider` contract, and
the example reference integration. Media3 1.11.1 behavior verified
against the published source where the platform, not the host, owns a
mechanism.

## Conformance matrix

| AAOS requirement | verdict | evidence |
|---|---|---|
| Manifest: both `androidx.media3.session.MediaLibraryService` and `android.media.browse.MediaBrowserService` intent actions, `exported=true`, `foregroundServiceType="mediaPlayback"` | conformant | reference integration declares all four exactly as documented |
| Root menu structure: ≤4 root children, browsable-only at root | conformant | reference tree: one browsable root child (`hermetic-media`), playables exclusively at leaf level; the provider contract documents the constraint |
| No pagination dependence: `page`/`pageSize` must not be load-bearing | conformant | the tree answers full result sets independent of paging params; slicing is a courtesy for media3-native clients that ask, never required for correctness |
| `onGetRoot` speed: no authentication or slow work before answering | conformant | every callback answers `Futures.immediateFuture` over memory-resident trees; the provider contract makes synchronous-in-memory an explicit host obligation ("a blocking network read here is an ANR-shaped bug the host owns") |
| Legacy-interop deadlock safety | conformant | media3 warns that legacy `MediaBrowserCompat` callers may block the main thread until the root future completes — the scaffold's immediate-future design is deadlock-free by construction |
| System-app access: non-null root for system callers | conformant | `onGetSession` answers every controller; the car docs mandate allowing system apps, and default-open is the conformant default. Premium-content gating is host policy layered on `onGetSession`/`onConnect` — documented, deliberately not scaffolded |
| Per-level item-count limits | host-content | the car design guidelines cap rendered items per level for driver-distraction reasons; enforcement is content-shaping, noted in the provider contract |
| Tab rendering: monochrome icons, short labels | host-content | documentation-level guidance, recorded in ADVANCED.md |

## The gap found and fixed: root-hints pass-through

**Shape**: AAOS communicates root-structure constraints through root
hints — `BROWSER_ROOT_HINTS_KEY_ROOT_CHILDREN_LIMIT` (expect 4) and
`BROWSER_ROOT_HINTS_KEY_ROOT_CHILDREN_SUPPORTED_FLAGS` (expect
browsable-only) — and not all AAOS versions send them, so conformant
static trees are the baseline. But the car docs explicitly describe the
*adaptive* pattern: a host that normally surfaces a root-level playable
nests it under a browsable when the hints demand. Media3 delivers the
hints inside `LibraryParams` (legacy-browser hints arrive in
`params.extras`; `isRecent` is a typed field).

The scaffold's original provider contract was `rootItem()` — zero
arguments. The hints were swallowed at the callback boundary, making the
documented AAOS adaptation **impossible for hosts**: a verification
failure in the strict sense, since "supports the template contract"
includes "does not foreclose the documented adaptation."

**Fix** (this branch, pre-release so the interface break is free):
`rootItem(params)` now receives the `LibraryParams` verbatim. Hosts with
static conformant trees ignore it — the reference integration does, with
a comment explaining why. Hosts that adapt read the hints without
needing media3 internals knowledge beyond the two documented keys. The
design principle holds: root-shape policy is content, content belongs to
the host — but the *information* is plumbing, and plumbing is the
scaffold's job to deliver.

While in the file: corrected the courtesy-slicing edge case in
`onGetChildren`/`onGetSearchResult` — a page request beyond the end now
answers empty rather than repeating the whole list.

## Playback resumption — the deliberate deferral

AAOS boot-time resumption (the media card SystemUI shows after a car
restart) is media3-internal machinery: when SystemUI asks with
`isRecent`, media3 answers the recent root itself and routes content
through `MediaSession.Callback.onPlaybackResumption` — verified in the
1.11.1 source (`MediaLibrarySessionImpl`). Non-SystemUI browsers asking
with `isRecent` reach the host callback normally.

The scaffold does not implement `onPlaybackResumption`, and that is
correct for v1 of the scaffold: resumption in this architecture is
*deep-link shaped* — the composite player holds no renderable items by
design, so "resume" means re-initiating host navigation to the last
mediaId. That decision (which mediaId? cold-start JS not yet running?
which surface?) is host-product policy exactly the way
`onPlayMediaIdRequested` routing is. The primitive a future enhancement
would need already exists — the deep-link dispatch path is
initiation-shaped, not playback-shaped. Recorded here as a candidate
v1.x enhancement with its design constraint, not as a defect.

## What remains host responsibility (documented, not scaffolded)

- **Caller validation** beyond system-default-open: package/signature
  allowlists per the UAMP `PackageValidator` pattern.
- **Assistant connectivity**: Gemini/Google Assistant must be able to
  connect — the default-open policy already satisfies this; a host that
  adds gating must allowlist the assistant packages. This is the B4
  surface (voice certification), audited separately.
- **Content shaping**: per-level counts, tab labels, monochrome icons.

## Verification status of this document

Static audit + source-verified media3 behavior. The hints pass-through
ships with Kotlin unit coverage; an end-to-end hints assertion (a legacy
browser genuinely sending root hints) is not reproducible in the
launcher-sim harness — media3-native `MediaBrowser` clients don't
originate legacy hint bundles — and is noted as evidence-by-construction
rather than device evidence. The static conformance dimensions are
device-verified transitively: the merged media-library e2e lane
(3/3 green on phone37) exercises the exact service/manifest/tree shape
audited here.
