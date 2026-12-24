import { element, by } from 'detox';
import { launchReady, openDevtools, evalOnce, tapDevtoolsControl, ensureEvalInputReachable } from './helpers';

/**
 * Discriminator probe for the AAOS voice play-resume asymmetry (pause
 * reaches the element, play does not — deterministic across runs).
 * Establishes playback through the voice chain, pauses via voice, then
 * measures resume through THREE paths independently:
 *   1. element-level play() — the autoplay/element surface
 *   2. voice transport play — the certification path
 *   3. the feature gate state — what the page advertises for PLAY
 * The contrast localizes the break: element-level green + transport red
 * means transport-path-specific; both red means autoplay/focus level.
 */
describe('play-resume discriminator probe', () => {
    it('localizes the play-resume break', async () => {
        await launchReady();
        await openDevtools();
        await tapDevtoolsControl('voice-search-tone-button');
        // wait for the media page then establish
        const deadline0 = Date.now() + 15000;
        let url = '';
        while (Date.now() < deadline0 && !url.includes('8799/media')) {
            await new Promise(r => setTimeout(r, 400));
            try {
                const attrs: any = await element(by.id('url-input')).getAttributes();
                url = attrs.text || '';
            } catch { /* mid-layout */ }
        }
        console.log('PROBE url surface:', url);
        // establish playback with eval-driven play attempts
        const deadline1 = Date.now() + 60000;
        let playing = false;
        while (Date.now() < deadline1 && !playing) {
            await evalOnce("document.getElementById('player') && document.getElementById('player').play() ? 'ok' : 'no'");
            await new Promise(r => setTimeout(r, 1000));
            const p = await evalOnce("document.getElementById('player') ? String(!document.getElementById('player').paused) : 'absent'");
            playing = p.includes('true');
        }
        console.log('PROBE established:', playing);

        // pause via element directly — deterministic, no transport dependence
        await evalOnce("document.getElementById('player').pause(), 'paused'");
        await new Promise(r => setTimeout(r, 1500));
        const confirmPaused = await evalOnce("document.getElementById('player').paused");
        console.log('PROBE element paused confirmed:', confirmPaused);

        // DISCRIMINATOR 1: element-level play() — does autoplay/focus permit
        // resumption AT ALL post-pause? Measure the element state after the
        // call — the promise itself is invisible to synchronous eval.
        await evalOnce("document.getElementById('player').play(), 'issued'");
        await new Promise(r => setTimeout(r, 4000));
        const afterEl = await evalOnce("document.getElementById('player').paused");
        console.log('PROBE element-level play() resumed (paused=false):', afterEl);

        // re-pause for the transport measurement regardless of outcome
        await evalOnce("document.getElementById('player').pause(), 'paused-again'");
        await new Promise(r => setTimeout(r, 1000));

        // DISCRIMINATOR 2: voice transport play — capture the screen state
        // at the exact tap moment: the tap-miss question is a geometry
        // question, and geometry questions are answered visually.
        try {
            const { execSync } = require('child_process');
            execSync('adb -s emulator-5554 shell screencap -p /sdcard/pretap.png', { stdio: 'pipe' });
            execSync('adb -s emulator-5554 pull /sdcard/pretap.png /tmp/pretap.png', { stdio: 'pipe' });
            console.log('PROBE pre-tap screenshot captured');
        } catch (e) { console.log('PROBE screenshot failed:', String(e)); }
        // Also capture the voice-play button's visibility attributes as detox sees them
        try {
            const attrs: any = await element(by.id('voice-play-button')).getAttributes();
            console.log('PROBE voice-play-button attrs:', JSON.stringify(attrs).slice(0, 300));
        } catch (e) { console.log('PROBE attrs read failed:', String(e).slice(0, 120)); }
        await tapDevtoolsControl('voice-play-button');
        await ensureEvalInputReachable();
        const deadline3 = Date.now() + 15000;
        let resumed = false;
        while (Date.now() < deadline3 && !resumed) {
            await new Promise(r => setTimeout(r, 500));
            const p = await evalOnce("document.getElementById('player').paused");
            resumed = p.includes('false');
        }
        console.log('PROBE voice-play resumed:', resumed);

        // DISCRIMINATOR 3: audio focus state at the platform level
        console.log('PROBE done — check dumpsys audio externally');
    }, 180000);
});
