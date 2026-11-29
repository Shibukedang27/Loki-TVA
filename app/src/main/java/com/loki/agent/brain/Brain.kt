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
        val t0 = System.currentTimeMillis()
        val r = chat(ctx, listOf(ChatMsg("user", "Reply with just: Loki online")), 20, only = id)
        val ms = System.currentTimeMillis() - t0
        return when (r) {
            is LlmResult.Ok -> "online · $ms ms · ${r.endpoint}: ${r.text.take(60)}"
            is LlmResult.Fail -> r.errors.joinToString("; ")
        }
    }
}

/** The chat screen's brain: persona + tools. Blocking, run it off the main thread. */
object ChatAgent {
    fun respond(ctx: Context, history: List<ChatMsg>, only: ProviderId?, includeSchedule: Boolean): ChatTurn {
        val s = Settings(ctx)
        val user = history.lastOrNull { it.role == "user" }?.content ?: ""
        val system = com.loki.agent.agent.Agent.chatPrompt(ctx, includeSchedule)
        val llm: (List<ChatMsg>) -> LlmResult = { Brain.chat(ctx, it, 700, only) }
        if (com.loki.agent.brain.tools.Guard.outOfScope(user)) return ChatTurn(com.loki.agent.brain.tools.Guard.NO_ORDERS, null, null, "guard")
        if (!s.chatTools) {
            // tools off: plain answers, still no fake "done"
            val r = llm(listOf(ChatMsg("system", system.substringBefore("TOOLS.") + "You have no tools right now: never claim to have done anything."))+ history)
            return when (r) {
                is LlmResult.Ok -> ChatTurn(com.loki.agent.brain.tools.Guard.clean(r.text.trim(), false, user), null,
                    if (com.loki.agent.brain.tools.FinanceNote.applies(user)) com.loki.agent.brain.tools.FinanceNote.NOTE else null, r.endpoint)
                is LlmResult.Fail -> ChatTurn("No model answered, boss. Check CONFIG > Model or the cloud keys.", null, null, null, true)
            }
        }
        val env = com.loki.agent.agent.AndroidToolEnv(ctx)
        return ChatCore.respond(user, history, system, env, llm)
    }

    fun undo(ctx: Context, u: com.loki.agent.brain.tools.Undo) =
        com.loki.agent.brain.tools.ToolRunner.undo(u, com.loki.agent.agent.AndroidToolEnv(ctx))
}
