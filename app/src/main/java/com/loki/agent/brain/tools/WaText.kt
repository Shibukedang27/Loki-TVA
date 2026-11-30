package com.loki.agent.brain.tools

/**
 * "Who and what" from any way he asks for a WhatsApp message. Deterministic, so the recipe runs
 * without the model. Fixed against 1.7.1: "send a message on whatsapp to mithilesh saying, welcome
 * home mate" became to="mithilesh saying, welcome home", text="whatsapp".
 *
 * Steps: strip lead-ins ("no no", "yeah mate can you") and where it happens ("on your browser",
 * "on whatsapp", "open whatsapp and"), then match one shape, most specific first:
 *   to X: body · to X saying/that/with/telling him/, body · search for X and text him body ·
 *   text/message/tell/ping X body · send/say/wish body to X · X which greets him body
 * The body keeps his words ("welcome home mate"); only a trailing "please" and quotes are dropped.
 */
object WaText {
    private const val I = "(?i)"
    private val WA = """(?:whats\s?app(?:\s+web)?|wa)"""
    private val MSG = """(?:message|msg|text|whatsapp|wa|note|dm)"""
    private val PLACE = Regex("""$I[\s,]*\b(?:on|in|via|through|using|over|from|with)\s+(?:the\s+|your\s+|my\s+|ur\s+|loki'?s?\s+)?(?:$WA|loki\s+browser|browser|chrome|web)\b(?:\s+(?:web|app))?""")
    private val LEAD = Regex("""$I^(?:(?:no|nah|yeah|yea|yes|yep|ok|okay|hey|hi|so|now|and|also|then|please|pls|plz|mate|bro|boss|loki|just|listen|alright|right)\b[\s,.!]*)*(?:(?:can|could|will|would)\s+(?:you|u)\s+(?:please\s+|pls\s+)?)?(?:please\s+|pls\s+|go\s+(?:and\s+)?|quickly\s+)?""")
    private val OPEN_FIRST = Regex("""$I^(?:open|go\s+to|use|launch|start)\s+(?:up\s+)?(?:the\s+)?(?:$WA|web\.whatsapp\.com|loki\s+browser|the\s+browser|your\s+browser|browser)\s*(?:,|and\s+then|and|then)?\s*""")
    private val SEP = """(?:\s*[,:;-]\s*|\s+)(?:saying|that\s+says|which\s+says|that\s+reads|says|telling\s+(?:him|her|them)(?:\s+that)?|tell\s+(?:him|her|them)(?:\s+that)?|and\s+(?:say|tell\s+(?:him|her|them))(?:\s+that)?|with\s+(?:the\s+)?(?:message|text|msg)|with|that)\s*[,:]?\s*"""
    private val COLON = """\s*[,:;—-]\s*"""
    private val NOT_A_NAME = setOf("me", "you", "u", "loki", "us", "him", "her", "them", "it", "this", "that", "someone", "contact", "whatsapp")

    data class Msg(val to: String, val text: String)

    /** Is this a request to send a WhatsApp message at all? (A verb of messaging, and WhatsApp or a send shape.) */
    fun looksLikeMessage(raw: String): Boolean {
        val t = raw.lowercase()
        val verb = Regex("""\b(send|text|message|msg|tell|say|wish|greet|ping|drop|shoot|write|dm|reply|whats\s?app)\b""").containsMatchIn(t)
        return verb && (Regex("""\bwhats\s?app\b|\bwa\b""").containsMatchIn(t) ||
            Regex("""\b(send|text|message|msg|tell|ping|dm)\b.*\b(to|him|her|them|saying|says|telling|message|msg|text)\b|^\s*(text|message|msg|tell|ping|dm|whatsapp)\s+\w|:""").containsMatchIn(t))
    }

