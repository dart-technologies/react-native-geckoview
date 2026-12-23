import { element, by, waitFor } from 'detox';
import { execSync } from 'child_process';
import { launchReady, establishPlayback, openDevtools, evalOnce } from './helpers';
import { MEDIA_PAGE, PAGE_TWO } from './testServer';

/**
 * E2E B1 coverage: focus-independent D-pad transport end to end.
 *
 * The chain under test: adb-injected DPAD keyevents (no dedicated media
 * keys involved) → Android focus dispatch → GeckoTransportView
 * pre-dispatch interception → MediaDelegate.dispatchTransportCommand →
 * the page's media element. Position advance/stall in the media bar is
 * the ground-truth oracle, identical to the media suite.
 *
 * The non-vacuity pairs:
 * - interception ON: center toggles playback, right seeks forward
 * - interception OFF (toggle): the same keys change nothing
 *
 * Focus honesty: the suite deliberately does NOT manage focus beyond what
 * navigation produces — the feature exists for ambiguous-focus reality.
 * If a focus state defeats view-level interception on the example's
 * chrome-heavy layout, that is a real finding about the embedding shape
 * boundary, and it lands in the docs rather than being hidden by test
 * choreography.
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
    // Platform reality, verified by trace: the first DPAD DOWN after any
    // touch interaction is absorbed by the system's touch-mode exit — only
    // its UP reaches the app. Every detox tap re-enters touch mode, so each
    // test key is potentially "first". Prime with a sacrificial unmapped
    // press (DPAD_UP is in no keymap, falls through harmlessly) so the key
    // under test always arrives with its DOWN event intact. Real TV/rotary
    // users know this as the first-press focus wake; it is platform
    // behavior, not a library defect.
    execSync(`adb -s ${serial} shell input keyevent KEYCODE_DPAD_UP`);
    await new Promise((r) => setTimeout(r, 250));
    execSync(`adb -s ${serial} shell input keyevent ${keycode}`);
}

async function expectPositionStalled() {
    await new Promise((r) => setTimeout(r, 1200));
    const p1 = positionOf(await mediaBarText());
    await new Promise((r) => setTimeout(r, 2000));
    const p2 = positionOf(await mediaBarText());
    if (!(p1 >= 0 && Math.abs(p2 - p1) < 0.6)) {
        throw new Error(`position moved while it should stall: ${p1} -> ${p2}`);
    }
    return p2;
}

describe('D-pad transport (B1)', () => {
    beforeAll(async () => {
        await launchReady();
    });

    it('activates media for the transport tests', async () => {
        await navigateToMedia();
        // Eval-driven deterministic establishment — the autoplay race is
        // run-level stochastic (see helpers.establishPlayback).
        await establishPlayback();
        await waitFor(element(by.id('media-info-text')))
            .toBeVisible()
            .withTimeout(20000);
        const deadline = Date.now() + 10000;
        let text = '';
        while (Date.now() < deadline) {
            text = await mediaBarText();
            if (text.includes('Hermetic Tone')) break;
            await new Promise((r) => setTimeout(r, 500));
        }
        if (!text.includes('Hermetic Tone')) {
            throw new Error(`metadata missing from media bar: "${text}"`);
        }
        // Let playback establish a moving position before transport input.
        await new Promise((r) => setTimeout(r, 2500));
    });

    it('KEYCODE_DPAD_CENTER pauses playback while media is active', async () => {
        await keyevent('KEYCODE_DPAD_CENTER');
        await expectPositionStalled();
    });

    it('KEYCODE_DPAD_CENTER again resumes playback', async () => {
        await keyevent('KEYCODE_DPAD_CENTER');
        await new Promise((r) => setTimeout(r, 2500));
        const p1 = positionOf(await mediaBarText());
        await new Promise((r) => setTimeout(r, 1500));
        const p2 = positionOf(await mediaBarText());
        if (!(p2 > p1)) {
            throw new Error(`position did not resume after center toggle: ${p1} -> ${p2}`);
        }
    });

    it('KEYCODE_DPAD_RIGHT seeks forward while media is active', async () => {
        const before = positionOf(await mediaBarText());
        await keyevent('KEYCODE_DPAD_RIGHT');
        await new Promise((r) => setTimeout(r, 1800));
        const after = positionOf(await mediaBarText());
        // SEEK_INCREMENT_MS is 10 s; playback advances during the waits too,
        // so accept anything clearly beyond playback-only advance.
        if (!(after > before + 6)) {
            throw new Error(`dpad-right did not seek forward: ${before} -> ${after}`);
        }
    });

    it('with the transport toggle OFF the same keys change nothing', async () => {
        // The non-vacuity negative: disable interception, then verify the
        // center key no longer reaches playback. Position keeps advancing
        // through both keypresses — playback must be undisturbed.
        await element(by.id('dpad-transport-button')).tap();
        await new Promise((r) => setTimeout(r, 800));

        const before = positionOf(await mediaBarText());
        await keyevent('KEYCODE_DPAD_CENTER');
        await new Promise((r) => setTimeout(r, 1500));
        await keyevent('KEYCODE_DPAD_RIGHT');
        await new Promise((r) => setTimeout(r, 1500));
        const after = positionOf(await mediaBarText());

        // Playback was never paused nor seeked: position advanced by roughly
        // playback rate alone (under 6 s of wall time in the window, and no
        // 10 s seek jump).
        if (!(after > before && after < before + 6)) {
            throw new Error(`keys changed playback despite toggle OFF: ${before} -> ${after}`);
        }

        // Restore for other suites — the toggle is app state.
        await element(by.id('dpad-transport-button')).tap();
    });

    it('mid-playback url-input submit navigates — the editing-focus yield', async () => {
        // Regression pin for the navigation-swallow defect (H1, root-caused
        // 2026-12-23): with media active and enter transport-mapped, the
        // activity-forwarding path ate the url bar's submit key as
        // togglePlayPause ahead of window dispatch. The library's
        // editing-focus yield must let the submit through. Playback is
        // playing and interception is ON at this point in the suite — the
        // exact configuration that reproduced the swallow.
        // Vacuity guard: with no active media the interception is gated off
        // and navigation succeeds trivially — the pin would pass without
        // exercising the yield at all. Playback must be active at entry.
        const bar = await mediaBarText();
        if (!bar.includes('Hermetic Tone')) {
            throw new Error(`pin is vacuous without active playback (bar: ${bar.slice(0, 60)})`);
        }

        await element(by.id('url-input')).clearText();
        await element(by.id('url-input')).typeText(PAGE_TWO);
        await element(by.id('url-input')).tapReturnKey();
        await new Promise((r) => setTimeout(r, 5000));

        await openDevtools();
        const loc = await evalOnce('location.href');
        if (!loc.includes('/two')) {
            throw new Error(`mid-playback submit did not navigate (location: ${loc}) — editing-focus yield regressed`);
        }
        // Panel stays open; the media bar assertions of later tests read
        // through it fine (established choreography in every suite).
    });
});
