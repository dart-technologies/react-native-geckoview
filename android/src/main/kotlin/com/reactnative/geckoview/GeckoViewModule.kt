package com.reactnative.geckoview

import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.facebook.react.bridge.*
import com.facebook.react.modules.core.DeviceEventManagerModule
import com.facebook.react.uimanager.UIManagerHelper
import com.facebook.react.uimanager.events.Event
import java.util.Collections
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.StorageController

/**
 * Generic view-level event for GeckoView. Wraps an event name + payload so a
 * single class can carry every `onGeckoXxx` → `topGeckoXxx` dispatch. Uses the
 * explicit `Event(surfaceId, viewTag)` constructor required by RN 0.83+; the
 * EventDispatcher resolves surfaceId from the viewTag when callers pass -1.
 */
private class GeckoGenericEvent(
    surfaceId: Int,
    viewTag: Int,
    private val nativeEventName: String,
    private val params: WritableMap?,
) : Event<GeckoGenericEvent>(surfaceId, viewTag) {
    override fun getEventName(): String = nativeEventName
    override fun getEventData(): WritableMap? = params

    // Each event is discrete (a page load, a prompt, a media action), so two in
    // a row for one view must both reach JS, like the activated and play a view
    // gets when it binds a playing pooled session. RN 0.88 ignores this for a
    // surfaceId of -1, but would coalesce them under any other.
    override fun canCoalesce(): Boolean = false
}

class GeckoViewModule(reactContext: ReactApplicationContext) : ReactContextBaseJavaModule(reactContext) {
    private val pendingPrompts: MutableMap<String, PromptInfo> =
        Collections.synchronizedMap(mutableMapOf())
    private val pendingPermissions: MutableMap<String, PermissionInfo> =
        Collections.synchronizedMap(mutableMapOf())
    private val timeoutHandler = Handler(Looper.getMainLooper())
    // A capture must run on the UI thread; its PNG encoding and file I/O must not.
    // One save runs and one waits, so at most MAX_PENDING_SNAPSHOTS captured
    // bitmaps are held; a capture beyond that rejects with SNAPSHOT_BUSY.
    internal var snapshotExecutor: java.util.concurrent.Executor = java.util.concurrent.ThreadPoolExecutor(
        1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(MAX_PENDING_SNAPSHOTS - 1),
    ) { runnable -> Thread(runnable, "GeckoViewSnapshot").apply { isDaemon = true } }
    private val timeoutRunnables: MutableMap<String, Runnable> =
        Collections.synchronizedMap(mutableMapOf())
    // Snapshots are tracked per-session so closeSession only removes its own
    // captures. A flat Set previously caused closeSession to wipe every
    // session's snapshots whenever any one was closed.
    private val snapshotsBySession: MutableMap<String, MutableSet<java.io.File>> = mutableMapOf()
    private val snapshotsLock = Any()

    /** A save in flight; cleanup of its session cancels it. Guarded by [snapshotsLock]. */
    private class PendingSnapshot(val sessionKey: String) {
        var cancelled = false
    }
    private val pendingSnapshots: MutableSet<PendingSnapshot> = mutableSetOf()

    data class PromptInfo(
        val prompt: Any,
        val result: GeckoResult<Any>,
        val sessionKey: String? = null,
        val createdAt: Long = System.currentTimeMillis(),
    )

    data class PermissionInfo(val result: GeckoResult<Int>, val sessionKey: String? = null)

    init {
        GeckoSessionManager.init(reactContext.applicationContext)
        // Every path that closes a session reports it to onSessionClosing.
        GeckoSessionManager.registerModule(this)
    }

    override fun getName() = "GeckoViewModule"

