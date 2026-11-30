package com.loki.agent.bots

import com.loki.agent.brain.ChatCore
import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.ChatTurn
import com.loki.agent.brain.LlmResult
import com.loki.agent.brain.tools.Guard
import com.loki.agent.brain.tools.ToolCall
import com.loki.agent.brain.tools.ToolEnv
import com.loki.agent.brain.tools.ToolResult
import com.loki.agent.brain.tools.ToolRunner
import java.time.ZoneId

/** Which tools a bot may touch. */
object BotScope {
    const val GAME = "game_session"
    val KNOWN: Set<String> get() = (ToolRunner.ALL + Bot.HANDOFF + GAME).toSet()

    fun clean(tools: Set<String>, main: Boolean): Set<String> =
        tools.filter { it in KNOWN && (main || it != Bot.HANDOFF) }.toSet()

    /** The main bot with no list set gets every chat tool plus handoff. Others get exactly their list. */
    fun effective(bot: Bot): Set<String> =
        if (bot.main && bot.tools.isEmpty()) (ToolRunner.ALL + Bot.HANDOFF).toSet() else clean(bot.tools, bot.main)

    fun allowed(bot: Bot, tool: String) = tool in effective(bot)
}

/** Builds the extra prompt lines for a bot (the handoff list for the main bot). */
object BotPrompt {
    fun handoffSpec(main: Bot, others: List<Bot>): String {
        if (!BotScope.allowed(main, Bot.HANDOFF)) return ""
        val list = others.filter { !it.main && it.enabled }
        if (list.isEmpty()) return ""
        return "handoff(bot, task)  - give a task to another bot and get its answer. Bots: " +
            list.joinToString("; ") { "${it.id} (${it.name}: ${it.persona.take(60)})" }
    }
}

/**
 * Runs chat turns for any bot. Same safety rules as the main chat for every bot:
 * tool whitelist per bot, daily action cap, everything written to the audit log, and the
 * guards (no fake "done", no ordered/paid/booked) because it all goes through ChatCore.
 */
class BotRunner(
    private val store: BotStore,
    private val env: ToolEnv,
    private val zone: ZoneId,
    /** model call for a bot (its own provider/model choice) */
    private val llmFor: (Bot) -> (List<ChatMsg>) -> LlmResult,
    /** system prompt for a bot */
    private val systemFor: (Bot) -> String,
    /** runs a game session for the Game Session bot; null = not available here */
    private val game: ((Bot, Map<String, String>) -> ToolResult)? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object { const val MAX_DEPTH = 1 }

    /** [history] = the conversation to send (defaults to the bot's own saved chat plus this message). */
    fun respond(bot: Bot, userText: String, depth: Int = 0, saveHistory: Boolean = true, history: List<ChatMsg>? = null): ChatTurn {
        val history = history ?: (store.history(bot.id) + ChatMsg("user", userText))
        // memory: durable facts he mentions are kept on the phone; the relevant ones, a summary of older
        // turns and any unfinished request go with the last 20 turns to whichever model answers
        if (saveHistory) com.loki.agent.brain.ChatMemory.extract(userText).forEach { store.remember(bot.id, it) }
        val facts = com.loki.agent.brain.ChatMemory.recall(store.memory(bot.id), userText)
        val summary = com.loki.agent.brain.ChatMemory.summarize(com.loki.agent.brain.ChatMemory.older(history))
        val system = systemFor(bot) + com.loki.agent.brain.ChatMemory.block(summary, facts, com.loki.agent.brain.Recover.pending(clock()))
        val turn = ChatCore.respond(userText, com.loki.agent.brain.ChatMemory.window(history), system, env, llmFor(bot), clock) { call -> tool(bot, call, depth) }
        if (saveHistory) store.appendHistory(bot.id, ChatMsg("user", userText), ChatMsg("assistant", turn.reply))
        return turn
    }

    /** One tool call from [bot]: scope, cap, run, audit. */
    fun tool(bot: Bot, call: ToolCall, depth: Int = 0): ToolResult {
        if (!BotScope.allowed(bot, call.name)) {
            store.audit(AuditEntry(clock(), bot.id, call.name, false, "not allowed", counted = false))
            return ToolResult(false, "NOT ALLOWED · ${call.name}",
                "${bot.name} isn't allowed to use ${call.name}. You can change its tools on the Bots screen.")
        }
        val used = store.usedToday(bot.id, zone)
        if (used >= bot.dailyCap) {
            store.audit(AuditEntry(clock(), bot.id, call.name, false, "daily cap", counted = false))
            return ToolResult(false, "CAP · ${bot.dailyCap}/day reached",
                "${bot.name} has used its ${bot.dailyCap} actions for today, so I didn't run ${call.name}. Raise the cap on the Bots screen if you need more.")
        }
        val res = when (call.name) {
            Bot.HANDOFF -> handoff(bot, call, depth)
            BotScope.GAME -> game?.invoke(bot, call.args) ?: ToolResult(false, "NOT AVAILABLE · game sessions", "Game sessions aren't available here.")
            // the browser agent thinks with this bot's own model
            "browser_task" -> ToolRunner.run(call, object : ToolEnv by env {
                override val think: ((List<ChatMsg>) -> String?) = { m -> (llmFor(bot)(m) as? com.loki.agent.brain.LlmResult.Ok)?.text }
            })
            else -> ToolRunner.run(call, env)
        }
        // final safety net, same as the main chat
        val safe = if (Guard.claimsFinal(res.reply)) res.copy(reply = Guard.NOT_FINAL) else res
        store.audit(AuditEntry(clock(), bot.id, call.name, safe.ok, safe.status.take(80)))
        return safe
    }

    private fun handoff(from: Bot, call: ToolCall, depth: Int): ToolResult {
        if (depth >= MAX_DEPTH) return ToolResult(false, "NO · nested handoff", "Bots can't pass a task on again; I stopped here.")
        val key = call.args["bot"]?.trim()?.lowercase() ?: ""
        val task = call.args["task"]?.trim()?.takeIf { it.isNotEmpty() } ?: return ToolResult(false, "BAD ARGS · task", "I didn't catch the task to hand off.")
        val target = store.all().firstOrNull { it.id == key || it.name.lowercase() == key }
            ?: return ToolResult(false, "NO BOT · $key", "There's no bot called \"$key\".")
        if (target.id == from.id || target.main) return ToolResult(false, "NO · self", "A bot can't hand a task to itself.")
        if (!target.enabled) return ToolResult(false, "OFF · ${target.name}", "${target.name} is switched off.")
        val turn = respond(target, "[task from ${from.name}] $task", depth + 1)
        val ok = !turn.failed && (turn.tool?.ok ?: true)
        val lines = buildList {
            turn.tool?.let { add("${target.name} › ${it.call} · ${if (it.ok) "✓" else "✕"} ${it.status}") }
            addAll(turn.tool?.lines ?: emptyList())
        }
        return ToolResult(ok, "HANDOFF · ${target.name}${if (ok) "" else " · failed"}", "${target.name}: ${turn.reply}",
            detail = turn.tool?.detail, lines = lines, card = turn.tool?.card, undo = turn.tool?.undo)
    }

    /** Scheduled run: the bot's task as if he typed it. Returns null when nothing was due. */
    fun runScheduled(now: Long): List<Pair<Bot, ChatTurn>> {
        val due = BotScheduler.due(store.all(), store.lastRuns(), now, zone)
        return due.map { b ->
            store.markRun(b.id, now)
            b to respond(b, b.task.ifBlank { "Do your scheduled check and report briefly." })
        }
    }
}
