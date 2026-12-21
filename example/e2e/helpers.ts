import { device, element, by, waitFor } from 'detox';

/**
 * Shared e2e helpers.
 *
 * The suites run on software-rendered emulators where the startup event
 * storm (initial navigation, location/address-bar updates) re-layouts the
 * toolbar while espresso's synthesized tap is in flight — the press is
 * cancelled and the toggle never fires. Real users on settled hardware do
 * not hit this; it is harness robustness, not a product defect. Every
 * interaction that can race startup therefore goes through retry-tolerant
 * helpers rather than bare taps. The final assertions stay exact.
 */

/**
 * Launch the app and wait until the first interactive surface is present.
 * Without this gate the first tap can land before React has attached
 * handlers on a cold process.
 */
export async function launchReady() {
    await device.launchApp({ newInstance: true });
    await waitFor(element(by.id('url-input'))).toBeVisible().withTimeout(20000);
    // The startup storm ends when the initial navigation's location update
    // lands in the address bar — the last re-layout of startup. Tapping
    // before this races the churn and the press can be cancelled; the
    // canonical trailing-slash form only appears once loading settles.
    // (The progress suite uses the same signal for load completion.)
    await waitFor(element(by.id('url-input'))).toHaveText('https://example.com/').withTimeout(30000);
}

/**
 * Open the dev-tools panel, retrying the toggle when a startup re-layout
 * eats the press. A tap that did register is never repeated: the panel is
 * verified after every attempt before toggling again, so retries cannot
 * close an already-open panel.
 */
export async function openDevtools() {
    for (let attempt = 0; attempt < 3; attempt++) {
        // Never toggle blind: if the panel is already open — including the
        // late-rendering case, where an earlier tap did land but the big
        // scroll view is still mounting — tapping again would close it.
        try {
            await waitFor(element(by.id('devtools-panel'))).toBeVisible().withTimeout(1500);
            return;
        } catch {
            // Genuinely closed — safe to toggle.
        }
        await element(by.id('devtools-button')).tap();
        try {
            await waitFor(element(by.id('devtools-panel'))).toBeVisible().withTimeout(5000);
            return;
        } catch {
            // Tap lost to a mid-flight re-layout — the loop re-verifies
            // before toggling again.
        }
    }
    await waitFor(element(by.id('devtools-panel'))).toBeVisible().withTimeout(8000);
}

/**
 * Type an eval script and run it, retrying the run tap when the press is
 * eaten by the keyboard layout transition that follows input focus. The
 * assertion target never changes: the result must carry exactly the
 * expected text — retries only re-fire the trigger, they never weaken the
 * check. replaceText is used deliberately: the field is a controlled
 * component, and per-keystroke synthesis is the flakiest path on a
 * software-rendered emulator.
 */
export async function runEvalExpect(script: string, expectedText: string) {
    await element(by.id('eval-input')).replaceText(script);
    for (let attempt = 0; attempt < 3; attempt++) {
        await element(by.id('eval-run-button')).tap();
        try {
            await waitFor(element(by.id('eval-result'))).toHaveText(expectedText).withTimeout(5000);
            return;
        } catch {
            // Tap lost to a layout transition — fire again.
        }
    }
    await element(by.id('eval-run-button')).tap();
    await waitFor(element(by.id('eval-result'))).toHaveText(expectedText).withTimeout(10000);
}
