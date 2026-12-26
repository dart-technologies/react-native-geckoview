/**
 * @format
 * App component integration test
 */

import React from 'react';
// Import from 'pure' which doesn't auto-register afterEach cleanup hooks
import { render, fireEvent, RenderResult, cleanup, waitFor } from '@testing-library/react-native/pure';
import App from '../App';

// The example app reads live window insets through safe-area-context; the
// library ships its own jest mock (insets default to zero, overridable
// per-test via mockUseSafeAreaInsets).
jest.mock('react-native-safe-area-context', () => require('react-native-safe-area-context/jest/mock').default);

// Mock GeckoView with event handler support
const mockGeckoViewRef = {
    loadUrl: jest.fn(),
    goBack: jest.fn(),
    goForward: jest.fn(),
    reload: jest.fn(),
    setUserAgent: jest.fn(),
    evaluateJavaScript: jest.fn(),
    resolvePrompt: jest.fn(),
    // The example installs the bundled spatial-navigation extension in a
    // startup effect — the mock must return a promise for the effect's
    // .then/.catch chain.
    installWebExtension: jest.fn().mockResolvedValue(undefined),
};

jest.mock('react-native-geckoview', () => {
    const React = require('react');
    return {
        __esModule: true,
        default: React.forwardRef((props: any, ref: any) => {
            React.useImperativeHandle(ref, () => mockGeckoViewRef);
            const { View } = require('react-native');
            return <View testID="geckoview" {...props} />;
        }),
        // The deep-link subscription is inert in unit tests — no native
        // emitter exists under jest. Returns an unsubscribe no-op like the
        // real contract.
        addMediaLibraryDeepLinkListener: jest.fn(() => () => {}),
    };
});

