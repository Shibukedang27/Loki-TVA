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

data class ChatTurn(
    val reply: String, val tool: ToolLog?, val note: String?, val via: String?, val failed: Boolean = false,
    /** A question waiting for his yes ("Send "hi" to Mithilesh?"): the chat shows Send it / Cancel. */
    val confirm: String? = null,
    /** A permission to ask for ("contacts"). */
    val ask: String? = null,
)

/**
 * One chat turn, without any Android parts so it can be tested:
 * 1. obvious requests ("remind me to X at 10") go straight to a tool,
 * 2. otherwise the model answers; if it answers with a tool call, the tool runs,
 * 3. "done" only comes from a tool that really worked; plain answers that claim actions are replaced,
 * 4. money questions get the not-financial-advice note.
 */
object ChatCore {
    /** One action waiting for his yes, with when it was asked. Expires after 5 minutes. */
    @Volatile var pending: Pair<com.loki.agent.brain.tools.Pending, Long>? = null
    private const val PENDING_MS = 5 * 60_000L
    private val YES = Regex("""^(?:yes|y|yeah|yea|yep|yup|ok|okay|sure|send|send it|go|go ahead|do it|haan|ha|han|confirm|yes send|yes send it|send it boss)(?:[\s,]+(?:boss|mate|bro|please|pls|it|now|send it))*[\s.!]*$""", RegexOption.IGNORE_CASE)
    private val NO = Regex("""^(?:no|n|nope|nah|cancel|stop|don'?t|dont|wait|leave it|not now|abort)(?:[\s,]+(?:boss|mate|bro|please|it|send|now))*[\s.!]*$""", RegexOption.IGNORE_CASE)

    fun respond(
        userText: String,
        history: List<ChatMsg>,
        system: String,
        env: ToolEnv,
        llm: (List<ChatMsg>) -> LlmResult,
        clock: () -> Long = System::currentTimeMillis,
        runner0: ((ToolCall) -> com.loki.agent.brain.tools.ToolResult)? = null,
    ): ChatTurn {
        // the browser agent thinks with the same model the chat uses
        val env = if (env.think != null) env else object : ToolEnv by env {
            override val think: ((List<ChatMsg>) -> String?) = { m -> (llm(m) as? LlmResult.Ok)?.text }
        }
        val runner: (ToolCall) -> com.loki.agent.brain.tools.ToolResult = runner0 ?: { ToolRunner.run(it, env) }
        val note = if (FinanceNote.applies(userText)) FinanceNote.NOTE else null
        // his answer to "Send it, boss?"
        pending?.let { (p, at) ->
            pending = null
            if (clock() - at < PENDING_MS) {
                if (YES.matches(userText.trim())) {
                    val res = p.run()
                    return finish(ToolCall("confirm", mapOf("yes" to p.question)), res, null, note, clock)
                }
                if (NO.matches(userText.trim())) return ChatTurn("Okay boss, cancelled. Nothing was sent.",
                    ToolLog("> confirm(no=\"${p.question.take(50)}\")", true, "CANCELLED · nothing sent", null, null, clock()), note, "rule")
            }
        }
        Intents.guess(userText, env.now)?.let { return runTool(it, env, null, note, clock, runner) }
        // "open whatsapp", "check it in your browser", "can you see my whatsapp": decided here, not by the model
        val earlier = history.filter { it.role == "user" }.map { it.content }.dropLast(1).takeLast(6)
        val caps = env.caps
        when (val r = Intents.route(userText, earlier, caps)) {
            is Intents.Route.Call -> return runTool(r.call, env, null, note, clock, runner)
            is Intents.Route.Say -> return ChatTurn(r.text, null, note, "rule")
            null -> {}
        }
        // food, rides, payments, shopping: no tool exists, so don't even let the model try to act it out
        if (Guard.outOfScope(userText)) return ChatTurn(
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
    ): ChatTurn = finish(call, runner(call), via, note, clock)

    /** Turns a tool result into the chat line; remembers a pending yes; never lets "sent" through unless it was. */
    fun finish(call: ToolCall, res: com.loki.agent.brain.tools.ToolResult, via: String?, note: String?, clock: () -> Long): ChatTurn {
        val log = ToolLog(call.pretty(), res.ok, res.status, res.detail, res.undo, clock(), res.image, res.lines, res.card)
        if (res.pending != null) pending = res.pending to clock()
        // belt and braces: no tool reply may claim an order, payment or booking, or a send that didn't happen
        val reply = when {
            Guard.claimsFinal(res.reply) -> Guard.NOT_FINAL
            !res.sent && Guard.claimsSent(res.reply) -> Guard.NOT_SENT
            else -> res.reply
        }
        return ChatTurn(reply, log, note, via ?: "tool", confirm = res.pending?.question, ask = res.ask)
    }
}
