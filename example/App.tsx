/**
 * Enhanced GeckoView Example App
 * Modern browser interface mirroring the Flutter GeckoView design
 * Features: Theme toggle, progress bar, user agent switching, and per-domain theme hooks
 */

import React, { useRef, useState, useEffect, useCallback, useMemo } from 'react';
import {
    BackHandler,
    NativeModules,
    StyleSheet,
    Text,
    View,
    TextInput,
    TouchableOpacity,
    Pressable,
    Modal,
    StatusBar,
    Platform,
    ScrollView,
    useWindowDimensions,
} from 'react-native';
import type { TextInputInstance } from 'react-native';
import GeckoView, { GeckoViewRef, MediaSessionActionPayload, addMediaLibraryDeepLinkListener } from 'react-native-geckoview';
import { SafeAreaProvider, useSafeAreaInsets } from 'react-native-safe-area-context';

// ============================================================================
// Types
// ============================================================================

interface PromptData {
    promptId: string;
    message: string;
    defaultValue: string;
}

interface AuthData {
    promptId: string;
    message: string;
}

interface MediaInfo {
    title: string;
    artist: string;
}

interface Theme {
    mode: 'light' | 'dark';
    colors: {
        background: string;
        surface: string;
        surfaceVariant: string;
        primary: string;
        primaryContainer: string;
        onPrimary: string;
        onSurface: string;
        onSurfaceVariant: string;
        border: string;
        shadow: string;
        error: string;
        success: string;
        accent: string;
        progressBackground: string;
        progressFill: string;
    };
}

// Native event types
interface PageStartNativeEvent { url: string; }
interface PageStopNativeEvent { success: boolean; }
interface ProgressChangeNativeEvent { progress: number; }
interface SecurityChangeNativeEvent { isSecure: boolean; host: string; }
interface PageErrorNativeEvent { uri: string; errorCode: number; errorCategory: string; errorMessage: string; }
interface PromptNativeEvent { promptId: string; message: string; defaultValue?: string; }
interface PopupNativeEvent { promptId: string; targetUri?: string; type: string; }
interface PopupBlockedNativeEvent { targetUri?: string; }
interface AuthNativeEvent { promptId: string; title?: string; message?: string; authOptions: unknown; type: string; }

// ============================================================================
// Theme Configuration
// ============================================================================

// Cap on the error-recovery budget — see errorRecoveryAttempts below.
const ERROR_RECOVERY_BUDGET_CAP = 100;

// RFC 3986 scheme production, used to classify address-bar input.
const SCHEME_PRODUCTION = /^([a-zA-Z][a-zA-Z0-9+.-]*):/;

// Schemes the address bar can pass to loadUrl — the same set the native
// navigation gate allowlists. Anything else the user qualifies explicitly
// is unsupported input, surfaced in the error branch.
const LOADABLE_SCHEMES = new Set(['http', 'https', 'about']);

// Schemes that are always treated as schemes — never as host:port labels —
// when input matches the scheme production. These resolve the ambiguity of
// single-label "name:digits" input: "localhost:8080" is host:port, but
// "tel:12345" is an opaque telephone URI, and a digits-only remainder
// cannot tell the two apart.
const WELL_KNOWN_NON_NETWORK_SCHEMES = new Set([
    'about', 'tel', 'mailto', 'sms', 'smsto', 'callto', 'geo', 'market',
    'intent', 'javascript', 'data', 'file', 'content', 'blob', 'ftp',
]);

// Benign initial origin: dart.art requests autoplay permission on load,
// which blocks the UI behind the permission modal before any e2e test or
// demo interaction can start.
const INITIAL_URL = 'https://example.com';

// The hermetic e2e origin, matched EXACTLY: scheme, host, and port. A
// prefix match would hand autoplay to any neighboring service whose port
// or host merely starts with the same digits — `10.0.2.2:87990` or
// `10.0.2.2:8799.evil` are different origins and must still see the modal
// (review round 1). Exported for the adversarial permission tests.
export const HERMETIC_E2E_ORIGIN = 'http://10.0.2.2:8799';

/**
 * Exact-origin test: the URI's origin — no more, no less — is the hermetic
 * fixture origin. Character-boundary comparison rather than a URL parser,
 * so the rule does not depend on engine-specific URL semantics: after the
 * exact origin string, only end-of-input or a path/query/fragment
 * delimiter can follow. Everything else (longer ports, suffixed hosts,
 * userinfo tricks) is a different origin.
 */
export function isHermeticE2EOrigin(uri: string): boolean {
    if (!uri.startsWith(HERMETIC_E2E_ORIGIN)) return false;
    const next = uri.charAt(HERMETIC_E2E_ORIGIN.length);
    return next === '' || next === '/' || next === '?' || next === '#';
}

const lightTheme: Theme = {
    mode: 'light',
    colors: {
        background: '#F5F5F7',
        surface: '#FFFFFF',
        surfaceVariant: '#F0F0F2',
        primary: '#FF6B35',
        primaryContainer: '#FFE8DE',
        onPrimary: '#FFFFFF',
        onSurface: '#1D1D1F',
        onSurfaceVariant: '#6E6E73',
        border: 'rgba(0, 0, 0, 0.08)',
        shadow: 'rgba(0, 0, 0, 0.1)',
        error: '#FF3B30',
        success: '#34C759',
        accent: '#007AFF',
        progressBackground: 'rgba(0, 0, 0, 0.08)',
        progressFill: '#34C759',
    },
};

const darkTheme: Theme = {
    mode: 'dark',
    colors: {
        background: '#000000',
        surface: '#1C1C1E',
        surfaceVariant: '#2C2C2E',
        primary: '#FF8F5E',
        primaryContainer: '#4A2E1C',
        onPrimary: '#000000',
        onSurface: '#F5F5F7',
        onSurfaceVariant: '#A1A1A6',
        border: 'rgba(255, 255, 255, 0.1)',
        shadow: 'rgba(0, 0, 0, 0.5)',
        error: '#FF453A',
        success: '#30D158',
        accent: '#0A84FF',
        progressBackground: 'rgba(255, 255, 255, 0.1)',
        progressFill: '#30D158',
    },
};

// ============================================================================
// Per-Domain Theme Hooks (YouTube adaptive theming)
// ============================================================================

interface ThemeHookConfig {
    script: string;
    requiresReload?: boolean;
}

const themeHookConfigs: Map<RegExp, ThemeHookConfig> = new Map([
    [/(?:^|\.)youtube\.com$/, {
        requiresReload: true,
        script: `
(function(forceDark){
  try {
    const apply = (isDark) => {
      const persistPreference = () => {
        try {
          const expiry = new Date(Date.now() + 31536000000).toUTCString();
          const existing = document.cookie.split('; ').find((row) => row.startsWith('PREF='))?.substring(5) ?? '';
          const parts = existing.split('&').filter((part) => part && !part.startsWith('f6='));
          parts.push('f6=' + (isDark ? '400' : '0'));
          const cookieValue = parts.join('&');
          document.cookie = 'PREF=' + cookieValue + '; path=/; domain=.youtube.com; expires=' + expiry + '; Secure; SameSite=None';
        } catch (cookieErr) { console.error('GeckoView theme hook cookie error', cookieErr); }
        try {
          localStorage.setItem('yt-client-theme', isDark ? 'THEME_DARK' : 'THEME_LIGHT');
        } catch (storageErr) { console.error('GeckoView theme hook storage error', storageErr); }
      };
      const html = document.documentElement;
      const app = document.querySelector('ytd-app');
      const body = document.body;
      if (html) { html.toggleAttribute('dark', isDark); html.toggleAttribute('light', !isDark); }
      if (app) { app.toggleAttribute('dark', isDark); app.toggleAttribute('light', !isDark); }
      if (body) { body.classList.toggle('yt-dark-mode', isDark); body.classList.toggle('yt-light-mode', !isDark); }
      persistPreference();
    };
    apply(forceDark);
  } catch (err) { console.error('GeckoView theme hook failed', err); }
})(__IS_DARK__);
`,
    }],
]);

// ============================================================================
// Icon Components
// ============================================================================

interface IconButtonProps {
    icon: string;
    onPress: () => void;
    size?: number;
    theme: Theme;
    disabled?: boolean;
    active?: boolean;
    testID?: string;
}

const IconButton: React.FC<IconButtonProps> = ({
    icon,
    onPress,
    size = 22,
    theme,
    disabled = false,
    active = false,
    testID,
}) => (
    <Pressable
        testID={testID}
        onPress={onPress}
        disabled={disabled}
        style={({ pressed }) => [
            styles.iconButton,
            {
                backgroundColor: pressed
                    ? theme.colors.surfaceVariant
                    : active
                        ? theme.colors.primaryContainer
                        : 'transparent',
                opacity: disabled ? 0.4 : 1,
            },
        ]}
    >
        <Text style={[
            styles.iconText,
            {
                fontSize: size,
                color: active ? theme.colors.primary : theme.colors.onSurface,
            }
        ]}>
            {icon}
        </Text>
    </Pressable>
);

// ============================================================================
// Browser App Bar Component
// ============================================================================

interface BrowserAppBarProps {
    children: React.ReactNode;
    theme: Theme;
}

const BrowserAppBar: React.FC<BrowserAppBarProps> = ({ children, theme }) => {
    // Live window inset, not StatusBar.currentHeight: that constant is
    // captured once at module load and intermittently resolves to zero
    // when the read races the insets attachment — leaving the bar under
    // the system status bar until the process dies.
    const insets = useSafeAreaInsets();
    return (
        <View style={[
            styles.appBar,
            {
                paddingTop: insets.top,
                backgroundColor: theme.colors.surface,
                shadowColor: theme.colors.shadow,
                borderBottomColor: theme.colors.border,
            },
        ]}>
            {children}
        </View>
    );
};

