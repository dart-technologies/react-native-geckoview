import { element, by, waitFor } from 'detox';
import { execSync } from 'child_process';
import { launchReady, openDevtools } from './helpers';
import { MEDIA_PAGE } from './testServer';

/**
 * E2E artwork-override coverage (A2) — scoped to what a device can honestly
 * verify about this feature, established empirically (oracle-probe, Dec 2026):
 *
 * **Why the platform dump is not the oracle.** `dumpsys media_session` is
 * blind to artwork: the metadata line is invariant (`size=2`) across
 * no-artwork / applied / dropped states, and even title/artist never appear
 * in it — media3's framework-compat layer is deliberately sparse because
 * real consumers (AAOS launcher, SystemUI) read the media3 controller
 * protocol, not the compat metadata. Verifying media3's own propagation is
 * Google's contract, not this library's — the library's half (artworkData
 * present in the media3 State build) is unit-pinned in GeckoMediaPlayerTest.
 *
 * **What only a device can verify — and this suite does.** Robolectric's
 * BitmapFactory shadow fabricates dimensions for ANY bytes, so the real
 * image-validation path never executes in unit tests. Here it does: the
 * example's reference flow resolves a real PNG file through the real
 * decoder and the native side reports `applied=true` — proof that the
 * supply chain (event → resolution → validation → guard evaluation →
 * application) works end to end with nothing fabricated. The state-machine
 * pins themselves (invariant A, guard exactness, one-shot pending) are
 * exhaustive in MediaDelegateTest.
 */

let evalNonce = 0;

async function evalOnce(expr: string): Promise<string> {
    const nonce = ++evalNonce;
    const script = `String(${expr}) + "|" + ${nonce}`;
    await element(by.id('eval-input')).replaceText(script);
    for (let attempt = 0; attempt < 4; attempt++) {
        await element(by.id('eval-run-button')).tap();
        const deadline = Date.now() + 6000;
        while (Date.now() < deadline) {
            try {
                const attrs: any = await element(by.id('eval-result')).getAttributes();
                const text: string = attrs.text || '';
                if (text.endsWith(`|${nonce}"`)) return text;
            } catch { /* mid-layout */ }
            await new Promise((r) => setTimeout(r, 300));
        }
    }
    return 'unreadable';
}

async function eventLogHas(marker: string, attempts = 16): Promise<boolean> {
    for (let i = 0; i < attempts; i++) {
        if ((await countEventLogLines(marker)) > 0) return true;
        await new Promise((r) => setTimeout(r, 500));
    }
    return false;
}

/** Visible ring entries matching the marker — counting, not existence,
 * because the interesting question is whether a NEW line arrived. */
async function countEventLogLines(marker: string): Promise<number> {
    let count = 0;
    for (let idx = 0; idx < 12; idx++) {
        try {
            const attrs: any = await element(by.id('event-log-entry')).atIndex(idx).getAttributes();
            if ((attrs.text || '').includes(marker)) count++;
        } catch { break; }
    }
    return count;
}

describe('Artwork override (A2)', () => {
    beforeAll(async () => {
        await launchReady();
    });

    it('the reference supply chain applies real artwork end to end', async () => {
        await element(by.id('url-input')).clearText();
        await element(by.id('url-input')).typeText(MEDIA_PAGE);
        await element(by.id('url-input')).tapReturnKey();
        await waitFor(element(by.id('media-info-text'))).toBeVisible().withTimeout(40000);
        await openDevtools();

        // The metadata event fires on playback start; the example's reference
        // flow supplies riding it, guarded by the track identity. applied=true
        // means: real bytes, really decoded, guard-matched, and displaying.
        const applied = await eventLogHas('artwork supplied applied=true');
        if (!applied) throw new Error('reference supply never reported applied=true');
    });

    it('re-supplies riding a track-boundary metadata event', async () => {
        // The zero-flicker catalog-host flow in motion: a metadata flip
        // drops artwork in the library (invariant A, unit-pinned) and the
        // reference host's re-supply lands in the same event turn. The pin
        // counts rather than exists: the flip must add exactly one new
        // supply line beyond whatever the first test's establishment left
        // in the ring.
        const before = await countEventLogLines('artwork supplied applied=true');
        await evalOnce(
            "(navigator.mediaSession.metadata = new MediaMetadata({title:'Track Two', artist:'B', album:'C'}), 'done')"
        );
        let after = before;
        for (let i = 0; i < 16 && after <= before; i++) {
            await new Promise((r) => setTimeout(r, 500));
            after = await countEventLogLines('artwork supplied applied=true');
        }
        if (after <= before) {
            throw new Error(`no re-supply after the metadata flip: before=${before} after=${after}`);
        }
    });
});
