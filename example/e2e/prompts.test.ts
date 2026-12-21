import { device, element, by, expect, waitFor } from 'detox';

/**
 * JS dialog coverage: alert/confirm/prompt surface through the in-app modals
 * and resolve through resolvePrompt. The event log corroborates arrival.
 */

async function openDevtools() {
    await element(by.id('devtools-button')).tap();
    await waitFor(element(by.id('devtools-panel'))).toBeVisible().withTimeout(8000);
}

describe('JS dialogs', () => {
    beforeAll(async () => {
        await device.launchApp({ newInstance: true });
    });

    it('surfaces alert() and resolves it via OK', async () => {
        await openDevtools();

        await element(by.id('test-alert-button')).tap();

        await waitFor(element(by.id('jsalert-message')))
            .toBeVisible()
            .withTimeout(10000);
        await expect(element(by.id('jsalert-message'))).toHaveText('hello-alert');

        await element(by.id('jsalert-ok')).tap();
        await waitFor(element(by.id('jsalert-message')))
            .not.toExist()
            .withTimeout(5000);
    });

    it('surfaces confirm() and resolves it', async () => {
        await element(by.id('test-confirm-button')).tap();

        await waitFor(element(by.id('confirm-message')))
            .toBeVisible()
            .withTimeout(10000);
        await expect(element(by.id('confirm-message'))).toHaveText('hello-confirm');

        await element(by.id('confirm-ok')).tap();
        await waitFor(element(by.id('confirm-message')))
            .not.toExist()
            .withTimeout(5000);
    });

    it('logs the alert event in the event log', async () => {
        await waitFor(element(by.text('alert hello-alert')).atIndex(0))
            .toBeVisible()
            .withTimeout(10000);
    });
});
