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

    @Volatile
    private var emitter: ((String) -> Unit)? = null

    internal fun registerEmitter(emit: (String) -> Unit) {
        emitter = emit
    }

    /**
     * Fire a deep-link initiation toward host JS. Returns whether a JS
     * endpoint was registered — services surface `false` in their logs as
     * "deep-link arrived but nobody is listening", which almost always
     * means the host forgot the JS-side subscription, not a library bug.
     */
    fun dispatchDeepLink(mediaId: String): Boolean {
        val emit = emitter ?: return false
        emit(mediaId)
        return true
    }
}
