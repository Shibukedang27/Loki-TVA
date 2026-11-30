package com.loki.agent.brain

import com.loki.agent.brain.tools.FinanceNote
import com.loki.agent.brain.tools.Guard
import com.loki.agent.brain.tools.Intents
import com.loki.agent.brain.tools.ToolCall
import com.loki.agent.brain.tools.ToolEnv
import com.loki.agent.brain.tools.ToolParser
import com.loki.agent.brain.tools.ToolRunner
import com.loki.agent.brain.tools.Undo

/**
 * The last task he gave (a tool call and how it ended), so "redo the task" / "try again" / "do it in
 * background" re-runs it instead of starting a new chat. [store] keeps it across app restarts.
 */
object LastTask {
    data class Entry(val call: ToolCall, val ok: Boolean, val sent: Boolean, val status: String)
    interface Store { fun save(json: String?); fun load(): String? }
    @Volatile var store: Store? = null
    @Volatile private var mem: Entry? = null
    /** Tools that count as a task worth redoing (not reminders or lookups). */
    val TASKS = setOf("whatsapp_message", "browser_task", "web_search", "open_url", "open_site")
    val SENDS = setOf("whatsapp_message")
    private val REDO = Regex("""\b(?:re-?do|retry|re-?try|try (?:it |that |this )?again|do (?:it|that|this) again|one more time|run it again|repeat (?:it|that|the task))\b|\b(?:do|run|try|send) (?:it|that|this|the task)\s+(?:in (?:the )?background|in your browser|yourself|by yourself|silently)\b|^\W*(?:just\s+)?(?:do it\s+)?in (?:the )?background\W*$""", RegexOption.IGNORE_CASE)
    val BACKGROUND = Regex("""\b(background|don'?t open|dont open|do not open|don'?t show|without opening)\b""", RegexOption.IGNORE_CASE)

    fun isRedo(text: String): Boolean {
        val t = text.trim()
        return t.length <= 160 && REDO.containsMatchIn(t)
    }

    fun remember(call: ToolCall, res: com.loki.agent.brain.tools.ToolResult) {
        if (call.name !in TASKS) return
        val e = Entry(call, res.ok, res.sent, res.status)
        mem = e
        try {
            store?.save(org.json.JSONObject().put("name", call.name).put("args", org.json.JSONObject(call.args as Map<*, *>))
                .put("ok", e.ok).put("sent", e.sent).put("status", e.status).toString())
        } catch (x: Exception) { }
    }

    fun get(): Entry? {
        mem?.let { return it }
        return try {
            val o = org.json.JSONObject(store?.load() ?: return null)
            val a = o.getJSONObject("args")
            Entry(ToolCall(o.getString("name"), a.keys().asSequence().associateWith { a.getString(it) }), o.optBoolean("ok"), o.optBoolean("sent"), o.optString("status"))
                .also { mem = it }
        } catch (x: Exception) { null }
    }

    fun clear() { mem = null; try { store?.save(null) } catch (x: Exception) { } }
    /** Forgets the in-memory copy only (what an app restart does); [get] reads the store again. */
    fun reload() { mem = null }
}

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
    /** "Open browser" button: he can look at Loki's hidden browser if he wants. */
    val showBrowser: Boolean = false,
)

