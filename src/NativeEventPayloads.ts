/**
 * Shared native event payload types for GeckoView events.
 *
 * These plain TypeScript interfaces describe the shape of every `onGecko*` /
 * `onPage*` event payload and are imported by `types.ts`, which wraps each in
 * `{ nativeEvent: T }` for the user-facing React prop types.
 *
 * NOTE: the codegen spec `GeckoViewNativeComponent.ts` does NOT import these —
 * RN codegen requires inline object-literal types in `DirectEventHandler<...>`,
 * so it re-declares each payload shape inline. The two definitions must be kept
 * in sync by hand: any change here must be mirrored in the matching
 * `DirectEventHandler` literal in `GeckoViewNativeComponent.ts`.
 *
 * Keep payloads free of `any`. Use `unknown` or structured types instead.
 */

export interface PageStartPayload {
    url: string;
}

export interface PageStopPayload {
    success: boolean;
}

export interface ProgressChangePayload {
    progress: number;
}

export interface SecurityChangePayload {
    isSecure: boolean;
    host: string;
}

export interface LocationChangePayload {
    url: string;
}

export interface NavigationCapabilityPayload {
    /** Atomic pair — both values are always the consistent snapshot at
     * emission time, never two independent events that can disagree across
     * a fast navigate-back. Sessions start with both false (empty history). */
    canGoBack: boolean;
    canGoForward: boolean;
}

export interface PageErrorPayload {
    uri: string;
    errorCode: number;
    errorCategory: string;
    errorMessage: string;
}

export interface MediaSessionActionPayload {
    action:
        | 'play'
        | 'pause'
        | 'stop'
        | 'activated'
        | 'deactivated'
        | 'metadata'
        | 'positionstate'
        | 'features'
        | 'transportcommand'
        | 'audiosessiontype';
    title?: string;
    artist?: string;
    album?: string;
    /** `positionstate` action: seconds, evented on state transitions —
     * never polled. */
    position?: number;
    duration?: number;
    playbackRate?: number;
    /** `features` action: raw GeckoView capability bitmask plus decoded
     * booleans. A capability is false when the page has not declared the
     * action — controls the page cannot honor must not be offered. */
    features?: number;
    canPlay?: boolean;
    canPause?: boolean;
    canStop?: boolean;
    canSeekTo?: boolean;
    canSeekForward?: boolean;
    canSeekBackward?: boolean;
    canSkipAd?: boolean;
    canNextTrack?: boolean;
    canPreviousTrack?: boolean;
    /** `transportcommand` action: a platform-originated transport command
     * (media key, launcher widget, voice) arrived. `command` is the wire
     * name ('play' | 'pause' | 'stop' | 'seekforward' | 'seekback' |
     * 'nexttrack' | 'previoustrack' | 'seekto'); `positionMs` accompanies
     * 'seekto'. Commands the host listed in `interceptedMediaCommands` are
     * emitted here but never execute by default — the host drives the
     * imperative media API, which rides the identical control path. */
    command?: string;
    positionMs?: number;
    /** `audiosessiontype` action: gecko's verbatim audio-session type for
     * the element (the W3C audio-session vocabulary — 'auto', 'playback',
     * 'transient', ...). Focus-policy refinement input: hosts can treat
     * transient-type elements as interruption-class. */
    audioSessionType?: string;
}

export interface AlertPromptPayload {
    promptId: string;
    message: string;
    defaultValue?: string;
}

export interface ConfirmPromptPayload {
    promptId: string;
    message: string;
    defaultValue?: string;
}

export interface TextPromptPayload {
    promptId: string;
    message: string;
    defaultValue?: string;
}

export interface PopupPromptPayload {
    promptId: string;
    targetUri?: string;
    type: string;
}

/**
 * Informational payload for a denied popup-style navigation. Carries no
 * `promptId`: the denial is final and `resolvePrompt` cannot answer it.
 */
export interface PopupBlockedPayload {
    targetUri?: string;
}

export interface BeforeUnloadPromptPayload {
    promptId: string;
    type: string;
}

export interface AuthOptions {
    level?: number;
    flags?: number;
    uri?: string;
    username?: string;
    [key: string]: unknown;
}

export interface AuthPromptPayload {
    promptId: string;
    title?: string;
    message?: string;
    authOptions: AuthOptions;
    type: string;
}

export interface PermissionRequestPayload {
    requestId: string;
    /**
     * One of `geolocation`, `notification`, `persistent_storage`, `xr`,
     * `media_key_system_access`, `autoplay_audible`, `autoplay_inaudible`,
     * `tracking`, `storage_access`, `local_device_access`,
     * `local_network_access` — or `unknown` for a permission type the library
     * does not map. Unmapped types still prompt; they never auto-grant.
     *
     * **Grant sensitivity:** `tracking` disables Gecko's tracking-protection
     * features for the requesting site, and `storage_access` lifts
     * storage-partitioning between sites — both weaken the privacy boundary
     * for the grantee, not just for the user who was asked. Default them to
     * deny unless the host has a product reason to allow.
     */
    permission: string;
    uri: string;
}

export interface WebExtensionMessagePayload {
    message: WebExtensionMessage;
}

export interface WebExtensionMessage {
    extensionId?: string;
    type?: string;
    direction?: string;
    inTrap?: boolean;
    modality?: string;
    /**
     * Present only when the sending content script's session is attributable
     * to a pooled session; background-script messages are session-agnostic
     * and omit it. Lets multi-view hosts scope the message to its view.
     */
    sessionKey?: string;
    raw?: string;
    [key: string]: unknown;
}

export interface FullScreenPayload {
    fullscreen: boolean;
}

export interface TitleChangePayload {
    title: string;
}

export interface ContextMenuPayload {
    x: number;
    y: number;
    linkUri?: string;
    srcUri?: string;
    type: string;
}

export interface FocusExitPayload {
    direction: 'up' | 'down' | 'left' | 'right';
}

export interface ContentProcessGonePayload {
    /**
     * `'crash'`: the content process crashed. `'kill'`: the system killed it,
     * for example to reclaim memory.
     */
    reason: 'crash' | 'kill';
}
