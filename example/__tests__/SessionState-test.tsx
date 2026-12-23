/**
 * Tests for the JS-facing surface of captureSessionState/restoreSessionState.
 *
 * Native-side branch coverage (flush correlation, timeout fallback, empty
 * guard, stash-before-mount, malformed input) lives in the Kotlin battery.
 * These tests pin the JS contract: session-key forwarding, promise shape,
 * null/boolean resolution semantics, and rejection propagation.
 */

import '../setup';

import React, { createRef } from 'react';
import { act, render } from '@testing-library/react-native';
import { NativeModules } from 'react-native';
import GeckoView, { GeckoViewRef } from 'react-native-geckoview';
import { fixtures } from './testUtils';

const geckoModule = () =>
    NativeModules.GeckoViewModule as {
        captureSessionState: jest.Mock;
        restoreSessionState: jest.Mock;
    };

const mountGecko = async (
    sessionKey: string = fixtures.sessionKeys.default
): Promise<React.RefObject<GeckoViewRef | null>> => {
    const ref = createRef<GeckoViewRef>();
    await render(
        <GeckoView
            ref={ref}
            sessionKey={sessionKey}
            source={{ uri: fixtures.urls.example }}
        />
    );
    return ref;
};

describe('GeckoView session-state surface — JS contract', () => {
    beforeEach(() => {
        jest.clearAllMocks();
    });

    it('exposes both verbs as functions on the ref', async () => {
        const ref = await mountGecko();
        expect(typeof ref.current!.captureSessionState).toBe('function');
        expect(typeof ref.current!.restoreSessionState).toBe('function');
    });

    it('capture forwards the sessionKey and resolves the serialized string', async () => {
        geckoModule().captureSessionState.mockResolvedValueOnce('opaque-serialized-state');
        const ref = await mountGecko('checkpoint-key');
        await act(async () => {
            await ref.current!.captureSessionState();
        });
        expect(geckoModule().captureSessionState).toHaveBeenCalledWith('checkpoint-key');

        geckoModule().captureSessionState.mockResolvedValueOnce('opaque-serialized-state');
        await expect(ref.current!.captureSessionState()).resolves.toBe('opaque-serialized-state');
    });

    it('capture resolves null when nothing is live — backgrounding-hook contract', async () => {
        // Hosts checkpoint on backgrounding without knowing which sessions
        // are open; null is the correct answer there, never a rejection.
        geckoModule().captureSessionState.mockResolvedValueOnce(null);
        const ref = await mountGecko();
        await expect(ref.current!.captureSessionState()).resolves.toBeNull();
    });

    it('restore forwards key and serialized string in order', async () => {
        geckoModule().restoreSessionState.mockResolvedValueOnce(true);
        const ref = await mountGecko('restore-key');
        await act(async () => {
            await ref.current!.restoreSessionState('the-state-string');
        });
        expect(geckoModule().restoreSessionState).toHaveBeenCalledWith('restore-key', 'the-state-string');
    });

    it('restore resolves false for the empty-state guard rather than rejecting', async () => {
        // bug-1687523 shape: an empty/unusable state declines quietly — the
        // host's recovery flow continues with a fresh session either way.
        geckoModule().restoreSessionState.mockResolvedValueOnce(false);
        const ref = await mountGecko();
        await expect(ref.current!.restoreSessionState('empty')).resolves.toBe(false);
    });

    it('restore propagates the malformed-input rejection', async () => {
        geckoModule().restoreSessionState.mockRejectedValueOnce(
            Object.assign(new Error('Serialized state is not a GeckoView session state'), {
                code: 'SESSION_STATE_MALFORMED',
            })
        );
        const ref = await mountGecko();
        await expect(ref.current!.restoreSessionState('garbage')).rejects.toMatchObject({
            code: 'SESSION_STATE_MALFORMED',
        });
    });
});
