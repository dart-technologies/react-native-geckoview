package com.reactnative.geckoview

import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import com.facebook.react.bridge.ReactContext
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.uimanager.ThemedReactContext
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import java.util.WeakHashMap

class GeckoViewManagerImpl {
    private val audioFocusMap = WeakHashMap<GeckoView, Boolean>()
    private val interceptedCommandsMap = WeakHashMap<GeckoView, Set<String>>()
    private val pendingUris = WeakHashMap<GeckoView, String>()
    // Default true preserves the prior hardcoded desktop UA/viewport behavior.
    private val desktopModeMap = WeakHashMap<GeckoView, Boolean>()
    private val closeSessionOnDropMap = WeakHashMap<GeckoView, Boolean>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun getName() = NAME

    fun createViewInstance(context: ThemedReactContext): GeckoView {
        GeckoSessionManager.init(context.applicationContext)
        return GeckoTransportView(context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS

            // Ensure the view receives D-pad key events on TV.
            post { requestFocus() }
        }
    }

    fun setSessionKey(view: GeckoView, sessionKey: String?) {
        if (sessionKey == null) return
        try {
            val session = GeckoSessionManager.getOrCreateSession(sessionKey)
            if (view.session != session) {
                val displaced = view.session
                view.setSession(session)
                view.post { view.requestFocus() }
                // A rebind leaves the displaced session viewless exactly like
                // a drop does: pooled, open, and — without this — still armed
                // with the full interactive delegate set attributed to a view
                // that no longer displays it. Only strip when this view was
                // its registered owner: in multi-view sharing the surviving
                // owner keeps its own delegates untouched.
                if (displaced != null && displaced != session &&
                    GeckoSessionManager.getView(displaced) === view) {
                    GeckoSessionManager.unregisterViewIfOwner(displaced, view)
                    stripInteractiveDelegates(displaced, displaced.isOpen)
                }
                GeckoSessionManager.registerView(session, view)
                applyDesktopMode(session, desktopModeMap[view] ?: true)
                val themedContext = view.context as? ThemedReactContext
                if (themedContext != null) {
                    attachDelegates(themedContext, view, session)
                }

                // Check for pending URI
                val pendingUri = pendingUris.remove(view)
                if (pendingUri != null) {
                    GeckoLog.d(TAG, "Loading pending URI")
                    loadUriWithRetry(view, pendingUri)
                }
            } else if (session.navigationDelegate !is GeckoViewNavigationDelegate &&
                session.isOpen && GeckoSessionManager.getView(session) === view) {
                // The session is already bound, yet its navigation gate is
                // missing: attachDelegates gave up after its retries (module
                // absent through ~300 ms of binding) or a detached gate from
                // a previous drop survived the rebind. A null delegate is the
                // engine-default load-everything posture, and without this
                // branch it was permanent — every later setSessionKey returns
                // early here. registerView/applyDesktopMode already ran in the
                // original bind, so only the delegates need re-arming.
                //
                // The ownership guard matches the attach-retry guard: a view
                // that still holds the session reference but is NOT the
                // registered owner must not re-arm — its delegates would be
                // attributed to the wrong viewId, and it would strip the
                // detached gate the owner's drop intentionally installed on a
                // pooled viewless session. The liveness check skips closed
                // pooled sessions, which need nothing re-attached.
                GeckoLog.w(TAG, "Session bound without delegates, re-attaching")
                val themedContext = view.context as? ThemedReactContext
                if (themedContext != null) {
                    attachDelegates(themedContext, view, session)
                }
            }
        } catch (e: Exception) {
            GeckoLog.e(TAG, "Error setting session key", e)
        }
    }

    /**
     * Set by the JS wrapper when it generated the view's `sessionKey` because
     * the host passed none. No other view can bind that key, so
     * [onDropViewInstance] closes the session rather than leave it pooled, and
     * open, for the life of the process. A host's key keeps pooling.
     */
    fun setCloseSessionOnDrop(view: GeckoView, value: Boolean) {
        closeSessionOnDropMap[view] = value
    }

