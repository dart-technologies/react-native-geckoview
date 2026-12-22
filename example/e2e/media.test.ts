import { element, by, waitFor } from 'detox';
import { execSync } from 'child_process';
import { launchReady, openDevtools, establishPlayback } from './helpers';
import { MEDIA_PAGE } from './testServer';

/**
 * E2E media-session coverage: the v0.3.0 platform bridge end to end.
 *
 * The chain under test: hermetic media page (synthesized PCM tone, real
 * Media Session API metadata + action handlers) → GeckoView media session
 * activation → native MediaDelegate registry → platform Media3 session →
 * and back inbound: keyevent-injected platform transport → feature-gated
 * dispatch into the page's action handlers.
 *
 * Assertion surfaces:
 * - `media-info-text` — the example's media bar renders live position
 *   state (`[pos/dur s]`), readable through getAttributes(). Position
 *   advance/stall is the ground truth for play/pause state.
 * - the devtools event log — `mediaAction <x>` lines prove emission,
 *   including `transportcommand` for platform-inbound keys.
 *
 * Playback start needs no choreography: the page attempts autoplay, the
 * permission request is auto-granted for the hermetic origin by the
 * example (scoped — real origins still modal), and playback begins.
 */

async function navigateToMedia() {
    await element(by.id('url-input')).clearText();
    await element(by.id('url-input')).typeText(MEDIA_PAGE);
    await element(by.id('url-input')).tapReturnKey();
}

async function mediaBarText(): Promise<string> {
    const attrs = await element(by.id('media-info-text')).getAttributes();
    return (attrs as { text?: string }).text || '';
}

function positionOf(text: string): number {
    const m = text.match(/\[([0-9.]+)\//);
    return m ? parseFloat(m[1]) : -1;
}

async function keyevent(keycode: string) {
    const serial = process.env.ANDROID_SERIAL || 'emulator-5554';
    execSync(`adb -s ${serial} shell input keyevent ${keycode}`);
}

describe('Media Session', () => {
    beforeAll(async () => {
        await launchReady();
    });

    it('activates the media session with metadata on playback', async () => {
        await navigateToMedia();

        // Establishment is the prerequisite, not the subject — eval-driven
        // deterministic convergence, see helpers.establishPlayback.
        await establishPlayback();
        // The media bar appears when the first media event arrives, and
        // carries the page-published metadata. Content is verified through
        // the rendered text rather than a matcher: detox has no regex
        // matching on Android, and the metadata is the assertion.
        await waitFor(element(by.id('media-info-text')))
            .toBeVisible()
            .withTimeout(20000);
        const deadline = Date.now() + 10000;
        let text = '';
        while (Date.now() < deadline) {
            text = await mediaBarText();
            if (text.includes('Hermetic Tone') && text.includes('E2E Suite')) break;
            await new Promise((r) => setTimeout(r, 500));
        }
        if (!text.includes('Hermetic Tone') || !text.includes('E2E Suite')) {
            throw new Error(`metadata missing from media bar: "${text}"`);
        }
    });

    it('advances position state during playback', async () => {
        // Depends on the playback started in the previous test (same app
        // instance — suites run serially in one file).
        await waitFor(element(by.id('media-info-text')))
            .toBeVisible()
            .withTimeout(10000);
        const first = positionOf(await mediaBarText());
        // Position events are evented, not polled — give Gecko room for at
        // least one timeupdate cadence tick.
        await new Promise((r) => setTimeout(r, 2500));
        const second = positionOf(await mediaBarText());
        if (!(first >= 0 && second > first)) {
            throw new Error(`position did not advance: ${first} -> ${second}`);
        }
    });

    it('pauses and resumes through the imperative API', async () => {
        await element(by.id('media-pause')).tap();
        await new Promise((r) => setTimeout(r, 1200));
        const p1 = positionOf(await mediaBarText());
        await new Promise((r) => setTimeout(r, 2000));
        const p2 = positionOf(await mediaBarText());
        if (!(p1 >= 0 && Math.abs(p2 - p1) < 0.6)) {
            throw new Error(`position advanced while paused: ${p1} -> ${p2}`);
        }

        await element(by.id('media-play')).tap();
        await new Promise((r) => setTimeout(r, 2500));
        const p3 = positionOf(await mediaBarText());
        if (!(p3 > p2)) {
            throw new Error(`position did not resume: paused-at ${p2}, now ${p3}`);
        }
    });

    it('seeks through the imperative API', async () => {
        await element(by.id('media-seekto15')).tap();
        await new Promise((r) => setTimeout(r, 1500));
        const p = positionOf(await mediaBarText());
        if (!(p >= 14 && p <= 20)) {
            throw new Error(`seekto(15s) landed at ${p}`);
        }
    });

    it('routes platform media keys inbound through the bridge', async () => {
        // KEYCODE_MEDIA_PAUSE (127) — routed by the framework to the active
        // platform session, which the bridge feature-gates into the page.
        // Ground truth: position stalls. Then KEYCODE_MEDIA_PLAY (126)
        // resumes it.
        await new Promise((r) => setTimeout(r, 800));
        await keyevent('KEYCODE_MEDIA_PAUSE');
        await new Promise((r) => setTimeout(r, 1200));
        const p1 = positionOf(await mediaBarText());
        await new Promise((r) => setTimeout(r, 2000));
        const p2 = positionOf(await mediaBarText());
        if (!(p1 >= 0 && Math.abs(p2 - p1) < 0.6)) {
            throw new Error(`media key pause did not stall position: ${p1} -> ${p2}`);
        }

        await keyevent('KEYCODE_MEDIA_PLAY');
        await new Promise((r) => setTimeout(r, 2500));
        const p3 = positionOf(await mediaBarText());
        if (!(p3 > p2)) {
            throw new Error(`media key play did not resume: paused-at ${p2}, now ${p3}`);
        }
    });

    it('emits transportcommand for platform-inbound keys', async () => {
        await openDevtools();
        // nexttrack: chosen so no earlier test can have left the same log
        // line behind — a stale-line pass would prove nothing.
        await keyevent('KEYCODE_MEDIA_NEXT');
        await waitFor(element(by.text('mediaAction transportcommand nexttrack')).atIndex(0))
            .toBeVisible()
            .withTimeout(10000);
    });
});
