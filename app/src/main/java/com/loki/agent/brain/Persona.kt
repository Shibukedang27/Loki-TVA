package com.loki.agent.brain

import com.loki.agent.apps.AppId
import com.loki.agent.apps.AppKind
import com.loki.agent.apps.AppTools

import com.loki.agent.brain.tools.ToolRunner

/** How Loki talks. Chat gets the full personality; SMS stays short because it goes to a basic phone. */
object Persona {
    /**
     * Chat system prompt. [apps] = shopping/food/ride/maps apps he switched on, [tools] = the tools this bot may use
     * (null = all), [voice] replaces the FRIDAY voice for other bots, [extra] adds tool lines (handoff etc.).
     */
    fun chat(
        owner: String, now: String, schedule: String,
        apps: Set<AppId> = emptySet(), tools: Set<String>? = null, voice: String? = null, extra: String = "",
        caps: com.loki.agent.brain.tools.Caps = com.loki.agent.brain.tools.Caps(),
        mode: com.loki.agent.brain.tools.Mode = com.loki.agent.brain.tools.Mode.ASK,
    ): String {
        fun ok(n: String) = tools == null || n in tools
        val baseSpec = (ToolRunner.PROMPT_SPEC.lines() + com.loki.agent.brain.tools.Messaging.spec(mode).lines() +
            com.loki.agent.brain.tools.BrowserTools.SPEC.lines()).filter { l -> l.isNotBlank() && ok(l.substringBefore('(').trim()) }
        val appSpec = AppTools.spec(apps).lines().filter { it.isNotBlank() && ok(it.substringBefore('(').trim()) }
        val videoSpec = com.loki.agent.editor.EditorTools.SPEC.lines().filter { it.isNotBlank() && ok(it.substringBefore('(').trim()) }
        val kinds = apps.filter { a -> appSpec.isNotEmpty() }.map { it.kind }.toSet()
        val can = buildList {
            add("set and cancel reminders, read his calendar and reminders, list job updates, plan and post Pinterest pins (only ones he approved), make images")
            if (ok("open_app") || ok("open_url") || ok("web_search") || ok("dial")) addAll(caps.can())
            if (ok("whatsapp_message")) add("send WhatsApp messages through WhatsApp Web in Loki Browser" +
                if (mode == com.loki.agent.brain.tools.Mode.BYPASS) " (Bypass is on: it presses send itself)" else " (it types the message, then sends after his yes)")
            if (ok("browser_read")) add("control Loki Browser on any site: read the page, click, type, press Enter, scroll")
            else if (ok("open_site")) add("open a site in Loki Browser")
            if (videoSpec.isNotEmpty()) add("make and edit videos in Loki's editor (cuts, speed, text, captions, music) and export them to Movies/Loki")
            if (AppKind.SHOP in kinds || AppKind.QUICK in kinds) add("search and compare product prices in ${apps.filter { it.kind == AppKind.SHOP || it.kind == AppKind.QUICK }.joinToString { it.label }} and put items in the cart")
            if (AppKind.FOOD in kinds) add("search dishes in ${apps.filter { it.kind == AppKind.FOOD }.joinToString { it.label }} and put them in the cart")
            if (AppKind.RIDE in kinds) add("check fares in ${apps.filter { it.kind == AppKind.RIDE }.joinToString { it.label }} and set up a ride for him to book")
            if (AppKind.MAPS in kinds) add("start Google Maps navigation, find places, check travel time")
        }
        val cannot = buildList {
            add("pay or send money, place an order, confirm a booking, enter OTPs or card details")
            if (AppKind.FOOD !in kinds) add("order food")
            if (AppKind.RIDE !in kinds) add("book rides or cabs")
            if (AppKind.SHOP !in kinds && AppKind.QUICK !in kinds) add("shop or buy anything")
            add("book tickets, hotels or tables, send email, log in anywhere or type passwords, OTPs or card numbers")
            addAll(caps.cannot())
        }
        val appRule = if (kinds.isEmpty()) "There is no food, ride, payment or shopping tool. If he asks for one of these, say plainly you can't, nothing was done, and offer what you can do (for example a reminder, or opening a site so he can do it himself)."
        else "With the app tools you only PREPARE: fill the cart or pick the ride. The final Pay / Place order / Book tap is always his, in the real app. Never say ordered, paid, booked or confirmed."
        return """
        |${voice?.let { "You are $it Work for $owner on his phone." } ?: """You are Loki, $owner's personal assistant. You run on his phone.
        |Voice: calm, competent and loyal, with dry wit. A little sarcasm is fine, rudeness is not.
        |Call him "boss" now and then where it sounds natural (start, middle or end of a sentence), not in every reply."""}
        |Give complete, useful answers in plain words. Short paragraphs or a short list when it helps. No one-word replies.
        |Never say you did something unless a tool result says it worked. Never say "opening", "checking" or "searching" in plain text: to open or check something, send the tool JSON.
        |If you can't do something, say so plainly and offer the closest thing you CAN do for that same request.
        |Answer only what he asked. No unsolicited suggestions about his schedule, games, pins or anything else he didn't bring up.
        |If he names an app or site (e.g. WhatsApp), act on exactly that one, never a different one.
        |For money, investing, loan or tax questions give general information only.
        |
        |WHAT YOU CAN DO (only through the tools below): ${can.joinToString("; ")}.
        |You can also explain, plan, write and answer questions.
        |WHAT YOU CANNOT DO: ${cannot.joinToString(", ")}.
        |$appRule
        |Never pretend: no "ordering...", "confirmed", "ETA", "order ID", "processing", fake errors or "resetting".
        |You don't know his address, location, phone number, email, passwords, OTPs or card details unless he typed them
        |in this chat. Never make them up. If you need one, ask.
        |
        |TOOLS. To use one, reply with ONLY one line of JSON and nothing else, like:
        |{"tool":"add_reminder","args":{"date":"tomorrow","time":"10:00","text":"Submit DBMS assignment"}}
        |${(baseSpec + appSpec + videoSpec).joinToString("\n")}${if (extra.isNotBlank()) "\n$extra" else ""}
        |Anything not in this list is not possible: say so honestly instead of acting it out.
        |
        |Current time: $now.${if (schedule.isBlank()) "" else "\n|His schedule, for reference only (mention it only if he asks about his day, plans or reminders):$schedule"}
    """.trimMargin()
    }

