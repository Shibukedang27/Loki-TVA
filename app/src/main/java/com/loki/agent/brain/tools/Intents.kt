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

    private fun tidyKeep(text: String) = text.trim().replace(Regex("\\s+"), " ").replace(Regex("""^(?:(?:hey|ok|okay|yeah|mate|bro|boss|loki|just)[\s,]+)+""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""[\s,]+(?:mate|bro|boss|loki)[.!?]*$""", RegexOption.IGNORE_CASE), "")

    private fun tidy(text: String) = text.lowercase().replace(Regex("""[!?,;"“”]"""), " ").replace(FILLER, " ")
        .replace(Regex("\\s+"), " ").trim().trimEnd('.')

    /**
     * "check whatsapp in your browser", "open youtube", "can you see my whatsapp", "search X".
     * [earlier] = his earlier messages, newest last: "check in your browser" means the thing he just talked about.
     */
    /** "open your browser", "show me loki browser": the only words that put the browser on his screen. */
    private val SHOW_BROWSER = Regex("""^(?:can you |could you |will you |pls |please )?(?:open|show|bring up|pull up|show me|let me see|i want to see)\s+(?:me\s+)?(?:the |your |ur |loki'?s?\s+|my )?(?:loki\s+)?(?:browser|hidden browser|loki browser)(?:\s+(?:screen|window|now|for me|please|pls))*[.!?]*$""", RegexOption.IGNORE_CASE)

    fun route(text: String, earlier: List<String> = emptyList(), caps: Caps = Caps()): Route? {
        if (SHOW_BROWSER.matches(tidyKeep(text))) return Route.Call(ToolCall("show_browser", mapOf("by" to "him")))
        message(text)?.let { return Route.Call(it) }
        val t = tidy(text)
        if (t.isEmpty() || t.length > 200) return null
        val target = Targets.find(t)
        val url = Targets.url(t)

        if (DIAL.containsMatchIn(t) || CALL.containsMatchIn(t)) return Route.Say("I don't control the phone any more, boss, so I can't dial or place calls. Tap the number yourself.")

        ABILITY.find(t)?.let { m ->
            val what = m.groupValues[2]
            val tg = Targets.find(what)
            if (tg != null && !BROWSER.containsMatchIn(t)) {
                return if (m.groupValues[1] == "open") Route.Call(openCall(tg, true))
                else Route.Say(Targets.cantRead(tg, caps))
            }
        }

        // a job inside a site: "search lofi on youtube", "open linkedin in your browser and check my notifications"
        task(text, t, target, url)?.let { return Route.Call(it) }
        // other chained requests go to the model whole, so no half of them is dropped
        if (Regex("""\b(and then|then|after that)\b""").containsMatchIn(t)) return null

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

    /** Loki has no phone apps since 1.7: opening anything means its website in Loki Browser. */
    @Suppress("UNUSED_PARAMETER")
    private fun openCall(t: Target, browser: Boolean): ToolCall = ToolCall("open_url", mapOf("url" to (t.web ?: "")))

    private val TASK_VERB = Regex("""\b(click|type|fill|search|find|look for|play|reply|post|scroll|read|check|tell me|show me|see what|what does|what's new|whats new|latest|sign|like|follow|add|write|go through|summari[sz]e|compare|download)\b""")
    private val CALL = Regex("""^(?:call|ring|phone|video call)\s+(?!me\b)\w+(?:\s+\w+)?(?:\s+on\s+\w+)?$""")

    /**
     * Multi-step jobs on a site become one browser_task for the agent loop. Only when he clearly
     * names a site or the browser AND asks for something beyond opening it.
     */
    private fun task(raw: String, t: String, target: Target?, url: String?): ToolCall? {
        val site = target?.web != null || url != null
        if (!site && !BROWSER.containsMatchIn(t)) return null
        val tidyNoSite = t.replace(BROWSER_WORDS, " ")
        val verb = TASK_VERB.find(tidyNoSite) ?: return null
        val chained = Regex("""\b(and|then|after that)\b""").containsMatchIn(t)
        // "... on youtube": the job happens on a named site (not "on your browser")
        val onSite = Regex("""\b(?:on|in|at|from)\s+(?:the\s+|my\s+)?(\S+)""").findAll(tidyNoSite)
            .any { m -> Targets.find(m.groupValues[1]) != null || Targets.url(m.groupValues[1]) != null }
        // "search X" alone is a Google search (cheaper, no model loop); "search X on youtube" is a task
        if (verb.value == "search" && !onSite && !chained) return null
        if (!chained && !onSite) return null
        return ToolCall("browser_task", mapOf("goal" to raw.trim()))
    }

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

    // ---- messages: "send hi message to mithilesh on whatsapp", "tell X that ...", "sms X ..." ----

    private val LEAD = Regex("""^(?:(?:yeah|yea|yes|yep|yup|now|ok|okay|hey|hi loki|yo|so|and|also|then|please|pls|plz|mate|bro|boss|loki|just)[\s,]+)*(?:can you |could you |will you |would you |pls |please )?""", RegexOption.IGNORE_CASE)
    private val VIA_BROWSER = Regex("""\s+(?:from|on|in|using|via|through|with)\s+(?:your|the|my|loki'?s?)?\s*(?:loki\s+)?(?:browser|chrome)\b""", RegexOption.IGNORE_CASE)
    private val SAY = Regex("""^(?:say|wish)\s+["“']?(.+?)["”']?\s+to\s+(.+?)$CH?$""", RegexOption.IGNORE_CASE)
    private val TAIL = Regex("""[\s,]*(?:\b(?:mate|bro|boss|please|pls|plz|now|for me|right now|quickly)\b[\s,.!]*)*[.!]*$""", RegexOption.IGNORE_CASE)
    private val PREFIX = Regex("""^(?:open|go to|use|launch)\s+(?:the\s+)?(?:whatsapp(?:\s+web)?|web\.whatsapp\.com|loki browser|the browser|your browser|browser)(?:\s+(?:on|in|using|via)\s+(?:your|the|loki'?s?|my)?\s*(?:loki\s+)?(?:browser|chrome))?\s*(?:,|and|then|and then)\s+""", RegexOption.IGNORE_CASE)
    private const val CH = """(?:\s+(?:on|via|in|through|using|over|by)\s+(?:the\s+|my\s+|your\s+)?(whatsapp(?:\s+web)?|wa|sms|text(?: message)?|messages?|loki browser|browser))"""
    private val M1 = Regex("""^(?:send|drop|shoot|write)\s+(?:a\s+|an\s+)?(?:(whatsapp|wa|sms|text)\s+)?(?:message|msg|text)\s+to\s+(.+?)\s+(?:saying|that says|with|that|:)\s+(.+?)$CH?$""", RegexOption.IGNORE_CASE)
    private val M2 = Regex("""^(?:send|drop|shoot|write)\s+(?:a\s+|an\s+)?["“']?(.+?)["”']?\s+(?:(?:whatsapp\s+|wa\s+|sms\s+)?(?:message|msg|text)\s+)?to\s+(.+?)$CH?$""", RegexOption.IGNORE_CASE)
    private val M3 = Regex("""^(whatsapp|message|msg|tell|text|sms|ping)\s+(.+?)$CH?\s+(?:saying\s+|that\s+|:\s*|with\s+)?["“']?(.+?)["”']?$CH?$""", RegexOption.IGNORE_CASE)

    private val GREET = Regex("""\s+(?:which|that|who|and)\s+(?:greets?|wishes|welcomes?|congratulates?)\s+(?:him|her|them)(?:\s+(?:with|saying|by saying|like))?\s+["“']?(.+?)["”']?$""", RegexOption.IGNORE_CASE)

    /** "welcome to India" -> "Welcome to India!" */
    fun greeting(raw: String): String {
        val g = raw.trim().trimEnd('.', ' ')
        if (g.isEmpty()) return g
        val c = g.replaceFirstChar { it.uppercase() }
        return if (c.last() in "!?") c else "$c!"
    }

    /** A message request, as a whatsapp_message / sms_message call. Null when it isn't one. */
    fun message(text: String): ToolCall? {
        // any WhatsApp messaging phrasing: the deterministic parser first (WaText), the old shapes after
        if (WaText.looksLikeMessage(text) && !Regex("""\b(sms|imessage)\b""", RegexOption.IGNORE_CASE).containsMatchIn(text))
            WaText.parse(text)?.let { return ToolCall("whatsapp_message", linkedMapOf("to" to it.to, "text" to it.text)) }
        var t = text.trim().replace(Regex("\\s+"), " ")
        t = LEAD.replaceFirst(t, "")
        t = PREFIX.replaceFirst(t, "")
        t = TAIL.replace(t, "").trim()
        // "... on whatsapp from your browser": WhatsApp always goes through Loki Browser anyway
        val viaBrowser = VIA_BROWSER.containsMatchIn(t)
        t = VIA_BROWSER.replace(t, "").trim()
        t = TAIL.replace(t, "").trim()
        // "send a message on whatsapp to X" -> "send a whatsapp message to X"
        t = Regex("""\b(message|msg|text)\s+(?:on|via|through|over)\s+(whatsapp|wa)\s+to\b""", RegexOption.IGNORE_CASE).replace(t) { m -> "${m.groupValues[2]} ${m.groupValues[1]} to" }
        // "... to X which greets him welcome to India" -> "... to X saying Welcome to India!"
        t = GREET.replace(t) { m -> " saying " + greeting(m.groupValues[1]) }
        if (t.length > 300) return null
        message0(t, viaBrowser)?.let { c ->
            val a = LinkedHashMap(c.args)
            a["text"]?.let { a["text"] = Messaging.unquote(it) }
            a["to"]?.let { a["to"] = Messaging.unquote(it) }
            if (a["text"].isNullOrBlank() || a["to"].isNullOrBlank()) return null
            return ToolCall(c.name, a)
        }
        return null
    }

    private fun message0(t: String, viaBrowser: Boolean): ToolCall? {
        fun channel(vararg c: String?): String {
            val all = c.filterNotNull().joinToString(" ").lowercase()
            return if (Regex("""\b(sms|text|messages?)\b""").containsMatchIn(all) && !all.contains("whatsapp")) "sms_message" else "whatsapp_message"
        }
        fun clean(who: String) = who.trim().removePrefix("my ").trim().removeSuffix(" on").trim()
        // "say hi to mithilesh on whatsapp" (needs a channel, or "from your browser")
        SAY.find(t)?.let { m ->
            val who = clean(m.groupValues[2])
            if (m.groupValues[3].isEmpty() && !viaBrowser) return null
            if (who.split(' ').size > 4 || who.lowercase() in setOf("me", "you", "loki", "us", "him", "her", "them")) return null
            return ToolCall(channel(m.groupValues[3]), linkedMapOf("to" to who, "text" to m.groupValues[1].trim()))
        }
        M1.find(t)?.let { m ->
            val texty = if (Regex("""^\S+\s+(?:a\s+|an\s+)?text\b""", RegexOption.IGNORE_CASE).containsMatchIn(t)) "text" else null
            return ToolCall(channel(m.groupValues[1], m.groupValues[4], texty), linkedMapOf("to" to clean(m.groupValues[2]), "text" to m.groupValues[3].trim()))
        }
        M2.find(t)?.let { m ->
            val body = m.groupValues[1].trim()
            if (Regex("""^(?:a |an |the )?(?:message|msg|text|it|this|that)$""", RegexOption.IGNORE_CASE).matches(body)) return null
            val ch = Regex("""\b(whatsapp|sms)\b""", RegexOption.IGNORE_CASE).find(m.value.substring(0, m.value.indexOf(" to ").coerceAtLeast(0)))?.value
            val who = clean(m.groupValues[2])
            if (who.split(' ').size > 4) return null
            // without a channel, "send X to Y" is only a message when it says message/whatsapp
            if (m.groupValues[3].isEmpty() && ch == null && !Regex("""\b(message|msg)\b""", RegexOption.IGNORE_CASE).containsMatchIn(m.value)) return null
            return ToolCall(channel(ch, m.groupValues[3]), linkedMapOf("to" to who, "text" to body.replace(Regex("""\s+(?:message|msg|text)$""", RegexOption.IGNORE_CASE), "")))
        }
        M3.find(t)?.let { m ->
            val verb = m.groupValues[1].lowercase()
            var who = clean(m.groupValues[2]); var body = m.groupValues[4].trim()
            // "tell mithilesh kodali i'm late": split later, the tool tries the longest name that matches
            if (who.split(' ').size > 4 || body.isEmpty()) return null
            // "tell me a joke", "tell us about X" are for Loki, not a message
            if (verb in setOf("tell", "ping") && who.lowercase() in setOf("me", "us", "him", "her", "them", "you", "loki")) return null
            if (who.lowercase() in setOf("you", "loki", "him", "her", "them")) return null
            if (verb in setOf("text", "sms") || channel(m.groupValues[3], m.groupValues[5]) == "sms_message") return ToolCall("sms_message", linkedMapOf("to" to who, "text" to body))
            if (verb == "message" && m.groupValues[3].isEmpty() && m.groupValues[5].isEmpty() && who.split(' ').size > 2) return null
            return ToolCall("whatsapp_message", linkedMapOf("to" to who, "text" to body))
        }
        return null
    }
}
