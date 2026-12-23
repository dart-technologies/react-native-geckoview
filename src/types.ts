import type { NativeSyntheticEvent, ViewProps } from 'react-native';
import type {
    AlertPromptPayload,
    AuthPromptPayload,
    BeforeUnloadPromptPayload,
    ConfirmPromptPayload,
    ContentProcessGonePayload,
    ContextMenuPayload,
    FocusExitPayload,
    LocationChangePayload,
    MediaSessionActionPayload,
    NavigationCapabilityPayload,
    PageErrorPayload,
    PageStartPayload,
    PageStopPayload,
    PermissionRequestPayload,
    PopupBlockedPayload,
    PopupPromptPayload,
    ProgressChangePayload,
    SecurityChangePayload,
    TextPromptPayload,
    FullScreenPayload,
    TitleChangePayload,
    WebExtensionMessagePayload,
} from './NativeEventPayloads';

export type {
    AlertPromptPayload,
    AuthPromptPayload,
    BeforeUnloadPromptPayload,
    ConfirmPromptPayload,
    ContentProcessGonePayload,
    ContextMenuPayload,
    FocusExitPayload,
    LocationChangePayload,
    MediaSessionActionPayload,
    NavigationCapabilityPayload,
    PageErrorPayload,
    PageStartPayload,
    PageStopPayload,
    PermissionRequestPayload,
    PopupBlockedPayload,
    PopupPromptPayload,
    ProgressChangePayload,
    SecurityChangePayload,
    TextPromptPayload,
    TitleChangePayload,
    WebExtensionMessagePayload,
} from './NativeEventPayloads';

/** Callback receiving a React Native `NativeSyntheticEvent<T>` wrapper. */
export type GeckoEventHandler<T> = (event: NativeSyntheticEvent<T>) => void;

/**
 * Enhanced Tracking Protection level.
 *
 * - `0` — Disabled.
 * - `1` — Standard (default in Firefox).
 * - `2` — Strict.
 */
export type EnhancedTrackingProtectionLevel = 0 | 1 | 2;

/**
 * Cookie banner handling mode.
 *
 * - `0` — Disabled (banners are not auto-handled).
 * - `1` — Reject banners.
 * - `2` — Reject banners; accept if the site doesn't expose a reject option.
 *
 * Note: Mozilla's `COOKIE_BANNER_MODE_REJECT_OR_ACCEPT` (value 2) is the
 * closest available to "accept" — there is no pure-accept mode.
 */
export type CookieBannerMode = 0 | 1 | 2;

/** Security-sensitive Gecko runtime options. Must be configured before first mount. */
export interface GeckoSecurityOptions {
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
     * Max captured snapshot size in pixels before `captureSnapshot` rejects with
     * `SNAPSHOT_TOO_LARGE`. Defaults to 16,777,216 (4096×4096). Raise for 8K
     * panels or lower on memory-constrained devices.
     */
    maxSnapshotPixels?: number;
    /**
     * Honor the legacy `__FOCUS_EXIT__:<direction>` document.title prefix as a
     * focus-exit signal. Defaults to false.
     *
     * **Security:** the title is fully controlled by the page — enabling this
     * lets any web content forge the trusted spatial-navigation signal and
     * steer host focus at will. Enable only if you are pinned to a
     * spatial-navigation extension older than 3.x; 3.x and later signal over
     * the trusted native-messaging channel and are unaffected.
     */
    allowLegacyTitleFocusExit?: boolean;
}

/** Props accepted by the {@link GeckoView} component. */
/**
 * Playback-restriction transition payload (v0.4 pause-preserve contract).
 * `source` attributes the write: native car wiring is `host-native`, the JS
 * setter is `host-js`, `system-init` is reserved for initialization-time
 * state. See docs/DESIGN-playback-restriction-contract.md.
 */
export interface PlaybackRestrictionChangedEvent {
    allowed: boolean;
    source: 'host-native' | 'host-js' | 'system-init';
}

