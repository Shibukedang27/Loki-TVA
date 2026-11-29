package com.loki.agent.voice

/** What a spoken line means. Simple phone actions are handled here without a model. */
sealed class VoiceCmd {
    object Stop : VoiceCmd()
    data class Open(val app: String) : VoiceCmd()
    data class Scroll(val down: Boolean) : VoiceCmd()
    object Back : VoiceCmd()
    object Home : VoiceCmd()
    object Recents : VoiceCmd()
    object Notifications : VoiceCmd()
    object ReadScreen : VoiceCmd()
    data class Tap(val label: String) : VoiceCmd()
    data class Type(val text: String) : VoiceCmd()
    /** Several steps on screen ("open youtube and search lofi"): the phone agent does it. */
    data class Task(val goal: String) : VoiceCmd()
    /** Anything else: a normal chat turn (reminders, questions, app tools...). */
    data class Chat(val text: String) : VoiceCmd()
}

object VoiceCommands {
    // "loki" isn't in the offline model's vocabulary; it hears it as "low key", so the grammars use that
    val WAKE = listOf("hey loki", "okay loki", "ok loki", "hey low key", "okay low key", "low key", "loki")
    val STOP_WORDS = setOf("stop", "loki stop", "low key stop", "cancel", "abort", "never mind", "nevermind", "shut up", "quiet")

    /** Small fixed grammars for the offline recogniser: cheap to run all the time and few false hits. */
    val WAKE_GRAMMAR = listOf("hey low key", "okay low key", "low key", "[unk]")
    val BUSY_GRAMMAR = listOf("stop", "cancel", "low key stop", "stop it", "[unk]")
    val CONFIRM_GRAMMAR = listOf("yes", "yeah", "yep", "sure", "go ahead", "do it", "no", "nope", "don't", "cancel", "stop", "wait", "[unk]")
    fun grammarJson(words: List<String>) = org.json.JSONArray(words).toString()
    fun wakeHit(text: String) = norm(text).contains("low key")
    /** A command said in the same breath as "Hey Loki" is only trusted if it's a known control or a real sentence. */
    fun inlineOk(text: String): Boolean {
        val words = norm(text).split(' ').filter { it.isNotBlank() && it != "unk" }
        if (words.isEmpty()) return false
        val c = parse(text)
        return (c != null && c !is VoiceCmd.Chat && c !is VoiceCmd.Stop) || words.size >= 3
    }
    fun busyStop(text: String) = norm(text).let { it.contains("stop") || it.contains("cancel") }

    // no "okay": the recogniser invents it from noise too often, and a wrong yes is the bad direction
    private val YES = Regex("""^(yes|yeah|yep|yup|sure|do it|go ahead|confirm|confirmed|haan|correct|affirmative)\b""")
    private val NO = Regex("""^(no|nope|nah|don't|do not|cancel|stop|wait|nahi|negative)\b""")

    fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ']"), " ").replace(Regex("\\s+"), " ").trim()

    /** Strips a leading wake phrase ("hey loki, open maps" -> "open maps"). */
    fun stripWake(s: String): String {
        var t = norm(s)
        for (w in WAKE) if (t.startsWith("$w ")) { t = t.removePrefix("$w ").trim(); break } else if (t == w) return ""
        return t
    }

    fun isStop(s: String) = norm(s).let { t -> t in STOP_WORDS || t.split(' ').let { it.size <= 3 && it.any { w -> w == "stop" || w == "cancel" } } }
    fun isYes(s: String) = YES.containsMatchIn(norm(s)) && !isNo(s)
    fun isNo(s: String) = NO.containsMatchIn(norm(s))
    fun heardWake(s: String) = norm(s).let { t -> WAKE.any { t == it || t.startsWith("$it ") || t.endsWith(" $it") } }

    private val MULTI = Regex("""\b(and then|then|and)\b""")

