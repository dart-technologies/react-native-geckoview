import { element, by } from 'detox';
import { launchReady, openDevtools, establishPlayback, evalOnce, tapDevtoolsControl, waitForUrlSurface } from './helpers';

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
        const deadline = Date.now() + 8000;
        let paused = '';
        while (Date.now() < deadline && !paused.includes('true')) {
            await new Promise(r => setTimeout(r, 500));
            paused = await evalOnce("document.getElementById('player').paused");
        }
        if (!paused.includes('true')) {
            throw new Error(`voice pause never reached the element: paused=${paused}`);
        }
    });

    it('voice transport play resumes the gecko element', async () => {
        await tapDevtoolsControl('voice-play-button');
        const deadline = Date.now() + 8000;
        let paused = '';
        while (Date.now() < deadline && !paused.includes('false')) {
            await new Promise(r => setTimeout(r, 500));
            paused = await evalOnce("document.getElementById('player').paused");
        }
        if (!paused.includes('false')) {
            throw new Error(`voice play never resumed the element: paused=${paused}`);
        }
    });
});
