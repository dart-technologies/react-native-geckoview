import { element, by, waitFor, device } from 'detox';
import { launchReady, establishPlayback, evalOnce, ensureEvalInputReachable, openDevtools } from './helpers';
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

    it('establishes playback on the media page', async () => {
        await navigateToMedia();
        await establishPlayback();
        if (!(await chromeVisible())) {
            throw new Error('chrome should be visible before fullscreen');
        }
    });

    it('requestFullscreen hides the host chrome through the cooperation contract', async () => {
        // Transient user activation is required for requestFullscreen —
        // gecko implements the spec, and the rejection is observable as
        // "TypeError: Fullscreen request denied". Activation is transient:
        // it expires within seconds and the eval bridge's multi-tap typing
        // dance outlives it. So the request script is PRE-STAGED into the
        // eval input (no time pressure), then a real tap on the webview
        // confers activation — espresso-injected input is isTrusted as far
        // as the document is concerned — and the Run tap fires the request
        // within the same second. Taps on RN chrome neither consume nor
        // refresh activation, so the ordering is safe. The request target
        // is the visible #stage container — not the zero-rendered audio
        // element, whose lack of a rendered box is its own refusal class —
        // and the promise is mirrored because fullscreen errors are silent
        // otherwise.
        const script = "(window.__fsResult='pending', document.getElementById('stage').requestFullscreen().then(()=>{window.__fsResult='resolved'},(e)=>{window.__fsResult='rejected:'+e.name+':'+e.message}), 'sent')";
        await openDevtools();
        await ensureEvalInputReachable();
        await element(by.id('eval-input')).replaceText(script);
        await element(by.id('geckoview')).tap();
        await element(by.id('eval-run-button')).tap();
        await new Promise((r) => setTimeout(r, 800));
        // The promise settles within a frame or two when it settles at all.
        await new Promise((r) => setTimeout(r, 1500));
        const verdict = await evalOnce("String(window.__fsResult)");
        if (!verdict.includes('resolved')) {
            throw new Error(`requestFullscreen did not resolve: ${verdict}`);
        }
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
