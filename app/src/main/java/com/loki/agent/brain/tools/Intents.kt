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

    // ---- opening apps and sites, decided here so a small model can't pick the wrong one ----

    /** What [route] decided: run a tool, or say something plain without asking the model. */
    sealed class Route {
        data class Call(val call: ToolCall) : Route()
        data class Say(val text: String) : Route()
    }

    private val FILLER = Regex("""\b(mate|bro|bruh|boss|loki|please|pls|plz|yaar|dude|buddy|man|sir|hey|hi|ok|okay|just|quickly|now)\b""")
    private val BROWSER = Regex("""\b(browser|chrome|online|internet|on the web|in the web|website|web version|loki browser)\b""")
    private val BROWSER_WORDS = Regex("""\b(in|on|using|with|via|from)?\s*(your|the|my|loki'?s?)?\s*(loki browser|browser|chrome|internet|web version|website|online|web)\b""")
    private val LOOK = Regex("""\b(open|check|go to|goto|visit|load|show|pull up|look|search|browse|see|use|try|find)\b""")
    private val ABILITY = Regex("""^(?:can|could|will|do|are|r) (?:you|u) (?:able to |even |actually )*(see|read|check|access|view|look at|look into|get into|open|watch|monitor)\s+(?:into |in |at )?(?:my |the |our )?(.+?)$""")
    private val OPEN = Regex("""^(?:can you |could you |will you |would you |go |)(?:open|launch|start|pull up|bring up|go to|goto|visit|take me to)(?: up)?\s+(?:the |my |up )?(.+?)(?:\s+app)?(?:\s+(?:on|in) (?:my|the) phone|\s+for me)?$""")
    private val CHECK_APP = Regex("""^(?:check|see|show me)\s+(?:my |the )?(.+?)(?:\s+(?:messages|msgs|chats|inbox|notifications|feed))?$""")
    private val SEARCH = Regex("""^(?:can you |could you )?(?:search|google|look up|lookup|search up)(?: for| about)?\s+(.+?)(?:\s+(?:on|in|using) (?:google|the web|the internet|your browser|the browser|browser))?$""")
    private val DIAL = Regex("""^(?:call|dial|ring|phone)\s+(\+?[\d][\d\s-]{5,17}\d)$""")

    private fun tidy(text: String) = text.lowercase().replace(Regex("""[!?,;"“”]"""), " ").replace(FILLER, " ")
        .replace(Regex("\\s+"), " ").trim().trimEnd('.')

    /**
     * "check whatsapp in your browser", "open youtube", "can you see my whatsapp", "search X".
     * [earlier] = his earlier messages, newest last: "check in your browser" means the thing he just talked about.
     */
    fun route(text: String, earlier: List<String> = emptyList(), caps: Caps = Caps()): Route? {
        val t = tidy(text)
        if (t.isEmpty() || t.length > 140 || Regex("""\b(and then|then|after that)\b""").containsMatchIn(t)) return null
        val target = Targets.find(t)
        val url = Targets.url(t)

        DIAL.find(t)?.let { return Route.Call(ToolCall("dial", mapOf("number" to it.groupValues[1].filter { c -> c.isDigit() || c == '+' }))) }

        ABILITY.find(t)?.let { m ->
            val what = m.groupValues[2]
            val tg = Targets.find(what)
            if (tg != null && !BROWSER.containsMatchIn(t)) {
                return if (m.groupValues[1] == "open") Route.Call(openCall(tg, false))
                else Route.Say(Targets.cantRead(tg, caps))
            }
        }

        if (BROWSER.containsMatchIn(t) && LOOK.containsMatchIn(t)) {
            val ruled = Targets.ruledOut(t)
            if (url != null) return Route.Call(ToolCall("open_url", mapOf("url" to url)))
            if (target?.web != null) return Route.Call(ToolCall("open_url", mapOf("url" to target.web)))
            val q = t.replace(Regex("""\b(?:not|instead of|rather than)\s+\S+"""), " ").replace(BROWSER_WORDS, " ")
                .replace(Regex("""^(?:can|could|will|would) (?:you|u) """), "")
                .replace(Regex("""^(?:open|check|go to|goto|visit|load|show|pull up|look|search|browse|see|use|try|find|google)(?: up| for| at| out| about| it| this| that| there)*\b"""), "")
                .replace(Regex("""\b(it|this|that|there|for me)\b"""), " ").replace(Regex("\\s+"), " ").trim()
            if (q.length >= 3) return Route.Call(ToolCall("web_search", mapOf("query" to q)))
            val prev = earlier.asReversed().firstNotNullOfOrNull { e -> Targets.find(e)?.takeIf { it.key !in ruled && it.web != null } }
            return Route.Call(if (prev != null) ToolCall("open_url", mapOf("url" to prev.web!!)) else ToolCall("open_url", emptyMap()))
        }

        SEARCH.find(t)?.let { m ->
            val q = m.groupValues[1].trim()
            // "search lofi on youtube" is a job for the app, not Google
            if (Regex("""\s(?:on|in) \w+$""").containsMatchIn(q) && Targets.find(q.substringAfterLast(' ')) != null) return null
            if (q.length >= 2) return Route.Call(ToolCall("web_search", mapOf("query" to q)))
        }

        OPEN.find(t)?.let { m ->
            val obj = m.groupValues[1]
            if (obj.split(' ').size > 4) return null
            if (url != null) return Route.Call(ToolCall("open_url", mapOf("url" to url)))
            val tg = Targets.find(obj) ?: return null
            return Route.Call(openCall(tg, false))
        }

        CHECK_APP.find(t)?.let { m ->
            val tg = Targets.find(m.groupValues[1])
            if (tg != null && m.groupValues[1].split(' ').size <= 3) return Route.Call(openCall(tg, false))
        }
        return null
    }

    private fun openCall(t: Target, browser: Boolean): ToolCall =
        if (!browser && t.packages.isNotEmpty()) ToolCall("open_app", mapOf("app" to t.key))
        else ToolCall("open_url", mapOf("url" to (t.web ?: "")))

    /** Which app or site an opening tool call points at. */
    fun targetOf(call: ToolCall): String? {
        val v = call.args.values.joinToString(" ")
        Targets.url(v)?.let { u -> val h = u.substringAfter("://").substringBefore('/'); return Targets.ALL.firstOrNull { it.host == h }?.key ?: h }
        return Targets.find(v)?.key
    }

    /**
     * A model's open/search call must point at what he asked for. If he named WhatsApp and the model
     * picked LinkedIn, run WhatsApp. If he named nothing and the model made a target up, ask instead.
     */
    fun checkOpen(call: ToolCall, userText: String, earlier: List<String> = emptyList()): ToolCall {
        if (call.name !in ToolRunner.OPENERS) return call
        val t = tidy(userText)
        val ruled = Targets.ruledOut(t)
        val wanted = Targets.find(t)
            ?: earlier.asReversed().firstNotNullOfOrNull { e -> Targets.find(e)?.takeIf { it.key !in ruled } }
        val got = targetOf(call)
        val browser = BROWSER.containsMatchIn(t)
        if (wanted != null) {
            if (got == wanted.key && got !in ruled) return call
            return openCall(wanted, browser)
        }
        if (call.name == "web_search") return call
        val url = Targets.url(t)
        if (url != null) return ToolCall("open_url", mapOf("url" to url))
        // he named no app or site: only keep the call if what it opens is in his own words
        val host = got?.substringBefore('.')?.takeIf { it.length >= 3 }
        if (got != null && got !in ruled && host != null && (t.contains(host) || earlier.any { it.lowercase().contains(host) })) return call
        return ToolCall("open_url", emptyMap())
    }
}
