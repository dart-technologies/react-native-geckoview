import { element, by, expect, waitFor } from 'detox';
import { launchReady, openDevtools } from './helpers';
import { PAGE_ONE, PAGE_TWO, TEST_ORIGIN } from './testServer';

/**
 * Session-state checkpoint/restore (C1) — the kiosk/AAOS process-death
 * surface. Behavioral proof rather than format inspection: the serialized
 * form is gecko-opaque, so the assertions pin what restoration *does* —
 * captured history becomes navigable again after restore.
 */

async function navigateTo(url: string) {
    await element(by.id('url-input')).clearText();
    await element(by.id('url-input')).typeText(url);
    await element(by.id('url-input')).tapReturnKey();
}

describe('Session state checkpoint/restore', () => {
    beforeAll(async () => {
        await launchReady();
        await openDevtools();
    });

    it('captured history restores and becomes navigable', async () => {
        // Build a two-entry history on the hermetic origin.
        await navigateTo(PAGE_ONE);
        await waitFor(element(by.text(`locationChange ${PAGE_ONE}`)).atIndex(0))
            .toBeVisible()
            .withTimeout(20000);
        await navigateTo(PAGE_TWO);
        await waitFor(element(by.text(`locationChange ${PAGE_TWO}`)).atIndex(0))
            .toBeVisible()
            .withTimeout(20000);

        // Capture: the serialization exists and is non-trivial.
        await element(by.id('capture-state-button')).tap();
        await waitFor(element(by.id('session-state-result')))
            .toBeVisible()
            .withTimeout(8000);
        let info = '';
        for (let i = 0; i < 20 && !info.includes('captured len='); i++) {
            const attrs = await element(by.id('session-state-result')).getAttributes();
            info = (attrs as { text?: string }).text || '';
            if (!info.includes('captured len=')) await new Promise(r => setTimeout(r, 400));
        }
        if (!info.includes('captured len=')) {
            throw new Error(`capture did not produce a state: "${info}"`);
        }

        // Navigate away from the checkpoint pages entirely — the restored
        // history must bring them back, proving the checkpoint carried content
        // rather than being a no-op accept. The away page stays on the
        // hermetic origin: external origins are a documented fast-fail flake
        // vector on software-rendered emulators, and unknown paths on the
        // hermetic server serve trivial HTML with no media interference.
        const AWAY_PAGE = `${TEST_ORIGIN}/elsewhere`;
        await navigateTo(AWAY_PAGE);
        await waitFor(element(by.text(`locationChange ${AWAY_PAGE}`)).atIndex(0))
            .toBeVisible()
            .withTimeout(20000);

        // Restore: accepted.
        await element(by.id('restore-state-button')).tap();
        let restored = '';
        for (let i = 0; i < 20 && !restored.includes('restore applied=true'); i++) {
            const attrs = await element(by.id('session-state-result')).getAttributes();
            restored = (attrs as { text?: string }).text || '';
            if (!restored.includes('restore applied=true')) await new Promise(r => setTimeout(r, 400));
        }
        if (!restored.includes('restore applied=true')) {
            throw new Error(`restore was not accepted: "${restored}"`);
        }

        // The restored session re-renders its current history entry — the
        // hermetic page returns without any fresh navigation input.
        await waitFor(element(by.text(`locationChange ${PAGE_TWO}`)).atIndex(1))
            .toBeVisible()
            .withTimeout(20000);

        // And the restored back-stack is genuinely navigable: back reaches
        // PAGE_ONE, which existed only inside the checkpoint.
        await element(by.id('back-button')).tap();
        await waitFor(element(by.text(`locationChange ${PAGE_ONE}`)).atIndex(1))
            .toBeVisible()
            .withTimeout(15000);
    });
});
