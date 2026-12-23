package com.reactnative.geckoview

import android.content.Context
import android.content.pm.PackageManager
import com.facebook.react.bridge.UiThreadUtil
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings

/**
 * Pool of GeckoSessions keyed by the JS `sessionKey`.
 *
 * Threading: sessions are created, opened and closed on the UI thread only,
 * because GeckoRuntime.create, GeckoSession.open and GeckoSession.close assert
 * it. Ref methods arrive on the native-modules thread and only look up a
 * session a view already opened ([getOpenSession]); they never build one.
 *
 * Lock order: this object's monitor may be held while taking
 * [GeckoRuntimeManager]'s (opening a session needs the runtime), never the
 * reverse. [GeckoRuntimeManager.shutdown] relies on that.
 */
object GeckoSessionManager {
    //
    // Lock order, wherever these meet module prompt state: pendingPrompts /
    // pendingPermissions monitor FIRST, then this object's monitor (the
    // store paths recheck attribution inside their insert critical section).
    // Nothing holding this monitor may acquire a prompt-map monitor — the
    // closing settlement is notified strictly outside synchronized(this) —
    // and session.close() must never move inside it: a close-time callback
    // reaching a prompt map under that ordering deadlocks.

    private val sessions = java.util.concurrent.ConcurrentHashMap<String, GeckoSession>()
    private val openedSessionKeys = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    )
    @Volatile private var context: Context? = null
    @Volatile private var playbackAllowed: Boolean? = null

    fun isPlaybackAllowed(): Boolean = playbackAllowed == true

    /**
     * Called by the host's UX-restriction wiring — natively (the car-service
     * listener path, source `host-native`) or through the JS module method
     * (source `host-js`). See docs/DESIGN-playback-restriction-contract.md.
     *
     * Pause-preserve semantics: restriction never closes sessions or drops
     * props. Activation pauses every active media session (position is
     * preserved — pause does not lose currentTime) and arms enforcement in
     * each MediaDelegate, which pauses back any media that starts or resumes
     * while restricted. Lifting disarms enforcement only: nothing auto-resumes,
     * because audio restarting unprompted in a changed context is worse than
     * a press. Hosts wanting auto-resume compose the change event with the
     * transport commands.
     *
     * Transitions notify registered modules (the JS event) strictly outside
     * this object's monitor, matching the closing-settlement discipline.
     */
    fun setPlaybackAllowed(allowed: Boolean, source: String = SOURCE_HOST_NATIVE) {
        val old = playbackAllowed
        playbackAllowed = allowed
        if (!allowed) {
            UiThreadUtil.runOnUiThread {
                pauseAllMedia()
            }
        }
        if (old != allowed) {
            notifyPlaybackRestrictionChanged(allowed, source)
        }
    }

    /**
     * Pause every active media session across the pool. Reaches delegates
     * through the pooled sessions themselves: a dropped view's delegate stays
     * attached to its pooled session, so viewless pooled playback is covered
     * the same as visible playback.
     */
    private fun pauseAllMedia() {
        for (session in sessions.values) {
            try {
                (session.mediaSessionDelegate as? MediaDelegate)?.pauseActiveMedia()
            } catch (e: Exception) {
                GeckoLog.w(TAG, "Failed to pause media for restriction", e)
            }
            // Exit-on-gate-close (design: fullscreen-cooperation §4): the
            // host hid chrome because the content owned the screen, and
            // enforcement just ended that ownership — leaving a frozen
            // fullscreen surface up strands the user without any way to
            // interact. Unconditional and blind: exitFullScreen on a
            // non-fullscreen session is a harmless no-op, so no state
            // tracking is needed anywhere.
            try {
                exitFullscreenIfOpen(session)
            } catch (e: Exception) {
                GeckoLog.w(TAG, "Failed to exit fullscreen for restriction", e)
            }
        }
    }

    /**
     * Exit fullscreen on [session] when open — the per-session half of
     * exit-on-gate-close, extracted so the guard is unit-pinnable (only an
     * open session can be fullscreen: presentation requires a compositor).
     */
    internal fun exitFullscreenIfOpen(session: GeckoSession) {
        if (session.isOpen) session.exitFullScreen()
    }

    private fun notifyPlaybackRestrictionChanged(allowed: Boolean, source: String) {
        val targets = synchronized(modules) { modules.toList() }
        for (module in targets) {
            try {
                module.onPlaybackRestrictionChanged(allowed, source)
            } catch (e: Throwable) {
                GeckoLog.w(TAG, "Failed to notify restriction change", e)
            }
        }
    }

    /**
     * Install the application Context. Never opens pooled sessions: a session
     * opens only when a view binds it on the UI thread, so one left unopened
     * can't be revived here with no view attached (this used to open them,
     * from whichever thread created the module).
     */
    @Synchronized
    fun init(appContext: Context) {
        context = appContext
        if (playbackAllowed == null) {
            playbackAllowed = !appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)
        }
    }

    /**
     * UI thread only: view prop setters bind sessions through here. Creates
     * the pooled session for [key] if needed and opens it.
     */
    @Synchronized
    fun getOrCreateSession(key: String, desktopMode: Boolean = true): GeckoSession {
        check(UiThreadUtil.isOnUiThread()) {
            "GeckoSessions are created and opened on the UI thread only"
        }
        val session = sessions.getOrPut(key) {
            GeckoSession(
                GeckoSessionSettings.Builder()
                    .userAgentMode(
                        if (desktopMode) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                        else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
                    )
                    .viewportMode(
                        if (desktopMode) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                        else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
                    )
                    .build()
            )
        }

        ensureSessionOpen(key, session)
        return session
    }

    /**
     * The pooled session for [key] if a view has opened it, else null. Never
     * creates or opens a session, so it is safe on any thread; ref methods
     * treat null as "session unavailable".
     *
     * A session whose content process died is closed by GeckoView itself, so
     * it must not be handed out either: ref methods on a closed GeckoSession
     * throw or silently lose the navigation, and the designed recovery is the
     * host remounting the view after onContentProcessGone. Reopening is a
     * UI-thread operation and cannot happen here — this is safe on any thread.
     */
    fun getOpenSession(key: String): GeckoSession? =
        if (openedSessionKeys.contains(key)) sessions[key]?.takeIf { it.isOpen } else null

    /**
     * UI thread only (GeckoSession.close asserts it). Registered modules drop
     * [key]'s snapshots first, whether or not a session was pooled for it.
     */
    fun releaseSession(key: String) {
        // Remove the session from the index BEFORE notifying: attribution
        // (getSessionKey) must fail for any prompt/eval/snapshot arriving
        // after this point, and the store paths recheck attribution inside
        // their insert critical section — so an insert either lands before
        // the removal (and the closing settlement below collects it) or
        // after it (and is denied unattributable). The reverse order left a
        // window where an entry inserted after the settlement snapshot sat
        // for the full timeout, answerable for a dead page.
        val removed = synchronized(this) {
            openedSessionKeys.remove(key)
            pendingRestores.remove(key)
            sessions.remove(key)
        }
        notifySessionsClosing(listOf(key))
        removed?.let { session ->
            // views is internally synchronized per-op and close is confined to
            // the UI thread — neither needs this object's monitor, and close
            // must not run inside it (see the lock-order note above).
            views.remove(session)
            GeckoSessionStateCache.evict(session)
            releaseAudioFocus(session)
            session.close()
        }
    }

    /**
     * UI thread only (GeckoSession.close asserts it). Shutdown closes
     * sessions here rather than through closeSession, so
     * registered modules drop every session's snapshots first, the same way.
     */
    fun closeAllSessions() {
        // Same ordering discipline as releaseSession: empty the index first
        // so late-arriving attributions fail closed, then settle, then close.
        val snapshot = synchronized(this) {
            val keys = sessions.keys.toList()
            val list = sessions.values.toList()
            sessions.clear()
            openedSessionKeys.clear()
            keys to list
        }
        notifySessionsClosing(snapshot.first)
        // Same monitor discipline as releaseSession: per-op view removal and
        // UI-thread-confined close need no additional locking, and close must
        // stay outside this object's monitor.
        snapshot.second.forEach { session ->
            try {
                views.remove(session)
                releaseAudioFocus(session)
                session.close()
            } catch (e: Throwable) {
                GeckoLog.w(TAG, "Failed to close session", e)
            }
        }
        // Mass-close is terminal for every pooled session, so no view
        // association may survive it — including any orphaned entry whose
        // session left the index before its view was unregistered.
        views.clear()
    }

    // Modules that keep per-session state (snapshots) to drop when a session
    // closes. Weak: this process-wide pool must not retain a module from a
    // torn-down React instance.
    private val modules: MutableSet<GeckoViewModule> = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<GeckoViewModule, Boolean>())
    )

    internal fun registerModule(module: GeckoViewModule) {
        modules.add(module)
    }

    internal fun unregisterModuleForTest(module: GeckoViewModule) {
        modules.remove(module)
    }

    /**
     * Before the sessions close, so a save that hasn't registered its file by
     * then never will. Called outside this object's monitor: modules take
     * their own locks.
     */
    private fun notifySessionsClosing(keys: List<String>) {
        if (keys.isEmpty()) return
        val targets = synchronized(modules) { modules.toList() }
        for (module in targets) {
            for (key in keys) {
                try {
                    module.onSessionClosing(key)
                } catch (e: Throwable) {
                    GeckoLog.w(TAG, "Failed to clean up a closing session", e)
                }
            }
        }
    }

    /** A page playing when its session closes never reports onPause/onStop. */
    private fun releaseAudioFocus(session: GeckoSession) {
        try {
            (session.mediaSessionDelegate as? MediaDelegate)?.release()
        } catch (e: Exception) {
            GeckoLog.w(TAG, "Failed to release audio focus", e)
        }
    }

    private fun ensureSessionOpen(key: String, session: GeckoSession) {
        // GeckoView closes a session itself when its content process dies;
        // reopen it for the view binding it rather than hand out a dead page.
        if (openedSessionKeys.contains(key) && session.isOpen) {
            return
        }

        val runtime = context?.let { GeckoRuntimeManager.getRuntime(it) } ?: return

        try {
            session.open(runtime)
            openedSessionKeys.add(key)
        } catch (e: IllegalStateException) {
            // GeckoSession.open throws if already open; treat as success.
            openedSessionKeys.add(key)
        } catch (e: Exception) {
            GeckoLog.w(TAG, "Failed to open GeckoSession", e)
        }
        if (openedSessionKeys.contains(key)) {
            GeckoRuntimeManager.getWebExtensionController()?.bindInternalBridge(session)
            applyPendingRestore(key, session)
        }
    }

    /**
     * Host-checkpointed state stashed for a session that did not exist or was
     * not open at restore time — the process-death flow is restore-before-
     * mount shaped, so the restore must not demand a live session. Applied
     * once when the session next opens, then dropped: a restore is a point-
     * in-time checkpoint, not a persistent override the session keeps
     * snapping back to.
     */
    private val pendingRestores = HashMap<String, GeckoSession.SessionState>()

    fun stashPendingRestore(key: String, state: GeckoSession.SessionState) {
        synchronized(this) { pendingRestores[key] = state }
    }

    private fun applyPendingRestore(key: String, session: GeckoSession) {
        val state = synchronized(this) { pendingRestores.remove(key) } ?: return
        try {
            session.restoreState(state)
            GeckoLog.d(TAG, "Applied stashed session state for key $key")
        } catch (t: Throwable) {
            // A failed restore must not break session opening — the host's
            // checkpoint may come from an older GeckoView serialization, and
            // a blank session is always better than a dead one.
            GeckoLog.w(TAG, "Stashed session state failed to apply for key $key", t)
        }
    }

    // WeakHashMap is not thread-safe, yet it's written from the UI thread
    // (registerView) and read from the Gecko message thread (getAllViews/getView
    // via WebExtensionController). Wrap it and hold the monitor while iterating.
    private val views: MutableMap<GeckoSession, java.lang.ref.WeakReference<org.mozilla.geckoview.GeckoView>> =
        java.util.Collections.synchronizedMap(java.util.WeakHashMap())

    fun registerView(session: GeckoSession, view: org.mozilla.geckoview.GeckoView) {
        views[session] = java.lang.ref.WeakReference(view)
    }

    /** A pooled session must not retain a dropped view or its Activity. */
    fun unregisterView(view: org.mozilla.geckoview.GeckoView) {
        synchronized(views) { views.entries.removeAll { it.value.get() == null || it.value.get() === view } }
    }

    /**
     * Drop [session]'s ownership registration if [view] is its registered
     * owner — the rebind path's mirror of unregisterView: a session left
     * behind when its owner view rebinds to another key is viewless and must
     * not stay owned by a view that no longer displays it.
     */
    fun unregisterViewIfOwner(session: GeckoSession, view: org.mozilla.geckoview.GeckoView) {
        synchronized(views) { if (views[session]?.get() === view) views.remove(session) }
    }

    fun getView(session: GeckoSession): org.mozilla.geckoview.GeckoView? {
        return views[session]?.get()
    }

    fun getAllViews(): List<org.mozilla.geckoview.GeckoView> {
        return synchronized(views) { views.values.mapNotNull { it.get() }.distinct() }
    }

    fun getAllSessions() = sessions.toMap()

    @Synchronized
    fun getSessionKey(session: GeckoSession): String? {
        return sessions.entries.firstOrNull { it.value === session }?.key
    }

    internal const val PLAYBACK_RESTRICTED = "PLAYBACK_RESTRICTED"
    internal const val PLAYBACK_RESTRICTED_MESSAGE = "Media is blocked by vehicle UX restrictions"
    const val SOURCE_HOST_NATIVE = "host-native"
    const val SOURCE_HOST_JS = "host-js"
    const val SOURCE_SYSTEM_INIT = "system-init"

    private const val TAG = "GeckoSessionManager"
}
