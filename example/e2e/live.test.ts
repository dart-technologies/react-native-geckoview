import { element, by, waitFor } from 'detox';
import { execSync } from 'child_process';
import { launchReady, openDevtools, evalOnce, evalFire, ensureEvalInputReachable, establishPlayback } from './helpers';
import { LIVE_PAGE, MEDIA_PAGE } from './testServer';

jest.retryTimes(0);

/**
 * Live-stream witness (D3) — closes the C3 verification loop against the
 * hermetic unbounded-stream fixture. docs/DESIGN-live-stream-semantics.md
 * scoped the assertions: position advancing, seek commands absent, and the
 * duration semantics honest about what the platform publishes.
 *
 * Fixture premise, empirically established (liveprobe, same harness): gecko
 * derives a HUGE-FINITE duration (~268435s — the 0xffffffff sentinel size
 * divided by the WAV bitrate), not Infinity. The Infinity/NaN path of leg-2
 * sanitization is real but unreachable through this fixture shape — it stays
 * Kotlin-pinned. What the fixture does produce end-to-end:
 *
 * - `seekable` empty at the element — the non-seekable truth of the stream
 * - position advancing in real time — playback correctness on an unbounded
 *   source with no content-length end
 * - duration transparency at the JS contract — raw values reach hosts
 *   (hosts may legitimately render live semantics; the platform surface is
 *   the sanitized one)
 * - ACTION_SEEK_TO absent from the platform session's legacy action
 *   projection (leg 3, end-to-end) — seekability never materializes
 */

function adbShell(cmd: string): string {
    const serial = process.env.ANDROID_SERIAL || 'emulator-5554';
    try {
        return execSync(`adb -s ${serial} shell ${cmd}`, { timeout: 10000 }).toString();
    } catch {
        return '';
    }
}

function mediaSessionDump(): string {
    return adbShell('dumpsys media_session');
}

// Legacy PlaybackState action bits the framework shim projects.
const ACTION_PLAY = 4;
const ACTION_PAUSE = 2;
const ACTION_SEEK_TO = 256;

/**
 * evalOnce returns the devtools rendering: `ok: ` followed by the bridge's
 * JSON-encoded result string, itself nonce-suffixed (`content|42"`). Unwrap
 * both layers: strip the prefix, decode the JSON string literal, drop the
 * nonce. Empty string on anything unexpected — callers assert, so a failed
 * unwrap surfaces as a wrong value, not a silent pass.
 */
function unwrapEval(raw: string): string {
    if (!raw.startsWith('ok: ')) return '';
    try {
        const decoded = JSON.parse(raw.slice(4)) as string;
        return decoded.replace(/\|\d+$/, '');
    } catch {
        return '';
    }
}

async function navigateToLive() {
    await element(by.id('url-input')).clearText();
    await element(by.id('url-input')).typeText(LIVE_PAGE);
    await element(by.id('url-input')).tapReturnKey();
}

async function mediaBarText(): Promise<string> {
    const attrs = await element(by.id('media-info-text')).getAttributes();
    return (attrs as { text?: string }).text || '';
}