    fun parse(raw: String): Msg? {
        var t = raw.trim().replace(Regex("\\s+"), " ").replace('’', '\'')
        t = LEAD.replaceFirst(t, "")
        t = PLACE.replace(t, " ").replace(Regex("\\s+"), " ").trim()
        t = LEAD.replaceFirst(t, "")
        t = OPEN_FIRST.replaceFirst(t, "")
        t = LEAD.replaceFirst(t, "")
        t = t.replace(Regex("""$I\b(?:a|an)\s+(?:$MSG\s+)?($MSG)\b"""), "$1")
        t = t.trim()
        val shapes: List<Pair<Regex, (MatchResult) -> Msg?>> = listOf(
            // "search for contact X and text him: body", "find X and send him body"
            Regex("""$I^(?:search|look|find)(?:\s+for)?\s+(?:the\s+)?(?:contact\s+|chat\s+)?(.+?)\s+and\s+(?:then\s+)?(?:text|message|msg|send|tell|ping|write|say|wish)(?:\s+(?:him|her|them|it))?(?:\s+(?:a\s+)?$MSG)?(?:$SEP)?\s*(.+)$""") to { m -> Msg(m.groupValues[1], m.groupValues[2]) },
            // "send (whatsapp) message to X saying body", "message to X: body", "msg to X body"
            Regex("""$I^(?:(?:send|drop|shoot|write)\s+)?$MSG\s+to\s+(.+?)(?:$SEP|$COLON)(.+)$""") to { m -> Msg(m.groupValues[1], m.groupValues[2]) },
            // "send hi message to X", "send a good morning text to X"
            Regex("""$I^(?:send|drop|shoot|write)\s+(.+?)\s+$MSG\s+to\s+(.+)$""") to { m -> Msg(m.groupValues[2], m.groupValues[1]) },
            // "msg to X body" (one-word name, no separator)
            Regex("""$I^(?:(?:send|drop|shoot|write)\s+)?$MSG\s+to\s+(\S+)\s+(.+)$""") to { m -> Msg(m.groupValues[1], m.groupValues[2]) },
            // "send X a message saying body"
            Regex("""$I^(?:send|drop|shoot|write)\s+(.+?)\s+(?:a\s+)?$MSG(?:$SEP|$COLON|\s+)(.+)$""") to { m -> Msg(m.groupValues[1], m.groupValues[2]) },
            // "text/message/tell/ping X saying body", "whatsapp X: body", "tell X that body"
            Regex("""$I^(?:text|message|msg|tell|ping|whatsapp|wa|dm|write\s+to)\s+(.+?)(?:$SEP|$COLON)(.+)$""") to { m -> Msg(m.groupValues[1], m.groupValues[2]) },
            // "send body to X", "say body to X", "wish happy birthday to X", "greet X with body"
            Regex("""$I^(?:greet|wish)\s+(.+?)\s+(?:with|saying)\s+(.+)$""") to { m -> Msg(m.groupValues[1], m.groupValues[2]) },
            Regex("""$I^(?:send|say|wish|drop|write|tell)\s+(.+?)\s+to\s+(.+)$""") to { m -> Msg(m.groupValues[2], m.groupValues[1]) },
            // "text X body" with no separator: the first word is the name
            Regex("""$I^(?:text|message|msg|whatsapp|ping)\s+(\S+)\s+(.+)$""") to { m -> Msg(m.groupValues[1], m.groupValues[2]) },
        )
        for ((re, mk) in shapes) {
            val m = re.find(t) ?: continue
            val r = mk(m) ?: continue
            val to = cleanTo(r.to)
            var body = cleanBody(r.text)
            val greet = Regex("""$I^(?:which|that|who|and)\s+(?:greets?|wishes|welcomes?|congratulates?)\s+(?:him|her|them)(?:\s+(?:with|saying|by saying|like))?\s+(.+)$""").find(body)
            if (greet != null) body = Intents.greeting(cleanBody(greet.groupValues[1]))
            if (to.isEmpty() || body.isEmpty() || to.lowercase() in NOT_A_NAME || to.split(' ').size > 4) continue
            if (Regex("""$I^to\b""").containsMatchIn(to) || Regex("""$I^to\s""").containsMatchIn(body) && r.to.split(' ').size == 1 && Regex("""$I^(?:send|drop)""").containsMatchIn(t)) continue
            // "send a message to mithilesh" with nothing to say isn't a full request
            if (Regex("""$I^(?:a\s+)?$MSG$""").matches(body)) continue
            return Msg(to, body)
        }
        // "... to X which greets him welcome to India"
        Regex("""$I\bto\s+(.+?)\s+(?:which|that|who)\s+(?:greets?|wishes|welcomes?|congratulates?)\s+(?:him|her|them)(?:\s+(?:with|saying|by saying|like))?\s+(.+)$""").find(t)?.let { m ->
            val to = cleanTo(m.groupValues[1]); val body = Intents.greeting(cleanBody(m.groupValues[2]))
            if (to.isNotEmpty() && body.isNotEmpty() && to.lowercase() !in NOT_A_NAME) return Msg(to, body)
        }
        return null
    }

    private fun cleanTo(s: String): String {
        var t = s.trim().trim(',', ':', ';', '"', '\'', '“', '”')
        t = PLACE.replace(t, " ")
        t = t.replace(Regex("""$I^(?:to\s+)?(?:my\s+|the\s+|our\s+)?(?:contact\s+|friend\s+|chat\s+(?:with\s+)?)?"""), "")
        t = t.replace(Regex("""$I[\s,]+(?:on|in|via)$"""), "")
        t = t.replace(Regex("""$I(?:[\s,]+(?:mate|bro|boss|please|pls|now|for me|quickly))+$"""), "")
        return Messaging.unquote(t.replace(Regex("\\s+"), " ").trim().trim(',', '.'))
    }

    private fun cleanBody(s: String): String {
        var t = s.trim().trimStart(',', ':', ';', '-', ' ')
        t = PLACE.replace(t, " ").replace(Regex("\\s+"), " ").trim()
        t = t.replace(Regex("""$I(?:[\s,]+(?:please|pls|plz|right now|for me))+[.!]*$"""), "")
        return Messaging.unquote(t.trim())
    }
}