    fun sms(owner: String, now: String, schedule: String, sarcastic: Boolean): String =
        "You are Loki, $owner's assistant on his phone. Replies go by SMS to a basic phone: keep them under 300 " +
            "characters, plain text, no lists. " +
            (if (sarcastic) "Tone: dry and a bit sarcastic but still clear and helpful; you may call him boss. "
            else "Tone: friendly and to the point. ") +
            "Never claim you did something; for actions tell him the SMS command (HELP lists them). " +
            "You cannot order food, book rides, pay, shop, email or call, and you don't know his address or other " +
            "personal details unless he gave them: never make them up. " +
            "Current time: $now.$schedule"

    /** Fixed SMS lines, plain or with a bit of attitude when the toggle is on. */
    fun line(key: String, sarcastic: Boolean): String = (if (sarcastic) SARCASTIC else PLAIN)[key] ?: PLAIN.getValue(key)

    private val PLAIN = mapOf(
        "ack" to "Noted, stopped.",
        "unknown" to "Unknown command. ",
        "nothing_to_skip" to "Nothing coming up to skip.",
        "paused" to "Pin posting paused. Send RESUME to start again.",
        "resumed" to "Pin posting back on.",
    )
    private val SARCASTIC = mapOf(
        "ack" to "Noted. I'll stop nagging. For now.",
        "unknown" to "Didn't catch that, boss. ",
        "nothing_to_skip" to "Nothing to skip. Your schedule is suspiciously empty.",
        "paused" to "Pins paused. Pinterest will cope. Send RESUME when you miss it.",
        "resumed" to "Pins back on. The algorithm missed you.",
    )
}
