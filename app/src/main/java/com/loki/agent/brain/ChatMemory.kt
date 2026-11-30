package com.loki.agent.brain

/**
 * Loki's longer memory, all on the phone: the last [TURNS] turns go to every model as they are,
 * older ones are folded into a running summary, durable facts about him are pulled out of what he
 * says and the relevant ones are recalled each turn.
 */
object ChatMemory {
    const val TURNS = 20
    const val MAX_FACTS = 200
    private const val SUMMARY_CHARS = 1500

    fun window(history: List<ChatMsg>): List<ChatMsg> = history.takeLast(TURNS * 2)
    fun older(history: List<ChatMsg>): List<ChatMsg> = history.dropLast(TURNS * 2)

    /** Short running summary of the turns that fell out of the window. Pure, no model call. */
    fun summarize(older: List<ChatMsg>): String {
        if (older.isEmpty()) return ""
        val lines = older.mapNotNull { m ->
            val t = m.content.replace(Regex("\\s+"), " ").trim()
            if (t.isEmpty()) null else (if (m.role == "user") "He: " else "Loki: ") + t.take(if (m.role == "user") 140 else 90)
        }
        val out = ArrayDeque<String>()
        var len = 0
        for (l in lines.asReversed()) { if (len + l.length > SUMMARY_CHARS) break; out.addFirst(l); len += l.length + 1 }
        return out.joinToString("\n")
    }

    private val I = RegexOption.IGNORE_CASE
    private val RULES = listOf(
        Regex("""\b(?:please\s+)?remember\s+(?:that\s+)?(.{4,160})""", I) to { m: MatchResult -> m.groupValues[1] },
        Regex("""\bmy name is ([\p{L} .'-]{2,40})""", I) to { m: MatchResult -> "His name is ${m.groupValues[1].trim()}" },
        Regex("""\bcall me ([\p{L} .'-]{2,30})""", I) to { m: MatchResult -> "He likes to be called ${m.groupValues[1].trim()}" },
        Regex("""\bi (?:live|stay) in ([\p{L} ,.'-]{2,40})""", I) to { m: MatchResult -> "He lives in ${m.groupValues[1].trim()}" },
        Regex("""\bi(?:'m| am) from ([\p{L} ,.'-]{2,40})""", I) to { m: MatchResult -> "He is from ${m.groupValues[1].trim()}" },
        Regex("""\bi (?:study|work) (?:at|in|for) ([\p{L}\d &,.'-]{2,50})""", I) to { m: MatchResult -> "He studies/works at ${m.groupValues[1].trim()}" },
        Regex("""\bi(?:'m| am) (?:a|an) ([\p{L}\d ,.'-]{3,50})""", I) to { m: MatchResult -> "He is a ${m.groupValues[1].trim()}" },
        Regex("""\bi (?:really )?(?:like|love|prefer|hate|don'?t like) ([\p{L}\d ,.'-]{3,60})""", I) to { m: MatchResult -> "He said: I ${m.value.substringAfter("i ", m.value).trim()}" },
        Regex("""\bmy ([\p{L} ]{2,25}) is ([\p{L}\d @+.,'-]{2,60})""", I) to { m: MatchResult -> "His ${m.groupValues[1].trim()} is ${m.groupValues[2].trim()}" },
    )
    private val SKIP = Regex("""\b(password|otp|pin|cvv|card|passcode|one[- ]time)\b""", I)

    /** Durable facts about him in [text]. Never secrets. */
    fun extract(text: String): List<String> {
        val t = text.trim()
        if (t.endsWith("?") || SKIP.containsMatchIn(t)) return emptyList()
        return RULES.mapNotNull { (re, f) -> re.find(t)?.let { f(it).trim().trimEnd('.', '!', ',').take(160) } }
            .filter { it.length >= 4 }.distinct().take(3)
    }

    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\d]+")).filter { it.length >= 3 }.toSet()

    /** The facts that matter for [text]: word overlap first, then the newest ones. */
    fun recall(facts: List<String>, text: String, max: Int = 10): List<String> {
        val w = words(text)
        val scored = facts.withIndex().map { (i, f) -> Triple(f, (words(f) intersect w).size, i) }
        val hits = scored.filter { it.second > 0 }.sortedWith(compareBy({ -it.second }, { -it.third })).map { it.first }
        return (hits + facts.takeLast(4).reversed()).distinct().take(max)
    }

    /** The memory part of the system prompt. */
    fun block(summary: String, facts: List<String>, pending: Recover.PendingTask?): String = buildString {
        if (facts.isNotEmpty()) append("\nWHAT YOU KNOW ABOUT HIM (from earlier chats): ").append(facts.joinToString(" | "))
        if (summary.isNotBlank()) append("\nEARLIER IN THIS CHAT (summary):\n").append(summary)
        if (pending != null) append("\nUNFINISHED REQUEST: he asked \"").append(pending.text.take(200)).append("\" and you still need the ")
            .append(pending.missing).append(". If his new message gives it, finish that request.")
    }
}