data class ChatTurn(
    val reply: String, val tool: ToolLog?, val note: String?, val via: String?, val failed: Boolean = false,
    /** A question waiting for his yes ("Send "hi" to Rahul?"): the chat shows Send it / Cancel. */
    val confirm: String? = null,
    /** A permission to ask for ("contacts"). */
    val ask: String? = null,
    /** He asked to see the browser ("open your browser"): the screen opens it. Never set by a task. */
    val openBrowser: Boolean = false,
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
        val t = respond0(userText, history, system, env, llm, clock, runner0)
        // what the owner likes to be called, in place of Loki's default "boss"
        return t.copy(reply = com.loki.agent.profile.Boss.p.address(t.reply))
    }

    private fun respond0(
        userText: String,
        history: List<ChatMsg>,
        system: String,
        env: ToolEnv,
        llm: (List<ChatMsg>) -> LlmResult,
        clock: () -> Long,
        runner0: ((ToolCall) -> com.loki.agent.brain.tools.ToolResult)?,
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
        // "gmail" after "which site?": finishes the earlier request instead of starting over
        Recover.complete(userText, clock())?.let { return runTool(it, env, null, note, clock, runner) }
        Intents.guess(userText, env.now)?.let { return runTool(it, env, null, note, clock, runner) }
        // "redo the task", "try again", "do it in background": the last task again, not a new chat
        if (Intents.message(userText) == null && LastTask.isRedo(userText)) return redo(userText, env, note, clock, runner)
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
        // the model can't put the browser on his screen; only his own words can (see Intents.route)
        // the model re-issuing a message that already went (copied from earlier in the chat) never re-sends by itself
        if (call != null && call.name in LastTask.SENDS) LastTask.get()?.let { last ->
            if (last.call == call && (last.sent || last.ok) && Intents.message(userText) == null) {
                val p = com.loki.agent.brain.tools.Pending("Send this again: ${call.pretty().take(80)}?") { runner(call).also { LastTask.remember(call, it) } }
                pending = p to clock()
                return ChatTurn("That message already went earlier, so I didn't send it again. Want me to send it once more?", null, note, ok.endpoint, confirm = p.question)
            }
        }
        if (call != null) {
            val c0 = Intents.checkOpen(if (call.name == "show_browser") ToolCall("show_browser", emptyMap()) else call, userText, earlier)
            // missing args: fill them from what he said before running; retry once on BAD ARGS; then keep the request
            val c = Recover.fill(call, userText, earlier) ?: c0
            var res = runner(c)
            var ran = c
            if (Recover.isBadArgs(res.status)) Recover.fill(c, userText, earlier)?.takeIf { it != c }?.let { ran = it; res = runner(it) }
            if (Recover.isBadArgs(res.status)) Recover.remember(userText, ran, clock()) else Recover.clear()
            LastTask.remember(ran, res)
            return finish(ran, res, ok.endpoint, note, clock)
        }
        val text = Guard.clean(ok.text.trim(), toolRan = false, userText = userText, caps = caps)
        return ChatTurn(text, null, note, ok.endpoint)
    }

    fun runTool(
        call: ToolCall, env: ToolEnv, via: String?, note: String?, clock: () -> Long = System::currentTimeMillis,
        runner: (ToolCall) -> com.loki.agent.brain.tools.ToolResult = { ToolRunner.run(it, env) },
    ): ChatTurn {
        val res = runner(call)
        LastTask.remember(call, res)
        return finish(call, res, via, note, clock)
    }

    private fun redo(userText: String, env: ToolEnv, note: String?, clock: () -> Long,
                     runner: (ToolCall) -> com.loki.agent.brain.tools.ToolResult): ChatTurn {
        val last = LastTask.get() ?: return ChatTurn("There's nothing to redo yet, boss. Tell me the task and I'll do it in my browser in the background.", null, note, "rule")
        val bg = if (LastTask.BACKGROUND.containsMatchIn(userText)) "Everything already runs in my hidden browser in the background now; nothing opens on your screen. " else ""
        if (last.sent || last.status.startsWith("QUEUED") || (last.ok && last.call.name in LastTask.SENDS)) {
            // it already went: sending again needs his yes, in any mode
            val p = com.loki.agent.brain.tools.Pending("Do it again: ${last.call.pretty().take(80)}?") { runner(last.call).also { LastTask.remember(last.call, it) } }
            pending = p to clock()
            return ChatTurn("${bg}That one already went through (${last.status}). Do it again anyway?", null, note, "rule", confirm = p.question)
        }
        val turn = runTool(last.call, env, null, note, clock, runner)
        return if (bg.isEmpty()) turn else turn.copy(reply = bg + turn.reply)
    }

    /** Turns a tool result into the chat line; remembers a pending yes; never lets "sent" through unless it was. */
    fun finish(call: ToolCall, res: com.loki.agent.brain.tools.ToolResult, via: String?, note: String?, clock: () -> Long): ChatTurn {
        val log = ToolLog(call.pretty(), res.ok, res.status, res.detail, res.undo, clock(), res.image, res.lines, res.card, res.showBrowser || res.openBrowser)
        if (res.pending != null) pending = res.pending to clock()
        // belt and braces: no tool reply may claim an order, payment or booking, or a send that didn't happen
        val reply = when {
            Guard.claimsFinal(res.reply) -> Guard.NOT_FINAL
            !res.sent && Guard.claimsSent(res.reply) -> Guard.NOT_SENT
            else -> res.reply
        }
        return ChatTurn(reply, log, note, via ?: "tool", confirm = res.pending?.question, ask = res.ask, openBrowser = res.openBrowser && call.args["by"] == "him")
    }
}