    fun setSource(view: GeckoView, source: ReadableMap?) {
        val uri = source?.getString("uri") ?: return
        if (!GeckoViewModule.isSafeLoadUrl(uri)) {
            GeckoLog.d(TAG, "Rejecting source URI with disallowed scheme")
            return
        }
        loadUriWithRetry(view, uri)
    }

    fun setHandleAudioFocus(view: GeckoView, handleAudioFocus: Boolean) {
        audioFocusMap[view] = handleAudioFocus
    }

    fun setInterceptedMediaCommands(view: GeckoView, commands: com.facebook.react.bridge.ReadableArray?) {
        val wireNames = mutableSetOf<String>()
        commands?.let {
            for (i in 0 until it.size()) {
                it.getString(i)?.let { name -> wireNames.add(name) }
            }
        }
        interceptedCommandsMap[view] = wireNames
    }

    /**
     * Apply the `transportKeyMap` prop (B1): semantic key name → transport
     * verb. Unknown names and verbs are dropped with a warning rather than
     * failing — a typo'd host config degrades to fewer intercepted keys,
     * never to a crash or a silent total failure of the feature.
     */
    fun setTransportKeyMap(view: GeckoView, map: ReadableMap?) {
        val transportView = view as? GeckoTransportView ?: return
        if (map == null) {
            transportView.transportKeyCodes = null
            return
        }
        val resolved = mutableMapOf<Int, String>()
        try {
            val iter = map.keySetIterator()
            while (iter.hasNextKey()) {
                val semanticKey = iter.nextKey()
                val keyCode = GeckoTransportView.SEMANTIC_KEYCODES[semanticKey]
                if (keyCode == null) {
                    GeckoLog.w(TAG, "transportKeyMap: unknown semantic key '$semanticKey' — dropped")
                    continue
                }
                // ReadableMap.getString throws on type mismatch — a malformed
                // host config must degrade to fewer keys, never crash prop
                // application.
                val verb = try {
                    map.getString(semanticKey)
                } catch (e: Exception) {
                    null
                }
                if (verb == null || verb !in GeckoTransportView.VALID_VERBS) {
                    GeckoLog.w(TAG, "transportKeyMap: unknown verb '$verb' for '$semanticKey' — dropped")
                    continue
                }
                resolved[keyCode] = verb
            }
        } catch (e: Exception) {
            GeckoLog.w(TAG, "transportKeyMap: malformed prop — no keys intercepted", e)
            transportView.transportKeyCodes = emptyMap()
            return
        }
        transportView.transportKeyCodes = resolved
    }

    /**
     * After React Native applies a batch of the view's props. It doesn't order
     * the setters, so `handleAudioFocus` can arrive after `sessionKey` bound
     * the session: apply it to the session's MediaDelegate here. This also
     * covers the prop changing on a mounted view.
     */
    fun onAfterUpdateTransaction(view: GeckoView) {
        try {
            (view.session?.mediaSessionDelegate as? MediaDelegate)?.let { delegate ->
                delegate.setHandleAudioFocus(audioFocusMap[view] ?: false)
                interceptedCommandsMap[view]?.let { delegate.interceptedCommands = it }
            }
        } catch (e: Exception) {
            GeckoLog.w(TAG, "Failed to apply handleAudioFocus", e)
        }
        // Recovery for the attach give-up: React Native never re-invokes
        // setSessionKey for an unchanged prop, but every prop batch passes
        // through here. If the bound session's navigation gate is missing —
        // or still the detached floor — re-attach. A foreign view's real
        // delegate satisfies the instanceof check, so this cannot steal
        // ownership in multi-view sharing.
        try {
            val session = view.session
            if (session != null && session.navigationDelegate !is GeckoViewNavigationDelegate &&
                session.isOpen && GeckoSessionManager.getView(session) === view) {
                // Same ownership discipline as the attach-retry guard: only the
                // registered owner may re-arm. Without it a stale-bound view —
                // one whose session was stolen by a second binding that has
                // since dropped — would strip the detached gate intentionally
                // installed on the pooled, viewless session and restore every
                // interactive funnel attributed to the wrong viewId.
                val themedContext = view.context as? ThemedReactContext
                if (themedContext != null) {
                    GeckoLog.w(TAG, "Bound session missing delegates, re-attaching after update")
                    attachDelegates(themedContext, view, session)
                }
            }
        } catch (e: Exception) {
            GeckoLog.w(TAG, "Failed to re-attach delegates after update", e)
        }
    }

