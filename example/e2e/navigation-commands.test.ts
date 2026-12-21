import { device, element, by, expect, waitFor } from 'detox';

/**
 * Navigation-command coverage: goBack/goForward/stop — the commands whose
 * threading contract the PR #9 fix re-established. Every one of these taps
 * enters the native module on the native-modules thread.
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

describe('Navigation commands', () => {
    beforeAll(async () => {
        await device.launchApp({ newInstance: true });
    });

    it('goBack returns to the previous page and goForward re-advances', async () => {
        await openDevtools();

        await navigateTo('https://example.com');
        await waitFor(element(by.text('locationChange https://example.com/')).atIndex(0))
            .toBeVisible()
            .withTimeout(20000);

        await navigateTo('https://www.iana.org/domains/example');
        await waitFor(element(by.text('locationChange https://www.iana.org/domains/example')).atIndex(0))
            .toBeVisible()
            .withTimeout(20000);

        await element(by.id('back-button')).tap();
        await waitFor(element(by.text('locationChange https://example.com/')).atIndex(0))
            .toBeVisible()
            .withTimeout(15000);

        await element(by.id('forward-button')).tap();
        await waitFor(element(by.text('locationChange https://www.iana.org/domains/example')).atIndex(0))
            .toBeVisible()
            .withTimeout(15000);
    });

    it('stop halts an in-flight load without crashing', async () => {
        await navigateTo('https://example.com');
        // Stop immediately — even if the page already finished, stop is a
        // documented no-op and must not throw.
        await element(by.id('stop-button')).tap();
        // The app must remain responsive: the dev panel still visible.
        await waitFor(element(by.id('devtools-panel'))).toBeVisible().withTimeout(8000);
    });
});