describe('Live-stream semantics', () => {
    beforeAll(async () => {
        await launchReady();
    });

    it('establishes playback on the unbounded stream with the fixture premise', async () => {
        await navigateToLive();
        await new Promise((r) => setTimeout(r, 5000));
        await openDevtools();
        await ensureEvalInputReachable();

        await evalOnce("(document.getElementById('player').play(), 1)");
        const deadline = Date.now() + 15000;
        let playing = false;
        while (Date.now() < deadline) {
            const paused = await evalOnce("document.getElementById('player').paused");
            if (paused.includes('false')) { playing = true; break; }
            await new Promise((r) => setTimeout(r, 1000));
        }
        if (!playing) throw new Error('live playback never established');

        // The fixture premise — recorded as evidence before assertion:
        // huge-finite duration (sentinel-derived), empty seekable.
        const premiseRaw = unwrapEval(await evalOnce(
            "JSON.stringify({" +
            "d:document.getElementById('player').duration," +
            "seekLen:document.getElementById('player').seekable.length})"
        ));
        const premise = JSON.parse(premiseRaw);
        console.log('fixture premise: ' + JSON.stringify(premise));
        // detox hijacks the global expect — assertions here are throw-based,
        // the harness idiom.
        if (premise.seekLen !== 0) throw new Error(`seekable must be empty on a live stream: ${premise.seekLen}`);
        // Duration must be huge (a live broadcast has no end) — the sentinel
        // derivation yields ~268435s; assert order-of-magnitude, not exactness.
        if (!(premise.d > 100000)) throw new Error(`duration must be huge-finite: ${premise.d}`);
    });

    it('advances position in real time on the unbounded stream', async () => {
        const t1 = parseFloat(unwrapEval(await evalOnce("document.getElementById('player').currentTime")));
        await new Promise((r) => setTimeout(r, 3000));
        const t2 = parseFloat(unwrapEval(await evalOnce("document.getElementById('player').currentTime")));
        console.log(`position samples: ${t1} -> ${t2}`);
        if (!(t2 > t1)) throw new Error(`position did not advance: ${t1} -> ${t2}`);
    });

    it('renders duration transparently at the JS contract surface', async () => {
        // The media bar renders [pos/dur] from raw bridge values — the JS
        // contract is transparency (sanitization is platform-side only).
        await waitFor(element(by.id('media-info-text')))
            .toBeVisible()
            .withTimeout(15000);
        const deadline = Date.now() + 10000;
        let text = '';
        while (Date.now() < deadline) {
            text = await mediaBarText();
            if (/\[\d+\.\d\/\d{6,}\.\ds\]/.test(text)) break;
            await new Promise((r) => setTimeout(r, 500));
        }
        console.log('media bar witness: ' + text);
        if (!/\[\d+\.\d\/\d{6,}\.\ds\]/.test(text)) {
            throw new Error(`raw huge duration not rendered transparently: "${text}"`);
        }
    });

    it('projects no seek action to the platform session during playback', async () => {
        // Leg 3 end-to-end: the framework shim's legacy action projection
        // must not carry ACTION_SEEK_TO for the non-seekable stream.
        // Captured mid-playback — the post-teardown dump is stale evidence.
        const dump = mediaSessionDump();
        const stateLine = dump.split('\n').find((l) => l.includes('state=PlaybackState'));
        console.log('platform witness: ' + (stateLine || 'no state line'));
        if (!stateLine) throw new Error('no media session visible in platform dump during playback');

        const actionsMatch = stateLine.match(/actions=(\d+)/);
        if (!actionsMatch) throw new Error('no actions field in platform playback state');
        const actions = parseInt(actionsMatch[1], 10);
        console.log(`platform actions bitmask: ${actions} (seek=${(actions & ACTION_SEEK_TO) !== 0})`);
        if ((actions & ACTION_SEEK_TO) !== 0) {
            throw new Error(`ACTION_SEEK_TO must not project for a non-seekable stream: actions=${actions}`);
        }
    });

    it('positive control: the seekable media page does project ACTION_SEEK_TO', async () => {
        // Absence-of-evidence is meaningless without evidence the projection
        // is faithful: the same capture against the seekable fixture must
        // show ACTION_SEEK_TO, or the live-stream absence above proves nothing.
        // Mid-suite chrome navigation does not commit during/after media
        // playback on this harness — url-input accepts the text but neither
        // espresso tapReturnKey nor real-input-pipeline keyevent ENTER fires
        // the submit (probe-verified: the page never navigates, playback
        // currentTime never interrupts). Suite-start navigation works fine;
        // the swallow is specific to the post-playback focus state and is a
        // separate recorded finding. The control needs the seekable page
        // playing, not chrome realism — eval-driven navigation is the honest
        // path here: a real gecko navigation, just not chrome-initiated.
        await evalFire("location.href = '" + MEDIA_PAGE + "'");
        await new Promise((r) => setTimeout(r, 5000));
        await establishPlayback();

        const dump = mediaSessionDump();
        const stateLine = dump.split('\n').find((l) => l.includes('state=PlaybackState'));
        console.log('control witness: ' + (stateLine || 'no state line'));
        if (!stateLine) throw new Error('no media session visible during control playback');
        const actionsMatch = stateLine.match(/actions=(\d+)/);
        if (!actionsMatch) throw new Error('no actions field in control playback state');
        const actions = parseInt(actionsMatch[1], 10);
        console.log(`control actions bitmask: ${actions} (seek=${(actions & ACTION_SEEK_TO) !== 0})`);
        if ((actions & ACTION_SEEK_TO) === 0) {
            throw new Error(
                `positive control failed: ACTION_SEEK_TO absent on SEEKABLE media (actions=${actions}) — ` +
                'the legacy projection is unfaithful and the live-stream witness is meaningless'
            );
        }
    });
});
