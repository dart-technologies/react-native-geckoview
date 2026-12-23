/**
 * Tests for the JS-facing surface of clearCaches.
 *
 * Native-side branch coverage (flag scoping, eviction error propagation,
 * runtime-uninitialized rejection) lives in the Kotlin battery. These
 * tests pin the JS contract: ref exposure, promise shape, and rejection
 * propagation.
 */

import '../setup';

import React, { createRef } from 'react';
import { act, render } from '@testing-library/react-native';
import { NativeModules } from 'react-native';
import GeckoView, { GeckoViewRef } from 'react-native-geckoview';
import { fixtures } from './testUtils';

const geckoModule = () =>
    NativeModules.GeckoViewModule as {
        clearCaches: jest.Mock;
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

describe('GeckoView cache-eviction surface — JS contract', () => {
    beforeEach(() => {
        jest.clearAllMocks();
    });

    it('exposes clearCaches as a function on the ref', async () => {
        const ref = await mountGecko();
        expect(typeof ref.current!.clearCaches).toBe('function');
    });

    it('invokes the native module and resolves void', async () => {
        const ref = await mountGecko();
        await act(async () => {
            await expect(ref.current!.clearCaches()).resolves.toBeUndefined();
        });
        expect(geckoModule().clearCaches).toHaveBeenCalledTimes(1);
        // Runtime-global surface: no sessionKey crosses the bridge, unlike
        // the session-scoped verbs — the eviction is not per-session.
        expect(geckoModule().clearCaches).toHaveBeenCalledWith();
    });

    it('propagates native rejection', async () => {
        geckoModule().clearCaches.mockRejectedValueOnce(new Error('CACHE_CLEAR_FAILED: disk gone'));
        const ref = await mountGecko();
        await expect(ref.current!.clearCaches()).rejects.toThrow('CACHE_CLEAR_FAILED');
    });
});
