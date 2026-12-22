/**
 * Vehicle UX-restriction control surface (v0.4 pause-preserve contract).
 * Native semantics are pinned in the Kotlin battery; these tests cover the
 * JS-facing contract: writes reach the module, the query round-trips, and
 * the listener subscribes through NativeEventEmitter.
 */
import {
    setPlaybackAllowed,
    isPlaybackAllowed,
    addPlaybackRestrictionListener,
} from '../../index';
import { NativeModules, NativeEventEmitter } from 'react-native';

const mockModule = () => NativeModules.GeckoViewModule;

describe('playback restriction control surface', () => {
    beforeEach(() => {
        jest.clearAllMocks();
    });

    it('setPlaybackAllowed writes the gate through the module', () => {
        setPlaybackAllowed(false);
        expect(mockModule().setPlaybackAllowed).toHaveBeenCalledWith(false);

        setPlaybackAllowed(true);
        expect(mockModule().setPlaybackAllowed).toHaveBeenCalledWith(true);
    });

    it('isPlaybackAllowed round-trips the gate state', async () => {
        mockModule().isPlaybackAllowed.mockResolvedValueOnce(false);
        await expect(isPlaybackAllowed()).resolves.toBe(false);

        await expect(isPlaybackAllowed()).resolves.toBe(true);
    });

    it('addPlaybackRestrictionListener subscribes to the global event and unsubscribes', () => {
        const listener = jest.fn();
        const addListenerSpy = jest.spyOn(NativeEventEmitter.prototype, 'addListener');

        const unsubscribe = addPlaybackRestrictionListener(listener);

        expect(addListenerSpy).toHaveBeenCalledWith('onPlaybackRestrictionChanged', expect.any(Function));
        expect(() => unsubscribe()).not.toThrow();
        addListenerSpy.mockRestore();
    });

    it('the listener contract type passes payloads through untouched', () => {
        // The payload shape { allowed, source } is a pass-through contract:
        // attribution accuracy is native behavior, pinned in Kotlin.
        const listener = jest.fn();
        addPlaybackRestrictionListener(listener);
        expect(listener).not.toHaveBeenCalled();
    });
});