    fun parse(raw: String): VoiceCmd? {
        val t = stripWake(raw)
        if (t.isBlank()) return null
        if (isStop(t)) return VoiceCmd.Stop
        // several steps -> agent, unless it's clearly a chat ask
        Regex("""^(open|launch|start) (.+?) (?:and|then|and then) (.+)$""").find(t)?.let { return VoiceCmd.Task(t) }
        Regex("""^(?:open|launch|start) (?:the )?(.+?)(?: app)?$""").find(t)?.let { m ->
            val app = m.groupValues[1]
            if (app.split(' ').size <= 3) return VoiceCmd.Open(app)
        }
        if (Regex("""^(scroll|swipe|page) (down|up)$""").matches(t) || t == "scroll" || t == "next") return VoiceCmd.Scroll(!t.contains("up"))
        if (t in setOf("go back", "back")) return VoiceCmd.Back
        if (t in setOf("go home", "home", "home screen")) return VoiceCmd.Home
        if (t in setOf("recent apps", "recents", "show recent apps")) return VoiceCmd.Recents
        if (t in setOf("show notifications", "open notifications", "notifications", "pull down notifications")) return VoiceCmd.Notifications
        if (t in setOf("read the screen", "read screen", "what's on the screen", "what's on screen", "what is on the screen", "read this")) return VoiceCmd.ReadScreen
        Regex("""^(?:tap|click|press|select|hit) (?:on )?(?:the )?(.+?)(?: button)?$""").find(t)?.let { return VoiceCmd.Tap(it.groupValues[1]) }
        Regex("""^(?:type|write|enter) (.+)$""").find(t)?.let { return VoiceCmd.Type(it.groupValues[1]) }
        Regex("""^(?:search|look up|find) (?:for )?(.+?) (?:on|in) (youtube|chrome|instagram|spotify|play store|settings|whatsapp)$""").find(t)?.let { return VoiceCmd.Task(t) }
        if (Regex("""^(?:in|on) (\w+)[, ]""").containsMatchIn(t) && MULTI.containsMatchIn(t)) return VoiceCmd.Task(t)
        return VoiceCmd.Chat(stripWakeRaw(raw.trim()))
    }

    private fun stripWakeRaw(r: String): String {
        val low = r.lowercase()
        for (w in WAKE) if (low.startsWith("$w ") || low.startsWith("$w,")) return r.substring(w.length).trimStart(',', ' ', '.')
        return r
    }
}

/** How spoken replies are cut down: no markdown, no lists, a couple of sentences. */
object Speakable {
    fun of(text: String, maxChars: Int = 280): String {
        var t = text
            .replace(Regex("""```[\s\S]*?```"""), " ")
            .replace(Regex("""[*_`#>]+"""), "")
            .replace(Regex("""\[(.+?)]\(.+?\)"""), "$1")
            .replace(Regex("""https?://\S+"""), "a link")
            .replace(Regex("""^\s*[-•]\s*""", RegexOption.MULTILINE), "")
            .replace("₹", " rupees ")
            .replace(Regex("""\s+"""), " ").trim()
        // rupee sign before the number reads wrong: "rupees 459" -> "459 rupees"
        t = t.replace(Regex("""rupees (\d[\d,]*)"""), "$1 rupees").replace(Regex("""\s+"""), " ")
        if (t.length <= maxChars) return t
        val sentences = Regex("""(?<=[.!?])\s+""").split(t)
        val sb = StringBuilder()
        for (s in sentences) { if (sb.length + s.length > maxChars) break; if (sb.isNotEmpty()) sb.append(' '); sb.append(s) }
        return if (sb.isNotEmpty()) sb.toString() + " More's on screen." else t.take(maxChars).substringBeforeLast(' ') + "…"
    }

    /** Short FRIDAY-style lines for the voice side. */
    val ACK = listOf("Yes, boss?", "Go ahead.", "Listening.", "I'm here.")
    const val STOPPED = "Stopped."
    const val CANT_PAY = "That's a pay or book button, boss. I don't press those. It's yours to tap."
}

/** Whether to keep the mic open, given the battery. Pure so it can be tested. */
object VoicePolicy {
    data class Cfg(val enabled: Boolean, val onlyCharging: Boolean, val minBattery: Int)
    /** Null = listen, otherwise the reason not to. */
    fun pause(cfg: Cfg, level: Int, charging: Boolean, powerSave: Boolean): String? = when {
        !cfg.enabled -> "off"
        cfg.onlyCharging && !charging -> "only while charging"
        !charging && level in 0 until cfg.minBattery -> "battery below ${cfg.minBattery}%"
        !charging && powerSave -> "battery saver is on"
        else -> null
    }
}
