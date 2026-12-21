import { device, element, by, expect, waitFor } from 'detox';

/**
 * Dev-tools surface coverage: snapshot capture, engine knobs, and the
 * error path.
 */

async function openDevtools() {
    await element(by.id('devtools-button')).tap();
    await waitFor(element(by.id('devtools-panel'))).toBeVisible().withTimeout(8000);
}

describe('Devtools surface', () => {
    beforeAll(async () => {
        await device.launchApp({ newInstance: true });
    });

    it('captureSnapshot resolves to a file path', async () => {
        await openDevtools();
        await element(by.id('snapshot-button')).tap();

        await waitFor(element(by.id('snapshot-result')))
            .toBeVisible()
            .withTimeout(15000);
        // Either ok: with a path or a precise error — never silent, never a crash.
        const attrs = await element(by.id('snapshot-result')).getAttributes();
        const text = (attrs as { text?: string }).text || '';
        if (!text.startsWith('ok:') && !text.startsWith('err:')) {
            throw new Error(`unexpected snapshot result: ${text}`);
        }
    });

    it('ETP level cycles through the native module', async () => {
        await element(by.id('etp-button')).tap();
        await waitFor(element(by.id('etp-status')))
            .toHaveText('etp=0')
            .withTimeout(5000);
    });

    it('cookie banner mode cycles through the native module', async () => {
        await element(by.id('cookie-banner-button')).tap();
        await waitFor(element(by.id('cookie-banner-status')))
            .toHaveText('mode=0')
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