describe('App', () => {
    beforeEach(() => {
        // Use advanceTimers to auto-advance fake timers when waiting
        jest.useFakeTimers({ advanceTimers: true });
        mockGeckoViewRef.loadUrl.mockClear();
        mockGeckoViewRef.goBack.mockClear();
        mockGeckoViewRef.goForward.mockClear();
        mockGeckoViewRef.reload.mockClear();
        mockGeckoViewRef.setUserAgent.mockClear();
    });

    afterEach(async () => {
        // Clear all pending timers before doing cleanup
        jest.clearAllTimers();
        // Manual cleanup since we're using pure import
        await cleanup();
        jest.useRealTimers();
        jest.restoreAllMocks();
    });

    it('renders without crashing', async () => {
        await render(<App />);
    });

    it('renders GeckoView component', async () => {
        const { getByTestId }: RenderResult = await render(<App />);
        expect(getByTestId('geckoview')).toBeTruthy();
    });

    describe('URL Bar', () => {
        // Note: Initial URL state is tested implicitly by other tests.
        // A dedicated "starts with default URL" test was causing timeout issues
        // due to testing-library cleanup interactions with fake timers.

        it('allows editing URL when focused', async () => {
            const { getByPlaceholderText } = await render(<App />);
            const input = getByPlaceholderText('Enter URL or search');

            await fireEvent.changeText(input, 'https://example.com');
            expect(input.props.value).toBe('https://example.com');
        });

        it('loads URL on submit', async () => {
            const { getByPlaceholderText } = await render(<App />);
            const input = getByPlaceholderText('Enter URL or search');

            await fireEvent.changeText(input, 'https://google.com');
            await fireEvent(input, 'submitEditing');

            // URL constructor adds trailing slash
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://google.com/');
        });

        it('adds https:// prefix when missing', async () => {
            const { getByPlaceholderText } = await render(<App />);
            const input = getByPlaceholderText('Enter URL or search');

            await fireEvent.changeText(input, 'example.com');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://example.com/');
        });

        it('performs Google search for invalid URLs', async () => {
            const { getByPlaceholderText } = await render(<App />);
            const input = getByPlaceholderText('Enter URL or search');

            await fireEvent.changeText(input, 'how to make coffee');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith(
                expect.stringContaining('google.com/search?q=how')
            );
        });
    });

    describe('Location Change Events', () => {
        it('updates URL bar on location change', async () => {
            const { getByTestId, getByPlaceholderText } = await render(<App />);
            const geckoView = getByTestId('geckoview');
            const input = getByPlaceholderText('Enter URL or search');

            // Simulate location change event
            await fireEvent(geckoView, 'onGeckoLocationChange', {
                nativeEvent: { url: 'https://newsite.com/page' }
            });

            expect(input.props.value).toBe('https://newsite.com/page');
        });

        it('ignores about:blank in URL updates', async () => {
            const { getByTestId, getByPlaceholderText } = await render(<App />);
            const geckoView = getByTestId('geckoview');
            const input = getByPlaceholderText('Enter URL or search');

            // First, set a real URL
            await fireEvent(geckoView, 'onGeckoLocationChange', {
                nativeEvent: { url: 'https://example.com' }
            });
            expect(input.props.value).toBe('https://example.com');

            // about:blank should be ignored
            await fireEvent(geckoView, 'onGeckoLocationChange', {
                nativeEvent: { url: 'about:blank' }
            });
            expect(input.props.value).toBe('https://example.com');
        });

        it('ignores javascript: URLs in URL updates', async () => {
            const { getByTestId, getByPlaceholderText } = await render(<App />);
            const geckoView = getByTestId('geckoview');
            const input = getByPlaceholderText('Enter URL or search');

            await fireEvent(geckoView, 'onGeckoLocationChange', {
                nativeEvent: { url: 'https://example.com' }
            });

            await fireEvent(geckoView, 'onGeckoLocationChange', {
                nativeEvent: { url: 'javascript:void(0)' }
            });
            expect(input.props.value).toBe('https://example.com');
        });
    });

    describe('Error Recovery Budget', () => {
        /**
         * The mount effect's initial navigation can resolve after render's
         * act flush, so tests that count loadUrl calls race it: observed as
         * the example.com initial load landing mid-loop and producing 106
         *calls where 105 were fired (4/5 local reproductions under
         * test-name filtering, once on CI). renderApp waits for the initial
         * load before returning, so counts reflect only what the test fires.
         */
        const renderApp = async () => {
            const result = await render(<App />);
            await waitFor(() =>
                expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://example.com/')
            );
            return result;
        };

        const fireError = async (geckoView: any, uri: string) => {
            await fireEvent(geckoView, 'onPageError', {
                nativeEvent: { uri, errorCode: -2, errorCategory: 'Network', errorMessage: 'boom' }
            });
        };

        // Errors in reality only exist for navigations the session actually
        // attempted — and the retry guard judges legitimacy by where the
        // session IS when the (bridge-delayed) error arrives. Tests model
        // the attempt with a locationChange first, the in-page-navigation
        // path; input-driven submission would clear the recovery budget
        // (userInitiated) and cannot model a hostile page minting failures.
        const navigateInPage = async (geckoView: any, url: string) => {
            await fireEvent(geckoView, 'onGeckoLocationChange', {
                nativeEvent: { url }
            });
        };

        it('retries a failing https URI once, then surfaces the error', async () => {
            const { getByTestId, queryByText } = await renderApp();
            const geckoView = getByTestId('geckoview');
            mockGeckoViewRef.loadUrl.mockClear();

            await navigateInPage(geckoView, 'https://flaky.example/');
            mockGeckoViewRef.loadUrl.mockClear();
            await fireError(geckoView, 'https://flaky.example/');
            // First failure: one automatic recovery attempt reloads the URI.
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://flaky.example/');
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledTimes(1);

            await fireError(geckoView, 'https://flaky.example/');
            // Second failure: the budget is spent — no further reload, error surfaces.
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledTimes(1);
            expect(queryByText(/Network: boom/)).toBeTruthy();
        });

        it('suppresses the retry when the session has moved on — the hijack regression', async () => {
            const { getByTestId, queryByText } = await renderApp();
            const geckoView = getByTestId('geckoview');
            mockGeckoViewRef.loadUrl.mockClear();

            // The e2e-observed failure: startup navigation to a flaky origin
            // errors, the bridge delivers the event seconds late, and by
            // then the session has navigated elsewhere. Pre-fix the retry
            // fired unconditionally and hijacked the live navigation back
            // to the dead page.
            await navigateInPage(geckoView, 'https://flaky.example/');
            await navigateInPage(geckoView, 'https://elsewhere.example/');
            mockGeckoViewRef.loadUrl.mockClear();
            await fireError(geckoView, 'https://flaky.example/');
            // No retry: the session is on elsewhere.example — retrying
            // flaky.example would steal the live navigation. The error
            // surfaces honestly instead.
            expect(mockGeckoViewRef.loadUrl).not.toHaveBeenCalled();
            expect(queryByText(/Network: boom/)).toBeTruthy();

            // Suppression does not spend the budget either — the budget
            // counts retries actually attempted. When the session genuinely
            // returns to flaky.example, its first failure there still earns
            // the one automatic retry.
            await navigateInPage(geckoView, 'https://flaky.example/');
            mockGeckoViewRef.loadUrl.mockClear();
            await fireError(geckoView, 'https://flaky.example/');
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://flaky.example/');
        });

        it('still retries when the error belongs to the page the session is on', async () => {
            const { getByTestId } = await renderApp();
            const geckoView = getByTestId('geckoview');
            mockGeckoViewRef.loadUrl.mockClear();

            // Positive control beside the hijack pin: same error, but the
            // session never moved — the retry must fire.
            await navigateInPage(geckoView, 'https://flaky.example/');
            mockGeckoViewRef.loadUrl.mockClear();
            await fireError(geckoView, 'https://flaky.example/');
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://flaky.example/');
        });

        it('does not retry non-http(s) error URIs at all', async () => {
            const { getByTestId } = await renderApp();
            const geckoView = getByTestId('geckoview');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireError(geckoView, 'about:neterror?e=netReset');
            await fireError(geckoView, 'file:///etc/passwd');

            expect(mockGeckoViewRef.loadUrl).not.toHaveBeenCalled();
        });

        it('an explicit user re-entry resets the spent budget despite normalization', async () => {
            const { getByTestId, getByPlaceholderText } = await renderApp();
            const geckoView = getByTestId('geckoview');
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            // Native reports the failing URI in NON-normalized form — no
            // trailing slash. Pre-fix, the raw key and the normalized re-entry
            // key diverged and the reset silently missed.
            await navigateInPage(geckoView, 'https://flaky.example');
            mockGeckoViewRef.loadUrl.mockClear();
            await fireError(geckoView, 'https://flaky.example');
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledTimes(1);
            await fireError(geckoView, 'https://flaky.example');
            // Budget spent.
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledTimes(1);

            // The user deliberately re-enters the address — without the scheme,
            // so normalization must line up for the reset to land.
            await fireEvent.changeText(input, 'flaky.example');
            await fireEvent(input, 'submitEditing');
            mockGeckoViewRef.loadUrl.mockClear();

            // A fresh failure after the explicit re-entry gets a recovery attempt
            // (loadUrlOrSearch normalizes before loading).
            await fireError(geckoView, 'https://flaky.example');
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://flaky.example/');
        });

        it('the budget is globally bounded — oldest keys are evicted past the cap', async () => {
            const { getByTestId } = await renderApp();
            const geckoView = getByTestId('geckoview');
            mockGeckoViewRef.loadUrl.mockClear();

            // A hostile page minting distinct failing URIs: each earns exactly
            // one retry, but the budget must not grow without bound.
            for (let i = 0; i < 105; i++) {
                await navigateInPage(geckoView, `https://fail-${i}.invalid/`);
                await fireError(geckoView, `https://fail-${i}.invalid/`);
            }
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledTimes(105);

            // The first URI's key was evicted by the cap: failing again earns
            // a fresh retry — proof the oldest entries leave the budget rather
            // than accumulating for the component's lifetime.
            mockGeckoViewRef.loadUrl.mockClear();
            await navigateInPage(geckoView, 'https://fail-0.invalid/');
            await fireError(geckoView, 'https://fail-0.invalid/');
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledTimes(1);

            // A still-resident key stays spent: a recent URI gets no retry at
            // all on either re-fire — the budget remembers it.
            mockGeckoViewRef.loadUrl.mockClear();
            await navigateInPage(geckoView, 'https://fail-104.invalid/');
            await fireError(geckoView, 'https://fail-104.invalid/');
            await fireError(geckoView, 'https://fail-104.invalid/');
            expect(mockGeckoViewRef.loadUrl).not.toHaveBeenCalled();
        });

        it('the reload button resets the current URI budget', async () => {
            const { getByTestId, getByText } = await renderApp();
            const geckoView = getByTestId('geckoview');

            // Navigate somewhere, then spend its budget.
            await fireEvent(geckoView, 'onGeckoLocationChange', {
                nativeEvent: { url: 'https://flaky.example/' }
            });
            mockGeckoViewRef.loadUrl.mockClear();
            await fireError(geckoView, 'https://flaky.example/');
            await fireError(geckoView, 'https://flaky.example/');
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledTimes(1);

            // The user reloads explicitly — an intentional retry.
            const reloadButton = getByText('↻');
            await fireEvent.press(reloadButton);
            mockGeckoViewRef.loadUrl.mockClear();

            // The next failure gets a recovery attempt again.
            await fireError(geckoView, 'https://flaky.example/');
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://flaky.example/');
        });

        it('a search-fallback submission also clears the spent budget', async () => {
            const { getByTestId, getByPlaceholderText } = await renderApp();
            const geckoView = getByTestId('geckoview');
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await navigateInPage(geckoView, 'https://flaky.example/');
            mockGeckoViewRef.loadUrl.mockClear();
            await fireError(geckoView, 'https://flaky.example/');
            await fireError(geckoView, 'https://flaky.example/');
            // Budget spent.
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledTimes(1);

            // The user submits something unparseable — a search, not a URL.
            // It is still an explicit navigation and must clear the budget.
            await fireEvent.changeText(input, 'flaky example search');
            await fireEvent(input, 'submitEditing');

            // The user ends up back on the failing page (in-page navigation,
            // a redirect chain, history traversal) — only then is a retry
            // legitimate, and it fires only because the search submission
            // cleared the spent budget. Without the clear this error would
            // be the third strike on a spent key.
            await navigateInPage(geckoView, 'https://flaky.example/');
            mockGeckoViewRef.loadUrl.mockClear();
            await fireError(geckoView, 'https://flaky.example/');
            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://flaky.example/');
        });

        it('an about:blank submission loads verbatim — the Open Here popup path', async () => {
            // Blocked-popup targets arrive through this same funnel: the
            // parser must not https-prefix opaque schemes — "about:blank"
            // became the meaningless https://about:blank and never loaded.
            const { getByPlaceholderText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'about:blank');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('about:blank');
        });

        it('a bare domain still earns the https prefix', async () => {
            const { getByPlaceholderText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'example.com');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://example.com/');
        });

        it('a bare host with a port still earns the https prefix', async () => {
            // "example.com:8443" satisfies the scheme production (dots are
            // legal scheme characters), so a naive scheme test treats the
            // host as a scheme and rejects the input. The numeric-port
            // remainder is the giveaway of a bare host.
            const { getByPlaceholderText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'example.com:8443');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://example.com:8443/');
        });

        it('localhost with a port earns the https prefix', async () => {
            const { getByPlaceholderText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'localhost:8080');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://localhost:8080/');
        });

        it('an about: URL with a fragment loads verbatim', async () => {
            const { getByPlaceholderText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'about:blank#section');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('about:blank#section');
        });

        it('an uppercase ABOUT: submission still loads rather than erroring', async () => {
            // The raw-input scheme comparison is lowercased by hand because
            // the on-device URL polyfill may preserve case in protocol.
            const { getByPlaceholderText, queryByText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'ABOUT:blank');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('about:blank');
            expect(queryByText(/Cannot load/)).toBeNull();
        });

        it('a hostless address-bar submission surfaces feedback instead of silently swallowing', async () => {
            const { getByPlaceholderText, queryByText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            // file:///x parses with no hostname — pre-fix it was dropped with
            // no load and no feedback. Opaque about: URIs no longer reach this
            // branch: they are genuinely loadable and go through.
            await fireEvent.changeText(input, 'file:///etc/passwd');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).not.toHaveBeenCalled();
            expect(queryByText(/Cannot load/)).toBeTruthy();
        });

        it('an opaque telephone URI is unsupported input, not a host:port pair', async () => {
            // "tel:12345" satisfies the scheme production with a digits-only
            // remainder — indistinguishable from "localhost:8080" by shape
            // alone. The well-known scheme pins the reading: this is a
            // telephone URI with no hostname, and rewriting it to
            // https://tel:12345/ would silently navigate to a nonsense host
            // instead of telling the user the input cannot load.
            const { getByPlaceholderText, queryByText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'tel:12345');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).not.toHaveBeenCalled();
            expect(queryByText(/Cannot load/)).toBeTruthy();
        });

        it('an opaque mailto URI surfaces the unsupported-input error', async () => {
            const { getByPlaceholderText, queryByText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'mailto:someone@example.com');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).not.toHaveBeenCalled();
            expect(queryByText(/Cannot load/)).toBeTruthy();
        });

        it('an explicitly qualified dotted scheme is never https-prefixed', async () => {
            // "custom.scheme://host/path" already carries an explicit scheme
            // separator. Because the scheme contains dots, the host:port
            // heuristic would otherwise classify it as a bare host and load
            // the meaningless "https://custom.scheme://host/path".
            const { getByPlaceholderText, queryByText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'custom.scheme://host/path');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).not.toHaveBeenCalledWith(
                expect.stringContaining('https://custom.scheme')
            );
            // Custom schemes are not in the native gate's allowlist either,
            // so the address bar surfaces the unsupported-input error rather
            // than handing the load off to be silently dropped.
            expect(mockGeckoViewRef.loadUrl).not.toHaveBeenCalled();
            expect(queryByText(/Cannot load/)).toBeTruthy();
        });

        it('an explicitly qualified https URL with a port loads verbatim', async () => {
            // The "://" rule must not break ordinary qualified input: the
            // URL loads under its own scheme, never re-prefixed.
            const { getByPlaceholderText, queryByText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'https://example.com:8443/path');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://example.com:8443/path');
            expect(queryByText(/Cannot load/)).toBeNull();
        });

        it('an uppercase explicit HTTPS scheme loads normalized', async () => {
            const { getByPlaceholderText, queryByText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'HTTPS://EXAMPLE.COM');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://example.com/');
            expect(queryByText(/Cannot load/)).toBeNull();
        });

        it('a single-label host with a port still earns the https prefix', async () => {
            // Ambiguous "name:digits" input resolves to host:port unless the
            // label is a well-known non-network scheme: local-network hosts
            // are commonly single labels, and rejecting them would break
            // development workflows (loopback fixtures, LAN devices).
            const { getByPlaceholderText, queryByText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'mylaptop:3000');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://mylaptop:3000/');
            expect(queryByText(/Cannot load/)).toBeNull();
        });

        it('a dotted scheme without slashes is still read as host:port', async () => {
            // "custom.scheme:8080" has no "://" separator, so the only
            // reading left is a host named custom.scheme on port 8080 —
            // the digits-remainder ambiguity resolution is documented in
            // loadUrlOrSearch.
            const { getByPlaceholderText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'custom.scheme:8080');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://custom.scheme:8080/');
        });

        it('a bare https:// scheme separator surfaces the unsupported-input error', async () => {
            // "https://" is scheme-qualified but hostless: nothing about it
            // can navigate anywhere. The hostless exemption exists for
            // about:blank, not for hierarchical schemes — handing it to
            // Gecko would bypass the validation the address bar exists for.
            const { getByPlaceholderText, queryByText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'https://');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).not.toHaveBeenCalled();
            expect(queryByText(/Cannot load/)).toBeTruthy();
        });

        it('a bare http:// scheme separator surfaces the unsupported-input error', async () => {
            const { getByPlaceholderText, queryByText } = await renderApp();
            const input = getByPlaceholderText('Enter URL or search');
            mockGeckoViewRef.loadUrl.mockClear();

            await fireEvent.changeText(input, 'http://');
            await fireEvent(input, 'submitEditing');

            expect(mockGeckoViewRef.loadUrl).not.toHaveBeenCalled();
            expect(queryByText(/Cannot load/)).toBeTruthy();
        });

        it('an uppercase web URL still loads under RN polyfill emulation', async () => {
            // jest runs on Node's spec-compliant URL, which cannot reproduce
            // the RN polyfill's failure to extract hostnames from uppercase
            // special schemes — the exact split that made this regression
            // invisible to the suite. Emulate the polyfill for this one
            // submission: a verbatim uppercase-scheme parse yields no
            // hostname. If loadUrlOrSearch ever parses the verbatim input
            // again instead of the scheme-lowercased form, this test fails.
            const RealURL = global.URL;
            class PolyfillEmulatedURL extends RealURL {
                constructor(input: string) {
                    super(input);
                    if (/^HTTPS?:\/\//.test(input)) {
                        Object.defineProperty(this, 'hostname', {
                            value: '',
                            configurable: true,
                        });
                    }
                }
            }
            global.URL = PolyfillEmulatedURL as typeof RealURL;
            try {
                const { getByPlaceholderText, queryByText } = await renderApp();
                const input = getByPlaceholderText('Enter URL or search');
                mockGeckoViewRef.loadUrl.mockClear();

                await fireEvent.changeText(input, 'HTTPS://EXAMPLE.COM');
                await fireEvent(input, 'submitEditing');

                expect(queryByText(/Cannot load/)).toBeNull();
                expect(mockGeckoViewRef.loadUrl).toHaveBeenCalledWith('https://example.com/');
            } finally {
                global.URL = RealURL;
            }
        });
    });

    describe('Navigation Controls', () => {
        it('calls goBack when back button pressed', async () => {
            const { getByText } = await render(<App />);

            await fireEvent.press(getByText('◀'));
            expect(mockGeckoViewRef.goBack).toHaveBeenCalled();
        });

        it('calls goForward when forward button pressed', async () => {
            const { getByText } = await render(<App />);

            await fireEvent.press(getByText('▶'));
            expect(mockGeckoViewRef.goForward).toHaveBeenCalled();
        });

        it('calls reload when reload button pressed', async () => {
            const { getByText } = await render(<App />);

            await fireEvent.press(getByText('↻'));
            expect(mockGeckoViewRef.reload).toHaveBeenCalled();
        });
    });

    describe('Progress Events', () => {
        it('updates progress on onGeckoProgressChange', async () => {
            const { getByTestId } = await render(<App />);
            const geckoView = getByTestId('geckoview');

            await fireEvent(geckoView, 'onGeckoPageStart', {
                nativeEvent: { url: 'https://example.com' }
            });

            await fireEvent(geckoView, 'onGeckoProgressChange', {
                nativeEvent: { progress: 50 }
            });
        });

        it('handles page stop event', async () => {
            const { getByTestId } = await render(<App />);
            const geckoView = getByTestId('geckoview');

            await fireEvent(geckoView, 'onGeckoPageStart', {
                nativeEvent: { url: 'https://example.com' }
            });

            await fireEvent(geckoView, 'onGeckoPageStop', {
                nativeEvent: { success: true }
            });
        });
    });

    describe('Security Indicator', () => {
        it('shows secure indicator for HTTPS', async () => {
            const { getByTestId, getByText } = await render(<App />);
            const geckoView = getByTestId('geckoview');

            await fireEvent(geckoView, 'onGeckoSecurityChange', {
                nativeEvent: { isSecure: true, host: 'example.com' }
            });

            expect(getByText('🔒')).toBeTruthy();
        });

        it('shows insecure indicator for HTTP', async () => {
            const { getByTestId, getByText } = await render(<App />);
            const geckoView = getByTestId('geckoview');

            await fireEvent(geckoView, 'onGeckoSecurityChange', {
                nativeEvent: { isSecure: false, host: 'example.com' }
            });

            expect(getByText('🔓')).toBeTruthy();
        });
    });

    describe('Theme Toggle', () => {
        it('toggles theme when theme button pressed', async () => {
            const { getByText } = await render(<App />);

            // Initial state is light mode, so icon is moon (🌙) to switch to dark
            const themeButton = getByText('🌙');
            expect(themeButton).toBeTruthy();

            await fireEvent.press(themeButton);

            // After toggle to dark mode, icon should be sun (☀️)
            expect(getByText('☀️')).toBeTruthy();
        });
    });

    describe('User Agent Switching', () => {
        it('sets desktop user agent', async () => {
            const { getByText } = await render(<App />);

            await fireEvent.press(getByText('🖥️'));

            expect(mockGeckoViewRef.setUserAgent).toHaveBeenCalledWith(
                expect.stringContaining('X11; Linux x86_64')
            );
        });

        it('resets to mobile user agent', async () => {
            const { getByText } = await render(<App />);

            // First switch to desktop
            await fireEvent.press(getByText('🖥️'));

            // Then switch back to mobile
            await fireEvent.press(getByText('📱'));

            expect(mockGeckoViewRef.setUserAgent).toHaveBeenLastCalledWith('');
        });
    });
});

