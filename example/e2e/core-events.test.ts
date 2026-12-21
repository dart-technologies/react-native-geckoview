import { device, element, by, expect, waitFor } from 'detox';

/**
 * Core event-pipeline coverage: navigation must produce the documented
 * onGecko* event sequence end to end. This is also the threading-regression
 * validation — if browser commands throw off the UI thread, no navigation
 * happens and every assertion here times out.
 *
 * The dev-tools event log is the assertion surface.
 */

async function openDevtools() {
    await element(by.id('devtools-button')).tap();
    await waitFor(element(by.id('devtools-panel'))).toBeVisible().withTimeout(8000);
}

async function navigateTo(url: string) {
    await element(by.id('url-input')).clearText();
    await element(by.id('url-input')).typeText(url);
    await element(by.id('url-input')).tapReturnKey();
}

describe('Core event pipeline', () => {
    beforeAll(async () => {
        await device.launchApp({ newInstance: true });
    });

    it('fires pageStart, locationChange and pageStop for a navigation', async () => {
        await openDevtools();
        await navigateTo('https://example.com');

        await waitFor(element(by.text('pageStart https://example.com/')).atIndex(0))
            .toBeVisible()
            .withTimeout(20000);
        await waitFor(element(by.text('locationChange https://example.com/')).atIndex(0))
            .toBeVisible()
            .withTimeout(10000);
        await waitFor(element(by.text('pageStop success=true')).atIndex(0))
            .toBeVisible()
            .withTimeout(10000);
    });

    it('fires securityChange for a secure origin', async () => {
        await waitFor(element(by.text('securityChange secure=true')).atIndex(0))
            .toBeVisible()
            .withTimeout(10000);
    });

    it('fires titleChange with the document title', async () => {
        await waitFor(element(by.text('titleChange Example Domain')).atIndex(0))
            .toBeVisible()
            .withTimeout(10000);
    });
});
