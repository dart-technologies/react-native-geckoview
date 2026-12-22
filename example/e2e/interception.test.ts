import { element, by, waitFor } from 'detox';
import { execSync } from 'child_process';
import { launchReady, openDevtools, establishPlayback } from './helpers';
import { MEDIA_PAGE } from './testServer';

/**
 * E2E B3 coverage: platform-command interception end to end, closing the
 * v0.3.0 verification gap (unit-verified then, never device-verified).
 *
 * The chain under test: adb-injected platform media keyevents → the
 * platform media session → the library's feature-gated dispatch → host
 * interception. The example wires interception of nexttrack/previoustrack
 * behind the intercept-media-button toggle (default off — interception is
 * opt-in host behavior) and deliberately composes nothing, so suppression
 * is directly readable.
 *
 * The emit-suppress-selective pins:
 * 1. EMIT: the transportcommand event still reaches the log.
 * 2. SUPPRESS: the page's nexttrack handler never runs — the fixture
 *    wires nexttrack to jump currentTime to 28 s, so execution would be
 *    unmistakable; the position continuing its natural advance instead
 *    is the suppression proof.
 * 3. SELECTIVE: play/pause is not intercepted — its keyevent still
 *    executes, proving interception doesn't blanket-break transport.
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

async function eventLogHas(marker: string, attempts = 14): Promise<boolean> {
    // Text matching rather than index scanning: the log accumulates
    // permission/navigation entries ahead of media ones, and the count is
    // timing-dependent. by.text matches anywhere in the tree, the same
    // pattern the media suite's transportcommand assertion uses.
    for (let i = 0; i < attempts; i++) {
        try {
            await waitFor(element(by.text(marker)).atIndex(0))
                .toBeVisible()
                .withTimeout(400);
            return true;
        } catch {
            await new Promise((r) => setTimeout(r, 400));
        }
    }
    return false;
}

describe('Platform-command interception (B3)', () => {
    beforeAll(async () => {
        await launchReady();
    });

    it('establishes playback with interception enabled', async () => {
        await navigateToMedia();
        // Autoplay races the permission round-trip under instrumentation —
        // run-level stochastic, proven across the B3 diagnosis. Establishment
        // is the prerequisite, not the subject: drive play() through the
        // eval bridge until the element confirms (see helpers).
        await establishPlayback();
        // Interception is enabled AFTER establishment, not before it:
        // device-proven (Dec 2026) that toggling the prop pre-navigation
        // poisons session activation — establishment never converged with
        // the tap first, converts in seconds without it. The subject of
        // this suite is what happens to key events once interception is
        // active, which requires it enabled only before the keys fly. The
        // mechanism (prop application vs activation interference) is an
        // open follow-up documented in docs/TESTING.md.
        await element(by.id('intercept-media-button')).tap();
        await new Promise((r) => setTimeout(r, 500));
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
    });

    it('KEYCODE_MEDIA_NEXT emits transportcommand but never executes', async () => {
        await openDevtools();
        const before = positionOf(await mediaBarText());
        await keyevent('KEYCODE_MEDIA_NEXT');

        // EMIT: the intercepted command is reported to the host.
        const emitted = await eventLogHas('mediaAction transportcommand nexttrack');
        if (!emitted) throw new Error('intercepted nexttrack never emitted transportcommand');

        // SUPPRESS: the fixture's nexttrack handler would jump position to
        // 28 s. Natural playback advances a second or two during the read
        // window — anything far short of the jump is suppression.
        await new Promise((r) => setTimeout(r, 1800));
        const after = positionOf(await mediaBarText());
        if (!(after < 20)) {
            throw new Error(`nexttrack executed despite interception: ${before} -> ${after}`);
        }
        if (!(after > before - 1)) {
            throw new Error(`position moved backwards unexpectedly: ${before} -> ${after}`);
        }
    });

    it('KEYCODE_MEDIA_PLAY_PAUSE still executes — interception is selective', async () => {
        // Play/pause is not in the interception list: the keyevent must
        // reach the page and pause playback — the position stalls.
        await keyevent('KEYCODE_MEDIA_PLAY_PAUSE');
        await new Promise((r) => setTimeout(r, 1200));
        const p1 = positionOf(await mediaBarText());
        await new Promise((r) => setTimeout(r, 2000));
        const p2 = positionOf(await mediaBarText());
        if (!(p1 >= 0 && Math.abs(p2 - p1) < 0.6)) {
            throw new Error(`non-intercepted play/pause failed to execute: ${p1} -> ${p2}`);
        }
    });
});
