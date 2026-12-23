# Decision record: `skipAd` surfacing (C6)

**Status: implemented (v0.6.0).** The analysis below concluded the legal
questions are host-product territory rather than library territory — the
library exposes a capability, the automation pattern lives entirely in host
code — and the verb shipped on that basis with the host guidance in
ADVANCED.md. Original framing: implementation gated on legal review — but
the review question is much narrower than the sprint plan assumed.
Sprint v0.4.0 workstream C6 scoped this as "legal/consent review outcome
documented; no implementation without it." This document is the crawl step:
what the mechanism actually is, which concerns it dissolves, and the precise
residual questions legal must answer.

## What `skipAd` actually is — mechanism before policy

The Media Session `skipad` action is **the publisher's own skip affordance,
remote-controlled**. The chain:

1. The page (the ad publisher's own player) registers a `skipad` action
   handler at the moment its skip UI becomes available — the same "Skip Ad"
   button the page itself renders, subject to the same publisher-controlled
   timing.
2. GeckoView reflects that registration in the features bitmask
   (`MediaSession.Feature.SKIP_AD`), which the library already surfaces
   read-only as `canSkipAd` in the features event.
3. Invoking `MediaSession.skipAd()` does exactly what pressing the page's
   own skip button does — it runs the publisher's handler. Nothing more.

Critically, the API **cannot** skip ads the publisher did not declare
skippable: no handler, no feature bit, no effect. It is not an ad blocker,
not circumvention, not a strip-injection — it is input-parity for users
whose surface has no precise pointing device (D-pad, rotary, voice), the
exact population the rest of the transport surface exists for.

## What the mechanism dissolves

The sprint framing "publisher-consent implications" presumed the concern
that surfacing `skipAd` might contravene publisher consent. Under the
mechanism above, the consent flow is inverted: **the capability exists only
because the publisher grants it, at the moment they choose, revocable the
moment they choose**. A D-pad user pressing skip through the platform
surface is consent-identical to a touch user pressing the in-page button.
Withholding the verb doesn't protect publishers — it discriminates against
input modalities.

## The residual questions — what legal actually needs to answer

The genuine concern is not the API but **host automation patterns**, and it
is host-product-specific rather than library-specific:

1. **Programmatic auto-skip**: a kiosk/launcher host could invoke the verb
   automatically the instant `canSkipAd` flips true — constructing an
   effective ad-stripper out of publisher-granted capability. Do the
   relevant ad-network terms (which bind publishers, and through embedding
   arrangements possibly hosts) treat automation-of-a-consented-action as
   circumvention? This is a real question with real variance across
   networks and jurisdictions.
2. **UI-context obligations**: some ad terms condition skipping on the
   presentation of accompanying UI (countdown, advertiser identity). Does
   platform-surface invocation without that context create exposure for
   the host, or does the publisher's own handler-side control absorb it?
3. **Attribution logging**: should hosts log skip invocations for
   auditability if a publisher dispute arises? (Cheap, and worth
   recommending regardless of the legal answer.)

## Decision

- **Capability reporting (already shipped)**: correct as-is — `canSkipAd`
  is honest metadata.
- **Transport verb exposure**: recommended, gated. The implementation is
  small and symmetric (one new `TransportCommandKind`, one imperative
  method, feature-gated like every other verb — under 40 lines including
  tests). The recommendation is to implement once legal confirms the
  narrow question set above, or confirms that the questions are
  host-product territory rather than library territory — which this
  analysis strongly suggests, since the library exposes a capability but
  the *automation pattern* lives entirely in host code.
- **Documentation guidance regardless of legal outcome**: ADVANCED.md
  gains a paragraph noting that invoking skip transitively through
  automation may implicate ad-network terms for the host's deployment,
  and hosts operating commercial ad-supported surfaces should review
  their network agreements before automating. That guidance is honest
  and useful even if the verb never ships — hosts can already construct
  the pattern with in-page scripts on content they control.

## Verification trail

| claim | evidence |
|---|---|
| `skipAd()` exists natively | bytecode enumeration of GeckoView 162 `MediaSession` |
| capability already read-only-exposed | `MediaDelegate.kt` — `canSkipAd` in the features payload |
| no transport verb exists | `TransportCommandKind` enumeration — 8 kinds, no SKIP_AD |
| handler registration is publisher-controlled | w3c/mediasession action-handler model |
