package com.loki.agent.brain.tools

import java.time.LocalDateTime

/**
 * Catches the obvious requests without asking the model, so "remind me to X at 10" works the same
 * every time, even with a small offline model. Only clear patterns; everything else goes to the model.
 */
object Intents {
    private val TIME = """(\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm|a\.m\.|p\.m\.)?)"""
    private val DAY = """(today|tonight|tomorrow|tmrw|on\s+\w+|\d{4}-\d{2}-\d{2})"""
    private val R1 = Regex("""^(?:please\s+)?(?:can you\s+)?remind me\s+(?:to\s+)?(.+?)\s+(?:$DAY\s+)?at\s+$TIME(?:\s+$DAY)?[.!?]?$""", RegexOption.IGNORE_CASE)
    private val R2 = Regex("""^(?:please\s+)?(?:can you\s+)?remind me\s+(?:$DAY\s+)?at\s+$TIME(?:\s+$DAY)?\s+(?:to\s+)?(.+?)[.!?]?$""", RegexOption.IGNORE_CASE)
    private val AGENDA = Regex("""^(?:what'?s|what is|whats)\s+(?:on\s+)?(?:my\s+)?(?:schedule|agenda|plan)?\s*(?:for\s+)?(today|tomorrow)\??$""", RegexOption.IGNORE_CASE)
    private val JOBS = Regex("""\b(job|internship|application)s?\b.*\b(update|alert|news)s?\b|\bany (interview|shortlist|offer)s?\b""", RegexOption.IGNORE_CASE)

    fun guess(text: String, now: LocalDateTime): ToolCall? {
        val t = text.trim().replace(Regex("\\s+"), " ")
        R1.find(t)?.let { m ->
            val day = m.groupValues[2].ifBlank { m.groupValues[4] }
            return reminder(m.groupValues[1], m.groupValues[3], day)
        }
        R2.find(t)?.let { m ->
            val day = m.groupValues[1].ifBlank { m.groupValues[3] }
            return reminder(m.groupValues[4], m.groupValues[2], day)
        }
        AGENDA.find(t)?.let { return ToolCall("read_agenda", mapOf("date" to it.groupValues[1].lowercase())) }
        if (t.length < 80 && JOBS.containsMatchIn(t)) return ToolCall("list_jobs", mapOf("days" to "7"))
        return null
    }

    private fun reminder(what: String, time: String, day: String): ToolCall {
        val tonight = day.trim().equals("tonight", ignoreCase = true)
        val d = day.lowercase().removePrefix("on ").trim().let { if (it == "tonight") "today" else it }
        val args = linkedMapOf<String, String>()
        if (d.isNotEmpty()) args["date"] = d
        // "tonight at 8" means 20:00
        val bare = Regex("""^(\d{1,2})(?:[:.]\d{2})?$""").find(time.trim())
        args["time"] = if (tonight && bare != null && bare.groupValues[1].toInt() in 1..11) time.trim() + " pm" else time.trim()
        args["text"] = what.trim().replaceFirstChar { it.uppercase() }
        return ToolCall("add_reminder", args)
    }
}
