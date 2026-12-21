package com.reactnative.geckoview

import com.facebook.react.bridge.Arguments
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import java.util.UUID

class GeckoViewPromptDelegate(
    private val module: GeckoViewModule,
    private val viewId: Int,
    private val promptWrapperFactory: PromptWrapperFactory = DefaultPromptWrapperFactory()
) : GeckoSession.PromptDelegate {

    companion object {
        private const val TAG = "GeckoViewPromptDelegate"
    }

    override fun onAlertPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.AlertPrompt
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
        return handlePrompt(prompt, "onGeckoAlert", prompt.message ?: "", null, session)
    }

    override fun onButtonPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.ButtonPrompt
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
        return handlePrompt(prompt, "onGeckoConfirm", prompt.message, null, session)
    }

    override fun onTextPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.TextPrompt
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
        return handlePrompt(prompt, "onGeckoPrompt", prompt.message, prompt.defaultValue, session)
    }

    override fun onPopupPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.PopupPrompt
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
        val wrapper = promptWrapperFactory.createPopupPromptWrapper(prompt)
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()

        // Same scheme gate as onNewSession (Class G4): until the fix the
        // prompt path forwarded javascript:/data:/file: targets to host JS
        // unfiltered even though the twin path dropped them. The prompt is
        // answered with denial immediately — the page must not hang waiting
        // for a decision we will never ask the host for.
        if (!GeckoViewNavigationDelegate.isSafePopupUri(wrapper.targetUri)) {
            GeckoLog.d(TAG, "Denying popup prompt with disallowed target scheme")
            try {
                result.complete(wrapper.respond(false))
            } catch (e: Throwable) {
                // Same treatment as every other settle path: a dead prompt
                // object must not escape as an uncaught exception on the
                // caller's thread — the session is already gone either way.
                GeckoLog.w(TAG, "Error denying popup prompt", e)
            }
            return result
        }

        val promptId = UUID.randomUUID().toString()
        
        @Suppress("UNCHECKED_CAST")
        if (!module.storePendingPrompt(promptId, wrapper, result as GeckoResult<Any>, session)) {
            // Already settled fail-closed — no host event for a dead prompt.
            return result
        }

        val params = Arguments.createMap().apply {
            putString("promptId", promptId)
            putString("targetUri", wrapper.targetUri)
            putString("type", "popup")
        }
        module.sendViewEvent(viewId, "onGeckoPopup", params)
        
        return result
    }

    override fun onBeforeUnloadPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.BeforeUnloadPrompt
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
        val wrapper = promptWrapperFactory.createBeforeUnloadPromptWrapper(prompt)
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val promptId = UUID.randomUUID().toString()
        
        @Suppress("UNCHECKED_CAST")
        if (!module.storePendingPrompt(promptId, wrapper, result as GeckoResult<Any>, session)) {
            // Already settled fail-closed — no host event for a dead prompt.
            return result
        }

        val params = Arguments.createMap().apply {
            putString("promptId", promptId)
            putString("type", "beforeUnload")
        }
        module.sendViewEvent(viewId, "onGeckoBeforeUnload", params)
        
        return result
    }

    override fun onAuthPrompt(
        session: GeckoSession,
        prompt: GeckoSession.PromptDelegate.AuthPrompt
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
        val wrapper = promptWrapperFactory.createAuthPromptWrapper(prompt)
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val promptId = UUID.randomUUID().toString()
        
        @Suppress("UNCHECKED_CAST")
        if (!module.storePendingPrompt(promptId, wrapper, result as GeckoResult<Any>, session)) {
            // Already settled fail-closed — no host event for a dead prompt.
            return result
        }

        val params = Arguments.createMap().apply {
            putString("promptId", promptId)
            putString("title", wrapper.title)
            putString("message", wrapper.message)
            putMap("authOptions", Arguments.makeNativeMap(wrapper.authOptions))
            putString("type", "auth")
        }
        module.sendViewEvent(viewId, "onGeckoAuth", params)
        
        return result
    }

    private fun handlePrompt(
        prompt: Any,
        eventName: String,
        message: String?,
        defaultValue: String?,
        session: GeckoSession,
    ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
        val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
        val promptId = UUID.randomUUID().toString()

        // Cast result to Any for storage in module
        @Suppress("UNCHECKED_CAST")
        if (!module.storePendingPrompt(promptId, prompt, result as GeckoResult<Any>, session)) {
            // Already settled fail-closed — no host event for a dead prompt.
            return result
        }

        val params = Arguments.createMap().apply {
            putString("promptId", promptId)
            putString("message", message)
            putString("defaultValue", defaultValue)
        }
        module.sendViewEvent(viewId, eventName, params)
        
        return result
    }
}
