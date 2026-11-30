package com.loki.agent.brain

import com.loki.agent.brain.tools.FinanceNote
import com.loki.agent.brain.tools.Guard
import com.loki.agent.brain.tools.Intents
import com.loki.agent.brain.tools.ToolCall
import com.loki.agent.brain.tools.ToolEnv
import com.loki.agent.brain.tools.ToolParser
import com.loki.agent.brain.tools.ToolRunner
import com.loki.agent.brain.tools.Undo

/** A tool that ran (or was refused) during a chat turn. Shown as "> call" + "✓ OK ..." lines. */
data class ToolLog(
    val call: String,
    val ok: Boolean,
    val status: String,
    val detail: String?,
    val undo: Undo?,
    val at: Long,
    val image: String? = null,
    val lines: List<String> = emptyList(),
    val card: com.loki.agent.apps.ConfirmCard? = null,
)

data class ChatTurn(val reply: String, val tool: ToolLog?, val note: String?, val via: String?, val failed: Boolean = false)

/**
 * One chat turn, without any Android parts so it can be tested:
 * 1. obvious requests ("remind me to X at 10") go straight to a tool,
 * 2. otherwise the model answers; if it answers with a tool call, the tool runs,
 * 3. "done" only comes from a tool that really worked; plain answers that claim actions are replaced,
 * 4. money questions get the not-financial-advice note.
 */
object ChatCore {
    fun respond(
        userText: String,
        history: List<ChatMsg>,
        system: String,
        env: ToolEnv,
        llm: (List<ChatMsg>) -> LlmResult,
        clock: () -> Long = System::currentTimeMillis,
        runner: (ToolCall) -> com.loki.agent.brain.tools.ToolResult = { ToolRunner.run(it, env) },
    ): ChatTurn {
        val note = if (FinanceNote.applies(userText)) FinanceNote.NOTE else null
        val apps = env.apps?.let { a -> com.loki.agent.apps.AppId.entries.filter { a.enabled(it) }.toSet() } ?: emptySet()
        Intents.guess(userText, env.now, apps)?.let { return runTool(it, env, null, note, clock, runner) }
        // "open whatsapp", "check it in your browser", "can you see my whatsapp": decided here, not by the model
        val earlier = history.filter { it.role == "user" }.map { it.content }.dropLast(1).takeLast(6)
        val caps = env.caps
        when (val r = Intents.route(userText, earlier, caps)) {
            is Intents.Route.Call -> return runTool(r.call, env, null, note, clock, runner)
            is Intents.Route.Say -> return ChatTurn(r.text, null, note, "rule")
            null -> {}
        }
        // food, rides, payments, shopping: no tool exists, so don't even let the model try to act it out
        if (Guard.outOfScope(userText, apps.map { it.kind }.toSet())) return ChatTurn(
            Guard.NO_ORDERS,
            ToolLog("> no_tool(\"" + userText.trim().take(50) + "\")", false, "NOT AVAILABLE · no tool for that", null, null, clock()),
            null, "guard",
        )

        val r = llm(listOf(ChatMsg("system", system)) + history)
        if (r is LlmResult.Fail) return ChatTurn(
            "No model answered, boss. The offline model isn't ready and the cloud ones didn't respond. Commands like reminders still work.",
            null, null, null, failed = true,
        )
        val ok = r as LlmResult.Ok
        val call = ToolParser.parse(ok.text)
        // the model's open/search must point at what he asked for (never LinkedIn when he said WhatsApp)
        if (call != null) return runTool(Intents.checkOpen(call, userText, earlier), env, ok.endpoint, note, clock, runner)
        val text = Guard.clean(ok.text.trim(), toolRan = false, userText = userText, caps = caps)
        return ChatTurn(text, null, note, ok.endpoint)
    }

    fun runTool(
        call: ToolCall, env: ToolEnv, via: String?, note: String?, clock: () -> Long = System::currentTimeMillis,
        runner: (ToolCall) -> com.loki.agent.brain.tools.ToolResult = { ToolRunner.run(it, env) },
    ): ChatTurn {
        val res = runner(call)
        val log = ToolLog(call.pretty(), res.ok, res.status, res.detail, res.undo, clock(), res.image, res.lines, res.card)
        // belt and braces: no tool reply may claim an order, payment or booking
        val reply = if (Guard.claimsFinal(res.reply)) Guard.NOT_FINAL else res.reply
        return ChatTurn(reply, log, note, via ?: "tool")
    }
}
