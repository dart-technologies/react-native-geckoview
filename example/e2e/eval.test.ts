import { device, element, by, expect, waitFor } from 'detox';

/**
 * evaluateJavaScript coverage: the trusted-bridge round trip. Arithmetic
 * proves the eval executes; a DOM probe proves it runs against the loaded
 * document; the threading contract is exercised since eval enters on the
 * native-modules thread.
 */

async function openDevtools() {
    await element(by.id('devtools-button')).tap();
    await waitFor(element(by.id('devtools-panel'))).toBeVisible().withTimeout(8000);
}

describe('evaluateJavaScript', () => {
    beforeAll(async () => {
        await device.launchApp({ newInstance: true });
    });

    it('evaluates arithmetic and returns the result', async () => {
        await openDevtools();

        await element(by.id('eval-input')).clearText();
        await element(by.id('eval-input')).typeText('1+1');
        await element(by.id('eval-run-button')).tap();

        await waitFor(element(by.id('eval-result')))
            .toHaveText('ok: 2')
            .withTimeout(15000);
    });

    it('evaluates DOM access against the loaded document', async () => {
        // Navigate somewhere with a known document first.
        await element(by.id('url-input')).clearText();
        await element(by.id('url-input')).typeText('https://example.com');
        await element(by.id('url-input')).tapReturnKey();
        await waitFor(element(by.text('pageStop success=true')).atIndex(0))
            .toBeVisible()
            .withTimeout(20000);

        await element(by.id('eval-input')).clearText();
        await element(by.id('eval-input')).typeText('document.title');
        await element(by.id('eval-run-button')).tap();

        await waitFor(element(by.id('eval-result')))
            .toHaveText('ok: "Example Domain"')
            .withTimeout(15000);
    });
});
