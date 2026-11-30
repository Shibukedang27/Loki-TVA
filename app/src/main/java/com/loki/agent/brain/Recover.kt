package com.loki.agent.brain

import com.loki.agent.brain.tools.Targets
import com.loki.agent.brain.tools.ToolCall

/**
 * Fixes tool calls the model sent with missing args ("open_url()" with no url) from what he said,
 * and keeps the request he made so a short follow-up ("gmail") finishes it instead of starting over.
 */
object Recover {
    data class PendingTask(val text: String, val tool: String, val missing: String, val at: Long)
    interface Store { fun save(json: String?); fun load(): String? }
    @Volatile var store: Store? = null
    @Volatile private var mem: PendingTask? = null
    const val TTL_MS = 30 * 60_000L

    private val OPEN_ONLY = Regex("""^\W*(?:please\s+)?(?:can you\s+)?(?:open|launch|go to|show me|load)\s+(?:my\s+|the\s+)?[\w .-]{1,30}?\W*$""", RegexOption.IGNORE_CASE)
    private val URL_TOOLS = setOf("open_url", "open_site", "open_app")

    /** The site for [text]: a link, or a known name (gmail, whatsapp, linkedin, ...). */
    fun site(text: String): String? = Targets.url(text) ?: Targets.find(text)?.web

    private fun missing(call: ToolCall): String? = when (call.name) {
        "open_url" -> if ((call.args["url"] ?: call.args["site"] ?: call.args["link"]).isNullOrBlank()) "url" else null
        "open_site" -> if (call.args["site"].isNullOrBlank()) "site" else null
        "browser_task" -> if ((call.args["goal"] ?: call.args["task"] ?: call.args["text"]).isNullOrBlank()) "goal" else null
        else -> null
    }

    /**
     * [call] with its missing args filled from [userText] (then [earlier] messages), or null if nothing
     * could be filled. A real task on a site ("analyze my mails") becomes a browser_task there.
     */
    fun fill(call: ToolCall, userText: String, earlier: List<String> = emptyList()): ToolCall? {
        val m = missing(call) ?: return null
        if (m == "goal") return userText.trim().takeIf { it.isNotEmpty() }?.let { ToolCall("browser_task", call.args + ("goal" to it)) }
        val url = (listOf(userText) + earlier.reversed()).firstNotNullOfOrNull { site(it) } ?: return null
        return asTask(userText, url) ?: ToolCall("open_url", mapOf("url" to url))
    }

    /** "analyze my mails and suggest how to clean them" + gmail -> a browser task on Gmail, not just opening it. */
    fun asTask(text: String, url: String): ToolCall? {
        val t = text.trim()
        if (t.isEmpty() || OPEN_ONLY.matches(t) || t.split(Regex("\\s+")).size < 3) return null
        return ToolCall("browser_task", mapOf("goal" to t, "url" to url))
    }

    fun isBadArgs(status: String) = status.startsWith("BAD ARGS")

    fun remember(text: String, call: ToolCall, now: Long) {
        val p = PendingTask(text.trim(), call.name, missing(call) ?: "url", now)
        mem = p
        try { store?.save(org.json.JSONObject().put("text", p.text).put("tool", p.tool).put("missing", p.missing).put("at", p.at).toString()) } catch (e: Exception) {}
    }

    fun pending(now: Long): PendingTask? {
        val p = mem ?: try {
            store?.load()?.let { org.json.JSONObject(it) }?.let { o -> PendingTask(o.getString("text"), o.getString("tool"), o.optString("missing"), o.getLong("at")) }
        } catch (e: Exception) { null }
        return p?.takeIf { now - it.at < TTL_MS }
    }

    fun clear() { mem = null; try { store?.save(null) } catch (e: Exception) {} }

    /** His short answer to "which site?" finishing the earlier request. Null when it isn't an answer to it. */
    fun complete(userText: String, now: Long): ToolCall? {
        val p = pending(now) ?: return null
        val t = userText.trim()
        if (t.split(Regex("\\s+")).size > 6) return null
        val url = site(t) ?: return null
        clear()
        return asTask(p.text, url) ?: ToolCall("open_url", mapOf("url" to url))
    }
}
