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
        // Transient user activation is required for requestFullscreen
        // (gecko implements the spec) — and only input-pipeline events on
        // the document count. A detox tap on the webview is exactly that:
        // espresso injects through instrumentation, which is real input as
        // far as isTrusted is concerned. The eval-driving taps afterwards
        // hit RN chrome, not the document, so they don't consume it — the
        // activation survives until the request eval consumes it.
        await element(by.id('geckoview')).tap();
        const out = await evalOnce(
            "(document.getElementById('player').requestFullscreen(), 'requested')"
        );
        if (!out.includes('requested')) {
            throw new Error(`fullscreen request eval failed: ${out}`);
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
