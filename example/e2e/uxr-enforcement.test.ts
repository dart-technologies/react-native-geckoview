import { element, by, waitFor } from 'detox';
import { execSync } from 'child_process';
import { launchReady } from './helpers';
import { MEDIA_PAGE, PAGE_TWO } from './testServer';

/**
 * E2E UX-restriction enforcement — the v0.4.0 playback-restriction contract
 * (docs/DESIGN-playback-restriction-contract.md) proven end to end on an
 * automotive image.
 *
 * The chain under test: emulator driving-state injection → car service UX
 * restrictions → the example's reference wiring (CarUxRestrictionWiring) →
 * the library's playback gate → pause-preserve enforcement on live media —
 * and back out: parked again → playback re-allowed through the very
 * platform-inbound path that was blocked while driving.
 *
 * Pause-preserve semantics are the point of the assertions: navigation
 * keeps working while restricted (only playback is gated), position state
 * survives the restriction episode (nothing is closed or reloaded), and
 * playback recovers without any host intervention once parked.
 *
 * AAOS-only by construction: the driving-state injection surface
 * (`cmd car_service emulate-driving-state`) does not exist on phones, so
 * the suite self-skips unless the device reports the automotive
 * characteristic. The emulator's driving state is car-service-global and
 * persists across app restarts — the suite forces parked at entry and
 * restores it in afterAll even on failure, so a red run cannot poison
 * later suites.
 */

const serial = process.env.ANDROID_SERIAL || 'emulator-5554';

function adb(args: string): string {
    return execSync(`adb -s ${serial} shell ${args}`, { encoding: 'utf8' });
}

function isAutomotive(): boolean {
    try {
        return adb('getprop ro.build.characteristics').includes('automotive');
    } catch {
        return false;
    }
}

function setDrivingState(state: 'drive' | 'park') {
    execSync(`adb -s ${serial} shell cmd car_service emulate-driving-state ${state}`);
}

async function keyevent(keycode: string) {
    execSync(`adb -s ${serial} shell input keyevent ${keycode}`);
}

async function mediaBarText(): Promise<string> {
    const attrs = await element(by.id('media-info-text')).getAttributes();
    return (attrs as { text?: string }).text || '';
}

function positionOf(text: string): number {
    const m = text.match(/\[([0-9.]+)\//);
    return m ? parseFloat(m[1]) : -1;
}

async function navigateTo(url: string) {
    await element(by.id('url-input')).clearText();
    await element(by.id('url-input')).typeText(url);
    await element(by.id('url-input')).tapReturnKey();
}

/** Position stall proof: two reads separated by the cadence window must not advance. */
async function expectStalled(context: string): Promise<number> {
    await new Promise((r) => setTimeout(r, 1200));
    const p1 = positionOf(await mediaBarText());
    await new Promise((r) => setTimeout(r, 2000));
    const p2 = positionOf(await mediaBarText());
    if (!(p1 >= 0 && Math.abs(p2 - p1) < 0.6)) {
        throw new Error(`${context}: position advanced while restricted: ${p1} -> ${p2}`);
    }
    return p2;
}

const describeAutomotive = isAutomotive() ? describe : describe.skip;

describeAutomotive('UXR playback enforcement (AAOS)', () => {
    beforeAll(async () => {
        // Determinism: the driving state is device-global and survives
        // process death — never inherit whatever a previous run left.
        setDrivingState('park');
        await new Promise((r) => setTimeout(r, 1500));
        await launchReady();
    });

    afterAll(() => {
        // Restore even on failure — a red run must not leave later suites
        // (which assume playback works) running under restriction.
        try {
            setDrivingState('park');
        } catch {
            // Best effort — the next run's beforeAll re-forces it anyway.
        }
    });

    it('plays freely while parked', async () => {
        await navigateTo(MEDIA_PAGE);
        await waitFor(element(by.id('media-info-text')))
            .toBeVisible()
            .withTimeout(20000);
        const first = positionOf(await mediaBarText());
        await new Promise((r) => setTimeout(r, 2500));
        const second = positionOf(await mediaBarText());
        if (!(first >= 0 && second > first)) {
            throw new Error(`parked baseline did not advance: ${first} -> ${second}`);
        }
    });

    it('pauses playback when driving starts, preserving position', async () => {
        setDrivingState('drive');
        // Propagation: car service → wiring listener → gate → enforcement
        // pause → page pause handler. Device-local, but grant it slack.
        const stalledAt = await expectStalled('drive onset');
        // Pause-preserve, not destructive-close: the position at stall is
        // mid-stream (not reset to 0), proving the session survived.
        if (!(stalledAt > 0.5)) {
            throw new Error(`position reset on restriction — destructive behavior: ${stalledAt}`);
        }
    });

    it('blocks platform-inbound transport while restricted', async () => {
        await keyevent('KEYCODE_MEDIA_PLAY');
        await expectStalled('inbound play while restricted');
    });

    it('keeps navigation working while restricted', async () => {
        // The pause-preserve contract's core separation: only playback is
        // gated. Loading a different page must succeed mid-restriction.
        await navigateTo(PAGE_TWO);
        await waitFor(element(by.id('url-input')))
            .toHaveText(PAGE_TWO)
            .withTimeout(15000);
    });

    it('re-allows playback when parked again, through the same inbound path', async () => {
        // Back on the media page — a fresh element, since navigation
        // legitimately replaced the old one (restriction never did).
        await navigateTo(MEDIA_PAGE);
        await waitFor(element(by.id('media-info-text')))
            .toBeVisible()
            .withTimeout(20000);
        // Restrict again before parking, so the resume proof exercises the
        // full restricted→unrestricted transition on a live element.
        await new Promise((r) => setTimeout(r, 2000));
        setDrivingState('drive');
        const stalledAt = await expectStalled('re-restricted');

        setDrivingState('park');
        await new Promise((r) => setTimeout(r, 1500));
        await keyevent('KEYCODE_MEDIA_PLAY');
        await new Promise((r) => setTimeout(r, 2500));
        const resumed = positionOf(await mediaBarText());
        if (!(resumed > stalledAt)) {
            throw new Error(`playback did not resume after parking: stalled-at ${stalledAt}, now ${resumed}`);
        }
    });
});
