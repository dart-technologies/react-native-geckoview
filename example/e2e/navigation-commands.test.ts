import { element, by, expect, waitFor } from 'detox';
import { launchReady, openDevtools } from './helpers';
import { PAGE_ONE, PAGE_TWO } from './testServer';

/**
 * Navigation-command coverage: goBack/goForward/stop — the commands whose
 * threading contract the PR #9 fix re-established. Every one of these taps
 * enters the native module on the native-modules thread.
 */

async function navigateTo(url: string) {
    await element(by.id('url-input')).clearText();
    await element(by.id('url-input')).typeText(url);
    await element(by.id('url-input')).tapReturnKey();
}

describe('Navigation commands', () => {
    beforeAll(async () => {
        await launchReady();
    });

    it('goBack returns to the previous page and goForward re-advances', async () => {
        await openDevtools();

        await navigateTo(PAGE_ONE);
        await waitFor(element(by.text(`locationChange ${PAGE_ONE}`)).atIndex(0))
            .toBeVisible()
            .withTimeout(20000);

        // Two distinguishable pages on the hermetic origin (see
        // testServer.ts): external second origins fast-fail intermittently
        // under this harness, and the previously used
        // www.iana.org/domains/example 301-redirects, so the asserted
        // pre-redirect locationChange could never be observed.
        await navigateTo(PAGE_TWO);
        // Cold-origin margin: the first visit to a fresh origin pays full
        // DNS+TLS+first-render on a software-rendered emulator — observed
        // past the 20s mark even though the sequence is otherwise normal.
        await waitFor(element(by.text(`locationChange ${PAGE_TWO}`)).atIndex(0))
            .toBeVisible()
            .withTimeout(20000);

        await element(by.id('back-button')).tap();
        await waitFor(element(by.text(`locationChange ${PAGE_ONE}`)).atIndex(0))
            .toBeVisible()
            .withTimeout(15000);

        await element(by.id('forward-button')).tap();
        await waitFor(element(by.text(`locationChange ${PAGE_TWO}`)).atIndex(0))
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
