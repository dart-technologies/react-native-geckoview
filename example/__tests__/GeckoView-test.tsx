/**
 * @format
 * GeckoView Component Tests
 * 
 * Tests for the main GeckoView React component,
 * including props, imperative methods, and ref handling
 */

import '../setup';

import React from 'react';
import renderer, { ReactTestRenderer, ReactTestInstance } from 'react-test-renderer';
import { NativeModules } from 'react-native';
import { fixtures, GeckoViewModuleMock } from './testUtils';

// Use shared mock setup

import GeckoView, { GeckoViewRef } from 'react-native-geckoview';

describe('GeckoView Component', () => {
    beforeEach(() => {
        jest.clearAllMocks();
    });

    it('renders correctly', () => {
        let tree: ReactTestRenderer | undefined;
        renderer.act(() => {
            tree = renderer.create(<GeckoView source={{ uri: fixtures.urls.example }} />);
        });
        expect(tree).toBeDefined();
    });

    it('passes handleAudioFocus prop to native component', () => {
        let tree: ReactTestRenderer | undefined;
        renderer.act(() => {
            tree = renderer.create(<GeckoView handleAudioFocus={true} />);
        });
        const instance: ReactTestInstance = tree!.root;
        const nativeComponent = instance.findByType('GeckoView' as any);
        expect(nativeComponent.props.handleAudioFocus).toBe(true);
    });

    it('exposes imperative methods via ref', () => {
        const ref = React.createRef<GeckoViewRef>();
        renderer.act(() => {
            renderer.create(<GeckoView ref={ref} />);
        });

        expect(ref.current).not.toBeNull();
        expect(ref.current!.reload).toBeDefined();
        expect(ref.current!.resolvePrompt).toBeDefined();
        expect(ref.current!.setEnhancedTrackingProtectionLevel).toBeDefined();
    });

    it('calls native module methods', () => {
        const ref = React.createRef<GeckoViewRef>();
        renderer.act(() => {
            renderer.create(<GeckoView ref={ref} sessionKey={fixtures.sessionKeys.default} />);
        });

        const geckoModule = NativeModules.GeckoViewModule as GeckoViewModuleMock;

        ref.current!.reload();
        expect(geckoModule.reload).toHaveBeenCalledWith(fixtures.sessionKeys.default);

        ref.current!.exitFullscreen();
        expect(geckoModule.exitFullscreen).toHaveBeenCalledWith(fixtures.sessionKeys.default);

        ref.current!.resolvePrompt('prompt-id', true, 'text', 'user');
        expect(geckoModule.resolvePrompt).toHaveBeenCalledWith('prompt-id', true, 'text', 'user', undefined);

        ref.current!.setEnhancedTrackingProtectionLevel(1);
        expect(geckoModule.setEnhancedTrackingProtectionLevel).toHaveBeenCalledWith(1);

        ref.current!.setCookieBannerMode(2);
        expect(geckoModule.setCookieBannerMode).toHaveBeenCalledWith(2);
    });

    it('routes imperative media methods to the native module with the session key', async () => {
        const ref = React.createRef<GeckoViewRef>();
        renderer.act(() => {
            renderer.create(<GeckoView ref={ref} sessionKey={fixtures.sessionKeys.default} />);
        });

        const geckoModule = NativeModules.GeckoViewModule as GeckoViewModuleMock;

        await ref.current!.mediaPlay();
        expect(geckoModule.mediaPlay).toHaveBeenCalledWith(fixtures.sessionKeys.default);

        await ref.current!.mediaPause();
        expect(geckoModule.mediaPause).toHaveBeenCalledWith(fixtures.sessionKeys.default);

        await ref.current!.mediaStop();
        expect(geckoModule.mediaStop).toHaveBeenCalledWith(fixtures.sessionKeys.default);

        await ref.current!.mediaSkipAd();
        expect(geckoModule.mediaSkipAd).toHaveBeenCalledWith(fixtures.sessionKeys.default);

        await ref.current!.mediaSeekTo(15000);
        expect(geckoModule.mediaSeekTo).toHaveBeenCalledWith(fixtures.sessionKeys.default, 15000);

        await ref.current!.mediaSeekBy(-5000);
        expect(geckoModule.mediaSeekBy).toHaveBeenCalledWith(fixtures.sessionKeys.default, -5000);

        await ref.current!.mediaNextTrack();
        expect(geckoModule.mediaNextTrack).toHaveBeenCalledWith(fixtures.sessionKeys.default);

        await ref.current!.mediaPreviousTrack();
        expect(geckoModule.mediaPreviousTrack).toHaveBeenCalledWith(fixtures.sessionKeys.default);

        // The promise-returning contract: callers chain on these, so the
        // wrappers must surface the native promise rather than swallow it.
        expect(ref.current!.mediaPlay()).toBeInstanceOf(Promise);
    });

    it('routes artwork methods to the native module with the session key', async () => {
        const ref = React.createRef<GeckoViewRef>();
        renderer.act(() => {
            renderer.create(<GeckoView ref={ref} sessionKey={fixtures.sessionKeys.default} />);
        });

        const geckoModule = NativeModules.GeckoViewModule as GeckoViewModuleMock;

        const source = { uri: 'file:///catalog/art.png', guard: { title: 'Track', artist: 'Artist' } };
        await ref.current!.setMediaArtwork(source);
        expect(geckoModule.setMediaArtwork).toHaveBeenCalledWith(fixtures.sessionKeys.default, source);

        await ref.current!.clearMediaArtwork();
        expect(geckoModule.clearMediaArtwork).toHaveBeenCalledWith(fixtures.sessionKeys.default);

        // Same promise-surfacing contract as the transport methods.
        expect(ref.current!.setMediaArtwork({ uri: 'file:///x.png' })).toBeInstanceOf(Promise);
    });
});