    fun setContentBlockingEnabled(view: GeckoView, value: Boolean) {
        try {
            val runtime = GeckoRuntimeManager.getRuntime(view.context.applicationContext)
            val level = if (value) 2 else 0
            ContentBlockingController(runtime).setEnhancedTrackingProtectionLevel(level)
        } catch (e: Exception) {
            GeckoLog.w(TAG, "Failed to toggle content blocking", e)
        }
    }

    fun setCookieBannerMode(view: GeckoView, value: String?) {
        val mode = when (value?.trim()?.lowercase()) {
            "reject" -> 1
            "accept" -> 2
            else -> 0
        }

        try {
            val runtime = GeckoRuntimeManager.getRuntime(view.context.applicationContext)
            ContentBlockingController(runtime).setCookieBannerMode(mode)
        } catch (e: Exception) {
            GeckoLog.w(TAG, "Failed to set cookie banner mode", e)
        }
    }

    fun setDesktopMode(view: GeckoView, value: Boolean) {
        desktopModeMap[view] = value
        // Prop order isn't guaranteed; if the session already exists, apply
        // immediately, otherwise setSessionKey applies the stored value.
        view.session?.let { applyDesktopMode(it, value) }
    }

    private fun applyDesktopMode(session: GeckoSession, desktop: Boolean) {
        try {
            session.settings.userAgentMode = if (desktop)
                GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
            else
                GeckoSessionSettings.USER_AGENT_MODE_MOBILE
            session.settings.viewportMode = if (desktop)
                GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
            else
                GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        } catch (e: Throwable) {
            GeckoLog.w(TAG, "Failed to apply desktopMode", e)
        }
    }

    private fun getModule(context: ThemedReactContext): GeckoViewModule? {
        return try {
            context.getNativeModule(GeckoViewModule::class.java)
                ?: context.reactApplicationContext.getNativeModule(GeckoViewModule::class.java)
                ?: GeckoViewPackage.getModuleInstance()
        } catch (e: Exception) {
            GeckoLog.w(TAG, "Error getting GeckoViewModule", e)
            GeckoViewPackage.getModuleInstance()
        }
    }