    override fun getConstants(): Map<String, Any> = mapOf(
        "isAutomotive" to reactApplicationContext.packageManager
            .hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE)
    )

    @ReactMethod
    fun configureSecurity(options: ReadableMap, promise: Promise) {
        val parsed = try {
            GeckoSecurityConfig.Options(
                allowDrm = options.getBooleanOrDefault("allowDrm", false),
                allowAutoplay = options.getBooleanOrDefault("allowAutoplay", false),
                enableConsoleOutput = options.getBooleanOrDefault("enableConsoleOutput", false),
                cookieBehavior = options.getIntOrDefault(
                    "cookieBehavior",
                    org.mozilla.geckoview.ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS
                ),
                maxSnapshotPixels = options.getLongOrDefault("maxSnapshotPixels", 4096L * 4096L),
                allowLegacyTitleFocusExit = options.getBooleanOrDefault("allowLegacyTitleFocusExit", false),
            )
        } catch (e: Exception) {
            // JS is untyped: a wrong-typed option throws out of the getters,
            // and an exception escaping a @ReactMethod does NOT reject the
            // promise — the awaiting host hangs forever. Reject instead.
            promise.reject("INVALID_OPTIONS", e)
            return
        }
        val configured = GeckoRuntimeManager.configureSecurity(parsed)
        if (configured) {
            promise.resolve(null)
        } else {
            promise.reject(
                "GECKO_RUNTIME_ALREADY_INITIALIZED",
                "configureGeckoViewSecurity must be called before the first GeckoView is mounted"
            )
        }
    }

    @ReactMethod
    fun reload(sessionKey: String) {
        // GeckoSession.isOpen — read inside getOpenSession — asserts the UI
        // thread, and React calls this on the native-modules thread. The
        // commands themselves are @AnyThread; the gate is not.
        UiThreadUtil.runOnUiThread { openSession(sessionKey)?.reload() }
    }

    @ReactMethod
    fun goBack(sessionKey: String) {
        // GeckoSession.isOpen — read inside getOpenSession — asserts the UI
        // thread, and React calls this on the native-modules thread. The
        // commands themselves are @AnyThread; the gate is not.
        UiThreadUtil.runOnUiThread { openSession(sessionKey)?.goBack() }
    }

    @ReactMethod
    fun goForward(sessionKey: String) {
        // GeckoSession.isOpen — read inside getOpenSession — asserts the UI
        // thread, and React calls this on the native-modules thread. The
        // commands themselves are @AnyThread; the gate is not.
        UiThreadUtil.runOnUiThread { openSession(sessionKey)?.goForward() }
    }

    /**
     * Host-initiated fullscreen exit — the imperative half of the
     * cooperation contract (design: fullscreen-cooperation §3). Hosts wire
     * BACK and any product-specific exit input here; the library
     * deliberately does not consume BACK itself because that key is host
     * navigation chrome. Exit rides gecko's own callback back out, so the
     * emission pair completes through the same channel regardless of who
     * initiated — no split brain for the host to track. A no-op when the
     * session is not fullscreen.
     */
    @ReactMethod
    fun exitFullscreen(sessionKey: String) {
        UiThreadUtil.runOnUiThread { openSession(sessionKey)?.exitFullScreen() }
    }

    // --- Media transport control (v0.3.0 B2) ---
    // Every method resolves the pooled session by key — deliberately not the
    // view: background/pooled playback must stay controllable when no view
    // is attached (U5). The control path is MediaDelegate.executeTransportControl,
    // the identical path platform media keys ride, so kiosk/remote-management
    // hosts observe no behavioral split.

    private fun mediaTransport(sessionKey: String, command: TransportCommand, promise: Promise) {
        UiThreadUtil.runOnUiThread {
            // The gate is checked on the UI thread, at execution time — not
            // at receipt. A receipt-time check races restriction activation:
            // driving can start while the command is in flight between the
            // check and this block, and the command would execute unrestricted
            // (review round 1, "queued seeks ignore driving restrictions").
            // Check and act are both serialized here, and enforcement pausing
            // is too, so either ordering of the two is consistent: transport
            // first means the pause catches whatever started; pause first
            // means this check rejects.
            if (!GeckoSessionManager.isPlaybackAllowed()) {
                promise.reject(GeckoSessionManager.PLAYBACK_RESTRICTED, GeckoSessionManager.PLAYBACK_RESTRICTED_MESSAGE)
                return@runOnUiThread
            }
            val session = GeckoSessionManager.getOpenSession(sessionKey)
            if (session == null) {
                promise.reject("SESSION_NOT_FOUND", "No open session for key: $sessionKey")
                return@runOnUiThread
            }
            val delegate = session.mediaSessionDelegate as? MediaDelegate
            if (delegate == null) {
                promise.reject("MEDIA_UNAVAILABLE", "Session has no media delegate: $sessionKey")
                return@runOnUiThread
            }
            if (delegate.activeMediaSession() == null) {
                promise.reject("MEDIA_INACTIVE", "No active media in session: $sessionKey")
                return@runOnUiThread
            }
            val executed = delegate.executeTransportControl(command)
            if (executed) {
                promise.resolve(null)
            } else {
                // The page never declared the capability — offering the
                // control was the host's error, and it must be told.
                promise.reject(
                    "MEDIA_CAPABILITY_UNSUPPORTED",
                    "Page has not declared support for: ${command.wireName}"
                )
            }
        }
    }

    @ReactMethod
    fun mediaPlay(sessionKey: String, promise: Promise) =
        mediaTransport(sessionKey, TransportCommand.PLAY, promise)

    @ReactMethod
    fun mediaPause(sessionKey: String, promise: Promise) =
        mediaTransport(sessionKey, TransportCommand.PAUSE, promise)

    @ReactMethod
    fun mediaStop(sessionKey: String, promise: Promise) =
        mediaTransport(sessionKey, TransportCommand.STOP, promise)

    @ReactMethod
    fun mediaSkipAd(sessionKey: String, promise: Promise) =
        mediaTransport(sessionKey, TransportCommand.SKIP_AD, promise)

    @ReactMethod
    fun mediaSeekTo(sessionKey: String, positionMs: Double, promise: Promise) =
        mediaTransport(sessionKey, TransportCommand.seekTo(positionMs.toLong()), promise)

    @ReactMethod
    fun mediaSeekBy(sessionKey: String, deltaMs: Double, promise: Promise) =
        mediaTransport(
            sessionKey,
            TransportCommand.seekBy(deltaMs.toLong()),
            promise
        )

    @ReactMethod
    fun mediaNextTrack(sessionKey: String, promise: Promise) =
        mediaTransport(sessionKey, TransportCommand.NEXT_TRACK, promise)

    @ReactMethod
    fun mediaPreviousTrack(sessionKey: String, promise: Promise) =
        mediaTransport(sessionKey, TransportCommand.PREVIOUS_TRACK, promise)

    // --- Host-supplied artwork (A2 — docs/DESIGN-artwork-override.md) ---
    // Resolution (fetch/read/validate) is blocking I/O and runs on a
    // dedicated executor: never the UI thread, and never the shared
    // native-modules thread, where one slow artwork fetch would stall every
    // unrelated module call behind it. Same shape as snapshotExecutor — with
    // one sharper constraint: the pool stays single-threaded because that is
    // correctness, not politeness. Latest-supply-wins depends on supplies
    // applying in submission order; parallel resolution of a slow and a fast
    // uri could apply them inverted.

    internal var artworkExecutor: java.util.concurrent.Executor = java.util.concurrent.ThreadPoolExecutor(
        1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>(),
    ) { runnable -> Thread(runnable, "GeckoViewArtwork").apply { isDaemon = true } }

    @ReactMethod
    fun setMediaArtwork(sessionKey: String, source: ReadableMap, promise: Promise) {
        UiThreadUtil.runOnUiThread {
            val session = GeckoSessionManager.getOpenSession(sessionKey)
            if (session == null) {
                promise.reject("SESSION_NOT_FOUND", "No open session for key: $sessionKey")
                return@runOnUiThread
            }
            val delegate = session.mediaSessionDelegate as? MediaDelegate
            if (delegate == null) {
                promise.reject("MEDIA_UNAVAILABLE", "Session has no media delegate: $sessionKey")
                return@runOnUiThread
            }
            if (!source.hasKey("uri") || source.isNull("uri")) {
                promise.reject("ARTWORK_INVALID_INPUT", "source.uri is required")
                return@runOnUiThread
            }
            val uri = source.getString("uri") ?: ""
            val guard = if (source.hasKey("guard") && !source.isNull("guard")) {
                val g = source.getMap("guard")
                MediaDelegate.ArtworkGuard(
                    title = g?.takeIf { it.hasKey("title") && !it.isNull("title") }?.getString("title"),
                    artist = g?.takeIf { it.hasKey("artist") && !it.isNull("artist") }?.getString("artist"),
                    album = g?.takeIf { it.hasKey("album") && !it.isNull("album") }?.getString("album")
                    // An all-empty guard is no constraint at all — normalize
                    // to unguarded so the two shapes share one semantics
                    // (including the active-media requirement below) instead
                    // of diverging on a technicality.
                ).takeUnless { it.title == null && it.artist == null && it.album == null }
            } else null
            // Unguarded supply is meaningful only against playing-or-active
            // media: it binds to whatever is current NOW, and with nothing
            // active there is no now. Guarded supply carries its binding in
            // the guard, so inactivity is a normal pre-supply state for it.
            if (guard == null && delegate.activeMediaSession() == null) {
                promise.reject("MEDIA_INACTIVE", "No active media in session: $sessionKey")
                return@runOnUiThread
            }
            // Resolution is async — network fetches can take seconds while
            // the track context moves on. Unguarded binding therefore expires:
            // the context is captured here on the UI thread, and the completion
            // hop re-validates before applying, so a load that outlives its
            // track can never install the old track's image on the new one
            // (scan round 1 — wrong-artwork across the async boundary was the
            // one hole in invariant A). Guarded supplies skip the capture:
            // the guard re-evaluates fresh at apply time and is correct at
            // any delay by construction.
            val binding = if (guard == null) delegate.activeArtworkBinding() else null
            artworkExecutor.execute {
                when (val resolved = ArtworkResolver.resolve(reactApplicationContext, uri)) {
                    is ArtworkResolver.Result.Failure ->
                        promise.reject(resolved.code, "Artwork resolution failed: ${resolved.reason}")
                    is ArtworkResolver.Result.Success ->
                        UiThreadUtil.runOnUiThread {
                            if (binding != null && !delegate.isArtworkBindingCurrent(binding)) {
                                promise.reject(
                                    "ARTWORK_STALE",
                                    "Track context changed while the artwork was loading"
                                )
                                return@runOnUiThread
                            }
                            val applied = delegate.setMediaArtwork(resolved.bytes, guard)
                            promise.resolve(Arguments.createMap().apply {
                                putBoolean("applied", applied)
                            })
                        }
                }
            }
        }
    }

    @ReactMethod
    fun clearMediaArtwork(sessionKey: String, promise: Promise) {
        UiThreadUtil.runOnUiThread {
            val session = GeckoSessionManager.getOpenSession(sessionKey)
            if (session == null) {
                promise.reject("SESSION_NOT_FOUND", "No open session for key: $sessionKey")
                return@runOnUiThread
            }
            val delegate = session.mediaSessionDelegate as? MediaDelegate
            if (delegate == null) {
                promise.reject("MEDIA_UNAVAILABLE", "Session has no media delegate: $sessionKey")
                return@runOnUiThread
            }
            // Serialization matters: a clear that ran straight through on the
            // UI thread could be overtaken by a still-resolving earlier supply
            // whose completion hop then re-installs artwork the host already
            // cleared (scan round 1). Routing through the same single-threaded
            // executor makes host operations take effect in submission order —
            // the clear's application strictly follows the completion of every
            // resolution submitted before it.
            artworkExecutor.execute {
                UiThreadUtil.runOnUiThread {
                    delegate.clearMediaArtwork()
                    promise.resolve(null)
                }
            }
        }
    }

    // --- Playback restriction control (v0.4 pause-preserve contract) ---
    // The gate is runtime-global, so the honest shapes are module-level.
    // Native car wiring writes GeckoSessionManager directly with
    // SOURCE_HOST_NATIVE; writes here are attributed host-js. Both reach
    // the same state and the same transition event.

    @ReactMethod
    fun setPlaybackAllowed(allowed: Boolean) {
        GeckoSessionManager.setPlaybackAllowed(allowed, GeckoSessionManager.SOURCE_HOST_JS)
    }

    @ReactMethod
    fun isPlaybackAllowed(promise: Promise) {
        promise.resolve(GeckoSessionManager.isPlaybackAllowed())
    }

    // NativeEventEmitter (the JS playback-restriction subscription) probes
    // for these on the native module; without them it warns in dev.
    @ReactMethod
    fun addListener(eventName: String) {
        // Global events are emitted regardless of subscription count — the
        // emitter is a broadcast channel, and listener bookkeeping would buy
        // nothing but a divergent teardown race.
    }

    @ReactMethod
    fun removeListeners(count: Int) {
        // See addListener.
    }

    /**
     * GeckoSessionManager transition notification. Emitted as a global
     * (DeviceEventManager) event rather than a view event: the gate is
     * runtime-global and the primary deployment shape is native car wiring
     * writing while host JS reacts — view-scoped props can't represent it.
     */
    internal fun onPlaybackRestrictionChanged(allowed: Boolean, source: String) {
        val params = Arguments.createMap().apply {
            putBoolean("allowed", allowed)
            putString("source", source)
        }
        try {
            sendEvent("onPlaybackRestrictionChanged", params)
        } catch (e: Exception) {
            GeckoLog.w(TAG, "Failed to emit restriction change", e)
        }
    }

    @ReactMethod
    fun stop(sessionKey: String) {
        // GeckoSession.isOpen — read inside getOpenSession — asserts the UI
        // thread, and React calls this on the native-modules thread. The
        // commands themselves are @AnyThread; the gate is not.
        UiThreadUtil.runOnUiThread { openSession(sessionKey)?.stop() }
    }

    @ReactMethod
    fun closeSession(sessionKey: String) {
        // releaseSession reports the close to onSessionClosing, which drops the
        // session's snapshots.
        UiThreadUtil.runOnUiThread { GeckoSessionManager.releaseSession(sessionKey) }
    }

    @ReactMethod
    fun shutdown() {
        // Closing sessions asserts the UI thread; React calls this on the
        // native-modules thread.
        UiThreadUtil.runOnUiThread { GeckoRuntimeManager.shutdown() }
    }

    @ReactMethod
    fun loadUrl(sessionKey: String, url: String) {
        if (!isSafeLoadUrl(url)) {
            GeckoLog.d(TAG, "Rejecting loadUrl with disallowed scheme")
            return
        }
        // Same threading contract as the navigation commands above.
        UiThreadUtil.runOnUiThread { openSession(sessionKey)?.loadUri(url) }
    }

    @ReactMethod
    fun setUserAgent(sessionKey: String, userAgent: String) {
        // Same threading contract as the navigation commands.
        UiThreadUtil.runOnUiThread {
            val session = openSession(sessionKey) ?: return@runOnUiThread
            if (userAgent.isEmpty()) {
                session.settings.userAgentMode = org.mozilla.geckoview.GeckoSessionSettings.USER_AGENT_MODE_MOBILE
                session.settings.userAgentOverride = null
            } else {
                session.settings.userAgentMode = org.mozilla.geckoview.GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                session.settings.userAgentOverride = userAgent
            }
        }
    }

    @ReactMethod
    fun resolvePrompt(promptId: String, confirm: Boolean, text: String?, username: String?, password: String?) {
        // GeckoView 159's prompt answers are @UiThread, and completing one edits
        // the session's prompt storage, which the UI thread also changes.
        if (UiThreadUtil.isOnUiThread()) {
            resolvePromptOnUiThread(promptId, confirm, text, username, password)
        } else {
            UiThreadUtil.runOnUiThread { resolvePromptOnUiThread(promptId, confirm, text, username, password) }
        }
    }

    private fun resolvePromptOnUiThread(promptId: String, confirm: Boolean, text: String?, username: String?, password: String?) {
        // Remove before cancelling: if the id actually belongs to a pending
        // PERMISSION, cancelling first would strip its deny-timeout while the
        // entry stays behind — a permanent engine hang from one misrouted id.
        val pending = pendingPrompts.remove(promptId) ?: return
        cancelTimeout(promptId)
        val response = try {
            promptResponse(pending.prompt, confirm, text, username, password)
        } catch (e: Exception) {
            // The entry and its timeout are already gone, so nothing else will
            // answer this prompt: dismiss it rather than leave the page blocked.
            GeckoLog.e(TAG, "Error resolving prompt; dismissing it", e)
            try {
                dismissResponse(pending.prompt)
            } catch (dismissError: Exception) {
                GeckoLog.e(TAG, "Error dismissing prompt", dismissError)
                null
            }
        }
        if (response == null) {
            GeckoLog.w(TAG, "Unhandled prompt type; cannot resolve")
            return
        }
        try {
            pending.result.complete(response)
        } catch (e: Exception) {
            GeckoLog.e(TAG, "Error completing prompt", e)
        }
    }

    /** The GeckoView 159 response for a JS decision on a pending prompt. */
    private fun promptResponse(
        prompt: Any,
        confirm: Boolean,
        text: String?,
        username: String?,
        password: String?,
    ): GeckoSession.PromptDelegate.PromptResponse? = when (prompt) {
        // AlertPrompt declares no confirm(); an alert is acknowledged by dismissing it.
        is GeckoSession.PromptDelegate.AlertPrompt -> prompt.dismiss()
        is GeckoSession.PromptDelegate.ButtonPrompt -> prompt.confirm(
            if (confirm) GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE
            else GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE
        )
        is GeckoSession.PromptDelegate.TextPrompt ->
            if (confirm && text != null) prompt.confirm(text) else prompt.dismiss()
        is PopupPromptWrapper -> prompt.respond(confirm)
        is BeforeUnloadPromptWrapper -> prompt.confirm(confirm)
        is AuthPromptWrapper -> {
            // `password` is the explicit channel; fall back to `text`
            // for older callers that passed the password positionally.
            val pw = password ?: text
            if (confirm && username != null && pw != null) {
                prompt.confirm(username, pw)
            } else {
                prompt.dismiss()
            }
        }
        else -> null
    }

    /** The "cancel" answer for a pending prompt, used on timeout and when resolving fails. */
    private fun dismissResponse(prompt: Any): GeckoSession.PromptDelegate.PromptResponse? = when (prompt) {
        is PopupPromptWrapper -> prompt.respond(false)
        is BeforeUnloadPromptWrapper -> prompt.confirm(false)
        is AuthPromptWrapper -> prompt.dismiss()
        // Alert/Button/Text prompts are stored unwrapped (see
        // GeckoViewPromptDelegate.handlePrompt); dismiss() lives on BasePrompt.
        is GeckoSession.PromptDelegate.BasePrompt -> prompt.dismiss()
        else -> null
    }

    @ReactMethod
    fun resolvePermission(requestId: String, allow: Boolean) {
        // Same threading contract as resolvePrompt: GeckoView's permission
        // responses are @UiThread session state, and React invokes this on
        // the native-modules thread. UiThreadUtil executes inline when the
        // caller is already on the UI thread, so direct calls stay synchronous.
        UiThreadUtil.runOnUiThread {
            // Same ordering as resolvePrompt: a misrouted prompt id must not
            // strip this permission's deny-timeout.
            pendingPermissions.remove(requestId)?.let { info ->
                cancelTimeout(requestId)
                info.result.complete(if (allow)
                    org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                else
                    org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
                )
            }
        }
    }

    @ReactMethod
    fun installWebExtension(assetPath: String, promise: Promise) {
        // This can run before any GeckoView mounts, and creating the runtime
        // asserts the UI thread.
        UiThreadUtil.runOnUiThread {
            try {
                GeckoRuntimeManager.getRuntime(reactApplicationContext)
                val controller = GeckoRuntimeManager.getWebExtensionController()
                if (controller == null) {
                    promise.reject("GECKO_RUNTIME", "WebExtensionController not available")
                    return@runOnUiThread
                }

                controller.installExtension(assetPath) { success, error ->
                    if (success) {
                        promise.resolve(null)
                    } else if (error is IllegalArgumentException) {
                        promise.reject(
                            "INVALID_ASSET_PATH",
                            error.message ?: "Invalid extension asset path"
                        )
                    } else {
                        promise.reject(
                            "WEB_EXTENSION_INSTALL",
                            error?.message ?: "Failed to install web extension"
                        )
                    }
                }
            } catch (e: Exception) {
                promise.reject("WEB_EXTENSION_INSTALL", e)
            }
        }
    }

    @ReactMethod
    fun sendWebExtensionMessage(
        sessionKey: String,
        extensionId: String,
        message: String,
        promise: Promise
    ) {
        // WebExtension.Port is @UiThread in GeckoView, and React invokes this
        // on the native-modules thread. The promise settles inside the hop.
        UiThreadUtil.runOnUiThread {
            // Payload validation is attributed before the port lookup: a
            // malformed payload is a host bug with its own honest error,
            // not a phantom connectivity problem. The validator is pure and
            // static — one implementation shared by both layers, independent
            // of whether a controller even exists yet.
            when (val parsed = WebExtensionPayloadValidator.parseMessagePayload(message)) {
                is WebExtensionPayloadValidator.PayloadParse.Invalid -> {
                    promise.reject(
                        "INVALID_WEB_EXTENSION_MESSAGE",
                        "WebExtension payload refused: ${parsed.reason}"
                    )
                    return@runOnUiThread
                }
                else -> {}
            }
            val controller = GeckoRuntimeManager.getWebExtensionController()
            val sent = controller?.sendMessage(sessionKey, extensionId, message) ?: false
            if (sent) {
                promise.resolve(null)
            } else {
                promise.reject(
                    "WEB_EXTENSION_PORT_UNAVAILABLE",
                    "No connected WebExtension port for the requested extension and session"
                )
            }
        }
    }

    @ReactMethod
    fun setEnhancedTrackingProtectionLevel(level: Int, promise: Promise) {
        // ContentBlockingController methods are @UiThread/@HandlerThread in
        // GeckoView — some assert the handler thread as their first
        // instruction — and React invokes this on the native-modules thread.
        // Off-thread calls were not crashes only because the catch below
        // swallowed the assertion into a rejection: the setter never ran.
        UiThreadUtil.runOnUiThread {
            try {
                val runtime = GeckoRuntimeManager.getRuntime()
                if (runtime == null) {
                    promise.reject("GECKO_RUNTIME", "GeckoRuntime is not initialized")
                    return@runOnUiThread
                }
                ContentBlockingController(runtime).setEnhancedTrackingProtectionLevel(level)
                promise.resolve(null)
            } catch (e: IllegalArgumentException) {
                promise.reject("INVALID_ETP_LEVEL", e.message ?: "Invalid ETP level")
            } catch (e: Throwable) {
                promise.reject("ETP_SET_FAILED", e.message ?: "Failed to set ETP level")
            }
        }
    }

    @ReactMethod
    fun setCookieBannerMode(mode: Int, promise: Promise) {
        // Same threading contract as setEnhancedTrackingProtectionLevel.
        UiThreadUtil.runOnUiThread {
            try {
                val runtime = GeckoRuntimeManager.getRuntime()
                if (runtime == null) {
                    promise.reject("GECKO_RUNTIME", "GeckoRuntime is not initialized")
                    return@runOnUiThread
                }
                ContentBlockingController(runtime).setCookieBannerMode(mode)
                promise.resolve(null)
            } catch (e: IllegalArgumentException) {
                promise.reject("INVALID_COOKIE_BANNER_MODE", e.message ?: "Invalid cookie banner mode")
            } catch (e: Throwable) {
                promise.reject("COOKIE_BANNER_SET_FAILED", e.message ?: "Failed to set cookie banner mode")
            }
        }
    }

    @ReactMethod
    fun clearCaches(promise: Promise) {
        // Same threading contract as the content-blocking setters. Scoped
        // to ALL_CACHES deliberately: the kiosk/eviction use case is
        // reclaiming network+image cache pressure without destroying
        // cookies, auth sessions, permissions, or site data — the host
        // fleet stays enrolled and logged in while storage pressure is
        // relieved. Finer or broader eviction granularity is a follow-up
        // surface decision, not a missing parameter.
        UiThreadUtil.runOnUiThread {
            try {
                val runtime = GeckoRuntimeManager.getRuntime()
                if (runtime == null) {
                    promise.reject("GECKO_RUNTIME", "GeckoRuntime is not initialized")
                    return@runOnUiThread
                }
                runtime.storageController.clearData(StorageController.ClearFlags.ALL_CACHES)
                    .accept(
                        { promise.resolve(null) },
                        { error -> promise.reject("CACHE_CLEAR_FAILED", error?.message ?: "Failed to clear caches") }
                    )
            } catch (e: Throwable) {
                promise.reject("CACHE_CLEAR_FAILED", e.message ?: "Failed to clear caches")
            }
        }
    }

    @ReactMethod
    fun captureSessionState(sessionKey: String, promise: Promise) {
        // flush + state delivery are UI-thread operations; the waiter
        // correlation and the timeout both live there too, so the whole
        // capture is confined.
        UiThreadUtil.runOnUiThread {
            try {
                captureSessionStateOnUiThread(sessionKey, promise)
            } catch (e: Exception) {
                promise.reject("SESSION_STATE_ERROR", e.message ?: "captureSessionState failed", e)
            }
        }
    }

    private fun captureSessionStateOnUiThread(sessionKey: String, promise: Promise) {
        val session = GeckoSessionManager.getOpenSession(sessionKey)
        if (session == null) {
            // Nothing live to capture. Null rather than a rejection: a host
            // checkpointing on a backgrounding hook cannot know which
            // sessions are currently open, and "no state" is a correct
            // answer there, not an error.
            promise.resolve(null)
            return
        }

        val staleFallback = GeckoSessionStateCache.latest(session)
        var settled = false
        val handler = android.os.Handler(android.os.Looper.getMainLooper())

        val waiter: (org.mozilla.geckoview.GeckoSession.SessionState?) -> Unit = { state ->
            if (!settled) {
                settled = true
                promise.resolve(state?.toString())
            }
        }
        val timeout = Runnable {
            if (!settled) {
                settled = true
                GeckoSessionStateCache.dropWaiter(session, waiter)
                // Flush delivery never arrived — answer with whatever the
                // continuous stream last published. Stale-but-real beats
                // empty: the checkpoint is for process death, where the
                // difference is seconds of user state, not correctness.
                promise.resolve(staleFallback?.toString())
            }
        }

        if (!GeckoSessionStateCache.awaitNext(session, waiter)) {
            promise.reject(
                "SESSION_STATE_BUSY",
                "Too many overlapping captures for session: $sessionKey"
            )
            return
        }
        handler.postDelayed(timeout, 1500)
        try {
            session.flushSessionState()
        } catch (t: Throwable) {
            handler.removeCallbacks(timeout)
            GeckoSessionStateCache.dropWaiter(session, waiter)
            if (!settled) {
                settled = true
                // A closed-mid-capture session still has its last published
                // state — the same answer the timeout path would give.
                promise.resolve(staleFallback?.toString())
            }
        }
    }

    @ReactMethod
    fun restoreSessionState(sessionKey: String, serialized: String, promise: Promise) {
        UiThreadUtil.runOnUiThread {
            try {
                restoreSessionStateOnUiThread(sessionKey, serialized, promise)
            } catch (e: Exception) {
                promise.reject("SESSION_STATE_ERROR", e.message ?: "restoreSessionState failed", e)
            }
        }
    }

    private fun restoreSessionStateOnUiThread(sessionKey: String, serialized: String, promise: Promise) {
        val state = try {
            org.mozilla.geckoview.GeckoSession.SessionState.fromString(serialized)
        } catch (t: Throwable) {
            promise.reject(
                "SESSION_STATE_MALFORMED",
                "Serialized state is not a GeckoView session state: ${t.message}"
            )
            return
        }
        // The empty-state guard is load-bearing upstream behavior, not
        // caution: restoring an empty state destroys the session's existing
        // history under some GeckoView versions (bug 1687523).
        if (state == null || state.isEmpty()) {
            promise.resolve(false)
            return
        }

        val session = GeckoSessionManager.getOpenSession(sessionKey)
        if (session != null) {
            session.restoreState(state)
            promise.resolve(true)
            return
        }
        // Restore-before-mount: the process-death recovery flow restores
        // before any view exists. Stash for the session's next open — the
        // point-in-time checkpoint applies exactly once (see the manager).
        GeckoSessionManager.stashPendingRestore(sessionKey, state)
        promise.resolve(true)
    }

    @ReactMethod
    fun captureSnapshot(sessionKey: String, promise: Promise) {
        // GeckoView's ScreenshotBuilder.capture asserts the UI thread, and React
        // calls this on the native-modules thread. The capture's GeckoResult
        // also settles on the UI thread, so the promise settles from there.
        UiThreadUtil.runOnUiThread {
            try {
                captureSnapshotOnUiThread(sessionKey, promise)
            } catch (e: Exception) {
                promise.reject("SNAPSHOT_ERROR", e.message ?: "capturePixels failed", e)
            }
        }
    }

    private fun captureSnapshotOnUiThread(sessionKey: String, promise: Promise) {
        val view = GeckoSessionManager.getOpenSession(sessionKey)?.let { GeckoSessionManager.getView(it) }

        if (view == null) {
            promise.reject("VIEW_NOT_FOUND", "No GeckoView attached to session: $sessionKey")
            return
        }

        val maxPixels = GeckoSecurityConfig.current().maxSnapshotPixels
        val viewPixels = view.width.toLong() * view.height.toLong()
        if (viewPixels > maxPixels) {
            promise.reject(
                "SNAPSHOT_TOO_LARGE",
                "View exceeds $maxPixels pixels (${view.width}x${view.height})"
            )
            return
        }
        // Take a pending slot before capturing, atomically with the capacity
        // check: session cleanup can then cancel a capture still in flight, and
        // a burst can't start more captures than the save queue holds. Every
        // path that doesn't reach saveSnapshot gives the slot back.
        val pending = PendingSnapshot(sessionKey)
        val admitted = synchronized(snapshotsLock) {
            pendingSnapshots.size < MAX_PENDING_SNAPSHOTS && pendingSnapshots.add(pending)
        }
        if (!admitted) {
            promise.reject(SNAPSHOT_BUSY, SNAPSHOT_BUSY_MESSAGE)
            return
        }
        fun releaseSlot() {
            synchronized(snapshotsLock) { pendingSnapshots.remove(pending) }
        }

        val capture = try {
            view.capturePixels()
        } catch (e: Exception) {
            releaseSlot()
            throw e
        }
        capture.then(
            { bitmap ->
                if (bitmap == null) {
                    releaseSlot()
                    promise.reject("SNAPSHOT_ERROR", "Failed to capture snapshot: Bitmap is null")
                    return@then GeckoResult.fromValue(null)
                }
                if (bitmap.width.toLong() * bitmap.height.toLong() > maxPixels) {
                    releaseSlot()
                    bitmap.recycle()
                    promise.reject(
                        "SNAPSHOT_TOO_LARGE",
                        "Snapshot exceeds $maxPixels pixels (${bitmap.width}x${bitmap.height})"
                    )
                    return@then GeckoResult.fromValue(null)
                }
                // This continuation runs on the UI thread; encoding a full-screen
                // PNG and writing it would block input and rendering there.
                // saveSnapshot gives the slot back, including when the session
                // closed while the pixels were captured.
                try {
                    snapshotExecutor.execute { saveSnapshot(bitmap, pending, promise) }
                } catch (e: Exception) {
                    releaseSlot()
                    bitmap.recycle()
                    if (e is java.util.concurrent.RejectedExecutionException) {
                        promise.reject(SNAPSHOT_BUSY, SNAPSHOT_BUSY_MESSAGE)
                    } else {
                        promise.reject("SNAPSHOT_ERROR", "Error saving snapshot: ${e.message}")
                    }
                }
                GeckoResult.fromValue(null)
            },
            // Without this exception listener the React promise hangs forever
            // when capturePixels() completes with a Throwable.
            GeckoResult.OnExceptionListener<GeckoResult<Void>?> { throwable ->
                releaseSlot()
                promise.reject(
                    "SNAPSHOT_ERROR",
                    throwable.message ?: "capturePixels failed",
                    throwable,
                )
                GeckoResult.fromValue(null)
            },
        )
    }

    /** Encodes and stores a captured bitmap on [snapshotExecutor], then settles the promise. */
    private fun saveSnapshot(bitmap: android.graphics.Bitmap, pending: PendingSnapshot, promise: Promise) {
        // `try { ... } finally { recycle }`: every exit path must release the
        // native bitmap pixels promptly rather than waiting for GC.
        var file: java.io.File? = null
        try {
            synchronized(snapshotsLock) { refusal(pending) }?.let { (code, message) ->
                promise.reject(code, message)
                return
            }
            // `noBackupFilesDir` keeps the PNG out of Android auto-backup,
            // so page screenshots don't sync to cloud even if the host app
            // enables `allowBackup`. `deleteOnExit` + TTL eviction limits
            // disk residency.
            val dir = java.io.File(reactApplicationContext.noBackupFilesDir, "geckoview_snapshots")
            dir.mkdirs()
            evictStaleSnapshots(dir)
            val saved = java.io.File.createTempFile("snapshot", ".png", dir)
            file = saved
            saved.deleteOnExit()
            java.io.FileOutputStream(saved).use { stream ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
            }
            // Registration and session cleanup share the lock, so a file is
            // either registered before cleanup deletes it, or never registered.
            val refused = synchronized(snapshotsLock) {
                refusal(pending).also {
                    if (it == null) snapshotsBySession.getOrPut(pending.sessionKey) { mutableSetOf() }.add(saved)
                }
            }
            if (refused == null) {
                promise.resolve(saved.absolutePath)
            } else {
                saved.delete()
                promise.reject(refused.first, refused.second)
            }
        } catch (e: Exception) {
            file?.delete()
            promise.reject("SNAPSHOT_ERROR", "Error saving snapshot: ${e.message}")
        } finally {
            synchronized(snapshotsLock) { pendingSnapshots.remove(pending) }
            bitmap.recycle()
        }
    }

    /**
     * Why [pending] may no longer be saved, as a rejection code and message,
     * or null. Caller holds [snapshotsLock].
     */
    private fun refusal(pending: PendingSnapshot): Pair<String, String>? = when {
        pending.cancelled -> "VIEW_NOT_FOUND" to SNAPSHOT_SESSION_CLOSED_MESSAGE
        else -> null
    }

    @ReactMethod
    fun evaluateJavaScript(sessionKey: String, code: String, promise: Promise) {
        // The retries already post to the main looper; the initial call is
        // the only one React delivers off it, and the session-openness gate
        // asserts the UI thread.
        UiThreadUtil.runOnUiThread {
            tryEvaluateJavaScript(sessionKey, code, promise, attempt = 0)
        }
    }

    private fun tryEvaluateJavaScript(sessionKey: String, code: String, promise: Promise, attempt: Int) {
        // A closed or never-opened session has no bridge to wait for: reject
        // now instead of polling, and never rebuild the session from here.
        if (GeckoSessionManager.getOpenSession(sessionKey) == null) {
            promise.reject(
                "EVAL_BRIDGE_UNAVAILABLE",
                "GeckoView session is closed or has not been opened by a mounted view"
            )
            return
        }
        val controller = GeckoRuntimeManager.getWebExtensionController()
        // Returns true once the bridge owns `promise`: the request is queued on
        // the port and its pendingEval settles it. A false return means no
        // port yet for this session.
        if (controller != null && controller.evaluateJavaScript(sessionKey, code, promise)) {
            return
        }
        if (attempt >= EVAL_BRIDGE_MAX_RETRIES) {
            promise.reject(
                "EVAL_BRIDGE_UNAVAILABLE",
                "Trusted GeckoView eval bridge is not connected for this session"
            )
            return
        }
        // The bridge content script connects at document_idle; on a fresh
        // navigation there's a brief window with no port. Retry briefly before
        // giving up rather than failing the call on a benign timing race.
        timeoutHandler.postDelayed(
            { tryEvaluateJavaScript(sessionKey, code, promise, attempt + 1) },
            EVAL_BRIDGE_RETRY_DELAY_MS
        )
    }

    /**
     * The session a mounted view opened for [sessionKey], or null once it is
     * closed. Ref methods run on the native-modules thread, where opening a
     * GeckoSession throws, so they never create one: void methods no-op and
     * promise methods reject.
     */
    private fun openSession(sessionKey: String): GeckoSession? =
        GeckoSessionManager.getOpenSession(sessionKey).also {
            if (it == null) GeckoLog.d(TAG, "No open session for ref method; ignoring")
        }

    /**
     * Store a prompt awaiting the host's answer. Returns false when the prompt
     * could not be attributed to a pooled session — it was already settled
     * fail-closed, so the caller must not emit a host event for it.
     */
    fun storePendingPrompt(promptId: String, prompt: Any, result: GeckoResult<Any>, session: GeckoSession? = null): Boolean {
        val sessionKey = session?.let { GeckoSessionManager.getSessionKey(it) }
        if (sessionKey == null) {
            // A prompt whose session is not in the pool is either closing
            // (the close notification has already fired, so nothing would
            // ever settle it early) or foreign to this library. Storing it
            // under a null key leaves it for the full timeout, during which a
            // host answer completes a prompt whose page is gone. Settle it
            // fail-closed right now instead.
            GeckoLog.d(TAG, "Prompt from an unattributable session; dismissing immediately")
            try {
                dismissResponse(prompt)?.let { result.complete(it) }
            } catch (e: Throwable) {
                GeckoLog.w(TAG, "Error dismissing unattributable prompt", e)
            }
            return false
        }
        // Cap per session: most prompt types are serial per page, but popup
        // prompts are not — window.open never blocks the caller — so a page
        // can mint parallel entries that each sit for the full timeout, an
        // unbounded event stream to the host UI besides. Beyond the cap the
        // prompt is denied fail-closed, exactly like the unattributable case.
        //
        // Attribution is rechecked inside the insert critical section: the
        // key was resolved before the lock, and releaseSession now unindexes
        // before it settles — without the recheck an insert racing that
        // window would sit answerable for the full timeout on a dead page.
        val rejectReason = synchronized(pendingPrompts) {
            when {
                session == null || GeckoSessionManager.getSessionKey(session) != sessionKey ->
                    "unattributable at insert"
                pendingPrompts.values.count { it.sessionKey == sessionKey } >= MAX_PENDING_PROMPTS_PER_SESSION ->
                    "over the per-session cap"
                else -> {
                    pendingPrompts[promptId] = PromptInfo(prompt, result, sessionKey)
                    null
                }
            }
        }
        if (rejectReason != null) {
            GeckoLog.d(TAG, "Prompt rejected at store ($rejectReason); dismissing immediately")
            try {
                dismissResponse(prompt)?.let { result.complete(it) }
            } catch (e: Throwable) {
                GeckoLog.w(TAG, "Error dismissing rejected prompt", e)
            }
            return false
        }
        schedulePromptTimeout(promptId)
        return true
    }

    /**
     * Store a permission request awaiting the host's answer. Same contract as
     * [storePendingPrompt]: false means already-denied, emit no event.
     */
    fun storePendingPermission(requestId: String, result: GeckoResult<Int>, session: GeckoSession? = null): Boolean {
        val sessionKey = session?.let { GeckoSessionManager.getSessionKey(it) }
        if (sessionKey == null) {
            // Same reasoning as storePendingPrompt: no close notification can
            // match a null-keyed entry, so deny immediately, fail-closed.
            GeckoLog.d(TAG, "Permission request from an unattributable session; denying immediately")
            try {
                result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
            } catch (e: Throwable) {
                GeckoLog.w(TAG, "Error denying unattributable permission", e)
            }
            return false
        }
        // Same cap as prompts: a page looping permission requests (they do
        // not block the caller either) must not mint unbounded entries. Same
        // insert-time attribution recheck as storePendingPrompt, same reason.
        val rejectReason = synchronized(pendingPermissions) {
            when {
                session == null || GeckoSessionManager.getSessionKey(session) != sessionKey ->
                    "unattributable at insert"
                pendingPermissions.values.count { it.sessionKey == sessionKey } >= MAX_PENDING_PROMPTS_PER_SESSION ->
                    "over the per-session cap"
                else -> {
                    pendingPermissions[requestId] = PermissionInfo(result, sessionKey)
                    null
                }
            }
        }
        if (rejectReason != null) {
            GeckoLog.d(TAG, "Permission request rejected at store ($rejectReason); denying immediately")
            try {
                result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
            } catch (e: Throwable) {
                GeckoLog.w(TAG, "Error denying rejected permission", e)
            }
            return false
        }
        schedulePermissionTimeout(requestId)
        return true
    }

    private fun schedulePromptTimeout(promptId: String) {
        val runnable = Runnable {
            pendingPrompts.remove(promptId)?.let {
                GeckoLog.d(TAG, "Prompt timed out; dropping")
                try {
                    val response = dismissResponse(it.prompt)
                    if (response == null) GeckoLog.w(TAG, "Unhandled prompt type on timeout")
                    response?.let { r -> it.result.complete(r) }
                } catch (e: Throwable) {
                    GeckoLog.w(TAG, "Error dismissing timed-out prompt", e)
                }
            }
            timeoutRunnables.remove(promptId)
        }
        timeoutRunnables[promptId] = runnable
        timeoutHandler.postDelayed(runnable, PROMPT_TIMEOUT_MS)
    }

    private fun schedulePermissionTimeout(requestId: String) {
        val runnable = Runnable {
            pendingPermissions.remove(requestId)?.let {
                GeckoLog.d(TAG, "Permission timed out; denying")
                it.result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
            }
            timeoutRunnables.remove(requestId)
        }
        timeoutRunnables[requestId] = runnable
        timeoutHandler.postDelayed(runnable, PROMPT_TIMEOUT_MS)
    }

    private fun cancelTimeout(id: String) {
        timeoutRunnables.remove(id)?.let { timeoutHandler.removeCallbacks(it) }
    }

    private fun evictStaleSnapshots(dir: java.io.File) {
        val cutoff = System.currentTimeMillis() - SNAPSHOT_TTL_MS
        val toRemove = mutableListOf<java.io.File>()
        dir.listFiles()?.forEach { f ->
            if (f.lastModified() < cutoff) {
                try { f.delete() } catch (_: Throwable) {}
                toRemove.add(f)
            }
        }
        if (toRemove.isEmpty()) return
        synchronized(snapshotsLock) {
            for (set in snapshotsBySession.values) {
                set.removeAll(toRemove.toSet())
            }
        }
    }

    /**
     * [GeckoSessionManager] calls this on the UI thread just before it closes
     * the session for [sessionKey], through closeSession or shutdown.
     * GeckoView closing a session itself,
     * when its content process dies, isn't reported: that session's snapshots
     * go when the pool closes it or when they pass the TTL.
     */
    internal fun onSessionClosing(sessionKey: String) {
        cleanupSnapshotsForSession(sessionKey)
        settlePendingForClosingSession(sessionKey)
    }

    /**
     * A prompt or permission request belongs to the page that raised it; once
     * that session closes the decision is meaningless, but the entry used to
     * sit in the map until its 60s timeout — and a host answer in between
     * completed a dead GeckoResult. Settle immediately instead: prompts are
     * dismissed, permissions denied, both fail-closed. Entries without a
     * resolved session key are left to their timeouts.
     */
    private fun settlePendingForClosingSession(sessionKey: String) {
        val promptEntries = synchronized(pendingPrompts) {
            pendingPrompts.entries.filter { it.value.sessionKey == sessionKey }
        }
        for ((promptId, info) in promptEntries) {
            cancelTimeout(promptId)
            if (pendingPrompts.remove(promptId) == null) continue
            try {
                dismissResponse(info.prompt)?.let { info.result.complete(it) }
            } catch (e: Throwable) {
                GeckoLog.w(TAG, "Error dismissing prompt for closing session", e)
            }
        }

        val permissionEntries = synchronized(pendingPermissions) {
            pendingPermissions.entries.filter { it.value.sessionKey == sessionKey }
        }
        for ((requestId, info) in permissionEntries) {
            cancelTimeout(requestId)
            if (pendingPermissions.remove(requestId) == null) continue
            try {
                info.result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
            } catch (e: Throwable) {
                GeckoLog.w(TAG, "Error denying permission for closing session", e)
            }
        }
    }

    private fun cleanupSnapshotsForSession(sessionKey: String) {
        synchronized(snapshotsLock) {
            // A save still in flight for this session must not register its file afterwards.
            pendingSnapshots.forEach { if (it.sessionKey == sessionKey) it.cancelled = true }
            val set = snapshotsBySession.remove(sessionKey) ?: return
            for (f in set) {
                try { f.delete() } catch (_: Throwable) {}
            }
        }
    }

    // Test-only hooks (internal scope = library module only).
    internal fun seedSnapshotForTest(sessionKey: String, file: java.io.File) {
        synchronized(snapshotsLock) {
            snapshotsBySession.getOrPut(sessionKey) { mutableSetOf() }.add(file)
        }
    }

    internal fun snapshotsForSessionForTest(sessionKey: String): Set<java.io.File> =
        synchronized(snapshotsLock) {
            snapshotsBySession[sessionKey]?.toSet() ?: emptySet()
        }

    internal fun cleanupSnapshotsForSessionForTest(sessionKey: String) {
        cleanupSnapshotsForSession(sessionKey)
    }

    @ReactMethod
    fun mediaLibraryDeepLinkListenerAttached() {
        GeckoMediaLibraryEvents.onJsListenerAttached()
    }

    override fun initialize() {
        super.initialize()
        // Media-library deep-link routing: services fire on the native side,
        // host JS receives DeviceEventEmitter 'onGeckoMediaLibraryDeepLink'
        // with {mediaId}. Registered once per module instance — the single
        // slot is correct for the one-RN-instance-per-process embedding
        // shape every supported host uses.
        GeckoMediaLibraryEvents.registerEmitter { mediaId ->
            val params = Arguments.createMap().apply { putString("mediaId", mediaId) }
            sendEvent(GeckoMediaLibraryEvents.DEEP_LINK_EVENT, params)
        }
    }

    fun sendEvent(eventName: String, params: WritableMap?) {
        GeckoLog.d(TAG, "Sending global event")
        reactApplicationContext.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
            .emit(eventName, params)
    }

    fun sendViewEvent(viewId: Int, eventName: String, params: WritableMap?) {
        val nativeEventName = if (eventName.startsWith("on")) {
            "top" + eventName.substring(2)
        } else {
            eventName
        }
        GeckoLog.d(TAG, "Sending view event")
        try {
            val dispatcher = UIManagerHelper.getEventDispatcher(reactApplicationContext)
            if (dispatcher == null) {
                GeckoLog.d(TAG, "No EventDispatcher for view; dropping event")
                return
            }
            dispatcher.dispatchEvent(GeckoGenericEvent(-1, viewId, nativeEventName, params))
        } catch (e: Exception) {
            // Event emission is best-effort signaling: a failure — such as
            // dispatching through a React instance mid-teardown — must never
            // propagate back into the GeckoView delegate callback that
            // produced the event.
            GeckoLog.w(TAG, "Failed to dispatch view event", e)
        }
    }

    companion object {
        /**
         * Cap on unanswered prompts/permissions per session. Legitimate pages
         * never have more than one or two outstanding; the cap bounds what a
         * hostile page can mint in parallel (popup prompts and permission
         * requests do not block the caller, unlike alert/confirm).
         */
        internal const val MAX_PENDING_PROMPTS_PER_SESSION = 32

        private const val TAG = "GeckoViewModule"
        private const val PROMPT_TIMEOUT_MS = 60_000L

        /** Eval connect-race retry budget: up to ~2s (20 × 100ms) for the bridge port to appear. */
        private const val EVAL_BRIDGE_MAX_RETRIES = 20
        private const val EVAL_BRIDGE_RETRY_DELAY_MS = 100L

        /** Snapshots older than this are deleted on the next capture. */
        private const val SNAPSHOT_TTL_MS: Long = 5L * 60L * 1000L

        /** Captured bitmaps held at once: one being saved and one waiting. */
        internal const val MAX_PENDING_SNAPSHOTS = 2
        internal const val SNAPSHOT_BUSY = "SNAPSHOT_BUSY"
        private const val SNAPSHOT_BUSY_MESSAGE = "A previous snapshot is still being saved"
        private const val SNAPSHOT_SESSION_CLOSED_MESSAGE = "Session closed before the snapshot was saved"

        /**
         * Schemes permitted via the public `loadUrl` API.
         *
         * `javascript:` is excluded — host apps that forward user input (deep
         * link, QR code, pasted URL) would otherwise expose an XSS primitive
         * against the currently loaded origin. [evaluateJavaScript] uses the
         * trusted internal WebExtension bridge instead of public URL loading.
         */
        val ALLOWED_LOAD_SCHEMES = setOf("http", "https", "about")

        fun isSafeLoadUrl(url: String): Boolean {
            if (url.isEmpty()) return false
            val parsed = try { Uri.parse(url) } catch (_: Throwable) { return false }
            val scheme = parsed.scheme?.lowercase() ?: return false
            return scheme in ALLOWED_LOAD_SCHEMES
        }
    }
}

private fun ReadableMap.getBooleanOrDefault(name: String, defaultValue: Boolean): Boolean {
    return if (hasKey(name) && !isNull(name)) getBoolean(name) else defaultValue
}

private fun ReadableMap.getIntOrDefault(name: String, defaultValue: Int): Int {
    return if (hasKey(name) && !isNull(name)) getInt(name) else defaultValue
}

private fun ReadableMap.getLongOrDefault(name: String, defaultValue: Long): Long {
    // ReadableMap has no getLong; doubles round-trip integer pixel counts safely.
    return if (hasKey(name) && !isNull(name)) getDouble(name).toLong() else defaultValue
}
