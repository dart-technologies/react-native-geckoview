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
    // The e2eHarness launch arg is the harness-only signal MainActivity
    // keys its fullscreen-gate test seam on (documented there). Ordinary
    // launches never carry it, so the seam cannot be exercised outside
    // harness-driven launches.
    await device.launchApp({ newInstance: true, launchArgs: { e2eHarness: 'true' } });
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

let evalNonce = 0;

/**
 * Evaluate an expression in the page and read the result back, verified by
 * a per-call nonce so a stale read from an earlier eval can never be
 * mistaken for this one (the result field is a controlled component —
 * without the nonce, a slow eval looks exactly like a fast one). The eval
 * bridge runs in page context with xray vision: DOM builtins are readable,
 * page expandos are not — use element properties, never page globals.
 */
/**
 * Fire-and-forget eval for scripts whose success destroys the bridge
 * itself: a fullscreen-triggering request unmounts the devtools panel
 * mid-readback, so no result-reading variant can ever observe it. Types
 * and taps, then returns without waiting — correctness is the caller's
 * to assert on whatever the script was meant to cause.
 */
export async function evalFire(expr: string): Promise<void> {
    await element(by.id('eval-input')).replaceText(expr);
    await element(by.id('eval-run-button')).tap();
}

export async function evalOnce(expr: string): Promise<string> {
    const nonce = ++evalNonce;
    const script = `String(${expr}) + "|" + ${nonce}`;
    await element(by.id('eval-input')).replaceText(script);
    for (let attempt = 0; attempt < 4; attempt++) {
        try {
            await element(by.id('eval-run-button')).tap();
        } catch (e) {
            // The media bar's appearance reflows the panel and can push the
            // eval controls out of the visible region mid-suite — activation
            // lands whenever it lands. Re-establish reachability and retry
            // rather than dying on what is a layout event, not a failure.
            if (attempt < 3) {
                await ensureEvalInputReachable();
                await element(by.id('eval-input')).replaceText(script);
                continue;
            }
            throw e;
        }
        const deadline = Date.now() + 6000;
        while (Date.now() < deadline) {
            try {
                const attrs: any = await element(by.id('eval-result')).getAttributes();
                const text: string = attrs.text || '';
                if (text.endsWith(`|${nonce}"`)) return text;
                if (text.startsWith('err:')) return text;
            } catch { /* mid-layout */ }
            await new Promise((r) => setTimeout(r, 300));
        }
    }
    return 'unreadable';
}

/**
 * Scroll the devtools panel until the eval input is interactable. On
 * landscape/narrow layouts the input starts below the fold; espresso taps
 * on off-screen elements are no-ops, so reachability must be established
 * before any eval driving.
 *
 * The scan is bidirectional because the input's position relative to the
 * viewport is scroll-state-dependent, not fixed: the input sits in the
 * upper half of the panel content (right after the ever-growing event
 * log), so after a deep control tap scrolled the panel toward its bottom
 * the input is *above* the viewport and up-swipes alone can never bring
 * it back. Throws on total failure — the silent-exit version of this
 * helper turned reachability death into downstream eval errors that cost
 * a lane-length investigation to attribute.
 */
export async function ensureEvalInputReachable() {
    for (const dir of ['up', 'down'] as const) {
        for (let i = 0; i < 6; i++) {
            try {
                await element(by.id('eval-input')).replaceText('');
                return;
            } catch {
                try { await element(by.id('devtools-panel')).swipe(dir, 'fast', 0.5); } catch { /* end */ }
            }
        }
    }
    throw new Error('eval input never became reachable in either scroll direction');
}

/**
 * Poll the address bar until it contains the needle — the scroll-immune
 * navigation oracle. Event-log entries are visibility-asserted elsewhere,
 * but the devtools panel's scroll state is whatever the reachability
 * swipes left behind, so log entries can be present-yet-clipped; the url
 * surface is outside the panel and attribute reads don't care about
 * visibility at all.
 */
export async function waitForUrlSurface(needle: string, timeoutMs = 15000): Promise<string> {
    const deadline = Date.now() + timeoutMs;
    let text = '';
    while (Date.now() < deadline) {
        try {
            const attrs = await element(by.id('url-input')).getAttributes();
            text = (attrs as { text?: string }).text || '';
            if (text.includes(needle)) return text;
        } catch { /* mid-layout */ }
        await new Promise((r) => setTimeout(r, 400));
    }
    throw new Error(`url surface never showed "${needle}" — last: "${text}"`);
}

/**
 * Scroll the devtools panel until a control is tappable, then tap it.
 * Panel sections overflow differently across form factors — a row visible
 * on phone portrait clips below the fold on AAOS landscape — so fixed
 * positions are meaningless and every devtools tap goes through here.
 */
export async function tapDevtoolsControl(testID: string) {
    // Bidirectional for the same reason as ensureEvalInputReachable: after
    // a prior deep tap the target can be above the viewport, where up-swipes
    // never converge.
    for (const dir of ['up', 'down'] as const) {
        for (let i = 0; i < 5; i++) {
            try {
                await element(by.id(testID)).tap();
                return;
            } catch {
                try { await element(by.id('devtools-panel')).swipe(dir, 'fast', 0.5); } catch { /* end */ }
            }
        }
    }
    // Final attempt — the failure message should name the control.
    await element(by.id(testID)).tap();
}

