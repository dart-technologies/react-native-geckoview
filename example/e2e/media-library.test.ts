import { element, by } from 'detox';
import { launchReady, openDevtools, establishPlayback, tapDevtoolsControl, waitForUrlSurface } from './helpers';

/**
 * Media-library scaffold verification (B1/B2): the example's reference
 * service driven through a real MediaBrowser client connection — the same
 * binder path an AAOS launcher or voice assistant uses. Verifies the browse
 * contract shape and the deep-link initiation chain end to end: launcher
 * tap → service resolution → host dispatch → navigation → playback
 * establishment through the normal gecko activation path.
 */

describe('Media library scaffold', () => {
    beforeAll(async () => {
        await launchReady();
        await openDevtools();
    });

    it('browse exposes the tree contract through a real browser connection', async () => {
        await tapDevtoolsControl('launcher-browse-button');
        // Read the JSON tree once settled and assert contract shape — root
        // exists, the hermetic folder and playable items are present — rather
        // than exact content. Attribute reads are the harness's text oracle.
        // No visibility gate: the element is always-rendered inside the
        // scrollable panel, and its populated height is clipped by the scroll
        // viewport to a run-dependent fraction — espresso's 75% visibility
        // oracle is scroll-settle stochastic on wide screens (AAOS), while
        // attribute reads work on any attached view regardless of geometry.
        let json = '';
        for (let i = 0; i < 20 && !json.includes('hermetic-tone'); i++) {
            const attrs = await element(by.id('launcher-sim-result')).getAttributes();
            json = (attrs as { text?: string }).text || '';
            if (!json.includes('hermetic-tone')) await new Promise(r => setTimeout(r, 500));
        }
        if (!json.includes('"id":"root"')) throw new Error(`browse root missing: ${json.slice(0, 200)}`);
        if (!json.includes('hermetic-tone')) throw new Error(`playable tone item missing: ${json.slice(0, 200)}`);
        if (!json.includes('"playable":true')) throw new Error(`no playable items in tree: ${json.slice(0, 200)}`);
        if (!json.includes('"browsable":true')) throw new Error(`no browsable folders in tree: ${json.slice(0, 200)}`);
    });

    it('launcher tap deep-links into navigation and playback establishes', async () => {
        await tapDevtoolsControl('launcher-tap-tone-button');

        // The deep-link dispatch chain: service resolution → bus → JS
        // navigation — proven at the url surface, the scroll-immune oracle.
        await waitForUrlSurface('8799/media');

        // Playback establishment through the normal gecko activation path —
        // the same oracle the media suite uses. This is the end-to-end proof
        // that initiation works: the launcher caused playback with no
        // in-page interaction at all.
        await establishPlayback();
    });

    it('deep-link navigation is observable at the url surface', async () => {
        // The address bar reflects the deep-link-driven navigation — the
        // host-visible confirmation that initiation landed on the hermetic
        // media page rather than anywhere else.
        const attrs = await element(by.id('url-input')).getAttributes();
        const text = (attrs as { text?: string }).text || '';
        if (!text.includes('8799')) {
            throw new Error(`url surface does not reflect deep-link navigation: "${text}"`);
        }
    });
});
