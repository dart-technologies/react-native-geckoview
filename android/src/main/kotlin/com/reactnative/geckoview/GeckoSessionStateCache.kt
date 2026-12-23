package com.reactnative.geckoview

import org.mozilla.geckoview.GeckoSession

/**
 * Process-wide cache of the latest session state GeckoView has published per
 * session — the capture half of the host checkpoint/restore surface.
 *
 * GeckoView removed synchronous `saveState` in favor of continuous delivery
 * (bug 1463878): `ProgressDelegate.onSessionStateChange` fires whenever
 * history, form data, or scroll state changes, and `flushSessionState()`
 * forces a delivery. Mozilla's own consumer (android-components) keeps the
 * last delivered state and returns it on demand — this object is exactly
 * that cache, plus a one-shot waiter so `captureSessionState` can answer
 * with post-flush freshness instead of batching-stale data.
 *
 * Keyed by session identity because sessions outlive views in the pool: a
 * host capturing around process-death prep is not a view-lifetime concept.
 * Entries are evicted with the pooled session (releaseSession) — the string
 * a host already captured survives, which is the point of the surface.
 *
 * Main-thread confined like the rest of the session machinery: the delegate
 * callbacks delivering state fire there, and flush/restore are UI-thread
 * operations.
 */
internal object GeckoSessionStateCache {

    private val states = HashMap<GeckoSession, GeckoSession.SessionState>()
    private val waiters = HashMap<GeckoSession, MutableList<(GeckoSession.SessionState?) -> Unit>>()

    /** Delegate write-through: the latest published snapshot for the session. */
    @Synchronized
    fun publish(session: GeckoSession, state: GeckoSession.SessionState) {
        states[session] = state
        waiters.remove(session)?.forEach { it(state) }
    }

    /** Latest published state, or null when nothing was ever delivered. */
    @Synchronized
    fun latest(session: GeckoSession): GeckoSession.SessionState? = states[session]

    /**
     * Register a one-shot waiter completed by the next publish for this
     * session. Returns false without registering when the session already
     * has too many waiters — capture is host-triggered and infrequent, so
     * more than a handful of overlapping captures means a host bug, and an
     * unbounded list would leak them.
     */
    @Synchronized
    fun awaitNext(session: GeckoSession, callback: (GeckoSession.SessionState?) -> Unit): Boolean {
        val list = waiters.getOrPut(session) { mutableListOf() }
        if (list.size >= 4) return false
        list.add(callback)
        return true
    }

    /** Drop waiters without completing — the timeout path cleans up here. */
    @Synchronized
    fun dropWaiter(session: GeckoSession, callback: (GeckoSession.SessionState?) -> Unit) {
        waiters[session]?.remove(callback)
        if (waiters[session]?.isEmpty() == true) waiters.remove(session)
    }

    /** Pooled-session teardown: the cached snapshot dies with the session. */
    @Synchronized
    fun evict(session: GeckoSession) {
        states.remove(session)
        // Waiters time out on their own; completing them with null here would
        // race a legitimate in-flight flush for a session being recreated
        // under the same key.
    }

    /** Test seam. */
    @Synchronized
    fun resetForTesting() {
        states.clear()
        waiters.clear()
    }
}
