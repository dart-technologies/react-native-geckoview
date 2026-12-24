import { element, by, waitFor } from 'detox';
import { execSync } from 'child_process';
import { launchReady, openDevtools, evalOnce } from './helpers';
import { MEDIA_PAGE } from './testServer';

/**
 * B2 decomposition probe — WHERE does the AAOS rotary chain break?
 *
 * The rotary-probe established an exact oracle (paused media, element-direct
 * currentTime) and showed car-service rotary injection moves nothing. That
 * negative decomposes into two links:
 *
 *   A. does KEYCODE_NAVIGATE_NEXT/PREVIOUS drive transport when it reaches
 *      the input pipeline as a keyevent? (the B1 feature, rotary-mapped)
 *   B. does car-service rotary injection deliver those keyevents to the app
 *      at all? (the AAOS platform topology question)
 *
 * A passing while B fails means the library's rotary keymap is correct and
 * the gap is platform-level delivery — exactly the evidence B2 exists to
 * produce, since it decides whether rotary needs a different integration
 * seam (e.g. a rotary input service or focus-composition design).
 */

const SERIAL = process.env.ANDROID_SERIAL || 'emulator-5554';

function shell(cmd: string): string {
    return execSync(`adb -s ${SERIAL} shell ${cmd}`).toString();
}

function isAutomotive(): boolean {
    try {
        return shell('getprop ro.build.characteristics').includes('automotive');
    } catch {
        return false;
    }
}


async function currentTime(): Promise<number> {
    const out = await evalOnce("document.getElementById('player').currentTime");
    const m = out.match(/ok: "([\d.]+)\|/);
    if (!m) {
        // Fail fast, never NaN-tolerate: this probe's entire purpose is
        // precise measurement, so an unreadable oracle IS the failure — the
        // NaN-tolerant version burned the whole 300 s budget spinning empty
        // measurements whose buffered console output never even flushed.
        throw new Error(`rotary probe oracle unreadable: "${out}"`);
    }
    return parseFloat(m[1]);
}

async function measureInjected(label: string, injection: () => void): Promise<number> {
    const before = await currentTime();
    injection();
    await new Promise((r) => setTimeout(r, 1000));
    const after = await currentTime();
    const delta = after - before;
    console.log(`PROBE-DECOMPOSE ${label}: ${before} -> ${after} delta ${delta.toFixed(2)}`);
    return delta;
}

// AAOS-only by construction: car-service rotary injection (link B) does not
// exist on phones — `cmd car_service` errors out, and execSync would throw
// mid-probe. The AAOS verdict is recorded in
// docs/VERIFICATION-d2-aaos-media-transport.md.
const describeAutomotive = isAutomotive() ? describe : describe.skip;

describeAutomotive('rotary decomposition probe (B2)', () => {
    it('separates keyevent transport from car-service delivery', async () => {
        await launchReady();
        // AAOS activation is flaky in both directions of emulator age —
        // cold-boot network decay early, compositing decay late. One
        // re-navigation covers the transient cases; a persistent miss is
        // evidence, not noise.
        let activated = false;
        for (let nav = 0; nav < 2 && !activated; nav++) {
            await element(by.id('url-input')).clearText();
            await element(by.id('url-input')).typeText(MEDIA_PAGE);
            await element(by.id('url-input')).tapReturnKey();
            try {
                await waitFor(element(by.id('media-info-text'))).toBeVisible().withTimeout(40000);
                activated = true;
            } catch { console.log(`PROBE-DECOMPOSE activation attempt ${nav} missed`); }
        }
        if (!activated) throw new Error('media never activated across two navigations');
        await openDevtools();
        for (let i = 0; i < 8; i++) {
            try {
                await element(by.id('eval-input')).replaceText('probe');
                await element(by.id('eval-input')).replaceText('');
                break;
            } catch {
                try { await element(by.id('devtools-panel')).swipe('up', 'fast', 0.6); } catch { /* end */ }
            }
        }

        // Establish and park at mid-stream, then pause for the exact oracle.
        await evalOnce("(document.getElementById('player').play(), 1)");
        let playing = false;
        for (let i = 0; i < 10 && !playing; i++) {
            const a = await currentTime();
            await new Promise((r) => setTimeout(r, 1200));
            const b = await currentTime();
            if (b > a + 0.4) playing = true;
        }
        console.log(`PROBE-DECOMPOSE playing=${playing}`);
        if (!playing) throw new Error('playback never established');
        await evalOnce("(document.getElementById('player').currentTime = 12, 1)");
        await new Promise((r) => setTimeout(r, 600));
        await evalOnce("(document.getElementById('player').pause(), 1)");
        await new Promise((r) => setTimeout(r, 1000));
        const f0 = await currentTime();
        const f1 = await currentTime();
        console.log(`PROBE-DECOMPOSE frozen check: ${f0} vs ${f1}`);

        // LINK A — direct keyevent of the rotary-mapped codes. KEYCODE_NAVIGATE_NEXT
        // is 261 per AOSP; expect exactly +10 (paused, so zero playback noise).
        const deltaA1 = await measureInjected('A: keyevent NAVIGATE_NEXT(261)', () => shell('input keyevent 261'));
        const deltaA2 = await measureInjected('A: keyevent NAVIGATE_PREVIOUS(260)', () => shell('input keyevent 260'));

        // LINK B — car-service rotary injection, same expectation if the
        // platform delivers rotation as those keyevents to the app.
        shell('logcat -c'); // clean for injection-window capture
        const deltaB1 = await measureInjected('B: car-service rotary clockwise', () => shell('cmd car_service inject-rotary -c true'));
        const deltaB2 = await measureInjected('B: car-service rotary counterclockwise', () => shell('cmd car_service inject-rotary'));

        // Platform evidence: did ANY keyevent surface in the input system?
        try {
            const log = execSync(`adb -s ${SERIAL} shell logcat -d 2>/dev/null | grep -iE "navigate|rotary|keyevent" | tail -8`).toString();
            console.log('PROBE-DECOMPOSE logcat window:', JSON.stringify(log.slice(0, 600)));
        } catch { console.log('PROBE-DECOMPOSE logcat capture failed'); }

        console.log(`PROBE-DECOMPOSE VERDICT linkA-next=${Math.abs(deltaA1 - 10) < 2.5 ? 'PASS' : 'FAIL'} linkA-prev=${Math.abs(deltaA2 + 10) < 2.5 ? 'PASS' : 'FAIL'} linkB-cw=${Math.abs(deltaB1 - 10) < 2.5 ? 'PASS' : 'FAIL'} linkB-ccw=${Math.abs(deltaB2 + 10) < 2.5 ? 'PASS' : 'FAIL'}`);
    }, 300000);
});