export interface GeckoViewProps extends ViewProps {
    /** Initial URL to load. Changes are reloaded via `loadUrl`. */
    source?: { uri: string };
    /**
     * Stable identifier to pool a `GeckoSession` across remounts. Views sharing
     * a `sessionKey` reuse the same underlying session (history, cookies), which
     * stays open after they unmount, until `closeSession()`. Without one, the
     * view gets a session of its own, closed when the view unmounts.
     *
     * Read once at mount: changing the prop afterwards is ignored (a dev-mode
     * warning is logged). To rebind a view to another session, remount it —
     * e.g. by changing its React `key`.
     */
    sessionKey?: string;
    /** When true, requests system audio focus while media plays. */
    handleAudioFocus?: boolean;
    /**
     * Wire names of platform transport commands the host intercepts:
     * 'play' | 'pause' | 'stop' | 'seekforward' | 'seekback' | 'nexttrack' |
     * 'previoustrack' | 'seekto'. An intercepted command is still emitted in
     * `onMediaSessionAction` as action `transportcommand` but never executes
     * by default — the host drives the imperative media API (identical
     * control path) instead. This is the host override point for platform
     * media keys, launcher widgets, and voice transport.
     */
    interceptedMediaCommands?: string[];
    /**
     * Focus-independent D-pad/rotary media transport (B1). Maps semantic key
     * names to transport verbs; mapped keys are consumed before page dispatch,
     * but only while media is active in the bound session — otherwise keys
     * pass through to the page untouched. Empty or omitted disables
     * interception entirely.
     *
     * Verbs: 'togglePlayPause' (resolves against playback state), 'play',
     * 'pause', 'stop', 'seekForward', 'seekBack', 'nextTrack', 'previousTrack'.
     *
     * Composition note: hosts running spatial navigation typically map
     * `dpadCenter` only and leave the direction keys to focus movement —
     * the conflict is a product decision, not a library one. See
     * docs/DESIGN-dpad-transport.md.
     */
    transportKeyMap?: {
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
    };
    /** Enables Gecko's built-in content blocking (tracking protection). */
    contentBlockingEnabled?: boolean;
    /**
     * Cookie banner auto-handling mode. GeckoView 159 removed the cookie-banner
     * API, so `'reject'` and `'accept'` are logged as unsupported and change
     * nothing; omitted or `'none'` leaves banners to the page.
     */
    cookieBannerMode?: 'reject' | 'accept' | 'none';
    /**
     * Use a desktop user-agent and viewport instead of mobile. Defaults to
     * `true`. Applied to the session and updatable at runtime.
     */
    desktopMode?: boolean;

    /** Fired when a page calls `window.alert()`. Resolve via `resolvePrompt`. */
    onGeckoAlert?: GeckoEventHandler<AlertPromptPayload>;
    /** Fired when a page calls `window.confirm()`. Resolve via `resolvePrompt`. */
    onGeckoConfirm?: GeckoEventHandler<ConfirmPromptPayload>;
    /** Fired when a page calls `window.prompt()`. Resolve via `resolvePrompt`. */
    onGeckoPrompt?: GeckoEventHandler<TextPromptPayload>;

    /** Fired when a page attempts to open a popup window. Resolve via `resolvePrompt`. */
    onGeckoPopup?: GeckoEventHandler<PopupPromptPayload>;
    /**
     * Fired when a popup-style navigation (`target=_blank`, `window.open`
     * without popup features) is denied. Informational only — carries no
     * `promptId` and cannot be answered via `resolvePrompt`; `targetUri` is
     * included so the host may offer to open it in the current view.
     */
    onGeckoPopupBlocked?: GeckoEventHandler<PopupBlockedPayload>;
    /** Fired on `beforeunload` navigation confirmation. */
    onGeckoBeforeUnload?: GeckoEventHandler<BeforeUnloadPromptPayload>;
    /** Fired on HTTP basic/digest auth challenges. */
    onGeckoAuth?: GeckoEventHandler<AuthPromptPayload>;