// ============================================================================
// Progress Bar Component
// ============================================================================

interface ProgressBarProps {
    progress: number;
    theme: Theme;
    visible: boolean;
    testID?: string;
}

const ProgressBar: React.FC<ProgressBarProps> = ({ progress, theme, visible, testID }) => {
    // Gate visibility on `loading` only. The old `&& progress === 0` guard left
    // the bar rendered at 100% width after load (handlePageStop sets progress=1
    // while clearing loading), so the green bar never disappeared.
    if (!visible) return null;

    return (
        <View testID={testID} style={[styles.progressContainer, { backgroundColor: theme.colors.progressBackground }]}>
            <View
                style={[
                    styles.progressFill,
                    {
                        width: `${progress * 100}%`,
                        backgroundColor: theme.colors.progressFill,
                    },
                ]}
            />
        </View>
    );
};

// ============================================================================
// Main App Component
// ============================================================================

function BrowserApp({ referenceArtworkUri }: { referenceArtworkUri?: string }): React.JSX.Element {
    const geckoRef = useRef<GeckoViewRef>(null);
    const urlInputRef = useRef<TextInputInstance>(null);

    // Theme state
    const [themeMode, setThemeMode] = useState<'light' | 'dark'>('light');
    const theme = useMemo(() => themeMode === 'light' ? lightTheme : darkTheme, [themeMode]);

    // Navigation state
    const [inputUrl, setInputUrl] = useState<string>(INITIAL_URL);
    const [currentUri, setCurrentUri] = useState<URL | null>(null);
    const [isInputFocused, setIsInputFocused] = useState<boolean>(false);

    // Progress state
    const [loading, setLoading] = useState<boolean>(false);
    const [progress, setProgress] = useState<number>(0);
    const [isSecure, setIsSecure] = useState<boolean>(false);

    // Native event types
    interface LocationChangeNativeEvent { url: string; }

    // User Agent state
    const [userAgentMode, setUserAgentMode] = useState<'mobile' | 'desktop'>('mobile');

    // Media state
    const [mediaAction, setMediaAction] = useState<string | null>(null);
    const [mediaInfo, setMediaInfo] = useState<MediaInfo>({ title: '', artist: '' });

    // Prompt state
    const [promptData, setPromptData] = useState<PromptData | null>(null);
    const [authData, setAuthData] = useState<AuthData | null>(null);
    const [username, setUsername] = useState<string>('');
    const [password, setPassword] = useState<string>('');
    const [promptInput, setPromptInput] = useState<string>('');

    // Error state
    const [error, setError] = useState<string | null>(null);

    // Dev-tools surface: event log, eval console, snapshot, engine knobs.
    // The event log is the e2e assertion surface — every native event the
    // library emits lands here as a line the tests can read.
    const [devtoolsVisible, setDevtoolsVisible] = useState<boolean>(false);
    // B1 reference wiring: focus-independent D-pad transport. Default ON so
    // the e2e suite exercises interception; the toggle exists so the same
    // suite can verify keys pass through when the feature is disabled.
    const [dpadTransport, setDpadTransport] = useState<boolean>(true);
    // A2 reference wiring: host-supplied artwork. Default ON — the reference
    // flow re-supplies riding every metadata event with a guard binding the
    // track identity, the documented catalog-host pattern. The toggle exists
    // so e2e can verify invariant A (the track-boundary drop) without the
    // re-supply racing the assertion.
    const [artworkSupply, setArtworkSupply] = useState<boolean>(true);
    // B3 reference wiring: platform-command interception. Default OFF — the
    // feature is opt-in host behavior (the transport meaning belongs to the
    // host, not the page); the toggle lets e2e enable it and verify
    // emit-suppress-resume through real keyevents.
    const [interceptMedia, setInterceptMedia] = useState<boolean>(false);
    // C1 reference cooperation: the fullscreen state pair. The library
    // cannot resize itself in an RN hierarchy — the host hides chrome and
    // the flex layout expands the view naturally (see
    // docs/DESIGN-fullscreen-cooperation.md). BACK exits fullscreen before
    // any other back behavior — the Android/AAOS convention.
    const [fullscreenActive, setFullscreenActive] = useState<boolean>(false);
    // Eleven toolbar buttons at 40dp plus gaps and padding exceed a narrow
    // phone's width before the address field gets any — on screens under
    // 640dp the action buttons move to a second row so the field stays
    // usable. 640dp is the breakpoint: buttons+gaps+padding+margins measure
    // ~508dp and a usable container (padding, lock icon, editable text)
    // needs at least ~124dp. The count moves with the toolbar: when a
    // button arrives or leaves, this arithmetic is wrong until updated.
    const { width: windowWidth, height: windowHeight } = useWindowDimensions();

    useEffect(() => {
        const sub = BackHandler.addEventListener('hardwareBackPress', () => {
            if (fullscreenActive) {
                geckoRef.current?.exitFullscreen();
                return true;
            }
            return false;
        });
        return () => sub.remove();
    }, [fullscreenActive]);
    const narrowLayout = windowWidth < 640;
    const [eventLog, setEventLog] = useState<string[]>([]);
    const [evalInput, setEvalInput] = useState<string>('1+1');
    const [evalResult, setEvalResult] = useState<string>('');
    const [launcherSimResult, setLauncherSimResult] = useState<string>('');
    const [sessionStateInfo, setSessionStateInfo] = useState<string>('');
    // The captured serialization lives outside react state: multi-kilobyte
    // opaque strings don't belong in render, and the harness only needs the
    // shape metadata for assertions.
    const capturedStateRef = useRef<string | null>(null);
    const [snapshotResult, setSnapshotResult] = useState<string>('');
    const [etpLevel, setEtpLevel] = useState<number>(-1);
    const [jsAlertData, setJsAlertData] = useState<PromptData | null>(null);
    const [confirmData, setConfirmData] = useState<PromptData | null>(null);
    const [popupData, setPopupData] = useState<{ promptId: string; targetUri: string } | null>(null);
    const [popupBlockedData, setPopupBlockedData] = useState<{ targetUri: string } | null>(null);
    const [permissionData, setPermissionData] = useState<{ requestId: string; permission: string; uri: string } | null>(null);
    const [mediaPosition, setMediaPosition] = useState<{ position: number; duration: number; playbackRate: number } | null>(null);

    // (Initial load handled by the single useEffect below that calls loadUrlOrSearch(inputUrl).)

    // ========================================================================
    // Theme Hook Application
    // ========================================================================

    const applyPerDomainThemeHook = useCallback(async (triggeredByThemeChange = false) => {
        const controller = geckoRef.current;
        if (!controller || !currentUri) return;

        const host = currentUri.hostname?.toLowerCase();
        if (!host) return;

        for (const [pattern, config] of themeHookConfigs.entries()) {
            if (!pattern.test(host)) continue;

            const isDark = themeMode === 'dark';
            const script = config.script.replace(/__IS_DARK__/g, isDark ? 'true' : 'false');

            try {
                await controller.evaluateJavaScript(script);
                if (config.requiresReload && triggeredByThemeChange) {
                    controller.reload();
                }
            } catch (err) {
                console.error(`[ThemeHook] Failed for host=${host}:`, err);
                if (config.requiresReload && triggeredByThemeChange) {
                    controller.reload();
                }
            }
            break;
        }
    }, [currentUri, themeMode]);

    // ========================================================================
    // Navigation Handlers
    // ========================================================================

    // Bound error-driven recovery: retrying the same failing URI forever
    // loops reload → error → reload on any persistent failure (offline,
    // TLS, blocked domain). One recovery attempt per URI, bounded in total:
    // a hostile page can mint unlimited distinct failing URIs, each earning a
    // retry and a permanent Set entry, so the budget is a capped FIFO. Any
    // explicit user navigation (re-entry, reload, back, forward) clears it
    // wholesale — per-key resets cannot consistently identify the target
    // (search fallbacks and history destinations diverge from the failing
    // key), and user action is a presence signal the error path cannot
    // automate, so wholesale clearing cannot re-open the loop.
    const errorRecoveryAttempts = useRef(new Set<string>());
    // The latest navigation intent, mirrored synchronously at loadUrl time.
    // Error events arrive over the RN bridge seconds late; whether the
    // session has moved on from the failed page must be judged against
    // intent captured NOW, not render-time state (the e2e-observed hijack:
    // a startup example.com flake's late error retried over the test's
    // media navigation, reverting it mid-assertion).
    const navigationIntentRef = useRef<URL | null>(null);

    const logEvent = useCallback((entry: string) => {
        // Newest first: entries under test are always at the top of the log,
        // so visibility assertions never depend on scroll position.
        setEventLog(prev => [entry, ...prev.slice(0, 29)]);
    }, []);

    const loadUrlOrSearch = useCallback((input: string, userInitiated = false) => {
        const trimmed = input.trim();
        // A human deliberately submitting the bar — whatever it parses to,
        // even a search fallback — is the presence signal that clears the
        // recovery budget. Error-driven recovery passes userInitiated=false
        // and must never reset it.
        if (userInitiated) errorRecoveryAttempts.current.clear();
        // Whether input is scheme-qualified cannot be decided by the scheme
        // production alone: "example.com:8443" and "localhost:8080" both
        // satisfy it (dots and digits are legal scheme characters). The
        // classification:
        //
        //   * Input with an explicit "://" separator is scheme-qualified,
        //     ALWAYS — even a dotted scheme (custom.scheme://x). It is never
        //     re-prefixed: https-prefixing it would produce the meaningless
        //     "https://custom.scheme://x".
        //   * A single label followed by digits ("localhost:8080",
        //     "mylaptop:3000") is a bare host:port — UNLESS the label is a
        //     well-known non-network scheme: "tel:12345" is an opaque
        //     telephone URI, not a host named "tel", and belongs in the
        //     unsupported-input branch rather than loading https://tel:12345/.
        //   * A dotted label with a colon but no slashes
        //     ("example.com:8443") is a bare host:port — the dotted-scheme
        //     case is already captured by the "://" rule, so host:port is
        //     the only reading left.
        //
        // Everything else matching the scheme production ("about:blank",
        // "mailto:x@y.z") is scheme-qualified opaque input.
        const schemeMatch = trimmed.match(SCHEME_PRODUCTION);
        const remainder = schemeMatch ? trimmed.slice(schemeMatch[0].length) : '';
        const hostAndPort = schemeMatch !== null
            && !remainder.startsWith('//')
            && !WELL_KNOWN_NON_NETWORK_SCHEMES.has(schemeMatch[1].toLowerCase())
            && (schemeMatch[1].includes('.') || /^\d+([/?#]|$)/.test(remainder));

        if (schemeMatch !== null && !hostAndPort) {
            // Scheme-qualified input is never re-prefixed. Only the schemes
            // the native navigation gate accepts can load from the address
            // bar; anything else (tel:, file:, custom schemes, javascript:)
            // is unsupported input — surfaced explicitly rather than silently
            // dropped by the native gate or mangled by an https rewrite.
            const scheme = schemeMatch[1].toLowerCase();
            if (!LOADABLE_SCHEMES.has(scheme)) {
                setError(`Cannot load "${trimmed}" from the address bar`);
                return;
            }
            // Schemes are case-insensitive: normalize the prefix by hand
            // rather than trusting the URL polyfill, whose opaque-URL
            // behavior varies on-device. Normalize the remainder through the
            // constructor when it parses (lowercasing, trailing slashes) —
            // verbatim when it doesn't: opaque shapes like about:blank#x load
            // fine even where the polyfill rejects them.
            const schemeLowercased = `${scheme}:${remainder}`;
            let normalized = schemeLowercased;
            let parsed: URL | null = null;
            try {
                // Parse the scheme-normalized form rather than the verbatim
                // input: the RN polyfill only recognizes lowercase http/https
                // as special schemes, so hostname extraction — which the
                // hostless validation below depends on — silently yields
                // nothing for uppercase input like HTTPS://EXAMPLE.COM.
                parsed = new URL(schemeLowercased);
                normalized = parsed.toString();
            } catch {
                // Opaque shapes the polyfill rejects — load the verbatim form.
            }
            // http/https are hierarchical schemes: one that parses hostless
            // ("https://") or not at all cannot navigate anywhere, and belongs
            // in the unsupported-input branch rather than being handed to
            // Gecko. The hostless exemption is about:'s alone — about:blank
            // is legitimately hostless.
            if (scheme !== 'about' && (parsed === null || !parsed.hostname)) {
                setError(`Cannot load "${trimmed}" from the address bar`);
                return;
            }
            setCurrentUri(parsed); navigationIntentRef.current = parsed;
            geckoRef.current?.loadUrl(normalized);
        } else {
            try {
                // Bare hosts and host:port pairs earn the https prefix.
                const uri = new URL(`https://${trimmed}`);
                if (uri.hostname) {
                    setCurrentUri(uri); navigationIntentRef.current = uri;
                    geckoRef.current?.loadUrl(uri.toString());
                } else {
                    // Input that parses hostless even after prefixing cannot
                    // be loaded from the address bar. Surface that instead of
                    // swallowing the submission.
                    setError(`Cannot load "${trimmed}" from the address bar`);
                    return;
                }
            } catch {
                // Not a host at all — treat as search query.
                const searchQuery = encodeURIComponent(trimmed);
                const fallback = new URL(`https://www.google.com/search?q=${searchQuery}`);
                setCurrentUri(fallback); navigationIntentRef.current = fallback;
                geckoRef.current?.loadUrl(fallback.toString());
            }
        }
        setError(null);
    }, []);

    // Reload, back and forward are explicit user navigations too: like
    // re-entering the address, they deliberately take control, so they clear
    // the recovery budget. Resetting on load success instead is not
    // loop-safe — an about:neterror commit can report success while
    // currentUri still holds the failing page — and resetting per-key misses
    // the history destination, whose key is the one that matters.
    const resetRecoveryBudget = useCallback(() => {
        errorRecoveryAttempts.current.clear();
    }, []);

    const goBack = useCallback(() => {
        resetRecoveryBudget();
        geckoRef.current?.goBack();
    }, [resetRecoveryBudget]);
    const goForward = useCallback(() => {
        resetRecoveryBudget();
        geckoRef.current?.goForward();
    }, [resetRecoveryBudget]);
    const reload = useCallback(() => {
        resetRecoveryBudget();
        geckoRef.current?.reload();
    }, [resetRecoveryBudget]);

    const toggleTheme = useCallback(() => {
        const newMode = themeMode === 'light' ? 'dark' : 'light';
        setThemeMode(newMode);
        // Apply per-domain theme hooks after toggle
        setTimeout(() => applyPerDomainThemeHook(true), 100);
    }, [themeMode, applyPerDomainThemeHook]);

    const setDesktopMode = useCallback(() => {
        setUserAgentMode('desktop');
        geckoRef.current?.setUserAgent(
            'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'
        );
        // Optional: Load a DRM demo. An explicit user navigation, so it
        // clears the recovery budget like the others.
        resetRecoveryBudget();
        geckoRef.current?.loadUrl('https://bitmovin.com/demos/drm');
    }, [resetRecoveryBudget]);

    const setMobileMode = useCallback(() => {
        setUserAgentMode('mobile');
        geckoRef.current?.setUserAgent(''); // Reset to default mobile
    }, []);

    // ========================================================================
    // Event Handlers
    // ========================================================================

    const handlePageStart = useCallback((e: { nativeEvent: PageStartNativeEvent }) => {
        const url = e.nativeEvent.url;
        console.log('📄 Page loading:', url);
        logEvent(`pageStart ${url}`);
        // Don't update input for about:blank or internal pages
        if (url && !url.startsWith('about:') && !url.startsWith('javascript:')) {
            try {
                const uri = new URL(url);
                setCurrentUri(uri); navigationIntentRef.current = uri;
                // Only update input if not focused (user might be typing)
                if (!isInputFocused) {
                    setInputUrl(url);
                }
            } catch {
                // Invalid URL, ignore
            }
        }
        setLoading(true);
        setProgress(0);
        setError(null);
    }, [isInputFocused, logEvent]);

    const handlePageStop = useCallback((e: { nativeEvent: PageStopNativeEvent }) => {
        console.log('✅ Page loaded:', e.nativeEvent.success);
        logEvent(`pageStop success=${e.nativeEvent.success}`);
        setLoading(false);
        setProgress(1);
        // Apply theme hooks after page load
        setTimeout(() => applyPerDomainThemeHook(), 500);
    }, [applyPerDomainThemeHook, logEvent]);

    const handleProgressChange = useCallback((e: { nativeEvent: ProgressChangeNativeEvent }) => {
        setProgress(e.nativeEvent.progress / 100);
    }, []);
    // Progress is too chatty for the event log — pageStart/pageStop bracket it.

    const handleSecurityChange = useCallback((e: { nativeEvent: SecurityChangeNativeEvent }) => {
        setIsSecure(e.nativeEvent.isSecure);
        logEvent(`securityChange secure=${e.nativeEvent.isSecure}`);
    }, [logEvent]);

    const handlePageError = useCallback((e: { nativeEvent: PageErrorNativeEvent }) => {
        const { errorMessage, errorCategory, uri } = e.nativeEvent;
        console.error('❌ Navigation error:', errorCategory, errorMessage);
        logEvent(`error ${errorCategory} ${uri}`);

        // The budget key must be the normalized form the user-initiated reset
        // deletes (new URL(...).toString()): the raw native uri and the
        // normalized re-entry string diverge on trailing slashes, casing and
        // default ports, and a divergent key makes deliberate retries hit an
        // already-spent budget. Retrying is gated to http(s): anything else
        // (about:neterror, file:, unparsable) has no meaningful reload, and
        // loadUrlOrSearch's catch-all would turn the failure into a Google
        // search for the failed URI — leaking it off-device.
        let key: string | null = null;
        if (uri && /^https?:\/\//i.test(uri)) {
            try {
                key = new URL(uri).toString();
            } catch {
                key = null;
            }
        }

        // Retry only when the session has not moved on. Error events cross
        // the RN bridge seconds late; if a newer navigation (user input,
        // link click, test driver) superseded the failed page in the
        // meantime, retrying now hijacks it back — observed in e2e as the
        // media navigation spontaneously reverting to example.com whenever
        // the startup load flaked. The comparison is against intent captured
        // at loadUrl/locationChange time, not render state: render closures
        // are stale at async-event time by construction. Suppression is
        // fail-safe — the error surfaces honestly instead of the navigation
        // being stolen. And it costs nothing: the budget counts retries
        // actually attempted, so a suppressed retry leaves the key unspent
        // for when the session genuinely returns.
        //
        // Known limitation, accepted deliberately: a redirect TARGET that
        // fails before committing names the target URI in the error while
        // intent still names the original — the retry is skipped though no
        // newer navigation started. Correct correlation needs redirect-chain
        // tracking in the native delegate (navigation identifiers), which is
        // library-layer machinery disproportionate to an example convenience:
        // the failure direction is a skipped automatic retry with the error
        // honestly surfaced — the pre-convenience behavior — never a hijack.
        if (key && !errorRecoveryAttempts.current.has(key)
            && navigationIntentRef.current?.toString() === key) {
            if (errorRecoveryAttempts.current.size >= ERROR_RECOVERY_BUDGET_CAP) {
                // Sets iterate in insertion order: evict the oldest key.
                const oldest = errorRecoveryAttempts.current.values().next().value;
                if (oldest !== undefined) errorRecoveryAttempts.current.delete(oldest);
            }
            errorRecoveryAttempts.current.add(key);
            loadUrlOrSearch(uri);
        } else {
            setError(`${errorCategory}: ${errorMessage}`);
        }
        setLoading(false);
    }, [loadUrlOrSearch, logEvent]);

    const handleLocationChange = useCallback((e: { nativeEvent: LocationChangeNativeEvent }) => {
        const url = e.nativeEvent.url;
        console.log('📍 Location changed:', url);
        logEvent(`locationChange ${url}`);
        // Don't update input for about:blank or internal pages
        if (url && !url.startsWith('about:') && !url.startsWith('javascript:')) {
            try {
                const uri = new URL(url);
                setCurrentUri(uri); navigationIntentRef.current = uri;
                // Only update input if not focused (user might be typing)
                if (!isInputFocused) {
                    setInputUrl(url);
                }
            } catch {
                // Invalid URL, ignore
            }
        }
    }, [isInputFocused, logEvent]);

    const handleMediaAction = useCallback((e: { nativeEvent: MediaSessionActionPayload }) => {
        const { action, title, artist, album, position, duration, playbackRate, command } = e.nativeEvent;
        console.log('🎵 Media action:', action);
        // Positionstate events stream at media cadence; logging each one
        // would flood the ring buffer other suites assert against. The
        // position probe lives in the media bar instead.
        if (action !== 'positionstate') {
            logEvent(`mediaAction ${action}${command ? ` ${command}` : ''}`);
        }
        setMediaAction(action);
        if (title || artist) {
            setMediaInfo({ title: title || '', artist: artist || '' });
        }
        if (action === 'positionstate' && position != null) {
            setMediaPosition({ position, duration: duration || 0, playbackRate: playbackRate || 1 });
        }
        // A2 reference host behavior: re-supply artwork riding each metadata
        // event, guarded by the track identity the event itself carries. The
        // library drops artwork at the boundary (invariant A) and this supply
        // lands in the same event turn — the zero-flicker catalog-host flow
        // the design's guard semantics exist for. Host-controlled input: the
        // bytes ship with the app; nothing page-derived ever enters this uri.
        if (action === 'metadata' && artworkSupply && referenceArtworkUri) {
            geckoRef.current?.setMediaArtwork({
                uri: referenceArtworkUri,
                guard: {
                    ...(title != null ? { title } : {}),
                    ...(artist != null ? { artist } : {}),
                    ...(album != null ? { album } : {}),
                },
            }).then(({ applied }) => {
                logEvent(`artwork supplied applied=${applied}`);
            }).catch((err) => {
                logEvent(`artwork supply failed ${err?.code ?? 'error'}`);
            });
        }
    }, [logEvent, artworkSupply, referenceArtworkUri]);

    // Prompt handlers
    const handleAlert = useCallback((e: { nativeEvent: PromptNativeEvent }) => {
        const { promptId, message } = e.nativeEvent;
        logEvent(`alert ${message}`);
        // In-app modal rather than Alert.alert: native dialogs are outside
        // the RN tree, so e2e drivers cannot reach their buttons.
        setJsAlertData({ promptId, message, defaultValue: '' });
    }, [logEvent]);

    const handleConfirm = useCallback((e: { nativeEvent: PromptNativeEvent }) => {
        const { promptId, message } = e.nativeEvent;
        logEvent(`confirm ${message}`);
        setConfirmData({ promptId, message, defaultValue: '' });
    }, [logEvent]);

    const handlePrompt = useCallback((e: { nativeEvent: PromptNativeEvent }) => {
        const { promptId, message, defaultValue } = e.nativeEvent;
        logEvent(`prompt ${message}`);
        setPromptData({ promptId, message, defaultValue: defaultValue || '' });
        setPromptInput(defaultValue || '');
    }, [logEvent]);

    const handlePopup = useCallback((e: { nativeEvent: PopupNativeEvent }) => {
        const { promptId, targetUri } = e.nativeEvent;
        logEvent(`popup ${targetUri}`);
        setPopupData({ promptId, targetUri: targetUri || '' });
    }, [logEvent]);

    // target=_blank and bare window.open navigations arrive here, already
    // denied: unlike onGeckoPopup they carry no promptId and cannot be
    // answered. Offering "open here" is the meaningful host choice.
    const handlePopupBlocked = useCallback((e: { nativeEvent: PopupBlockedNativeEvent }) => {
        const { targetUri } = e.nativeEvent;
        logEvent(`popupBlocked ${targetUri}`);
        if (!targetUri) return;
        setPopupBlockedData({ targetUri });
    }, [logEvent]);

    const handleAuth = useCallback((e: { nativeEvent: AuthNativeEvent }) => {
        const { promptId, message } = e.nativeEvent;
        logEvent(`auth ${message}`);
        setAuthData({ promptId, message: message || 'Authentication required' });
    }, [logEvent]);

    const runEvalWith = useCallback(async (code: string) => {
        if (!geckoRef.current) return;
        setEvalInput(code);
        setEvalResult('…');
        try {
            // The bridge contract hands back the evaluated value already
            // JSON-encoded as a string — display it verbatim rather than
            // double-encoding with another stringify pass.
            const result = await geckoRef.current.evaluateJavaScript(code);
            setEvalResult(`ok: ${result}`);
        } catch (e) {
            setEvalResult(`err: ${(e as Error).message}`);
        }
    }, []);

    const runEval = useCallback(() => {
        runEvalWith(evalInput);
    }, [runEvalWith, evalInput]);

    const runSnapshot = useCallback(async () => {
        if (!geckoRef.current) return;
        setSnapshotResult('…');
        try {
            const path = await geckoRef.current.captureSnapshot();
            setSnapshotResult(`ok: ${path}`);
        } catch (e) {
            setSnapshotResult(`err: ${(e as Error).message}`);
        }
    }, []);

    const cycleEtp = useCallback(async () => {
        const next = (etpLevel + 1) % 3;
        try {
            await geckoRef.current?.setEnhancedTrackingProtectionLevel(next as 0 | 1 | 2);
            setEtpLevel(next);
        } catch (e) {
            setEvalResult(`etp err: ${(e as Error).message}`);
        }
    }, [etpLevel]);

    const handleTitleChange = useCallback((e: { nativeEvent: { title: string } }) => {
        logEvent(`titleChange ${e.nativeEvent.title}`);
    }, [logEvent]);

    const handleFocusExit = useCallback((e: { nativeEvent: { direction: string } }) => {
        logEvent(`focusExit ${e.nativeEvent.direction}`);
    }, [logEvent]);

    const handleContentProcessGone = useCallback((e: { nativeEvent: { reason: string } }) => {
        logEvent(`processGone ${e.nativeEvent.reason}`);
    }, [logEvent]);

    const handleBeforeUnload = useCallback((e: { nativeEvent: { promptId: string } }) => {
        logEvent(`beforeUnload ${e.nativeEvent.promptId}`);
        // A beforeunload dialog unanswered stalls navigation forever; the
        // example has no UX for it, so stay-navigating is the honest default.
        geckoRef.current?.resolvePrompt(e.nativeEvent.promptId, false);
    }, [logEvent]);

    const handleContextMenu = useCallback((e: { nativeEvent: { type: string; linkUri?: string } }) => {
        logEvent(`contextMenu ${e.nativeEvent.type} ${e.nativeEvent.linkUri || ''}`);
    }, [logEvent]);

    const handlePermissionRequest = useCallback((e: { nativeEvent: { requestId: string; permission: string; uri: string } }) => {
        const { requestId, permission, uri } = e.nativeEvent;
        logEvent(`permissionRequest ${permission} ${uri}`);
        // Auto-grant autoplay scoped to the exact hermetic e2e origin:
        // playback there is synthesized test media, and a modal round-trip
        // per test would be pure choreography. Real hosts make the same
        // scoping decision for their own trusted origin; every other site
        // — including ports and hosts that merely share a prefix — still
        // gets the modal.
        if ((permission === 'autoplay_audible' || permission === 'autoplay_inaudible') &&
            isHermeticE2EOrigin(uri)) {
            geckoRef.current?.resolvePermission(requestId, true);
            logEvent('autoplayGranted hermetic');
            return;
        }
        setPermissionData({ requestId, permission, uri });
    }, [logEvent]);

    const handleWebExtensionMessage = useCallback((e: { nativeEvent: { message: { type?: string } } }) => {
        logEvent(`webExtMessage ${e.nativeEvent.message?.type || 'unknown'}`);
    }, [logEvent]);

    const submitPrompt = useCallback((text: string) => {
        if (promptData) {
            geckoRef.current?.resolvePrompt(promptData.promptId, true, text);
            setPromptData(null);
            setPromptInput('');
        }
    }, [promptData]);

    const submitAuth = useCallback(() => {
        if (authData) {
            geckoRef.current?.resolvePrompt(authData.promptId, true, undefined, username, password);
            setAuthData(null);
            setUsername('');
            setPassword('');
        }
    }, [authData, username, password]);

    // ========================================================================
    // Initial Load
    // ========================================================================

    // A media deep-link navigation accepted during startup supersedes the
    // default homepage — otherwise the unconditional timer below clobbers
    // the deep-link target half a second after the replayed initiation
    // lands (exactly the cold-start voice shape: the car boots, the
    // selection replays at attach, and example.com would navigate over it).
    const deepLinkNavigatedRef = useRef(false);

    useEffect(() => {
        // Load initial URL after component mounts. This must not depend on
        // inputUrl — every address-bar keystroke would re-arm the load — so
        // the effect reads the module constant rather than the state it
        // seeds, and the dependency list stays honest.
        const timer = setTimeout(() => {
            if (!deepLinkNavigatedRef.current) {
                loadUrlOrSearch(INITIAL_URL);
            }
        }, 500);
        return () => clearTimeout(timer);
    }, [loadUrlOrSearch]);

    // Spatial-navigation extension soak: install the bundled built-in once at
    // startup. The asset ships unzipped under assets/spatial_navigation/ and
    // the native controller pins its id via ensureBuiltIn. The log entry is
    // the observation point for device lanes — install failure there is a
    // lane defect, not a silent skip.
    useEffect(() => {
        let cancelled = false;
        geckoRef.current
            ?.installWebExtension('spatial_navigation')
            .then(() => {
                if (!cancelled) logEvent('spatial-navigation install: ok');
            })
            .catch((e: unknown) => {
                if (!cancelled) logEvent(`spatial-navigation install: FAILED ${(e as Error)?.message ?? e}`);
            });
        return () => {
            cancelled = true;
        };
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, []);

    // Media-library deep-link routing: launcher/voice initiations arrive
    // here with the host's own mediaId; the example's static tree keys map
    // to the hermetic harness pages. The navigation itself is the entire
    // contract — playback establishment and platform projection follow the
    // normal path. The event log entry doubles as the e2e observation point.
    useEffect(() => {
        const mediaLibraryUrls: Record<string, string> = {
            'hermetic-tone': 'http://10.0.2.2:8799/media',
            'hermetic-live': 'http://10.0.2.2:8799/live',
        };
        return addMediaLibraryDeepLinkListener(({ mediaId }) => {
            logEvent(`media-library deep-link: ${mediaId}`);
            const url = mediaLibraryUrls[mediaId];
            if (url) {
                deepLinkNavigatedRef.current = true;
                loadUrlOrSearch(url);
            }
        });
    }, [loadUrlOrSearch, logEvent]);

    // ========================================================================
    // Render
    // ========================================================================

    // The four action buttons render inline on wide screens and on a
    // second toolbar row when narrow — see narrowLayout above.
    const actionButtons = (
        <>
            {/* User Agent Mode Buttons */}
            <IconButton
                testID="desktop-button"
                icon="🖥️"
                onPress={setDesktopMode}
                theme={theme}
                active={userAgentMode === 'desktop'}
            />
            <IconButton
                testID="mobile-button"
                icon="📱"
                onPress={setMobileMode}
                theme={theme}
                active={userAgentMode === 'mobile'}
            />

            {/* Theme Toggle */}
            <IconButton
                testID="theme-button"
                icon={theme.mode === 'light' ? '🌙' : '☀️'}
                onPress={toggleTheme}
                theme={theme}
            />

            {/* D-pad Transport Toggle (B1) */}
            <IconButton
                testID="dpad-transport-button"
                icon="\u{1F3AE}"
                onPress={() => setDpadTransport(v => !v)}
                theme={theme}
                active={dpadTransport}
            />

            {/* Artwork Supply Toggle (A2) */}
            <IconButton
                testID="artwork-supply-button"
                icon={'\u{1F3A8}'}
                onPress={() => setArtworkSupply(v => !v)}
                theme={theme}
                active={artworkSupply}
            />

            {/* Command Interception Toggle (B3) */}
            <IconButton
                testID="intercept-media-button"
                icon={'\u{1F6C2}'}
                onPress={() => setInterceptMedia(v => !v)}
                theme={theme}
                active={interceptMedia}
            />

            {/* Dev Tools Toggle */}
            <IconButton
                testID="devtools-button"
                icon="🔧"
                onPress={() => setDevtoolsVisible(v => !v)}
                theme={theme}
                active={devtoolsVisible}
            />
        </>
    );

    return (
        <View style={[styles.container, { backgroundColor: theme.colors.background }]}>
            <StatusBar
                barStyle={theme.mode === 'dark' ? 'light-content' : 'dark-content'}
            />

            {/* Browser App Bar */}
            {/* Fullscreen cooperation: chrome hides while the page owns
                the screen; the flex layout expands the GeckoView naturally.
                testID lets the e2e assert cooperation directly. */}
            {!fullscreenActive && (
            <BrowserAppBar theme={theme}>
                <View style={styles.appBarContent}>
                    {/* Navigation Buttons */}
                    <IconButton testID="back-button" icon="◀" onPress={goBack} theme={theme} />
                    <IconButton testID="forward-button" icon="▶" onPress={goForward} theme={theme} />
                    <IconButton testID="reload-button" icon="↻" onPress={reload} theme={theme} />
                    <IconButton testID="stop-button" icon="✕" onPress={() => geckoRef.current?.stop()} theme={theme} />

                    {/* URL Input Field */}
                    <View style={[
                        styles.urlInputContainer,
                        { backgroundColor: theme.colors.surfaceVariant }
                    ]}>
                        <Text testID="security-indicator" style={[styles.securityIcon, { color: isSecure ? theme.colors.success : theme.colors.onSurfaceVariant }]}>
                            {isSecure ? '🔒' : '🔓'}
                        </Text>
                        <TextInput
                            ref={urlInputRef}
                            testID="url-input"
                            style={[styles.urlInput, { color: theme.colors.onSurface }]}
                            value={inputUrl}
                            onChangeText={setInputUrl}
                            onSubmitEditing={() => {
                                // Blur on submit: the keyboard must come down
                                // with navigation — correct UX everywhere, and
                                // on the car landscape window the undismissed
                                // keyboard occludes the bottom half of the
                                // screen, devtools panel included.
                                urlInputRef.current?.blur();
                                loadUrlOrSearch(inputUrl, true);
                            }}
                            onFocus={() => setIsInputFocused(true)}
                            onBlur={() => setIsInputFocused(false)}
                            placeholder="Enter URL or search"
                            placeholderTextColor={theme.colors.onSurfaceVariant}
                            autoCapitalize="none"
                            autoCorrect={false}
                            keyboardType="url"
                            returnKeyType="go"
                            selectTextOnFocus={true}
                        />
                    </View>

                    {!narrowLayout && actionButtons}
                </View>
                {narrowLayout && (
                    <View style={styles.appBarContent}>
                        {actionButtons}
                    </View>
                )}
            </BrowserAppBar>
            )}

            {/* Progress Bar */}
            <ProgressBar testID="progress-bar" progress={progress} theme={theme} visible={loading} />

            {/* Error Banner */}
            {error && (
                <View style={[styles.errorBanner, { backgroundColor: theme.colors.error }]}>
                    <Text testID="error-banner" style={styles.errorText}>❌ {error}</Text>
                    <TouchableOpacity onPress={() => setError(null)}>
                        <Text style={styles.errorDismiss}>✕</Text>
                    </TouchableOpacity>
                </View>
            )}

            {/* Media Info Bar + transport controls (imperative media API surface) */}
            {!fullscreenActive && mediaAction && mediaAction !== 'deactivated' && (
                <View style={[styles.mediaBar, { backgroundColor: theme.colors.accent }]}>
                    <Text style={styles.mediaText} testID="media-info-text">
                        🎵 {mediaAction.toUpperCase()}
                        {mediaInfo.title ? ` - ${mediaInfo.title}` : ''}
                        {mediaInfo.artist ? ` (${mediaInfo.artist})` : ''}
                        {mediaPosition ? ` [${mediaPosition.position.toFixed(1)}/${mediaPosition.duration.toFixed(1)}s]` : ''}
                    </Text>
                    <View style={styles.mediaControls}>
                        <IconButton testID="media-previoustrack" icon="⏮" onPress={() => geckoRef.current?.mediaPreviousTrack()} theme={theme} size={16} />
                        <IconButton testID="media-seekbackward" icon="⏪" onPress={() => geckoRef.current?.mediaSeekBy(-5000)} theme={theme} size={16} />
                        <IconButton testID="media-play" icon="▶️" onPress={() => geckoRef.current?.mediaPlay()} theme={theme} size={16} />
                        <IconButton testID="media-pause" icon="⏸" onPress={() => geckoRef.current?.mediaPause()} theme={theme} size={16} />
                        <IconButton testID="media-stop" icon="⏹" onPress={() => geckoRef.current?.mediaStop()} theme={theme} size={16} />
                        <IconButton testID="media-seekforward" icon="⏩" onPress={() => geckoRef.current?.mediaSeekBy(5000)} theme={theme} size={16} />
                        <IconButton testID="media-nexttrack" icon="⏭" onPress={() => geckoRef.current?.mediaNextTrack()} theme={theme} size={16} />
                        <IconButton testID="media-seekto15" icon="15s" onPress={() => geckoRef.current?.mediaSeekTo(15000)} theme={theme} size={16} />
                    </View>
                </View>
            )}

            {/* Content region — everything below the app bar. The devtools
                panel anchors to this container, so it can never cover the
                bar however tall the bar becomes (narrow two-row layout,
                larger insets). */}
            <View style={styles.contentArea}>
            {/* GeckoView */}
            <GeckoView
                testID="geckoview"
                ref={geckoRef}
                sessionKey="main-session"
                handleAudioFocus={true}
                style={styles.geckoview}
                onGeckoPageStart={handlePageStart}
                onGeckoPageStop={handlePageStop}
                onGeckoProgressChange={handleProgressChange}
                onGeckoSecurityChange={handleSecurityChange}
                onGeckoLocationChange={handleLocationChange}
                onPageError={handlePageError}
                onMediaSessionAction={handleMediaAction}
                onGeckoAlert={handleAlert}
                onGeckoConfirm={handleConfirm}
                onGeckoPrompt={handlePrompt}
                onGeckoPopup={handlePopup}
                onGeckoPopupBlocked={handlePopupBlocked}
                onGeckoAuth={handleAuth}
                onGeckoBeforeUnload={handleBeforeUnload}
                onTitleChange={handleTitleChange}
                onFullScreen={(e) => setFullscreenActive(e.nativeEvent.fullscreen)}
                onFocusExit={handleFocusExit}
                onContentProcessGone={handleContentProcessGone}
                onContextMenu={handleContextMenu}
                onPermissionRequest={handlePermissionRequest}
                onWebExtensionMessage={handleWebExtensionMessage}
                transportKeyMap={
                    dpadTransport
                        ? {
                              dpadCenter: 'togglePlayPause',
                              enter: 'togglePlayPause',
                              dpadLeft: 'seekBack',
                              dpadRight: 'seekForward',
                              // Rotary rotation (AOSP-grounded): clockwise is
                              // navigateNext, counterclockwise navigatePrevious.
                              // Nudges stay unmapped — SYSTEM_NAVIGATION_* are
                              // the car system's own focus-movement channel.
                              navigateNext: 'seekForward',
                              navigatePrevious: 'seekBack',
                          }
                        : undefined
                }
                interceptedMediaCommands={
                    // The reference interception: track commands are the
                    // natural host-ownership case (a host playlist deciding
                    // what "next" means). Intercepted commands emit
                    // transportcommand and never execute — the example logs
                    // them and deliberately composes nothing, so the e2e can
                    // read suppression directly; production hosts compose
                    // their own behavior in the event handler instead.
                    interceptMedia ? ['nexttrack', 'previoustrack'] : undefined
                }
            />

            {/* Dev Tools Panel — the e2e assertion surface */}
            {!fullscreenActive && devtoolsVisible && (
                <View testID="devtools-panel" style={[styles.devPanel, { backgroundColor: theme.colors.surface, borderColor: theme.colors.border }]}>
                    <ScrollView style={styles.devPanelScroll}>
                        <Text style={[styles.devHeading, { color: theme.colors.onSurface }]}>captureSnapshot</Text>
                        <View style={styles.devRow}>
                            <TouchableOpacity testID="snapshot-button" onPress={runSnapshot} style={[styles.devButton, { backgroundColor: theme.colors.primary }]}>
                                <Text style={{ color: theme.colors.onPrimary }}>Capture</Text>
                            </TouchableOpacity>
                            <Text testID="snapshot-result" style={[styles.devMono, { color: theme.colors.onSurfaceVariant }]}>{snapshotResult}</Text>
                        </View>

                        <Text style={[styles.devHeading, { color: theme.colors.onSurface }]}>Media Library (launcher sim)</Text>
                        <View style={styles.devRow}>
                            <TouchableOpacity
                                testID="launcher-browse-button"
                                style={[styles.devButton, { backgroundColor: theme.colors.primary }]}
                                onPress={async () => {
                                    try {
                                        const tree = await NativeModules.LauncherSim.browseLibrary();
                                        setLauncherSimResult(JSON.stringify(tree));
                                        logEvent('launcher browse completed');
                                    } catch (err) {
                                        setLauncherSimResult(`browse error: ${err}`);
                                    }
                                }}
                            >
                                <Text style={{ color: theme.colors.onPrimary }}>Browse</Text>
                            </TouchableOpacity>
                            <TouchableOpacity
                                testID="launcher-tap-tone-button"
                                style={[styles.devButton, { backgroundColor: theme.colors.primary }]}
                                onPress={async () => {
                                    try {
                                        await NativeModules.LauncherSim.tapMediaItem('hermetic-tone');
                                        logEvent('launcher tap: hermetic-tone issued');
                                    } catch (err) {
                                        setLauncherSimResult(`tap error: ${err}`);
                                    }
                                }}
                            >
                                <Text style={{ color: theme.colors.onPrimary }}>Tap tone</Text>
                            </TouchableOpacity>
                            <TouchableOpacity
                                testID="voice-search-tone-button"
                                style={[styles.devButton, { backgroundColor: theme.colors.primary }]}
                                onPress={async () => {
                                    try {
                                        await NativeModules.LauncherSim.voiceSearchPlay('tone');
                                        logEvent('voice search: tone issued');
                                    } catch (err) {
                                        setLauncherSimResult(`voice error: ${err}`);
                                        logEvent(`voice error: ${err}`);
                                    }
                                }}
                            >
                                <Text style={{ color: theme.colors.onPrimary }}>Voice "tone"</Text>
                            </TouchableOpacity>
                            <TouchableOpacity
                                testID="voice-pause-button"
                                style={[styles.devButton, { backgroundColor: theme.colors.primary }]}
                                onPress={async () => {
                                    try {
                                        await NativeModules.LauncherSim.transport('pause');
                                        logEvent('voice transport: pause issued');
                                    } catch (err) {
                                        setLauncherSimResult(`voice pause error: ${err}`);
                                        logEvent(`voice pause error: ${err}`);
                                    }
                                }}
                            >
                                <Text style={{ color: theme.colors.onPrimary }}>V pause</Text>
                            </TouchableOpacity>
                            <TouchableOpacity
                                testID="voice-play-button"
                                style={[styles.devButton, { backgroundColor: theme.colors.primary }]}
                                onPress={async () => {
                                    try {
                                        await NativeModules.LauncherSim.transport('play');
                                        logEvent('voice transport: play issued');
                                    } catch (err) {
                                        setLauncherSimResult(`voice play error: ${err}`);
                                        logEvent(`voice play error: ${err}`);
                                    }
                                }}
                            >
                                <Text style={{ color: theme.colors.onPrimary }}>V play</Text>
                            </TouchableOpacity>
                        </View>
                        <Text testID="launcher-sim-result" style={[styles.devMono, { color: theme.colors.onSurfaceVariant }]}>{launcherSimResult}</Text>
                        <Text style={[styles.devHeading, { color: theme.colors.onSurface }]}>Session State (C1)</Text>
                        <View style={styles.devRow}>
                            <TouchableOpacity
                                testID="capture-state-button"
                                style={[styles.devButton, { backgroundColor: theme.colors.primary }]}
                                onPress={async () => {
                                    try {
                                        const captured = await geckoRef.current?.captureSessionState();
                                        capturedStateRef.current = captured ?? null;
                                        setSessionStateInfo(captured ? `captured len=${captured.length}` : 'captured: null');
                                    } catch (err) {
                                        setSessionStateInfo(`capture error: ${err}`);
                                    }
                                }}
                            >
                                <Text style={{ color: theme.colors.onPrimary }}>Capture</Text>
                            </TouchableOpacity>
                            <TouchableOpacity
                                testID="restore-state-button"
                                style={[styles.devButton, { backgroundColor: theme.colors.primary }]}
                                onPress={async () => {
                                    try {
                                        const stashed = capturedStateRef.current;
                                        if (!stashed) {
                                            setSessionStateInfo('restore: nothing captured');
                                            return;
                                        }
                                        const applied = await geckoRef.current?.restoreSessionState(stashed);
                                        setSessionStateInfo(`restore applied=${applied}`);
                                    } catch (err) {
                                        setSessionStateInfo(`restore error: ${err}`);
                                    }
                                }}
                            >
                                <Text style={{ color: theme.colors.onPrimary }}>Restore</Text>
                            </TouchableOpacity>
                        </View>
                        <Text testID="session-state-result" style={[styles.devMono, { color: theme.colors.onSurfaceVariant }]}>{sessionStateInfo}</Text>

                        <Text style={[styles.devHeading, { color: theme.colors.onSurface }]}>Engine Knobs</Text>
                        <View style={styles.devRow}>
                            <TouchableOpacity testID="etp-button" onPress={cycleEtp} style={[styles.devButton, { backgroundColor: theme.colors.surfaceVariant }]}>
                                <Text style={{ color: theme.colors.onSurface }}>ETP</Text>
                            </TouchableOpacity>
                            <Text testID="etp-status" style={[styles.devMono, { color: theme.colors.onSurfaceVariant }]}>etp={etpLevel}</Text>
                        </View>

                        <Text style={[styles.devHeading, { color: theme.colors.onSurface }]}>Test Actions</Text>
                        <View style={styles.devRow}>
                            <TouchableOpacity testID="test-alert-button" onPress={() => runEvalWith('alert("hello-alert")')} style={[styles.devButton, { backgroundColor: theme.colors.surfaceVariant }]}>
                                <Text style={{ color: theme.colors.onSurface }}>alert</Text>
                            </TouchableOpacity>
                            <TouchableOpacity testID="test-confirm-button" onPress={() => runEvalWith('confirm("hello-confirm")')} style={[styles.devButton, { backgroundColor: theme.colors.surfaceVariant }]}>
                                <Text style={{ color: theme.colors.onSurface }}>confirm</Text>
                            </TouchableOpacity>
                            <TouchableOpacity testID="test-popup-button" onPress={() => runEvalWith('window.open("about:blank")')} style={[styles.devButton, { backgroundColor: theme.colors.surfaceVariant }]}>
                                <Text style={{ color: theme.colors.onSurface }}>popup</Text>
                            </TouchableOpacity>
                            <TouchableOpacity testID="test-error-button" onPress={() => loadUrlOrSearch('https://nonexistent.invalid', true)} style={[styles.devButton, { backgroundColor: theme.colors.surfaceVariant }]}>
                                <Text style={{ color: theme.colors.onSurface }}>error</Text>
                            </TouchableOpacity>
                        </View>
                        {/* Event Log is LAST in scroll order: it is passive
                            output and grows unboundedly — at the top it pushed
                            every interactive control below the visible band as
                            events accumulated, which is how harness taps came
                            to land on clipped, unreachable buttons on short
                            landscape form factors. */}
                        <Text style={[styles.devHeading, { color: theme.colors.onSurface }]}>Event Log</Text>
                        <View testID="event-log">
                            {eventLog.map((entry, i) => (
                                <Text key={i} testID="event-log-entry" style={[styles.devMono, { color: theme.colors.onSurfaceVariant }]}>
                                    {entry}
                                </Text>
                            ))}
                        </View>
                    </ScrollView>
                    {/* The eval oracle is pinned outside the ScrollView: it is
                        the lanes' driving instrument, and inside the scroll
                        region it was unreachable exactly when measurement
                        mattered — post-establishment reflows and the growing
                        event log pushed it out of the visible band on narrow
                        form factors, blinding every eval-driven oracle on the
                        car image. Pinning costs a fixed strip of panel height
                        on every form factor; scroll state can never affect it. */}
                    <View>
                        <Text style={[styles.devHeading, { color: theme.colors.onSurface }]}>evaluateJavaScript</Text>
                        <View style={styles.devRow}>
                            <TextInput
                                testID="eval-input"
                                style={[styles.devInput, { color: theme.colors.onSurface, borderColor: theme.colors.border }]}
                                value={evalInput}
                                onChangeText={setEvalInput}
                                autoCapitalize="none"
                                autoCorrect={false}
                                showSoftInputOnFocus={false}
                            />
                            <TouchableOpacity testID="eval-run-button" onPress={runEval} style={[styles.devButton, { backgroundColor: theme.colors.primary }]}>
                                <Text style={{ color: theme.colors.onPrimary }}>Run</Text>
                            </TouchableOpacity>
                        </View>
                        <Text testID="eval-result" style={[styles.devMono, { color: theme.colors.onSurfaceVariant }]}>{evalResult}</Text>
                    </View>
                </View>
            )}
            </View>

            {/* Prompt Modal */}
            <Modal visible={!!promptData} transparent animationType="fade">
                <View style={styles.modalOverlay}>
                    <View style={[styles.modalContent, { backgroundColor: theme.colors.surface }]}>
                        <ScrollView style={{ maxHeight: windowHeight * 0.5 }}>
                            <Text style={[styles.modalTitle, { color: theme.colors.onSurface }]}>
                                {promptData?.message}
                            </Text>
                        </ScrollView>
                        <TextInput
                            style={[
                                styles.modalInput,
                                {
                                    backgroundColor: theme.colors.surfaceVariant,
                                    color: theme.colors.onSurface,
                                    borderColor: theme.colors.border,
                                }
                            ]}
                            testID="prompt-input"
                            value={promptInput}
                            onChangeText={setPromptInput}
                            onSubmitEditing={() => submitPrompt(promptInput)}
                            placeholder="Enter text..."
                            placeholderTextColor={theme.colors.onSurfaceVariant}
                            autoFocus
                        />
                        <View style={styles.modalButtons}>
                            <TouchableOpacity
                                testID="prompt-cancel"
                                onPress={() => {
                                    geckoRef.current?.resolvePrompt(promptData?.promptId || '', false);
                                    setPromptData(null);
                                    setPromptInput('');
                                }}
                                style={[styles.modalButton, { backgroundColor: theme.colors.surfaceVariant }]}
                            >
                                <Text style={[styles.modalButtonText, { color: theme.colors.onSurface }]}>
                                    Cancel
                                </Text>
                            </TouchableOpacity>
                            <TouchableOpacity
                                testID="prompt-ok"
                                onPress={() => submitPrompt(promptInput)}
                                style={[styles.modalButton, { backgroundColor: theme.colors.primary }]}
                            >
                                <Text style={[styles.modalButtonText, { color: theme.colors.onPrimary }]}>
                                    OK
                                </Text>
                            </TouchableOpacity>
                        </View>
                    </View>
                </View>
            </Modal>

            {/* Auth Modal */}
            <Modal visible={!!authData} transparent animationType="fade">
                <View style={styles.modalOverlay}>
                    <View style={[styles.modalContent, { backgroundColor: theme.colors.surface }]}>
                        <ScrollView style={{ maxHeight: windowHeight * 0.5 }}>
                            <Text style={[styles.modalTitle, { color: theme.colors.onSurface }]}>
                                {authData?.message}
                            </Text>
                        </ScrollView>
                        <TextInput
                            style={[
                                styles.modalInput,
                                {
                                    backgroundColor: theme.colors.surfaceVariant,
                                    color: theme.colors.onSurface,
                                    borderColor: theme.colors.border,
                                }
                            ]}
                            testID="auth-username"
                            value={username}
                            onChangeText={setUsername}
                            placeholder="Username"
                            placeholderTextColor={theme.colors.onSurfaceVariant}
                            autoCapitalize="none"
                            autoFocus
                        />
                        <TextInput
                            style={[
                                styles.modalInput,
                                {
                                    backgroundColor: theme.colors.surfaceVariant,
                                    color: theme.colors.onSurface,
                                    borderColor: theme.colors.border,
                                }
                            ]}
                            testID="auth-password"
                            value={password}
                            onChangeText={setPassword}
                            placeholder="Password"
                            placeholderTextColor={theme.colors.onSurfaceVariant}
                            secureTextEntry
                        />
                        <View style={styles.modalButtons}>
                            <TouchableOpacity
                                testID="auth-cancel"
                                onPress={() => {
                                    geckoRef.current?.resolvePrompt(authData?.promptId || '', false);
                                    setAuthData(null);
                                    setUsername('');
                                    setPassword('');
                                }}
                                style={[styles.modalButton, { backgroundColor: theme.colors.surfaceVariant }]}
                            >
                                <Text style={[styles.modalButtonText, { color: theme.colors.onSurface }]}>
                                    Cancel
                                </Text>
                            </TouchableOpacity>
                            <TouchableOpacity
                                testID="auth-submit"
                                onPress={submitAuth}
                                style={[styles.modalButton, { backgroundColor: theme.colors.primary }]}
                            >
                                <Text style={[styles.modalButtonText, { color: theme.colors.onPrimary }]}>
                                    Login
                                </Text>
                            </TouchableOpacity>
                        </View>
                    </View>
                </View>
            </Modal>
            {/* JS Alert Modal */}
            <Modal visible={!!jsAlertData} transparent animationType="fade">
                <View style={styles.modalOverlay}>
                    <View style={[styles.modalContent, { backgroundColor: theme.colors.surface }]}>
                        <ScrollView style={{ maxHeight: windowHeight * 0.5 }}>
                            <Text testID="jsalert-message" style={[styles.modalTitle, { color: theme.colors.onSurface }]}>
                                {jsAlertData?.message}
                            </Text>
                        </ScrollView>
                        <View style={styles.modalButtons}>
                            <TouchableOpacity
                                testID="jsalert-ok"
                                onPress={() => {
                                    geckoRef.current?.resolvePrompt(jsAlertData?.promptId || '', true);
                                    setJsAlertData(null);
                                }}
                                style={[styles.modalButton, { backgroundColor: theme.colors.primary }]}
                            >
                                <Text style={[styles.modalButtonText, { color: theme.colors.onPrimary }]}>OK</Text>
                            </TouchableOpacity>
                        </View>
                    </View>
                </View>
            </Modal>

            {/* JS Confirm Modal */}
            <Modal visible={!!confirmData} transparent animationType="fade">
                <View style={styles.modalOverlay}>
                    <View style={[styles.modalContent, { backgroundColor: theme.colors.surface }]}>
                        <ScrollView style={{ maxHeight: windowHeight * 0.5 }}>
                            <Text testID="confirm-message" style={[styles.modalTitle, { color: theme.colors.onSurface }]}>
                                {confirmData?.message}
                            </Text>
                        </ScrollView>
                        <View style={styles.modalButtons}>
                            <TouchableOpacity
                                testID="confirm-cancel"
                                onPress={() => {
                                    geckoRef.current?.resolvePrompt(confirmData?.promptId || '', false);
                                    setConfirmData(null);
                                }}
                                style={[styles.modalButton, { backgroundColor: theme.colors.surfaceVariant }]}
                            >
                                <Text style={[styles.modalButtonText, { color: theme.colors.onSurface }]}>Cancel</Text>
                            </TouchableOpacity>
                            <TouchableOpacity
                                testID="confirm-ok"
                                onPress={() => {
                                    geckoRef.current?.resolvePrompt(confirmData?.promptId || '', true);
                                    setConfirmData(null);
                                }}
                                style={[styles.modalButton, { backgroundColor: theme.colors.primary }]}
                            >
                                <Text style={[styles.modalButtonText, { color: theme.colors.onPrimary }]}>OK</Text>
                            </TouchableOpacity>
                        </View>
                    </View>
                </View>
            </Modal>

            {/* Popup Request Modal — answerable, carries a promptId */}
            <Modal visible={!!popupData} transparent animationType="fade">
                <View style={styles.modalOverlay}>
                    <View style={[styles.modalContent, { backgroundColor: theme.colors.surface }]}>
                        <Text style={[styles.modalTitle, { color: theme.colors.onSurface }]}>Popup Request</Text>
                        <Text testID="popup-target" style={[styles.devMono, { color: theme.colors.onSurfaceVariant }]}>
                            {popupData?.targetUri}
                        </Text>
                        <View style={styles.modalButtons}>
                            <TouchableOpacity
                                testID="popup-deny"
                                onPress={() => {
                                    geckoRef.current?.resolvePrompt(popupData?.promptId || '', false);
                                    setPopupData(null);
                                }}
                                style={[styles.modalButton, { backgroundColor: theme.colors.surfaceVariant }]}
                            >
                                <Text style={[styles.modalButtonText, { color: theme.colors.onSurface }]}>Deny</Text>
                            </TouchableOpacity>
                            <TouchableOpacity
                                testID="popup-allow"
                                onPress={() => {
                                    geckoRef.current?.resolvePrompt(popupData?.promptId || '', true);
                                    setPopupData(null);
                                }}
                                style={[styles.modalButton, { backgroundColor: theme.colors.primary }]}
                            >
                                <Text style={[styles.modalButtonText, { color: theme.colors.onPrimary }]}>Allow</Text>
                            </TouchableOpacity>
                        </View>
                    </View>
                </View>
            </Modal>

            {/* Popup Blocked Modal — informational, no promptId */}
            <Modal visible={!!popupBlockedData} transparent animationType="fade">
                <View style={styles.modalOverlay}>
                    <View style={[styles.modalContent, { backgroundColor: theme.colors.surface }]}>
                        <Text style={[styles.modalTitle, { color: theme.colors.onSurface }]}>Popup Blocked</Text>
                        <Text testID="popupblocked-target" style={[styles.devMono, { color: theme.colors.onSurfaceVariant }]}>
                            {popupBlockedData?.targetUri}
                        </Text>
                        <View style={styles.modalButtons}>
                            <TouchableOpacity
                                testID="popupblocked-dismiss"
                                onPress={() => setPopupBlockedData(null)}
                                style={[styles.modalButton, { backgroundColor: theme.colors.surfaceVariant }]}
                            >
                                <Text style={[styles.modalButtonText, { color: theme.colors.onSurface }]}>Dismiss</Text>
                            </TouchableOpacity>
                            <TouchableOpacity
                                testID="popupblocked-openhere"
                                onPress={() => {
                                    if (popupBlockedData) loadUrlOrSearch(popupBlockedData.targetUri, true);
                                    setPopupBlockedData(null);
                                }}
                                style={[styles.modalButton, { backgroundColor: theme.colors.primary }]}
                            >
                                <Text style={[styles.modalButtonText, { color: theme.colors.onPrimary }]}>Open Here</Text>
                            </TouchableOpacity>
                        </View>
                    </View>
                </View>
            </Modal>

            {/* Permission Request Modal */}
            <Modal visible={!!permissionData} transparent animationType="fade">
                <View style={styles.modalOverlay}>
                    <View style={[styles.modalContent, { backgroundColor: theme.colors.surface }]}>
                        <Text testID="permission-message" style={[styles.modalTitle, { color: theme.colors.onSurface }]}>
                            {`Allow ${permissionData?.permission} for ${permissionData?.uri}?`}
                        </Text>
                        <View style={styles.modalButtons}>
                            <TouchableOpacity
                                testID="permission-deny"
                                onPress={() => {
                                    geckoRef.current?.resolvePermission(permissionData?.requestId || '', false);
                                    setPermissionData(null);
                                }}
                                style={[styles.modalButton, { backgroundColor: theme.colors.surfaceVariant }]}
                            >
                                <Text style={[styles.modalButtonText, { color: theme.colors.onSurface }]}>Deny</Text>
                            </TouchableOpacity>
                            <TouchableOpacity
                                testID="permission-allow"
                                onPress={() => {
                                    geckoRef.current?.resolvePermission(permissionData?.requestId || '', true);
                                    setPermissionData(null);
                                }}
                                style={[styles.modalButton, { backgroundColor: theme.colors.primary }]}
                            >
                                <Text style={[styles.modalButtonText, { color: theme.colors.onPrimary }]}>Allow</Text>
                            </TouchableOpacity>
                        </View>
                    </View>
                </View>
            </Modal>
        </View>
    );
}

// ============================================================================
// Styles
// ============================================================================

const styles = StyleSheet.create({
    container: {
        flex: 1,
    },
    devPanel: {
        position: 'absolute',
        right: 8,
        top: 8,
        bottom: 8,
        width: 380,
        maxWidth: '92%',
        borderRadius: 8,
        borderWidth: StyleSheet.hairlineWidth,
        padding: 8,
        opacity: 0.97,
    },
    devPanelScroll: {
        flex: 1,
    },
    devHeading: {
        fontWeight: '700',
        marginTop: 10,
        marginBottom: 4,
        fontSize: 13,
    },
    devMono: {
        fontFamily: Platform.OS === 'ios' ? 'Menlo' : 'monospace',
        fontSize: 11,
    },
    devRow: {
        flexDirection: 'row',
        alignItems: 'center',
        gap: 6,
        flexWrap: 'wrap',
    },
    devInput: {
        flex: 1,
        borderWidth: StyleSheet.hairlineWidth,
        borderRadius: 4,
        paddingHorizontal: 6,
        paddingVertical: 4,
        fontSize: 12,
        minWidth: 120,
    },
    devButton: {
        paddingHorizontal: 10,
        paddingVertical: 6,
        borderRadius: 4,
    },
    appBar: {
        paddingBottom: 8,
        paddingHorizontal: 8,
        shadowOffset: { width: 0, height: 2 },
        shadowOpacity: 0.1,
        shadowRadius: 4,
        elevation: 4,
        borderBottomWidth: StyleSheet.hairlineWidth,
    },
    appBarContent: {
        flexDirection: 'row',
        alignItems: 'center',
        gap: 4,
    },
    iconButton: {
        width: 40,
        height: 40,
        borderRadius: 20,
        alignItems: 'center',
        justifyContent: 'center',
    },
    iconText: {
        fontWeight: '500',
    },
    urlInputContainer: {
        flex: 1,
        flexDirection: 'row',
        alignItems: 'center',
        height: 40,
        borderRadius: 20,
        paddingHorizontal: 12,
        marginHorizontal: 4,
    },
    securityIcon: {
        fontSize: 14,
        marginRight: 6,
    },
    urlInput: {
        flex: 1,
        fontSize: 14,
        paddingVertical: 0,
    },
    progressContainer: {
        height: 3,
        overflow: 'hidden',
    },
    progressFill: {
        height: '100%',
    },
    errorBanner: {
        flexDirection: 'row',
        alignItems: 'center',
        justifyContent: 'space-between',
        paddingHorizontal: 16,
        paddingVertical: 10,
    },
    errorText: {
        color: '#FFFFFF',
        fontSize: 13,
        flex: 1,
    },
    errorDismiss: {
        color: '#FFFFFF',
        fontSize: 18,
        paddingLeft: 12,
    },
    mediaBar: {
        paddingHorizontal: 16,
        paddingVertical: 10,
    },
    mediaText: {
        color: '#FFFFFF',
        fontSize: 13,
        textAlign: 'center',
    },
    mediaControls: {
        flexDirection: 'row',
        justifyContent: 'center',
        alignItems: 'center',
        marginTop: 4,
    },
    contentArea: {
        flex: 1,
    },
    geckoview: {
        flex: 1,
    },
    modalOverlay: {
        flex: 1,
        backgroundColor: 'rgba(0, 0, 0, 0.5)',
        justifyContent: 'center',
        alignItems: 'center',
    },
    modalContent: {
        borderRadius: 16,
        padding: 24,
        width: '85%',
        maxWidth: 400,
        shadowColor: '#000',
        shadowOffset: { width: 0, height: 8 },
        shadowOpacity: 0.25,
        shadowRadius: 16,
        elevation: 8,
    },
    modalTitle: {
        fontSize: 18,
        fontWeight: '600',
        marginBottom: 20,
        textAlign: 'center',
    },
    modalInput: {
        borderWidth: 1,
        borderRadius: 12,
        paddingHorizontal: 16,
        paddingVertical: 12,
        marginBottom: 12,
        fontSize: 15,
    },
    modalButtons: {
        flexDirection: 'row',
        justifyContent: 'flex-end',
        marginTop: 8,
        gap: 12,
    },
    modalButton: {
        paddingHorizontal: 24,
        paddingVertical: 12,
        borderRadius: 12,
    },
    modalButtonText: {
        fontWeight: '600',
        fontSize: 15,
    },
});

/**
 * The example app targets SDK 36, where Android enforces edge-to-edge:
 * the window always draws behind the system status bar. The toolbar pads
 * itself by the live top inset via useSafeAreaInsets — the deprecated
 * StatusBar.currentHeight constant is captured once at module init and
 * races the window-insets attachment, intermittently yielding zero and
 * leaving the address bar underneath the status bar for the process's
 * whole lifetime (the state in which taps on the toolbar die in system
 * UI). The provider must wrap the component that reads the insets.
 */
export default function App({ referenceArtworkUri }: { referenceArtworkUri?: string }): React.JSX.Element {
    return (
        <SafeAreaProvider>
            <BrowserApp referenceArtworkUri={referenceArtworkUri} />
        </SafeAreaProvider>
    );
}
