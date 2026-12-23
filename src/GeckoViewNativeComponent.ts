import { codegenNativeComponent } from 'react-native';
import type { CodegenTypes, HostComponent, ViewProps } from 'react-native';

interface NativeProps extends ViewProps {
    sessionKey?: string;
    // Internal: the JS wrapper sets it when it generated `sessionKey` itself.
    // No other view can bind that key, so the native view closes the session
    // when React Native drops it instead of leaving it pooled.
    closeSessionOnDrop?: boolean;
    source?: { uri: string };
    handleAudioFocus?: boolean;
    contentBlockingEnabled?: boolean;
    cookieBannerMode?: CodegenTypes.WithDefault<'reject' | 'accept' | 'none', 'none'>;
    desktopMode?: CodegenTypes.WithDefault<boolean, true>;
    // Wire names of platform transport commands the host intercepts ('play',
    // 'pause', 'stop', 'seekforward', 'seekback', 'nexttrack', 'previoustrack',
    // 'seekto'). Intercepted commands are emitted in onMediaSessionAction
    // (action 'transportcommand') but never executed by default — the host
    // drives the imperative media API, which rides the identical control path.
    interceptedMediaCommands?: ReadonlyArray<string>;
    // Focus-independent D-pad/rotary transport (B1): semantic key name →
    // transport verb ('togglePlayPause', 'play', 'pause', 'stop',
    // 'seekForward', 'seekBack', 'nextTrack', 'previousTrack'). Mapped keys
    // are consumed before page dispatch — but only while media is active in
    // the bound session; otherwise keys pass through untouched. Empty/absent
    // disables interception. See docs/DESIGN-dpad-transport.md.
    transportKeyMap?: Readonly<{
        dpadCenter?: string;
        dpadUp?: string;
        dpadDown?: string;
        dpadLeft?: string;
        dpadRight?: string;
        enter?: string;
        navigateNext?: string;
        navigatePrevious?: string;
        nudgeUp?: string;
        nudgeDown?: string;
        nudgeLeft?: string;
        nudgeRight?: string;
    }>;

    // Event handlers matching types.ts
    onGeckoPageStart?: CodegenTypes.DirectEventHandler<{
        url: string;
    }>;
    onGeckoPageStop?: CodegenTypes.DirectEventHandler<{
        success: boolean;
    }>;
    onGeckoProgressChange?: CodegenTypes.DirectEventHandler<{
        progress: CodegenTypes.Double;
    }>;
    onGeckoSecurityChange?: CodegenTypes.DirectEventHandler<{
        isSecure: boolean;
        host: string;
    }>;
    onGeckoLocationChange?: CodegenTypes.DirectEventHandler<{
        url: string;
    }>;
    onGeckoNavigationCapabilityChange?: CodegenTypes.DirectEventHandler<{
        canGoBack: boolean;
        canGoForward: boolean;
    }>;
    onPageError?: CodegenTypes.DirectEventHandler<{
        uri: string;
        errorCode: CodegenTypes.Int32;
        errorCategory: string;
        errorMessage: string;
    }>;
    onMediaSessionAction?: CodegenTypes.DirectEventHandler<{
        action: string;
        title?: string;
        artist?: string;
        album?: string;
        position?: CodegenTypes.Double;
        duration?: CodegenTypes.Double;
        playbackRate?: CodegenTypes.Double;
        features?: CodegenTypes.Double;
        canPlay?: boolean;
        canPause?: boolean;
        canStop?: boolean;
        canSeekTo?: boolean;
        canSeekForward?: boolean;
        canSeekBackward?: boolean;
        canSkipAd?: boolean;
        canNextTrack?: boolean;
        canPreviousTrack?: boolean;
        command?: string;
        positionMs?: CodegenTypes.Double;
        audioSessionType?: string;
    }>;
    onGeckoAlert?: CodegenTypes.DirectEventHandler<{
        promptId: string;
        message: string;
        defaultValue?: string;
    }>;
    onGeckoConfirm?: CodegenTypes.DirectEventHandler<{
        promptId: string;
        message: string;
        defaultValue?: string;
    }>;
    onGeckoPrompt?: CodegenTypes.DirectEventHandler<{
        promptId: string;
        message: string;
        defaultValue?: string;
    }>;
    onGeckoPopup?: CodegenTypes.DirectEventHandler<{
        promptId: string;
        targetUri?: string;
        type: string;
    }>;
    onGeckoPopupBlocked?: CodegenTypes.DirectEventHandler<{
        targetUri?: string;
    }>;
    onGeckoBeforeUnload?: CodegenTypes.DirectEventHandler<{
        promptId: string;
        type: string;
    }>;
    onGeckoAuth?: CodegenTypes.DirectEventHandler<{
        promptId: string;
        title?: string;
        message?: string;
        authOptions: Readonly<{}>;
        type: string;
    }>;
    onPermissionRequest?: CodegenTypes.DirectEventHandler<{
        requestId: string;
        permission: string;
        uri: string;
    }>;
    onWebExtensionMessage?: CodegenTypes.DirectEventHandler<{
        message: Readonly<{}>;
    }>;

    onTitleChange?: CodegenTypes.DirectEventHandler<{
        title: string;
    }>;
    onFullScreen?: CodegenTypes.DirectEventHandler<{
        fullscreen: boolean;
    }>;
    onContextMenu?: CodegenTypes.DirectEventHandler<{
        x: CodegenTypes.Int32;
        y: CodegenTypes.Int32;
        linkUri?: string;
        srcUri?: string;
        type: string;
    }>;
    onFocusExit?: CodegenTypes.DirectEventHandler<{
        direction: 'up' | 'down' | 'left' | 'right';
    }>;
    onContentProcessGone?: CodegenTypes.DirectEventHandler<{
        reason: 'crash' | 'kill';
    }>;
}

export default codegenNativeComponent<NativeProps>(
    'GeckoView'
) as HostComponent<NativeProps>;
