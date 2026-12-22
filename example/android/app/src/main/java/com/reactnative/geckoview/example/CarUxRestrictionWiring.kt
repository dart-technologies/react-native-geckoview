package com.reactnative.geckoview.example

import android.car.Car
import android.car.drivingstate.CarUxRestrictions
import android.car.drivingstate.CarUxRestrictionsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.reactnative.geckoview.GeckoSessionManager

/**
 * Reference integration for the playback-restriction host contract
 * (docs/DESIGN-playback-restriction-contract.md — Layer 3).
 *
 * On automotive devices the library's playback gate starts closed; this
 * wiring drives it from the car's UX-restriction state: playback is allowed
 * exactly when distraction optimization is NOT required (the conservative
 * reading for a video-capable surface — hosts with audio-only ambitions can
 * inspect getActiveRestrictions() for finer policy). On phones there is no
 * car service, createCar returns null, and the gate stays at its
 * default-open — verified non-interference.
 *
 * The car classes are compile-time-only (useLibrary 'android.car' + manifest
 * required="false"), so everything here sits behind the automotive feature
 * check: on a phone none of it ever loads.
 *
 * Writes are native, so the change event attributes them `host-native`.
 *
 * Caveat documented for copiers: a Car instance created this way is
 * invalidated if the car service crashes — production hosts should use the
 * lifecycle-listener createCar variant and re-wire on restart. The example
 * models the common path, not crash recovery.
 */
object CarUxRestrictionWiring {
    private const val TAG = "CarUxRestrictionWiring"

    // The Car object must outlive install(): it owns the service binding,
    // and a finalized Car disconnects — taking the listener with it.
    private var car: Car? = null

    fun install(context: Context) {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) {
            return
        }
        // The synchronous connect variant blocks until the service binds —
        // off the main thread so a slow car-service boot can't freeze startup.
        Thread {
            try {
                val connected = Car.createCar(context.applicationContext)
                if (connected == null) {
                    // Includes the no-car-service case — fail safe, gate closed.
                    Log.w(TAG, "Car.createCar returned null; playback gate stays closed")
                    return@Thread
                }
                car = connected
                wireManager(connected)
            } catch (e: Throwable) {
                Log.w(TAG, "Car service unavailable; playback gate stays closed", e)
            }
        }.start()
    }

    private fun wireManager(car: Car) {
        try {
            val manager = car.getCarManager(Car.CAR_UX_RESTRICTION_SERVICE) as? CarUxRestrictionsManager
            if (manager == null) {
                Log.w(TAG, "UX restriction service unavailable on this device")
                return
            }
            // Listener events and the initial snapshot are funneled onto the
            // main thread so a snapshot apply can never interleave with a
            // listener apply: driving can start while wiring is in flight,
            // and an unserialized snapshot read-then-apply can overwrite the
            // listener's restricted write with a pre-change parked read —
            // the gate then stays open until the car reports another change
            // (review round 1, "stale parked state reopens playback").
            // Serialized, whichever observation is newer wins; anything the
            // snapshot misses because its dispatch is still in flight arrives
            // through the listener moments later.
            val mainHandler = Handler(Looper.getMainLooper())
            manager.registerListener { restrictions ->
                mainHandler.post { applyRestrictions(restrictions) }
            }
            // Registration may not echo the current state on every platform
            // version — apply the snapshot explicitly so the gate is right
            // even if nothing ever changes. The read happens inside the
            // posted runnable and nowhere near the wiring try/catch: the
            // getter is documented-nullable and can throw when the service
            // has not published a state yet, and an exception escaping onto
            // the main-thread queue crashes the host at startup (review
            // round 2, "missing restrictions snapshot crashes startup").
            mainHandler.post {
                val snapshot = try {
                    manager.currentCarUxRestrictions
                } catch (e: Throwable) {
                    Log.w(TAG, "UX restriction snapshot read failed; waiting for the listener", e)
                    null
                }
                applyRestrictions(snapshot)
            }
            Log.i(TAG, "Car UX-restriction listener registered")
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to wire UX restriction listener", e)
        }
    }

    private fun applyRestrictions(restrictions: CarUxRestrictions?) {
        if (restrictions == null) {
            // Null means the car has not published a state — no information,
            // not permission. The automotive gate starts closed and stays
            // closed until the listener delivers a real state.
            Log.i(TAG, "No UX restriction state published yet; gate unchanged")
            return
        }
        val allowed = !restrictions.isRequiresDistractionOptimization
        Log.i(
            TAG,
            "UX restrictions: distractionOptimization=${restrictions.isRequiresDistractionOptimization}" +
                " → playbackAllowed=$allowed"
        )
        GeckoSessionManager.setPlaybackAllowed(allowed, GeckoSessionManager.SOURCE_HOST_NATIVE)
    }
}
