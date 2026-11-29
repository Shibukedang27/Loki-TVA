package com.loki.agent.brain

import android.content.Context
import com.loki.agent.agent.AgentService
import com.loki.agent.brain.local.LocalLlm
import com.loki.agent.data.Settings

/** Picks a backend for each provider from the settings and runs the chain. Blocking. */
object Brain {
    fun localOpts(s: Settings) = LocalLlm.Opts(s.localModelPath, s.localContext, s.localThreads, s.localIdleMinutes)

    fun backend(ctx: Context, s: Settings, c: ProviderConfig): ChatBackend? = when (c.id) {
        ProviderId.LOCAL -> if (LocalLlm.problem(s.localModelPath) != null) null else ChatBackend { msgs, max ->
            AgentService.start(ctx) // keeps the process up while the model works
            LocalLlm.chat(localOpts(s), msgs, max)
        }
        else -> LlmClient.backend(c)
    }

    fun chat(ctx: Context, msgs: List<ChatMsg>, maxTokens: Int = 400, only: ProviderId? = null): LlmResult {
        val s = Settings(ctx)
        return ProviderChain.run(s.providerConfigs(), { backend(ctx, s, it) }, msgs, maxTokens, only)
    }

    /** For the Test buttons: one provider, a tiny question. */
    fun test(ctx: Context, id: ProviderId): String {
        val r = chat(ctx, listOf(ChatMsg("user", "Reply with just: Loki online")), 20, only = id)
        return when (r) {
            is LlmResult.Ok -> "${r.endpoint}: ${r.text.take(80)}"
            is LlmResult.Fail -> r.errors.joinToString("; ")
        }
    }
}
