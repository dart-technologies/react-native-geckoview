import { element, by, expect, waitFor } from 'detox';
import { launchReady, openDevtools, runEvalExpect } from './helpers';

/**
 * evaluateJavaScript coverage: the trusted-bridge round trip. Arithmetic
 * proves the eval executes; a DOM probe proves it runs against the loaded
 * document; the threading contract is exercised since eval enters on the
 * native-modules thread.
 */

describe('evaluateJavaScript', () => {
    beforeAll(async () => {
        await launchReady();
    });

    it('evaluates arithmetic and returns the result', async () => {
        await openDevtools();

        await runEvalExpect('1+1', 'ok: 2');
    });

    it('evaluates DOM access against the loaded document', async () => {
        await openDevtools();

        // Navigate somewhere with a known document first.
        await element(by.id('url-input')).replaceText('https://example.com');
        await element(by.id('url-input')).tapReturnKey();
        await waitFor(element(by.text('pageStop success=true')).atIndex(0))
            .toBeVisible()
            .withTimeout(20000);

        await runEvalExpect('document.title', 'ok: "Example Domain"');
    });
});