describe('Narrow layout', () => {
    beforeEach(() => {
        // Mirror the App describe's timer discipline: fake timers keep the
        // mounted tree's pending effects in the fake queue, where
        // clearAllTimers can kill them before cleanup — a real-timer cleanup
        // here hangs on effects that never settle.
        jest.useFakeTimers({ advanceTimers: true });
    });

    afterEach(async () => {
        // This describe is top-level, so the App describe's cleanup does not
        // cover it — without unmounting, the rendered instances' pending
        // effects (initial-load chain, theme hook) schedule renders that fire
        // after Jest's environment teardown, where react-native's lazy
        // useWindowDimensions getter throws on a dead module registry and the
        // uncaught error fails the process despite green tests.
        jest.clearAllTimers();
        await cleanup();
        jest.useRealTimers();
        jest.restoreAllMocks();
    });

    it('keeps the address field and action buttons on narrow screens', async () => {
        // 360dp is the width of a small phone in portrait — the width at
        // which all eight buttons in one row left no room for the field.
        const rn = require('react-native');
        const spy = jest.spyOn(rn, 'useWindowDimensions').mockReturnValue({ width: 360, height: 640, scale: 2, fontScale: 1 });
        const { getByTestId, queryAllByTestId }: RenderResult = await render(<App />);
        expect(getByTestId('url-input')).toBeTruthy();
        // All four action buttons still render — on the second row.
        expect(queryAllByTestId('devtools-button')).toHaveLength(1);
        expect(queryAllByTestId('theme-button')).toHaveLength(1);
        expect(queryAllByTestId('desktop-button')).toHaveLength(1);
        expect(queryAllByTestId('mobile-button')).toHaveLength(1);
        spy.mockRestore();
    });

    it('renders action buttons exactly once on wide screens', async () => {
        const { queryAllByTestId }: RenderResult = await render(<App />);
        expect(queryAllByTestId('devtools-button')).toHaveLength(1);
    });
});
