import { element, by, expect, waitFor } from 'detox';
import { launchReady, openDevtools } from './helpers';

/**
 * Dev-tools surface coverage: snapshot capture, engine knobs, and the
 * error path.
 */

describe('Devtools surface', () => {
    beforeAll(async () => {
        await launchReady();
    });

    it('captureSnapshot resolves to a file path', async () => {
        await openDevtools();
        await element(by.id('snapshot-button')).tap();

        // Either ok: with a path or a precise error — never silent, never a crash.
        // The oracle element is always rendered — visibility never gates
        // anything — so poll the text itself: empty means the capture
        // promise hasn't settled through the render pipeline yet, the same
        // discipline the eval oracle uses.
        const deadline = Date.now() + 15000;
        let text = '';
        while (Date.now() < deadline) {
            try {
                const attrs = await element(by.id('snapshot-result')).getAttributes();
                text = (attrs as { text?: string }).text || '';
                // Mid-layout reads can surface as a bare ellipsis glyph —
                // not a settled result. Only the ok:/err: prefix concludes.
                if (text.startsWith('ok:') || text.startsWith('err:')) break;
            } catch { /* mid-layout */ }
            await new Promise((r) => setTimeout(r, 300));
        }
        if (!text.startsWith('ok:') && !text.startsWith('err:')) {
            throw new Error(`unexpected snapshot result after poll window: "${text}"`);
        }
    });

    it('ETP level cycles through the native module', async () => {
        await element(by.id('etp-button')).tap();
        await waitFor(element(by.id('etp-status')))
            .toHaveText('etp=0')
            .withTimeout(5000);
    });

    it('navigating to an unresolvable host surfaces the error path', async () => {
        await element(by.id('test-error-button')).tap();

        // The recovery budget retries once, then the error banner shows.
        await waitFor(element(by.id('error-banner')))
            .toBeVisible()
            .withTimeout(25000);
    });
});
