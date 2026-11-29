package com.loki.agent.brain.tools

import org.json.JSONObject

/** One tool request from the model, e.g. {"tool":"add_reminder","args":{"time":"10:00","text":"..."}}. */
data class ToolCall(val name: String, val args: Map<String, String>) {
    /** How it shows in the chat log: > add_reminder(date="2026-12-01", time="10:00", text="...") */
    fun pretty(): String = "> $name(" + args.entries.joinToString(", ") { "${it.key}=\"${it.value.take(60)}\"" } + ")"
}

object ToolParser {
    private val KEYS = listOf("tool", "name", "action", "function")

    /**
     * Finds a tool call in a model reply. Small models wrap JSON in ```json fences or add a line
     * before it, so this looks for the first {...} that parses and has a tool name. Anything else
     * (plain text answers) returns null.
     */
    fun parse(text: String): ToolCall? {
        val t = text.trim()
        var start = t.indexOf('{')
        while (start >= 0) {
            val end = matchingBrace(t, start)
            if (end < 0) return null
            val obj = try { JSONObject(t.substring(start, end + 1)) } catch (e: Exception) { null }
            if (obj != null) {
                val name = KEYS.firstNotNullOfOrNull { k -> obj.optString(k).takeIf { it.isNotBlank() } }
                if (name != null) return ToolCall(name.trim().lowercase(), argsOf(obj))
            }
            start = t.indexOf('{', start + 1)
        }
        return null
    }

    private fun argsOf(obj: JSONObject): Map<String, String> {
        val a = obj.optJSONObject("args") ?: obj.optJSONObject("arguments") ?: obj.optJSONObject("parameters")
        val src = a ?: obj
        val out = linkedMapOf<String, String>()
        for (k in src.keys()) {
            if (a == null && k in KEYS) continue
            val v = src.opt(k)
            if (v != null && v != JSONObject.NULL && v !is JSONObject) out[k.lowercase()] = v.toString().trim()
        }
        return out
    }

    /** Index of the brace that closes the one at [open], skipping braces inside strings. */
    private fun matchingBrace(s: String, open: Int): Int {
        var depth = 0; var inStr = false; var esc = false
        for (i in open until s.length) {
            val c = s[i]
            if (inStr) { if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false; continue }
            when (c) { '"' -> inStr = true; '{' -> depth++; '}' -> { depth--; if (depth == 0) return i } }
        }
        return -1
    }
}
