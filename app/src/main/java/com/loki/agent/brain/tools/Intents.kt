package com.loki.agent.brain.tools

import com.loki.agent.apps.AppId
import com.loki.agent.apps.AppKind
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

    private val STORE = "(amazon|blinkit|zepto|instamart|swiggy instamart|swiggy|zomato)"
    private val ORDER = Regex("""^(?:hey\s+)?(?:loki[,\s]+)?(?:please\s+)?(?:can you\s+|could you\s+)?(?:order|get|buy)\s+(?:me\s+|us\s+)?(?:an?\s+|some\s+)?(.+?)(?:\s+(?:from|on|via|in)\s+$STORE)?[.!?]?$""", RegexOption.IGNORE_CASE)
    private val COMPARE = Regex("""^(?:please\s+)?(?:compare\s+(?:the\s+)?prices?\s+(?:of|for)\s+|(?:where is |what's |whats )?(?:the\s+)?(?:cheapest|best price (?:of|for))\s+)(.+?)[?.!]?$""", RegexOption.IGNORE_CASE)
    private val RIDE = Regex("""^(?:please\s+)?(?:can you\s+)?(?:book|get|call|find)\s+(?:me\s+)?(?:an?\s+)?(cab|taxi|auto|bike|ride|uber|ola|rapido|uber go|mini|sedan)\s+to\s+(.+?)(?:\s+(?:on|via|with)\s+(uber|ola|rapido))?[.!?]?$""", RegexOption.IGNORE_CASE)
    private val FARES = Regex("""^(?:how much (?:is|for) (?:an?\s+)?(?:cab|auto|bike|ride|uber|ola|rapido)\s+to|(?:cab|ride|auto)\s+(?:fares?|prices?)\s+to)\s+(.+?)\??$""", RegexOption.IGNORE_CASE)
    private val NAV = Regex("""^(?:please\s+)?(?:navigate|take me|directions|drive me)\s+to\s+(.+?)(?:\s+(?:by|on)\s+(walk|walking|bike|cycle|two-wheeler|scooter|car))?[.!?]?$""", RegexOption.IGNORE_CASE)
    private val ETA_Q = Regex("""^(?:how long|how far|eta)\s+(?:to|will it take to (?:get|reach) to|is it to|to reach)\s+(.+?)\??$""", RegexOption.IGNORE_CASE)
    private val PLACES = Regex("""^(?:find|show|search)\s+(?:me\s+)?(?:some\s+|a\s+)?(.+?)\s+(?:near me|nearby|around here|close by)[?.!]?$""", RegexOption.IGNORE_CASE)
    private val FOODY = Regex("""\b(pizza|burger|biryani|dosa|idli|momos|noodles|pasta|sandwich|rolls?|shawarma|paneer|chicken|thali|dinner|lunch|breakfast|food|meal|cake|ice cream|coffee|tea|juice|fries|wrap|kebab|tikka)\b""", RegexOption.IGNORE_CASE)

    /** App requests ("order me a pizza", "book a cab to X") when those apps are switched on. */
    private fun appGuess(t: String, apps: Set<AppId>): ToolCall? {
        if (apps.isEmpty()) return null
        fun on(k: AppKind) = apps.any { it.kind == k }
        NAV.find(t)?.let { if (on(AppKind.MAPS)) return ToolCall("navigate", buildMap { put("to", it.groupValues[1]); if (it.groupValues[2].isNotEmpty()) put("mode", it.groupValues[2]) }) }
        ETA_Q.find(t)?.let { if (on(AppKind.MAPS)) return ToolCall("eta", mapOf("to" to it.groupValues[1])) }
        PLACES.find(t)?.let { if (on(AppKind.MAPS)) return ToolCall("find_places", mapOf("query" to it.groupValues[1])) }
        RIDE.find(t)?.let { m ->
            if (!on(AppKind.RIDE)) return null
            val kind = m.groupValues[1].lowercase()
            val app = AppId.find(m.groupValues[3]) ?: AppId.find(kind)?.takeIf { it.kind == AppKind.RIDE }
            val type = kind.takeIf { it in setOf("auto", "bike", "mini", "sedan", "uber go") }
            return if (app != null) ToolCall("book_ride_prepare", buildMap { put("app", app.name.lowercase()); put("to", m.groupValues[2]); type?.let { put("type", it) } })
            else ToolCall("ride_quote", buildMap { put("to", m.groupValues[2]); type?.let { put("type", it) } })
        }
        FARES.find(t)?.let { if (on(AppKind.RIDE)) return ToolCall("ride_quote", mapOf("to" to it.groupValues[1])) }
        COMPARE.find(t)?.let { if (on(AppKind.QUICK) || on(AppKind.SHOP)) return ToolCall("compare_prices", mapOf("query" to it.groupValues[1])) }
        ORDER.find(t)?.let { m ->
            val what = m.groupValues[1].trim(); val store = AppId.find(m.groupValues[2])
            if (what.split(' ').size > 8) return null
            return when {
                store != null && store.kind == AppKind.FOOD && store in apps -> ToolCall("food_search", mapOf("query" to what, "app" to store.name.lowercase()))
                store != null && store in apps -> ToolCall("search_products", mapOf("query" to what, "store" to store.name.lowercase()))
                store == null && FOODY.containsMatchIn(what) && on(AppKind.FOOD) -> ToolCall("food_search", mapOf("query" to what))
                store == null && on(AppKind.QUICK) -> ToolCall("search_products", mapOf("query" to what))
                store == null && on(AppKind.SHOP) -> ToolCall("search_products", mapOf("query" to what, "store" to "amazon"))
                else -> null
            }
        }
        return null
    }

    fun guess(text: String, now: LocalDateTime, apps: Set<AppId> = emptySet()): ToolCall? {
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
        return appGuess(t, apps)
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
