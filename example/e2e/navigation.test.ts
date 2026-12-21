import { element, by, expect, waitFor } from 'detox';
import { launchReady } from './helpers';

/**
 * E2E Navigation Tests for GeckoView
 *
 * Tests core browser navigation functionality:
 * - URL loading
 * - Reload
 * - URL bar updates
 *
 * Hardened like the other suites: launchReady gates interaction on the
 * end of the startup storm, and replaceText avoids the per-keystroke
 * render churn of typeText — each keystroke on a controlled input is a
 * commit+measure cycle on the Fabric text pipeline, and that churn is
 * what widens the upstream spannable-cache race espresso occasionally
 * hits while pumping the main looper.
 */

describe('Navigation', () => {
    beforeAll(async () => {
        await launchReady();
    });

    it('should display the URL bar', async () => {
        await expect(element(by.id('url-input'))).toBeVisible();
    });

    it('should load a URL when submitted', async () => {
        await element(by.id('url-input')).replaceText('https://example.com');
        await element(by.id('url-input')).tapReturnKey();

        // Wait for page to load
        await waitFor(element(by.id('geckoview')))
            .toBeVisible()
            .withTimeout(15000);

        // URL bar should update with the loaded URL
        await waitFor(element(by.id('url-input')))
            .toHaveText('https://example.com/')
            .withTimeout(10000);
    });

    it('should reload the page when reload button is pressed', async () => {
        // Navigate to a page no other test uses: same-URL re-navigation
        // semantics in GeckoView are load-type dependent, and the address
        // bar only canonicalizes on locationChange — using a fresh origin
        // keeps the test about reload rather than about reload-vs-reload
        // ambiguity inherited from the previous test's navigation.
        await element(by.id('url-input')).replaceText('https://example.org');
        await element(by.id('url-input')).tapReturnKey();
        await waitFor(element(by.id('url-input')))
            .toHaveText('https://example.org/')
            .withTimeout(30000);

        // Press reload button
        await element(by.id('reload-button')).tap();

        // Page should still show same URL after reload
        await waitFor(element(by.id('url-input')))
            .toHaveText('https://example.org/')
            .withTimeout(30000);
    });

    it('should add https:// prefix to URLs without protocol', async () => {
        await element(by.id('url-input')).replaceText('example.com');
        await element(by.id('url-input')).tapReturnKey();

        // Should add https:// prefix
        await waitFor(element(by.id('url-input')))
            .toHaveText('https://example.com/')
            .withTimeout(15000);
    });

    it('should handle search queries', async () => {
        await element(by.id('url-input')).replaceText('test search query');
        await element(by.id('url-input')).tapReturnKey();

        // Should redirect to a search engine (wait for geckoview to be visible)
        await waitFor(element(by.id('geckoview')))
            .toBeVisible()
            .withTimeout(15000);
    });
});