    private fun attachDelegates(context: ThemedReactContext, view: GeckoView, session: GeckoSession, retryCount: Int = 0) {
        try {
            val module = getModule(context)
            if (module != null) {
                val viewId = view.id
                GeckoLog.d(TAG, "Attaching delegates to session")
                // Construct everything before assigning anything: a constructor
                // that throws — the media path's audio-service lookup is the
                // realistic one — must not strand the session half-armed. The
                // re-arm recovery reads only the navigation delegate, so a
                // partially attached session would read as healthy forever.
                val navigation = GeckoViewNavigationDelegate(context, module, viewId)
                val prompt = GeckoViewPromptDelegate(module, viewId)
                val permission = GeckoViewPermissionDelegate(module, viewId)
                val progress = GeckoViewProgressDelegate(module, viewId)
                val content = GeckoViewContentDelegate(module, viewId)
                // A dropped view leaves its MediaDelegate handling the pooled
                // session's audio focus (see onDropViewInstance). Point it at
                // this view rather than replace it: a fresh delegate would have
                // to request focus again, interrupting other audio. This view's
                // handleAudioFocus reaches it in onAfterUpdateTransaction.
                val media = session.mediaSessionDelegate as? MediaDelegate
                val reuseMedia = media != null && session.isOpen
                val constructedMedia = if (reuseMedia) null else
                    MediaDelegate(context, module, audioFocusMap[view] ?: false, viewId)
                session.navigationDelegate = navigation
                session.promptDelegate = prompt
                session.permissionDelegate = permission
                session.progressDelegate = progress
                session.contentDelegate = content
                if (reuseMedia) {
                    media!!.attachToView(module, viewId)
                } else {
                    // A session that isn't open plays nothing: GeckoView closed it
                    // after its content process died and the pool couldn't reopen
                    // it, or a restriction closed it since.
                    media?.release()
                    session.mediaSessionDelegate = constructedMedia
                }
                GeckoLog.d(TAG, "Delegates attached successfully")
            } else if (retryCount < 3) {
                // Retry after a short delay - module might not be initialized yet
                GeckoLog.d(TAG, "GeckoViewModule not available, retrying")
                mainHandler.postDelayed({
                    // The bind may have lost the session meanwhile: a second
                    // view bound to the same key steals it, and this retry must
                    // not overwrite the new owner's delegates with this view's
                    // id — the mirror image of the teardown ownership guard in
                    // onDropViewInstance. Window attachment is deliberately NOT
                    // a condition: delegates are session-level, not window-level,
                    // and aborting a not-yet-attached owner's chain here stranded
                    // the session gateless without even reaching the give-up
                    // floor — only genuine ownership loss should abandon.
                    if (view.session === session &&
                        GeckoSessionManager.getView(session) === view) {
                        attachDelegates(context, view, session, retryCount + 1)
                    }
                }, 100)
            } else {
                // Never leave null as the terminal state: a bound session with
                // no navigation delegate is the engine-default load-everything
                // posture, permanently — React Native does not re-invoke
                // setSessionKey for an unchanged prop. The full detached floor
                // is the fail-closed posture (host-driven loads still work;
                // the gesture funnels are denied) until a later prop batch
                // re-arms the real delegates through onAfterUpdateTransaction
                // or a rebind through setSessionKey. The SHARED strip matters
                // here beyond the navigation slice: when this give-up follows
                // a steal, the session still carries the previous owner's
                // armed prompt/permission/content delegates attributed to
                // that view's id — leaving them in place would keep funneling
                // the stolen session's interactive surface to the wrong view.
                GeckoLog.w(TAG, "GeckoViewModule not available after retries, installing detached floor")
                stripInteractiveDelegates(session, session.isOpen)
            }
        } catch (e: Exception) {
            GeckoLog.e(TAG, "Error attaching delegates", e)
        }
    }

    /**
     * Strip a session that is becoming viewless down to the detached floor:
     * the scheme gate stays up with everything interactive removed. Shared by
     * the drop path and the sessionKey-rebind path — a session left behind by
     * a rebind is viewless exactly like a dropped one and must not keep armed
     * delegates attributed to a view that no longer displays it. When
     * [pooledAlive] is false the session is closing or closed and needs no
     * gate at all. The media handling mirrors the drop rationale: a live
     * pooled session keeps its MediaDelegate (without events) so audio focus
     * still pauses playback; anything else is released.
     */
    private fun stripInteractiveDelegates(session: GeckoSession, pooledAlive: Boolean) {
        session.navigationDelegate =
            if (pooledAlive) DetachedNavigationDelegate else null
        session.promptDelegate = null
        session.permissionDelegate = null
        session.progressDelegate = null
        val media = session.mediaSessionDelegate
        if (media is MediaDelegate && pooledAlive) {
            media.detachFromView()
            session.contentDelegate = DetachedContentDelegate
        } else {
            (media as? MediaDelegate)?.release()
            session.mediaSessionDelegate = null
            session.contentDelegate = null
        }
    }

