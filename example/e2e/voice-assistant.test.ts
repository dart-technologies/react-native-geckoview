import { element, by } from 'detox';
import { launchReady, openDevtools, establishPlayback, evalOnce, tapDevtoolsControl, waitForUrlSurface, ensureEvalInputReachable } from './helpers';

/**
 * Voice-assistant certification (B4): the two assistant surfaces exercised
 * through the faithfully-shaped harness paths.
 *
 * Initiation: Google Assistant is a legacy media client — media3's legacy
 * shim translates its playFromSearch into a synthetic MediaItem with an
 * empty mediaId and the query in requestMetadata.searchQuery, then issues
 * setMediaItems + play. LauncherSim.voiceSearchPlay reproduces that exact
 * shape, so this lane IS the assistant path, not a proxy for it.
 *
 * Transport: assistant transport arrives as legacy TransportControls calls
 * which media3 translates into player commands on the session — identical
 * to controller-issued commands, which is what LauncherSim.transport sends.
 * The certification claim: voice transport through the library session's
 * composite player reaches the gecko-rendered element.
 */

describe('Voice assistant surface', () => {
    beforeAll(async () => {
        await launchReady();
        await openDevtools();
    });

    it('voice initiation resolves the query and playback establishes', async () => {
        await tapDevtoolsControl('voice-search-tone-button');

        // The query ('tone') must resolve to the hermetic-tone mediaId —
        // and the resolution proof is inherent in the navigation target:
        // hermetic-tone deep-links to /media, so the url surface reaching
        // it proves the search path resolved the real mediaId rather than
        // dispatching the empty synthetic one.
        await waitForUrlSurface('8799/media');
        await establishPlayback();
    });

    it('voice transport pause reaches the gecko element', async () => {
        // Precondition: playing from the prior leg. Voice pause through the
        // library session composite — the certification claim is end-to-end:
        // assistant-path transport → composite mirror → gecko session
        // command path → the element itself pauses.
        await tapDevtoolsControl('voice-pause-button');
        // The control tap swipes the panel wherever the button lives, which
        // on narrow/landscape layouts pushes the eval input back out of
        // reach — bare evalOnce propagates the replaceText throw. Re-establish
        // after the tap, before the oracle loop.
        await ensureEvalInputReachable();
        // 20 s, not 8: D2 measured multi-second transport latencies on the
        // car image, and each eval cycle costs ~2 s of the window — a tight
        // window converts slow-but-correct transport into a false negative.
        const deadline = Date.now() + 20000;
        let paused = '';
        while (Date.now() < deadline && !paused.includes('true')) {
            await new Promise(r => setTimeout(r, 500));
            paused = await evalOnce("document.getElementById('player').paused");
        }
        if (!paused.includes('true')) {
            // Decompose the failure: the page mirrors every mediaSession
            // action handler into window.__mediaProbe.handlersFired. 'pause'
            // present means the transport chain reached the page and the
            // defect is element-level; absent means the break is upstream —
            // composite forwarding, gecko controller, or session routing.
            const handlers = await evalOnce("(window.__mediaProbe||{handlersFired:[]}).handlersFired.join(',')");
            throw new Error(`voice pause never reached the element: paused=${paused} handlers=${handlers}`);
        }
    });

    it('voice transport play resumes the gecko element', async () => {
        await tapDevtoolsControl('voice-play-button');
        await ensureEvalInputReachable();
        const deadline = Date.now() + 20000;
        let paused = '';
        while (Date.now() < deadline && !paused.includes('false')) {
            await new Promise(r => setTimeout(r, 500));
            paused = await evalOnce("document.getElementById('player').paused");
        }
        if (!paused.includes('false')) {
            const handlers = await evalOnce("(window.__mediaProbe||{handlersFired:[]}).handlersFired.join(',')");
            throw new Error(`voice play never resumed the element: paused=${paused} handlers=${handlers}`);
        }
    });
});