/**
 * Establish playback on the hermetic media page deterministically.
 *
 * Why this exists: autoplay establishment is a genuine race — the
 * permission grant round-trips gecko → delegate → RN event → JS handler →
 * native resolve → gecko while gecko's one-shot play() promise waits.
 * Under espresso instrumentation the round trip sometimes loses, the
 * promise rejects, and the page's single attempt never recovers —
 * run-level stochastic failure that no amount of emulator hygiene fixes
 * (diagnosed across the B3 verification session: identical binaries pass
 * and fail within minutes of each other). Playback establishment is a
 * PREREQUISITE for the transport/interception suites, not their subject —
 * the autoplay gate itself is the enforcement suite's subject. So the
 * suites drive play() through the eval bridge until the element reports
 * playing, the same convergence pattern the rotary probe proved on AAOS.
 *
 * Each iteration is a fresh play() promise with a real time gap; even a
 * per-attempt loss rate turns into rapid convergence. The media bar stays
 * visible with the devtools panel open, so callers can assert it
 * immediately after.
 */
/**
 * Deterministic playback establishment — the countermeasure for gecko's
 * autoplay-permission race (play() rejects before the permission
 * round-trip completes, one-shot, no recovery). Two-stage verification:
 * the element must be playing AND the media session must have activated.
 * The second stage is not redundant: observed on device (Dec 2026), the
 * element can play while the session pipeline never engages — zero
 * mediaAction events, no bar — because gecko gates session activation on
 * audible-frame flow, which the software-rendered emulator's audio HAL
 * delivers late or stuttery. A pause/play cycle re-fires gecko's session
 * hooks, so the retry loop alternates play verification with a re-priming
 * cycle rather than hammering play alone. Session evidence is the media
 * bar: it renders the title text only when mediaAction events flow.
 */
/**
 * Prime the autoplay permission grant before touching the real player.
 *
 * The grant is a round-trip: gecko fires the permission request when playback
 * is first attempted, the example's JS handler auto-grants for the hermetic
 * origin, and the resolution crosses the bridge back. Until that round-trip
 * lands, every play() on the real element rejects with NotAllowedError — and
 * a rejected play is dead permanently, which is why establishment was a race:
 * whether the grant or the first attempt landed first decided the run.
 *
 * Probing with throwaway elements instead: a blocked probe costs nothing
 * (the element is disposable), each retry re-triggers the permission request,
 * and the first probe that reaches 'playing' proves the origin-wide grant is
 * in place — after which the real element's first play proceeds outside the
 * race entirely. NotAllowedError is the only retryable verdict; anything else
 * is a media-load problem the permission flow can't explain.
 */
async function primeAutoplayGrant(): Promise<void> {
    const fireProbe = "(function(){" +
        "var p=document.getElementById('player');" +
        "var src=p&&(p.currentSrc||p.src);" +
        "if(!src){window.__apProbe='nosrc';return 1;}" +
        "var a=new Audio(src);" +
        "window.__apProbe='pending';" +
        "a.play().then(function(){window.__apProbe='playing';a.pause();a.src='';})" +
        ".catch(function(e){window.__apProbe='blocked:'+e.name;});" +
        "return 1;})()";
    await evalOnce("window.__apProbe=void 0,1");
    await evalOnce(fireProbe);
    const deadline = Date.now() + 12000;
    let lastState = 'never-read';
    while (Date.now() < deadline) {
        const state = await evalOnce('String(window.__apProbe)');
        lastState = state;
        if (state.includes('playing')) return;
        if (state.includes('blocked:') || state.includes('nosrc')) {
            // Grant still in flight (or the page still initializing) — refire
            // a fresh probe. The throwaway is disposable, so this reset costs
            // nothing unlike real-element retries.
            await evalOnce(fireProbe);
        }
        await new Promise((r) => setTimeout(r, 700));
    }
    throw new Error(`autoplay grant never landed — last probe state: ${lastState.slice(0, 120)}`);
}

export async function establishPlayback(maxAttempts = 4): Promise<void> {
    await openDevtools();
    await ensureEvalInputReachable();
    await primeAutoplayGrant();
    for (let i = 0; i < maxAttempts; i++) {
        await evalOnce("(document.getElementById('player').play(), 1)");
        // The paused flip is NOT instant — eval play is fire-and-forget and
        // the element's playing transition lands when the pipeline starts,
        // which stretches past a second as the emulator ages. Judging at
        // 700ms misread in-flight plays as failed and re-firing reset the
        // activation pipeline every time — the self-defeating loop behind
        // most "establishment variance" this sprint (probe-proven Dec 2026:
        // a single uninterrupted fire activates in ~1s even on a loaded
        // emulator where the loop never converged). Patience first.
        await new Promise((r) => setTimeout(r, 3500));
        const state = await evalOnce("document.getElementById('player').paused");
        if (!state.includes('false')) continue;
        // Element playing — now the session half. Activation is SLOW, not
        // absent, on a loaded emulator — measured 2-3s even in healthy runs
        // — and the earlier pause-and-re-prime cycle was self-defeating:
        // every re-prime tore down the in-flight activation it was meant to
        // provoke, so nothing ever converged. Patience is the correct
        // posture: one play, one long probe window, no interference.
        const deadline = Date.now() + 12000;
        while (Date.now() < deadline) {
            try {
                const attrs: any = await element(by.id('media-info-text')).getAttributes();
                if (typeof attrs.text === 'string' && attrs.text.includes('Hermetic Tone')) return;
            } catch { /* mid-layout — keep probing */ }
            await new Promise((r) => setTimeout(r, 500));
        }
        // A full window without activation is the genuinely-stuck case; only
        // then is a fresh play() cycle worth the reset it costs.
    }
    throw new Error('playback never established despite eval-driven attempts');
}
