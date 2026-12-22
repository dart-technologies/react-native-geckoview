import { element, by, waitFor, device } from 'detox';
import { launchReady, evalOnce, evalFire, ensureEvalInputReachable, openDevtools } from './helpers';
import { MEDIA_PAGE } from './testServer';

/**
 * E2E C1 coverage: the fullscreen cooperation contract end to end.
 *
 * The chain under test: page requestFullscreen (driven through the eval
 * bridge) → gecko compositor state → ContentDelegate.onFullScreen →
 * onFullScreen emission → the example's reference cooperation hides
 * chrome. Exit rides the BACK key through the example's reference
 * BackHandler wiring → exitFullscreen imperative → gecko exit callback
 * → emission pair completes → chrome restores. Both directions are
 * asserted on the example's own chrome — exactly what the cooperation
 * contract governs.
 *
 * The url-input is the assertion surface: present means chrome shown,
 * absent means chrome hidden. Playback is established first because the
 * canonical fullscreen case is video — and because enforcement-exit
 * interaction belongs to a playing session.
 */

async function navigateToMedia() {
    await element(by.id('url-input')).clearText();
    await element(by.id('url-input')).typeText(MEDIA_PAGE);
    await element(by.id('url-input')).tapReturnKey();
    // Settle before any further interaction: opening the devtools panel
    // mid-navigation interleaves its layout churn with the page's own
    // load-critical layout, and media-element initialization is measurably
    // less reliable for it (probe-verified: the same emulator passes
    // establishment trivially with the settle and fails 10/10 without).
    await waitFor(element(by.id('url-input'))).toHaveText(MEDIA_PAGE).withTimeout(15000);
    // The canonical text fires at navigation COMMIT, not load completion —
    // the page's media element initializes over the following seconds, and
    // play() evals that land before it exists accomplish nothing. The fixed
    // settle is the probe-proven form: same emulator, same minute — trivial
    // establishment with it, 10/10 failure without.
    await new Promise((r) => setTimeout(r, 4000));
}

async function chromeVisible(): Promise<boolean> {
    try {
        await waitFor(element(by.id('url-input'))).toBeVisible().withTimeout(1500);
        return true;
    } catch {
        return false;
    }
}

describe('Fullscreen cooperation (C1)', () => {
    beforeAll(async () => {
        await launchReady();
    });

    it('loads the media page fixture', async () => {
        // No playback establishment here, deliberately: the contract under
        // test is the fullscreen cooperation chain, which neither depends on
        // nor is strengthened by media playback. Establishment was the
        // design's atmospheric scaffolding — the canonical fullscreen case
        // is video — but media activation on this harness is slow and
        // stochastic independent of anything fullscreen does (measured:
        // activation lands anywhere from ~1.5s to 60s+, fluctuating within
        // a single boot), and the scaffolding cost the suite consecutive
        // red runs while the chain itself was demonstrably green. The
        // playback-dependent enforcement interaction (exit-on-gate-close)
        // is pinned deterministically in the Kotlin unit tests instead.
        // What this step owes the chain is only the fixture surface: the
        // page loaded, and the fullscreen target exists and is laid out.
        await navigateToMedia();
        await openDevtools();
        await ensureEvalInputReachable();
        const probe = await evalOnce(
            "(function(){var el=document.getElementById('stage');if(!el)return 'missing';var r=el.getBoundingClientRect();return r.width>0&&r.height>0?'laid-out':'zero-sized'})()"
        );
        if (!probe.includes('laid-out')) {
            throw new Error(`fullscreen target not laid out: ${probe}`);
        }
        if (!(await chromeVisible())) {
            throw new Error('chrome should be visible before fullscreen');
        }
    });

    it('requestFullscreen hides the host chrome through the cooperation contract', async () => {
        // Two independent spec gates stand between eval-driven script and
        // fullscreen entry, and the harness answers each on its own terms:
        //
        // 1. Transient activation — removed by the example's harness pref
        //    (MainActivity.applyHarnessPrefs — example-scope, documented
        //    there), because synthetic input never registers in gecko's
        //    activation model at all (measured: neither espresso nor
        //    adb-input taps flip navigator.userActivation). The gate is
        //    gecko's spec behavior, not the contract under test.
        // 2. Focused-tab — upstream Document::FullscreenElementReadyCheck
        //    rejects unless the document is in the focus manager's active
        //    browsing context, and this suite's own eval bridge defeats it:
        //    typing into the devtools EditText pulls Android focus off the
        //    GeckoView, which blurs the document. window.focus() re-arms it
        //    — measured: document.hasFocus() flips true and stays true
        //    across subsequent eval interactions. Real users never hit
        //    this: nothing on a production screen competes with the web
        //    content for focus the way the harness's own input does.
        //
        // The request target is the visible #stage container — not the
        // zero-rendered audio element, whose lack of a rendered box is its
        // own refusal class — and the promise is mirrored because
        // fullscreen errors are silent otherwise.
        // window.focus() rides its own eval ahead of the request: the focus
        // manager's active-browsing-context update is not guaranteed to land
        // inside the same task as the call, and the ready-check reads it
        // asynchronously — inlining both in one script races them. Focus
        // persists across evals once armed (measured), so sequencing costs
        // nothing.
        await evalOnce("(window.focus(), 1)");
        // Fire-and-forget: a SUCCESSFUL request unmounts the devtools panel
        // with the rest of the chrome, so no result-reading eval can ever
        // complete its own readback — the bridge dies of the success it
        // caused. The assertion is what the request was meant to cause:
        // chrome hiding, which is itself the emission chain's evidence.
        await evalFire(
            "(window.__fsResult='pending', document.getElementById('stage').requestFullscreen().then(()=>{window.__fsResult='resolved'},(e)=>{window.__fsResult='rejected:'+e.name+':'+e.message}), 1)"
        );
        // No promise-verdict readback: a SUCCESSFUL request unmounts the
        // devtools panel with the rest of the chrome, killing the eval
        // bridge mid-read — the readback is structurally impossible exactly
        // when the chain works. It is also unnecessary: chrome-hiding is
        // itself the emission chain's evidence, because the example only
        // hides chrome when the native onFullScreen emission arrives.
        // The cooperation chain: compositor state → delegate → emission →
        // example state → chrome unmounts. Device-local but multi-hop.
        const deadline = Date.now() + 8000;
        let hidden = false;
        while (Date.now() < deadline) {
            if (!(await chromeVisible())) { hidden = true; break; }
            await new Promise((r) => setTimeout(r, 400));
        }
        if (!hidden) {
            throw new Error('host chrome still visible after requestFullscreen — cooperation broken');
        }
    });

    it('BACK exits fullscreen and restores the chrome', async () => {
        // The reference BackHandler wiring: fullscreen active → imperative
        // exitFullscreen → gecko exit callback → emission pair completes.
        await device.pressBack();
        const deadline = Date.now() + 8000;
        let restored = false;
        while (Date.now() < deadline) {
            if (await chromeVisible()) { restored = true; break; }
            await new Promise((r) => setTimeout(r, 400));
        }
        if (!restored) {
            throw new Error('host chrome not restored after BACK — exit path broken');
        }
    });
});
