package com.reactnative.geckoview.example

import android.content.ComponentName
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.WritableArray
import com.facebook.react.bridge.WritableMap
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors

/**
 * e2e-only launcher simulation: drives the example's media-library service
 * through a real MediaBrowser client connection — the identical binder path
 * an AAOS launcher or voice assistant uses. Exists so the detox lane can
 * verify browse + deep-link end to end without an actual launcher on the
 * emulator. Not part of the library; hosts never ship this.
 */
@UnstableApi
class LauncherSimModule(private val reactContext: ReactApplicationContext) :
    ReactContextBaseJavaModule(reactContext) {

    override fun getName(): String = "LauncherSim"

    // MediaController enforces main-thread access on every method, including
    // release. A direct executor would fire callbacks on whatever binder
    // thread completed the future — the exact wrong-thread failure this
    // executor avoids.
    private val executor = java.util.concurrent.Executor { command ->
        android.os.Handler(android.os.Looper.getMainLooper()).post(command)
    }

    private fun browserAsync(): ListenableFuture<MediaBrowser> {
        val token = SessionToken(
            reactContext,
            ComponentName(reactContext, ExampleMediaLibraryService::class.java)
        )
        return MediaBrowser.Builder(reactContext, token).buildAsync()
    }

    private fun <T> ListenableFuture<T>.onDone(
        browser: MediaBrowser,
        promise: Promise,
        label: String,
        block: (T) -> Unit
    ) {
        Futures.addCallback(this, object : FutureCallback<T> {
            override fun onSuccess(result: T) {
                try {
                    block(result)
                } catch (t: Throwable) {
                    browser.release()
                    promise.reject("LAUNCHER_SIM", "$label failed: ${t.message}", t)
                }
            }

            override fun onFailure(t: Throwable) {
                browser.release()
                promise.reject("LAUNCHER_SIM", "$label failed: ${t.message}", t)
            }
        }, executor)
    }

    /**
     * Browse the tree one level deep from root and report its shape:
     * { root: {id,title}, children: [...], grandchildren: {parentId: [...]} }
     * — enough for the harness to assert the browse contract without
     * encoding the example's exact content.
     */
    @ReactMethod
    fun browseLibrary(promise: Promise) {
        // @ReactMethod runs on the native-modules thread, but MediaBrowser
        // construction and every subsequent call are main-thread-confined —
        // hop the entire operation at entry and stay there via the executor.
        executor.execute { browseLibraryOnMain(promise) }
    }

    private fun browseLibraryOnMain(promise: Promise) {
        Futures.addCallback(browserAsync(), object : FutureCallback<MediaBrowser> {
            override fun onSuccess(browser: MediaBrowser) {
                browser.getLibraryRoot(null).onDone(browser, promise, "root connect") { rootResult ->
                    val root = rootResult.value
                    if (root == null) {
                        browser.release()
                        promise.reject("LAUNCHER_SIM", "null library root")
                        return@onDone
                    }
                    browser.getChildren(root.mediaId, 0, 100, null).onDone(browser, promise, "children") { childrenResult ->
                        val children = childrenResult.value.orEmpty()
                        val out = Arguments.createMap()
                        out.putMap("root", itemToMap(root))
                        val arr = Arguments.createArray()
                        val grandchildren = Arguments.createMap()
                        val browsable = children.filter { it.mediaMetadata.isBrowsable == true }
                        children.forEach { arr.pushMap(itemToMap(it)) }
                        if (browsable.isEmpty()) {
                            finishBrowse(browser, out, arr, grandchildren, promise)
                        } else {
                            var pending = browsable.size
                            browsable.forEach { parent ->
                                browser.getChildren(parent.mediaId, 0, 100, null).onDone(browser, promise, "grandchildren") { grandResult ->
                                    val garr = Arguments.createArray()
                                    grandResult.value.orEmpty().forEach { garr.pushMap(itemToMap(it)) }
                                    grandchildren.putArray(parent.mediaId, garr)
                                    pending--
                                    if (pending == 0) finishBrowse(browser, out, arr, grandchildren, promise)
                                }
                            }
                        }
                    }
                }
            }

            override fun onFailure(t: Throwable) {
                promise.reject("LAUNCHER_SIM", "browser connect failed: ${t.message}", t)
            }
        }, executor)
    }

    private fun finishBrowse(
        browser: MediaBrowser,
        out: WritableMap,
        arr: WritableArray,
        grandchildren: WritableMap,
        promise: Promise
    ) {
        out.putArray("children", arr)
        out.putMap("grandchildren", grandchildren)
        browser.release()
        promise.resolve(out)
    }

    /**
     * The launcher tap: setMediaItems + prepare + play against the service
     * session for the given mediaId — resolving through the session callback
     * exactly like a real launcher selection. Resolves once the commands are
     * issued; establishment is the harness's separate assertion.
     */
    @ReactMethod
    fun tapMediaItem(mediaId: String, promise: Promise) {
        executor.execute { tapMediaItemOnMain(mediaId, promise) }
    }

    private fun tapMediaItemOnMain(mediaId: String, promise: Promise) {
        Futures.addCallback(browserAsync(), object : FutureCallback<MediaBrowser> {
            override fun onSuccess(browser: MediaBrowser) {
                try {
                    val item = MediaItem.Builder().setMediaId(mediaId).build()
                    browser.setMediaItems(listOf(item), 0, 0L)
                    browser.prepare()
                    browser.play()
                    // Controller commands are async binder transactions:
                    // releasing synchronously here can tear down the
                    // connection before they ever reach the session. The
                    // release goes out deferred — the harness process
                    // outlives any plausible binder drain.
                    promise.resolve(true)
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        try { browser.release() } catch (_: Throwable) {}
                    }, 3000)
                } catch (t: Throwable) {
                    browser.release()
                    promise.reject("LAUNCHER_SIM", "tap failed: ${t.message}", t)
                }
            }

            override fun onFailure(t: Throwable) {
                promise.reject("LAUNCHER_SIM", "browser connect failed: ${t.message}", t)
            }
        }, executor)
    }

    private fun itemToMap(item: MediaItem): WritableMap {
        val map = Arguments.createMap()
        map.putString("id", item.mediaId)
        map.putString("title", item.mediaMetadata.title?.toString())
        map.putBoolean("playable", item.mediaMetadata.isPlayable == true)
        map.putBoolean("browsable", item.mediaMetadata.isBrowsable == true)
        return map
    }
}
