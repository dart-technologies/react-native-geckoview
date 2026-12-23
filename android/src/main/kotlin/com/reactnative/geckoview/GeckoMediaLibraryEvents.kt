package com.reactnative.geckoview

/**
 * Deep-link event bus — the native-to-JS routing half of the media-library
 * scaffold. [GeckoMediaLibraryService] fires [dispatchDeepLink] when a
 * launcher/voice initiation arrives; the host's JS receives it through the
 * normal DeviceEventEmitter channel as `onGeckoMediaLibraryDeepLink` and
 * performs the navigation decision where navigation decisions live.
 *
 * Single-slot by design: one RN instance per process in every supported
 * embedding shape. Registration happens in the module's initialize path;
 * the slot surviving view teardown is correct — deep-links target the
 * application, not one view.
 */
object GeckoMediaLibraryEvents {

    const val DEEP_LINK_EVENT = "onGeckoMediaLibraryDeepLink"

    private var emitter: ((String) -> Unit)? = null

    /**
     * Whether host JS has signalled a live listener. DeviceEventEmitter
     * drops events with no attached listener silently, so emitting is only
     * meaningful while this holds.
     */
    private var jsAttached = false

    /**
     * The cold-start buffer. Launcher initiation is cold-start-shaped by
     * nature — a car boots, the user taps media, the app process is not
     * even running — so resolution can fire before the RN module exists,
     * and commonly before JS has attached a listener even when the module
     * is up. Latest-wins is correct: initiation is about the most recent
     * request, never a queue.
     */
    private var pending: String? = null

    @Synchronized
    internal fun registerEmitter(emit: (String) -> Unit) {
        emitter = emit
        // A fresh module instance means a fresh bridge — any prior listener
        // died with the old one. Stashes accumulate until the new JS side
        // attaches and replays.
        jsAttached = false
    }

    /**
     * Test seam: the stash itself is never resettable production-side — a
     * deep-link must survive everything short of replay — but tests need
     * isolation. Clearing pending here is what makes each test independent;
     * registerEmitter alone deliberately preserves it.
     */
    internal fun registerEmitterInternalForTest(emit: (String) -> Unit) {
        pending = null
        registerEmitter(emit)
    }

    /**
     * Host JS attached a deep-link listener (through the library helper —
     * the only supported subscription path). Replays the cold-start stash
     * if one accumulated. Called on the native-modules thread; dispatch
     * runs on the main thread — the volatile fields make the handshake
     * safe, and the benign worst case is a stash replaying microseconds
     * after a live emit would have landed.
     */
    @Synchronized
    fun onJsListenerAttached() {
        jsAttached = true
        val stashed = pending
        if (stashed != null) {
            pending = null
            GeckoLog.d("GeckoMediaLibraryEvents", "replaying stashed deep-link: $stashed")
            emitter?.invoke(stashed)
        }
    }

    /**
     * Fire a deep-link initiation toward host JS. When no JS listener is
     * attached yet the mediaId stashes for replay at attach time — the
     * cold-start case. Delivery is therefore unconditional in structure;
     * the timing depends only on when host JS comes up.
     */
    @Synchronized
    fun dispatchDeepLink(mediaId: String) {
        val emit = emitter
        if (emit != null && jsAttached) {
            emit(mediaId)
        } else {
            pending = mediaId
        }
    }
}
