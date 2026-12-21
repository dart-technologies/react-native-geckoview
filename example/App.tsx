/**
 * Enhanced GeckoView Example App
 * Modern browser interface mirroring the Flutter GeckoView design
 * Features: Theme toggle, progress bar, user agent switching, and per-domain theme hooks
 */

import React, { useRef, useState, useEffect, useCallback, useMemo } from 'react';
import {
    StyleSheet,
    Text,
    View,
    TextInput,
    TouchableOpacity,
    Pressable,
    Alert,
    Modal,
    StatusBar,
    Platform,
} from 'react-native';
import GeckoView, { GeckoViewRef } from 'react-native-geckoview';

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
interface MediaActionNativeEvent { action: 'play' | 'pause' | 'stop' | 'activated' | 'deactivated' | 'metadata'; title?: string; artist?: string; album?: string; }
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

const BrowserAppBar: React.FC<BrowserAppBarProps> = ({ children, theme }) => (
    <View style={[
        styles.appBar,
        {
            backgroundColor: theme.colors.surface,
            shadowColor: theme.colors.shadow,
            borderBottomColor: theme.colors.border,
        },
    ]}>
        {children}
    </View>
);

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

export default function App(): React.JSX.Element {
    const geckoRef = useRef<GeckoViewRef>(null);

    // Theme state
    const [themeMode, setThemeMode] = useState<'light' | 'dark'>('light');
    const theme = useMemo(() => themeMode === 'light' ? lightTheme : darkTheme, [themeMode]);

    // Navigation state
    const [inputUrl, setInputUrl] = useState<string>('https://dart.art');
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
            setCurrentUri(parsed);
            geckoRef.current?.loadUrl(normalized);
        } else {
            try {
                // Bare hosts and host:port pairs earn the https prefix.
                const uri = new URL(`https://${trimmed}`);
                if (uri.hostname) {
                    setCurrentUri(uri);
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
                setCurrentUri(fallback);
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
        // Don't update input for about:blank or internal pages
        if (url && !url.startsWith('about:') && !url.startsWith('javascript:')) {
            try {
                const uri = new URL(url);
                setCurrentUri(uri);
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
    }, [isInputFocused]);

    const handlePageStop = useCallback((e: { nativeEvent: PageStopNativeEvent }) => {
        console.log('✅ Page loaded:', e.nativeEvent.success);
        setLoading(false);
        setProgress(1);
        // Apply theme hooks after page load
        setTimeout(() => applyPerDomainThemeHook(), 500);
    }, [applyPerDomainThemeHook]);

    const handleProgressChange = useCallback((e: { nativeEvent: ProgressChangeNativeEvent }) => {
        setProgress(e.nativeEvent.progress / 100);
    }, []);

    const handleSecurityChange = useCallback((e: { nativeEvent: SecurityChangeNativeEvent }) => {
        setIsSecure(e.nativeEvent.isSecure);
    }, []);

    const handlePageError = useCallback((e: { nativeEvent: PageErrorNativeEvent }) => {
        const { errorMessage, errorCategory, uri } = e.nativeEvent;
        console.error('❌ Navigation error:', errorCategory, errorMessage);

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

        if (key && !errorRecoveryAttempts.current.has(key)) {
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
    }, [loadUrlOrSearch]);

    const handleLocationChange = useCallback((e: { nativeEvent: LocationChangeNativeEvent }) => {
        const url = e.nativeEvent.url;
        console.log('📍 Location changed:', url);
        // Don't update input for about:blank or internal pages
        if (url && !url.startsWith('about:') && !url.startsWith('javascript:')) {
            try {
                const uri = new URL(url);
                setCurrentUri(uri);
                // Only update input if not focused (user might be typing)
                if (!isInputFocused) {
                    setInputUrl(url);
                }
            } catch {
                // Invalid URL, ignore
            }
        }
    }, [isInputFocused]);

    const handleMediaAction = useCallback((e: { nativeEvent: MediaActionNativeEvent }) => {
        const { action, title, artist } = e.nativeEvent;
        console.log('🎵 Media action:', action);
        setMediaAction(action);
        if (title || artist) {
            setMediaInfo({ title: title || '', artist: artist || '' });
        }
    }, []);

    // Prompt handlers
    const handleAlert = useCallback((e: { nativeEvent: PromptNativeEvent }) => {
        const { promptId, message } = e.nativeEvent;
        Alert.alert('Alert', message, [
            { text: 'OK', onPress: () => geckoRef.current?.resolvePrompt(promptId, true) }
        ]);
    }, []);

    const handleConfirm = useCallback((e: { nativeEvent: PromptNativeEvent }) => {
        const { promptId, message } = e.nativeEvent;
        Alert.alert('Confirm', message, [
            { text: 'Cancel', onPress: () => geckoRef.current?.resolvePrompt(promptId, false) },
            { text: 'OK', onPress: () => geckoRef.current?.resolvePrompt(promptId, true) }
        ]);
    }, []);

    const handlePrompt = useCallback((e: { nativeEvent: PromptNativeEvent }) => {
        const { promptId, message, defaultValue } = e.nativeEvent;
        setPromptData({ promptId, message, defaultValue: defaultValue || '' });
        setPromptInput(defaultValue || '');
    }, []);

    const handlePopup = useCallback((e: { nativeEvent: PopupNativeEvent }) => {
        const { promptId, targetUri } = e.nativeEvent;
        Alert.alert(
            'Popup Request',
            `A new window wants to open:\n${targetUri}`,
            [
                { text: 'Deny', onPress: () => geckoRef.current?.resolvePrompt(promptId, false) },
                { text: 'Allow', onPress: () => geckoRef.current?.resolvePrompt(promptId, true) }
            ]
        );
    }, []);

    // target=_blank and bare window.open navigations arrive here, already
    // denied: unlike onGeckoPopup they carry no promptId and cannot be
    // answered. Offering "open here" is the meaningful host choice.
    const handlePopupBlocked = useCallback((e: { nativeEvent: PopupBlockedNativeEvent }) => {
        const { targetUri } = e.nativeEvent;
        if (!targetUri) return;
        Alert.alert(
            'Popup Blocked',
            `A new window was blocked:\n${targetUri}`,
            [
                { text: 'Dismiss', style: 'cancel' as const },
                { text: 'Open Here', onPress: () => loadUrlOrSearch(targetUri, true) }
            ]
        );
    }, [loadUrlOrSearch]);

    const handleAuth = useCallback((e: { nativeEvent: AuthNativeEvent }) => {
        const { promptId, message } = e.nativeEvent;
        setAuthData({ promptId, message: message || 'Authentication required' });
    }, []);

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

    const initialUrlRef = useRef(inputUrl);
    useEffect(() => {
        // Load initial URL after component mounts
        const timer = setTimeout(() => {
            loadUrlOrSearch(initialUrlRef.current);
        }, 500);
        return () => clearTimeout(timer);
    }, [loadUrlOrSearch]);

    // ========================================================================
    // Render
    // ========================================================================

    return (
        <View style={[styles.container, { backgroundColor: theme.colors.background }]}>
            <StatusBar
                barStyle={theme.mode === 'dark' ? 'light-content' : 'dark-content'}
            />

            {/* Browser App Bar */}
            <BrowserAppBar theme={theme}>
                <View style={styles.appBarContent}>
                    {/* Navigation Buttons */}
                    <IconButton testID="back-button" icon="◀" onPress={goBack} theme={theme} />
                    <IconButton testID="forward-button" icon="▶" onPress={goForward} theme={theme} />
                    <IconButton testID="reload-button" icon="↻" onPress={reload} theme={theme} />

                    {/* URL Input Field */}
                    <View style={[
                        styles.urlInputContainer,
                        { backgroundColor: theme.colors.surfaceVariant }
                    ]}>
                        <Text testID="security-indicator" style={[styles.securityIcon, { color: isSecure ? theme.colors.success : theme.colors.onSurfaceVariant }]}>
                            {isSecure ? '🔒' : '🔓'}
                        </Text>
                        <TextInput
                            testID="url-input"
                            style={[styles.urlInput, { color: theme.colors.onSurface }]}
                            value={inputUrl}
                            onChangeText={setInputUrl}
                            onSubmitEditing={() => loadUrlOrSearch(inputUrl, true)}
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
                </View>
            </BrowserAppBar>

            {/* Progress Bar */}
            <ProgressBar testID="progress-bar" progress={progress} theme={theme} visible={loading} />

            {/* Error Banner */}
            {error && (
                <View style={[styles.errorBanner, { backgroundColor: theme.colors.error }]}>
                    <Text style={styles.errorText}>❌ {error}</Text>
                    <TouchableOpacity onPress={() => setError(null)}>
                        <Text style={styles.errorDismiss}>✕</Text>
                    </TouchableOpacity>
                </View>
            )}

            {/* Media Info Bar */}
            {mediaAction && mediaAction !== 'deactivated' && (
                <View style={[styles.mediaBar, { backgroundColor: theme.colors.accent }]}>
                    <Text style={styles.mediaText}>
                        🎵 {mediaAction.toUpperCase()}
                        {mediaInfo.title ? ` - ${mediaInfo.title}` : ''}
                        {mediaInfo.artist ? ` (${mediaInfo.artist})` : ''}
                    </Text>
                </View>
            )}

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
            />

            {/* Prompt Modal */}
            <Modal visible={!!promptData} transparent animationType="fade">
                <View style={styles.modalOverlay}>
                    <View style={[styles.modalContent, { backgroundColor: theme.colors.surface }]}>
                        <Text style={[styles.modalTitle, { color: theme.colors.onSurface }]}>
                            {promptData?.message}
                        </Text>
                        <TextInput
                            style={[
                                styles.modalInput,
                                {
                                    backgroundColor: theme.colors.surfaceVariant,
                                    color: theme.colors.onSurface,
                                    borderColor: theme.colors.border,
                                }
                            ]}
                            value={promptInput}
                            onChangeText={setPromptInput}
                            onSubmitEditing={() => submitPrompt(promptInput)}
                            placeholder="Enter text..."
                            placeholderTextColor={theme.colors.onSurfaceVariant}
                            autoFocus
                        />
                        <View style={styles.modalButtons}>
                            <TouchableOpacity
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
                        <Text style={[styles.modalTitle, { color: theme.colors.onSurface }]}>
                            {authData?.message}
                        </Text>
                        <TextInput
                            style={[
                                styles.modalInput,
                                {
                                    backgroundColor: theme.colors.surfaceVariant,
                                    color: theme.colors.onSurface,
                                    borderColor: theme.colors.border,
                                }
                            ]}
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
                            value={password}
                            onChangeText={setPassword}
                            placeholder="Password"
                            placeholderTextColor={theme.colors.onSurfaceVariant}
                            secureTextEntry
                        />
                        <View style={styles.modalButtons}>
                            <TouchableOpacity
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
    appBar: {
        paddingTop: Platform.OS === 'ios' ? 50 : 8,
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
