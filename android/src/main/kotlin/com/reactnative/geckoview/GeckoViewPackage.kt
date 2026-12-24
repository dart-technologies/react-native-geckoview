package com.reactnative.geckoview

import com.facebook.react.BaseReactPackage
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.module.model.ReactModuleInfo
import com.facebook.react.module.model.ReactModuleInfoProvider
import com.facebook.react.uimanager.ViewManager
import com.facebook.soloader.SoLoader

class GeckoViewPackage : BaseReactPackage() {

    companion object {
        private const val TAG = "GeckoViewPackage"

        // Singleton module instance per React instance - shared across all
        // lookups. The context is tracked alongside: BaseJavaModule keeps its
        // reactApplicationContext protected, so ownership of the instance
        // cannot be read back off the module itself.
        @Volatile
        private var moduleInstance: GeckoViewModule? = null

        @Volatile
        private var moduleContext: ReactApplicationContext? = null

        // Process-global like the state it guards: locking on the package
        // instance would be void in exactly the reload scenario the keying
        // exists for, since the new React instance may construct a new
        // package object holding a different monitor.
        private val MODULE_LOCK = Any()

        fun getModuleInstance(): GeckoViewModule? = moduleInstance

        private val MODULE_INFOS: Map<String, ReactModuleInfo> = mapOf(
            "GeckoViewModule" to ReactModuleInfo(
                "GeckoViewModule",
                "GeckoViewModule",
                false, // canOverrideExistingModule
                true,  // needsEagerInit
                false, // hasConstants
                // Turbo-ported in v0.7.0 (T3/T4): the module extends the
                // codegen-generated spec. Legacy-mode registration still
                // works through RN's superclass annotation walk, so hosts
                // on either architecture get the same module.
                true   // isTurboModule
            )
        )

        // Loaded exactly once (via the companion `init {}`) — subsequent
        // lookups through `createViewManagers` no-op.
        init {
            try {
                SoLoader.loadLibrary("react_codegen_GeckoViewSpec")
                GeckoLog.d(TAG, "Loaded react_codegen_GeckoViewSpec")
            } catch (e: UnsatisfiedLinkError) {
                GeckoLog.w(TAG, "Fabric codegen lib not available", e)
            }
        }
    }

    override fun createViewManagers(reactContext: ReactApplicationContext): List<ViewManager<*, *>> {
        return listOf(GeckoViewManager())
    }

    override fun getReactModuleInfoProvider(): ReactModuleInfoProvider =
        ReactModuleInfoProvider {
            MODULE_INFOS
        }

    override fun getModule(name: String, reactContext: ReactApplicationContext): NativeModule? {
        GeckoLog.d(TAG, "getModule called")
        return when (name) {
            "GeckoViewModule" -> {
                // Keyed to the requesting context: a React instance reload
                // (teardown plus recreation) re-enters here with a fresh
                // ReactApplicationContext, and handing back the stale
                // instance would bind every security-relevant view event to
                // the destroyed context's dead emitter for the rest of the
                // process lifetime — the same torn-down-instance retention
                // GeckoSessionManager's weak module set exists to avoid. The
                // creation is synchronized: a check-then-act race could split
                // the registry — React Native registering the instance its own
                // call returned while the singleton ends up the loser's —
                // leaving prompts stored on a module nobody can answer.
                synchronized(MODULE_LOCK) {
                    if (moduleInstance == null || moduleContext !== reactContext) {
                        moduleInstance = GeckoViewModule(reactContext)
                        moduleContext = reactContext
                    }
                    moduleInstance
                }
            }
            else -> null
        }
    }
}
