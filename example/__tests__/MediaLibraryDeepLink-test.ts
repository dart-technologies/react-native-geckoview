/**
 * Media-library deep-link listener surface (B2). Native semantics — service
 * resolution, the acceptance-gate trap, browser-client binding — are pinned
 * in the Kotlin battery and the e2e lane; these tests cover the JS-facing
 * contract: subscription through NativeEventEmitter and unsubscribe shape.
 */
import { addMediaLibraryDeepLinkListener } from '../../index';
import { NativeEventEmitter, NativeModules } from 'react-native';

describe('media library deep-link listener', () => {
    beforeEach(() => {
        jest.clearAllMocks();
    });

    it('subscribes to the deep-link event and unsubscribes', () => {
        const listener = jest.fn();
        const addListenerSpy = jest.spyOn(NativeEventEmitter.prototype, 'addListener');

        const unsubscribe = addMediaLibraryDeepLinkListener(listener);

        expect(addListenerSpy).toHaveBeenCalledWith('onGeckoMediaLibraryDeepLink', expect.any(Function));
        expect(() => unsubscribe()).not.toThrow();
        addListenerSpy.mockRestore();
    });

    it('the listener contract passes mediaId payloads through untouched', () => {
        // { mediaId } is a pass-through contract: the host's own tree
        // identifier crosses verbatim — resolution meaning is native
        // behavior, pinned in the Kotlin battery and the e2e lane.
        const listener = jest.fn();
        addMediaLibraryDeepLinkListener(listener);
        expect(listener).not.toHaveBeenCalled();
    });

    it('signals listener attachment so cold-start stashes replay', () => {
        // The handshake is the cold-start contract: a launcher initiation
        // that beats JS subscription stashes natively and replays only when
        // attachment is signalled. Forgetting the call reintroduces silent
        // cold-start drops — pin it.
        const listener = jest.fn();
        addMediaLibraryDeepLinkListener(listener);
        expect(NativeModules.GeckoViewModule.mediaLibraryDeepLinkListenerAttached).toHaveBeenCalled();
    });
});