    /** Fired when a page load begins. */
    onGeckoPageStart?: GeckoEventHandler<PageStartPayload>;
    /** Fired when a page load completes (success or failure). */
    onGeckoPageStop?: GeckoEventHandler<PageStopPayload>;
    /** Fired as page load progresses (0–100). */
    onGeckoProgressChange?: GeckoEventHandler<ProgressChangePayload>;
    /** Fired when the page security state changes (HTTPS/host). */
    onGeckoSecurityChange?: GeckoEventHandler<SecurityChangePayload>;
    /** Fired when the document location (URL) changes. */
    onGeckoLocationChange?: GeckoEventHandler<LocationChangePayload>;
    /** Fired when navigation capability transitions: history appears or
     * empties behind/ahead of the current entry. The payload is the atomic
     * pair — both values consistent at emission — so nav chrome can
     * enable/disable without tracking two independent event streams.
     * Sessions start with both false. */
    onGeckoNavigationCapabilityChange?: GeckoEventHandler<NavigationCapabilityPayload>;

    /** Fired when a page load fails. */
    onPageError?: GeckoEventHandler<PageErrorPayload>;

    /** Fired on media session state/metadata changes. */
    onMediaSessionAction?: GeckoEventHandler<MediaSessionActionPayload>;

    /** Fired when the page requests a permission. Resolve via `resolvePermission`. */
    onPermissionRequest?: GeckoEventHandler<PermissionRequestPayload>;

    /** Fired when an installed WebExtension sends a message to the host app. */
    onWebExtensionMessage?: GeckoEventHandler<WebExtensionMessagePayload>;

    /** Fired when the document title changes. */
    onTitleChange?: GeckoEventHandler<TitleChangePayload>;

    /**
     * Fired when the page moves an element into or out of fullscreen
     * presentation. State pair, not an edge: enter and exit both surface,
     * so host chrome cooperation (hide on enter, restore on exit) pairs
     * state to state and a host mounting mid-fullscreen learns the truth
     * with its next event. The library cannot resize itself — cooperation
     * is the host's layout decision; see docs/ADVANCED.md.
     */
    onFullScreen?: GeckoEventHandler<FullScreenPayload>;

    /** Fired on context-menu (long press) requests. */
    onContextMenu?: GeckoEventHandler<ContextMenuPayload>;

    /** Fired when D-pad / keyboard focus exits the view boundary. */
    onFocusExit?: GeckoEventHandler<FocusExitPayload>;

    /**
     * Fired when the content process showing this view's page crashes or is
     * killed. GeckoView has closed the session: the view stays blank, and
     * media that was playing has stopped, with no `onMediaSessionAction`
     * pause or stop guaranteed to follow. Remount the view to recover; see
     * `docs/ADVANCED.md`.
     */
    onContentProcessGone?: GeckoEventHandler<ContentProcessGonePayload>;
}

/**
 * Result returned from `evaluateJavaScript`.
 *
 * **Wire contract:** always a string — the bridge `JSON.stringify`s the
 * evaluated value and the library passes that encoding through verbatim.
 * Numbers, objects and booleans arrive JSON-encoded (`"2"`, `"{\"a\":1}"`),
 * strings arrive double-encoded (`"\"hello\""`), and `undefined` arrives as
 * the literal `"undefined"`. Callers that want the value must `JSON.parse`
 * the result themselves; the library never parses it, so a page-influenced
 * payload is never interpreted inside the bridge contract.
 */
export type EvaluateJavaScriptResult = unknown;

/** Imperative methods exposed via `ref` on a `GeckoView`. */
/**
 * Host-supplied artwork input for `setMediaArtwork`. `uri` is `content://`,
 * `file://`, or `http(s)://` and must be host-controlled — see the trust
 * clause on the method. Resolution is bounded (1 MiB cap), validated as a
 * decodable image, and never follows an https→http downgrade redirect;
 * every failure degrades to no artwork.
 */
export interface MediaArtworkSource {
    uri: string;
    /**
     * Optional identity binding: every supplied field must exact-match
     * (case-sensitive) the current track metadata or the artwork is not
     * applied. Omit for "whatever is playing now".
     */
    guard?: {
        title?: string;
        artist?: string;
        album?: string;
    };
}

