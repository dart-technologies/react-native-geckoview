import type { TurboModule } from 'react-native';
import { TurboModuleRegistry } from 'react-native';

/**
 * Turbo-module codegen spec for `GeckoViewModule` — the wire contract.
 *
 * Types here are the bridge truth and intentionally coarser than the
 * public types in `types.ts`: unions narrow at the wrapper layer
 * (`EnhancedTrackingProtectionLevel` is `number` here), and object types
 * are named because codegen cannot express anonymous nested objects.
 * `types.ts` re-exports these wire types so the two never drift.
 */

export interface GeckoSecurityWireOptions {
    /** Allow Encrypted Media Extensions / DRM key-system access. Defaults to false. */
    allowDrm?: boolean;
    /** Allow audible/inaudible autoplay without prompting. Defaults to false. */
    allowAutoplay?: boolean;
    /** Forward page console output to logcat in debug builds. Defaults to false. */
    enableConsoleOutput?: boolean;
    /**
     * GeckoView `ContentBlocking.CookieBehavior` constant applied at runtime
     * init. Defaults to `ACCEPT_NON_TRACKERS` (4).
     */
    cookieBehavior?: number;
    /**
     * Max captured snapshot size in pixels before `captureSnapshot` rejects
     * with `SNAPSHOT_TOO_LARGE`. Defaults to 16,777,216 (4096×4096).
     */
    maxSnapshotPixels?: number;
    /**
     * Honor the legacy `__FOCUS_EXIT__:<direction>` document.title prefix as
     * a focus-exit signal. Defaults to false.
     *
     * @deprecated Exists only for spatial-navigation extensions older than
     * 3.x; 3.x and later signal over the trusted native-messaging channel
     * and are unaffected. The title is fully page-controlled, so enabling
     * this lets any web content forge the trusted spatial-navigation signal
     * and steer host focus at will. Removal is scheduled for the v1.x
     * window — the first post-freeze breaking change under the deprecation
     * policy. Do not enable in new integrations.
     */
    allowLegacyTitleFocusExit?: boolean;
}

/** Optional identity binding for `setMediaArtwork` — see types.ts. */
export interface MediaArtworkGuardWire {
    title?: string;
    artist?: string;
    album?: string;
}

/**
 * Host-supplied artwork input for `setMediaArtwork`. `uri` is `content://`,
 * `file://`, or `http(s)://` and must be host-controlled. Resolution is
 * bounded (1 MiB cap), validated as a decodable image, and never follows
 * an https→http downgrade redirect; every failure degrades to no artwork.
 */
export interface MediaArtworkSourceWire {
    uri: string;
    guard?: MediaArtworkGuardWire;
}

export interface MediaArtworkResultWire {
    applied: boolean;
}

export interface Spec extends TurboModule {
    /**
     * Runtime security configuration. Must be called before the first
     * session is created; later calls reject.
     */
    configureSecurity(options: GeckoSecurityWireOptions): Promise<void>;

    reload(sessionKey: string): void;
    exitFullscreen(sessionKey: string): void;
    goBack(sessionKey: string): void;
    goForward(sessionKey: string): void;
    stop(sessionKey: string): void;
    closeSession(sessionKey: string): void;
    shutdown(): void;
    loadUrl(sessionKey: string, url: string): void;
    setUserAgent(sessionKey: string, userAgent: string): void;

    /** Settle a pending JS prompt/alert/auth dialog. */
    resolvePrompt(
        promptId: string,
        confirm: boolean,
        text?: string,
        username?: string,
        password?: string,
    ): void;
    /** Settle a pending permission request. */
    resolvePermission(requestId: string, allow: boolean): void;

    installWebExtension(assetPath: string): Promise<void>;
    sendWebExtensionMessage(
        sessionKey: string,
        extensionId: string,
        message: string,
    ): Promise<void>;

    setEnhancedTrackingProtectionLevel(level: number): Promise<void>;
    clearCaches(): Promise<void>;

    /** Base64 PNG of the session's visible content. */
    captureSnapshot(sessionKey: string): Promise<string>;
    /** GeckoView session-state serialization, or null when none exists. */
    captureSessionState(sessionKey: string): Promise<string | null>;
    restoreSessionState(sessionKey: string, serialized: string): Promise<boolean>;

    /**
     * Evaluate JS in the session's page over the trusted bridge. The wire
     * value is the JSON-encoded result as a string — callers that want the
     * value must `JSON.parse` it themselves; the library never parses it,
     * so a page-influenced payload is never interpreted inside the bridge
     * contract. The literal `"undefined"` means the evaluation produced
     * no value.
     */
    evaluateJavaScript(sessionKey: string, code: string): Promise<string>;

    mediaPlay(sessionKey: string): Promise<void>;
    mediaPause(sessionKey: string): Promise<void>;
    mediaStop(sessionKey: string): Promise<void>;
    mediaSkipAd(sessionKey: string): Promise<void>;
    mediaSeekTo(sessionKey: string, positionMs: number): Promise<void>;
    mediaSeekBy(sessionKey: string, deltaMs: number): Promise<void>;
    mediaNextTrack(sessionKey: string): Promise<void>;
    mediaPreviousTrack(sessionKey: string): Promise<void>;

    setMediaArtwork(
        sessionKey: string,
        source: MediaArtworkSourceWire,
    ): Promise<MediaArtworkResultWire>;
    clearMediaArtwork(sessionKey: string): Promise<void>;

    /**
     * Playback-restriction control (pause-preserve: only playback is gated,
     * never navigation or sessions). Full contract in
     * docs/DESIGN-playback-restriction-contract.md.
     */
    setPlaybackAllowed(allowed: boolean): void;
    isPlaybackAllowed(): Promise<boolean>;

    /**
     * Hooks the `onGeckoMediaLibraryDeepLink` event into the host's deep-link
     * handling — present so the module can defer event emission until a
     * listener exists rather than dropping deep links that race host startup.
     */
    mediaLibraryDeepLinkListenerAttached(): void;

    /** NativeEventEmitter contract for module-level events. */
    addListener(eventName: string): void;
    removeListeners(count: number): void;
}

export default TurboModuleRegistry.getEnforcing<Spec>('GeckoViewModule');