    /**
     * React Native drops a view when it deletes it, which with its default
     * Android flags happens only when the component unmounts or its surface
     * stops: never for StrictMode's double invocation or a Fast Refresh that
     * keeps state. A session keyed by the JS wrapper ([setCloseSessionOnDrop])
     * closes here, on the UI thread GeckoSession.close needs; any other stays
     * pooled.
     */
    fun onDropViewInstance(view: GeckoView) {
        // Ownership must be captured before unregistering. A second view bound
        // to the same sessionKey steals the session — and stripping delegates
        // here anyway would silently disable the navigation scheme gate, the
        // prompt funnel, and permission mediation on the SURVIVING view. Only
        // the session's registered owner performs teardown; a session with no
        // registered owner has no surviving view to protect.
        val sessionAtDrop = view.session
        val ownsSession = sessionAtDrop != null &&
            GeckoSessionManager.getView(sessionAtDrop).let { it == null || it === view }
        GeckoSessionManager.unregisterView(view)
        val closeOnDrop = closeSessionOnDropMap.remove(view) == true
        // The key of the session to close with this view, if it's still pooled:
        // the host's closeSession, shutdown or the playback gate may have closed
        // it already, and closing it again would report that twice.
        var closingKey: String? = null
        try {
            audioFocusMap.remove(view)
            pendingUris.remove(view)
            desktopModeMap.remove(view)
            val session = sessionAtDrop
            if (session != null && ownsSession) {
                if (closeOnDrop) closingKey = GeckoSessionManager.getSessionKey(session)
                // A pooled session that outlives its view keeps RUNNING while
                // invisible, and a null navigation delegate hands every scheme
                // to the engine default — which loads. The detached gate keeps
                // the scheme boundary up with everything interactive stripped.
                // A session closing with this view needs no gate at all.
                stripInteractiveDelegates(session, session.isOpen && closingKey == null)
            }
            view.releaseSession()
        } catch (e: Throwable) {
            GeckoLog.w(TAG, "Error dropping view instance", e)
        }
        // After the view lets go of the session, and even if that failed: no
        // view can bind a generated key again, so it would stay open until
        // shutdown.
        closingKey?.let { key ->
            try {
                GeckoSessionManager.releaseSession(key)
            } catch (e: Throwable) {
                GeckoLog.w(TAG, "Failed to close a dropped view's session", e)
            }
        }
    }

    private fun loadUriWithRetry(view: GeckoView, uri: String, retryCount: Int = 0) {
        // Pause-preserve: pages load while restricted — enforcement reaches
        // playback only, never navigation (design doc D-a).
        val session = view.session

        if (session == null) {
            GeckoLog.d(TAG, "Session not ready, queuing URI")
            pendingUris[view] = uri
            return
        }

        try {
            session.loadUri(uri)
            pendingUris.remove(view)
        } catch (e: Exception) {
            pendingUris[view] = uri

            if (retryCount < 3) {
                GeckoLog.d(TAG, "Failed to load URI; retrying")
                mainHandler.postDelayed(
                    {
                        if (view.isAttachedToWindow) {
                            loadUriWithRetry(view, uri, retryCount + 1)
                        }
                    },
                    150
                )
            } else {
                GeckoLog.e(TAG, "Failed to load URI after retries", e)
            }
        }
    }

    /**
     * Left on a pooled session no view shows. GeckoView reports a dead content
     * process, and closes the session, only through its content delegate; the
     * MediaDelegate then gives up the focus it holds for media that is gone.
     */
    private object DetachedContentDelegate : GeckoSession.ContentDelegate {
        override fun onCrash(session: GeckoSession) = MediaDelegate.releaseFor(session)

        override fun onKill(session: GeckoSession) = MediaDelegate.releaseFor(session)
    }

    companion object {
        const val NAME = "GeckoView"
        private const val TAG = "GeckoViewManager"
    }
}