export interface GeckoViewRef {
    /** Reload the current page. */
    reload: () => void;
    /**
     * Exit fullscreen presentation. The imperative half of the fullscreen
     * cooperation contract: hosts wire BACK and product-specific exit input
     * here. No-op when the session is not fullscreen; the exit event pair
     * completes through `onFullScreen` regardless of who initiated.
     */
    exitFullscreen: () => void;
    /** Navigate back in this session's history (no-op at root). */
    goBack: () => void;
    /** Navigate forward in this session's history (no-op at head). */
    goForward: () => void;
    /** Stop the currently loading page. */
    stop: () => void;
    /** Close and dispose this view's session. */
    closeSession: () => void;
    /**
     * Shut down the shared Gecko runtime. **Global blast radius:** this closes
     * *every* session and tears down the runtime for the whole process — in a
     * multi-view screen it affects all other GeckoViews, not just this one.
     * Prefer `closeSession` for per-view teardown.
     */
    shutdown: () => void;
    /** Install a built-in WebExtension by asset path. */
    installWebExtension: (assetPath: string) => Promise<void>;
    /**
     * Send a message to a connected WebExtension port in this session. The
     * message must serialize to a single JSON object — the extension's
     * `port.onMessage` observes exactly that object. Transport-unsafe shapes
     * (null array elements, mixed-kind arrays, trailing content) reject with
     * `INVALID_WEB_EXTENSION_MESSAGE`; see docs/ADVANCED.md for the contract.
     */
    sendWebExtensionMessage: (extensionId: string, message: string) => Promise<void>;
    /** Capture a PNG snapshot of the current page; resolves to a file path. */
    captureSnapshot: () => Promise<string>;
    /** Serialize the session's checkpointable state (history, form data,
     * scroll) as an opaque string for the host to persist. Flushes pending
     * state first and answers post-flush freshness where delivery cooperates;
     * null when the session has nothing live to capture. Hosts persist the
     * string themselves — process death destroys the in-process cache, which
     * is the entire point of checkpointing. */
    captureSessionState: () => Promise<string | null>;
    /** Restore a previously captured state string. Applies immediately when
     * the session is open; otherwise stashes for the session's next open —
     * the process-death recovery flow is restore-before-mount shaped.
     * Resolves false for empty/unusable states (the bug-1687523 guard);
     * rejects on malformed input. */
    restoreSessionState: (serialized: string) => Promise<boolean>;
    /**
     * Evaluate JavaScript against the current document through the trusted
     * internal WebExtension bridge.
     *
     * **Security:** the code runs in the bridge content-script context, with
     * DOM access but **without page-script globals** (a function/variable
     * defined by the page's own scripts is not visible here). Never evaluate
     * untrusted or user-provided strings. Rejects with:
     * - `EVAL_BRIDGE_UNAVAILABLE` if the session is closed, or the bridge
     *   content script has not connected within the retry window;
     * - `PLAYBACK_RESTRICTED` while the host's playback gate is closed (AAOS UX
     *   restrictions), including evaluations in flight when it closes;
     * - `EVAL_TIMEOUT` if the page does not answer in time;
     * - `EVAL_ERROR` if the script throws.
     *
     * @typeParam T  Expected return type; annotate to avoid casting at the call
     *   site (the value is still produced by the native bridge, not validated).
     */
    evaluateJavaScript: <T = EvaluateJavaScriptResult>(code: string) => Promise<T>;
    /**
     * Resolve a pending prompt event.
     *
     * @param text  For `onGeckoPrompt` (text input), the entered value.
     * @param username  For `onGeckoAuth` (HTTP basic/digest), the username.
     * @param password  For `onGeckoAuth`, the password.
     */
    resolvePrompt: (
        promptId: string,
        confirm: boolean,
        text?: string,
        username?: string,
        password?: string,
    ) => void;
    /** Resolve a pending `onPermissionRequest` event. */
    resolvePermission: (requestId: string, allow: boolean) => void;
    /**
     * Set Enhanced Tracking Protection level for the shared runtime.
     *
     * Rejects with `INVALID_ETP_LEVEL` if `level` is not `0`, `1`, or `2`.
     */
    setEnhancedTrackingProtectionLevel: (level: EnhancedTrackingProtectionLevel) => Promise<void>;
    /**
     * Set cookie banner auto-handling mode for the shared runtime.
     *
     * Rejects with `INVALID_COOKIE_BANNER_MODE` if `mode` is not `0`, `1`, or `2`.
     */
    setCookieBannerMode: (mode: CookieBannerMode) => Promise<void>;
    /**
     * Evict the shared runtime's network and image caches
     * (`StorageController.ClearFlags.ALL_CACHES`). Kiosk-scoped by design:
     * cookies, auth sessions, permissions, and site data survive, so a
     * fleet stays enrolled and logged in while storage pressure is
     * relieved — the correct periodic-hygiene primitive for long-lived
     * kiosk sessions that accumulate cache across content rotations.
     * Runtime-global like the other privacy surfaces, exposed through the
     * ref for API coherence. Rejects with `CACHE_CLEAR_FAILED` if the
     * eviction itself errors.
     */
    clearCaches: () => Promise<void>;
    /**
     * Load a new URL in this view's session.
     *
     * **Security:** only `http`, `https`, and `about` schemes are accepted.
     * `javascript:`, `data:`, `file:`, `content:`, and `blob:` URLs are
     * silently dropped to prevent XSS via host-app forwarding of
     * user-controlled URLs (deep link, QR scan, pasted URL). Use
     * `evaluateJavaScript` for trusted script execution.
     */
    loadUrl: (url: string) => void;
    /** Play the active media element. Rejects when the page never declared
     * play support (`MEDIA_CAPABILITY_UNSUPPORTED`), nothing is playing
     * (`MEDIA_INACTIVE`), the key has no open session (`SESSION_NOT_FOUND`),
     * or the playback gate is closed (`PLAYBACK_RESTRICTED`). */
    mediaPlay: () => Promise<void>;
    /** Pause the active media element; same rejection taxonomy as mediaPlay. */
    mediaPause: () => Promise<void>;
    /** Stop the active media element; same rejection taxonomy as mediaPlay. */
    mediaStop: () => Promise<void>;
    /** Invoke the publisher's own skip affordance — input parity for the
     * publisher-controlled skip button, never an ad blocker. Rejects when the
     * active media has not declared itself skippable. See
     * docs/DESIGN-skipad-decision.md before automating. */
    mediaSkipAd: () => Promise<void>;
    /** Seek the active media element to an absolute position (ms). */
    mediaSeekTo: (positionMs: number) => Promise<void>;
    /** Seek the active media element by a signed delta (ms) — page-defined
     * increments apply through the native seekForward/seekBackward controls. */
    mediaSeekBy: (deltaMs: number) => Promise<void>;
    /** Skip to the next track where the page declares track support. */
    mediaNextTrack: () => Promise<void>;
    /** Skip to the previous track where the page declares track support. */
    mediaPreviousTrack: () => Promise<void>;
    /**
     * Supply artwork for the active media session's platform surface
     * (lock screen, launcher, car media center). **Trusted input:** the uri
     * must be host-controlled — piping page-derived artwork URLs into this
     * surface reconstructs the confused deputy the page-artwork path was
     * removed for, now with the host app's principal behind the fetch.
     *
     * Binding semantics (docs/DESIGN-artwork-override.md): artwork drops to
     * none at every track-context boundary — any metadata event, activation,
     * or deactivation — and the host re-supplies, typically riding the
     * `metadata` media action event. Pass `guard` to bind by identity:
     * every supplied field must exact-match the current metadata or the
     * supply pends for exactly one metadata event (the pre-supply flow for
     * catalog hosts); a mismatch there drops it. Mismatch always fails to
     * no artwork, never to wrong artwork.
     *
     * Resolves with `{ applied }` — true when the artwork displays from
     * this point, false when it pends on its guard. Rejects
     * `SESSION_NOT_FOUND`, `MEDIA_UNAVAILABLE`, `MEDIA_INACTIVE`
     * (unguarded supply with nothing active), `ARTWORK_INVALID_INPUT`, or
     * the resolution failures `ARTWORK_INVALID_URI` / `ARTWORK_READ_FAILED`
     * / `ARTWORK_FETCH_FAILED` / `ARTWORK_TOO_LARGE` / `ARTWORK_NOT_AN_IMAGE`.
     */
    setMediaArtwork: (source: MediaArtworkSource) => Promise<{ applied: boolean }>;
    /** Drop any supplied artwork, applied or pending. */
    clearMediaArtwork: () => Promise<void>;
    /** Override the user-agent string. Empty string resets to default mobile UA. */
    setUserAgent: (userAgent: string) => void;
}
