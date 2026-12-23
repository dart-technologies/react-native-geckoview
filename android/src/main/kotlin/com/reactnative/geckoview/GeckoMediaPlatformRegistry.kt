package com.reactnative.geckoview

/**
 * Process-wide registry of live [GeckoMediaPlayer] instances — the seam the
 * library-service composite consults to find the playback surface worth
 * mirroring. Each GeckoSession publishes its own platform player (one media
 * element each), so without a registry the service would have no way to know
 * which session currently matters.
 *
 * Recency rule: the active player is the most-recently-state-changed one
 * whose delegate has activated media — the same most-recently-audible rule
 * the per-session surface uses internally, applied across sessions.
 *
 * Main-thread confined like everything else in the media stack: GeckoView
 * posts media events on the UI thread, player creation happens there, and
 * the Media3 service session's player looper is the application main looper.
 */
internal object GeckoMediaPlatformRegistry {

    private val players = LinkedHashSet<GeckoMediaPlayer>()
    private val stateChangeStamps = HashMap<GeckoMediaPlayer, Long>()
    private var stampCounter = 0L
    private val listeners = mutableListOf<() -> Unit>()

    fun register(player: GeckoMediaPlayer) {
        synchronized(this) {
            players.add(player)
            stateChangeStamps[player] = ++stampCounter
        }
        // Registration itself changes what activePlayer() can return — the
        // composite must invalidate even before the player's first state
        // change, not accidentally rely on one arriving.
        fireListeners()
    }

    fun unregister(player: GeckoMediaPlayer) {
        synchronized(this) {
            players.remove(player)
            stateChangeStamps.remove(player)
        }
        fireListeners()
    }

    /** Called by the player on every delegate-driven state invalidation. */
    fun notifyStateChanged(player: GeckoMediaPlayer) {
        synchronized(this) {
            if (!players.contains(player)) return
            stateChangeStamps[player] = ++stampCounter
        }
        fireListeners()
    }

    /**
     * The player worth mirroring, or null when nothing is activated anywhere
     * — in which case the composite presents IDLE, exactly like the
     * per-session surface with no media.
     */
    @Synchronized
    fun activePlayer(): GeckoMediaPlayer? {
        val activated = players.filter { it.hasActivatedMedia() }
        val candidates = if (activated.isNotEmpty()) activated else players.toList()
        return candidates.maxByOrNull { stateChangeStamps[it] ?: 0L }
    }

    /** Composite subscription: fired on any registration/state change. */
    @Synchronized
    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    @Synchronized
    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun fireListeners() {
        // Fired outside the registry monitor deliberately: listeners run
        // invalidateState → getState → activePlayer(), and while Java's
        // reentrant monitor makes same-thread re-entry technically safe,
        // invoking subscriber code inside a lock is a lock-ordering hazard
        // the first time any listener ever blocks elsewhere.
        val snapshot = synchronized(this) { listeners.toList() }
        snapshot.forEach { it() }
    }

    /** Test seam — production never resets. */
    @Synchronized
    fun resetForTesting() {
        players.clear()
        stateChangeStamps.clear()
        listeners.clear()
        stampCounter = 0
    }
}
