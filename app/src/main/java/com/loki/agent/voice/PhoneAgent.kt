package com.loki.agent.voice

import org.json.JSONArray
import org.json.JSONObject

/** One thing on screen the agent can act on. [id] is only valid for the snapshot it came from. */
data class UiNode(
    val id: Int, val label: String, val clickable: Boolean, val editable: Boolean = false,
    val scrollable: Boolean = false, val password: Boolean = false, val hint: String = "",
)

data class Snapshot(val pkg: String, val nodes: List<UiNode>) {
    val useful get() = nodes.count { it.label.isNotBlank() && (it.clickable || it.editable) }
}

/**
 * Which taps and typing are allowed. Three levels:
 * NEVER: paying, ordering, booking, money, OTP/password fields. No confirm can unlock these.
 * ASK:   things that leave the phone or can't be undone (send, post, delete, call, install...): he says yes first.
 * OK:    everything else.
 */
object PhoneSafety {
    enum class Level { OK, ASK, NEVER }
    private val I = RegexOption.IGNORE_CASE
    private val NEVER = Regex(
        """\b(pay\w*|place\s*(?:the\s*)?order|order\s*now|checkout|check\s*out|buy\s*(?:now|it)?|purchase\w*|book(?!mark)\w*|reserve|""" +
            """confirm\s*(?:order|booking|ride|payment|purchase|pickup|and\s*pay)|request\s*(?:ride|uber|ola|rapido|auto|cab|moto)|""" +
            """slide\s*to|swipe\s*to\s*(?:pay|order|book)|upi|wallet|add\s*money|send\s*money|transfer|recharge|redeem|subscribe|""" +
            """gems?|minecoins?|cvv|card\s*number|net\s*banking)\b|₹\s*\d|\brs\.?\s*\d""", I)
    private val ASK = Regex(
        """\b(send|post|publish|share|tweet|reply|comment|forward|delete|remove|erase|clear\s*(?:all|data)|uninstall|install|update|""" +
            """call|dial|video\s*call|submit|apply|accept|decline|allow|grant|permission|sign\s*out|log\s*out|sign\s*in|log\s*in|""" +
            """add\s*to\s*cart|follow|unfollow|block|report|save|archive|turn\s*(?:on|off)|enable|disable|factory|reset)\b""", I)
    private val SECRET_FIELD = Regex("""\b(password|passcode|otp|one[- ]time|pin|cvv|card|upi|mpin)\b""", I)

    fun tap(label: String): Level = when {
        NEVER.containsMatchIn(label) -> Level.NEVER
        ASK.containsMatchIn(label) -> Level.ASK
        else -> Level.OK
    }

    /** Typing into a field: never into password/OTP/card fields; text that looks like a card number or OTP is refused. */
    fun type(field: UiNode?, text: String): Level = when {
        field != null && (field.password || SECRET_FIELD.containsMatchIn(field.label + " " + field.hint)) -> Level.NEVER
        Regex("""\b\d{4,8}\b""").matches(text.trim()) || Regex("""(?:\d[ -]?){13,19}""").containsMatchIn(text) -> Level.NEVER
        else -> Level.OK
    }
}

sealed class AgentStep {
    data class Tap(val id: Int) : AgentStep()
    data class TapXY(val x: Float, val y: Float, val label: String) : AgentStep()
    data class Type(val id: Int, val text: String) : AgentStep()
    data class Scroll(val down: Boolean) : AgentStep()
    object Back : AgentStep()
    object Home : AgentStep()
    data class Open(val app: String) : AgentStep()
    data class Wait(val ms: Long) : AgentStep()
    object Vision : AgentStep()
    data class Done(val say: String) : AgentStep()
    data class Fail(val why: String) : AgentStep()
}

/** What the agent needs from the phone. The accessibility service + models give real ones; tests give fakes. */
interface PhoneIo {
    fun snapshot(): Snapshot?
    fun tap(id: Int): Boolean
    fun tapXY(x: Float, y: Float): Boolean
    fun type(id: Int, text: String): Boolean
    fun scroll(down: Boolean): Boolean
    fun back(): Boolean
    fun home(): Boolean
    fun open(app: String): Boolean
    fun pause(ms: Long)
    /** Text model, for picking the next step from the node list. */
    fun think(prompt: String): String?
    /** Vision model with a screenshot; null when not set up or it failed. */
    fun look(prompt: String): String?
    /** Asks out loud and listens for yes / no. */
    fun confirm(question: String): Boolean
    fun say(text: String)
    fun stopRequested(): Boolean
}

data class AgentResult(val ok: Boolean, val say: String, val steps: Int, val log: List<String>)

/**
 * Hands-free phone control: look at the screen (accessibility node tree first, a screenshot to a vision
 * model only when the tree has too little to go on), pick one step, check it against PhoneSafety, do it, repeat.
 */
class PhoneAgent(private val io: PhoneIo, private val maxSteps: Int = 12) {
    companion object {
        const val MAX_NODES = 60

        fun describe(s: Snapshot): String = s.nodes.filter { it.label.isNotBlank() || it.editable || it.scrollable }.take(MAX_NODES).joinToString("\n") { n ->
            val kind = listOfNotNull("button".takeIf { n.clickable }, "field".takeIf { n.editable }, "list".takeIf { n.scrollable }).joinToString(",").ifEmpty { "text" }
            "[${n.id}] $kind: ${(n.label.ifBlank { n.hint }).take(60)}"
        }

        fun prompt(goal: String, s: Snapshot, history: List<String>) = """
            |You control an Android phone for the user. Goal: $goal
            |App in front: ${s.pkg}
            |Screen (id, kind, text):
            |${describe(s)}
            |Done so far: ${history.takeLast(6).joinToString("; ").ifEmpty { "nothing" }}
            |Reply with ONE JSON action only:
            |{"action":"tap","id":N} {"action":"type","id":N,"text":"..."} {"action":"scroll","dir":"down|up"} {"action":"back"} {"action":"home"}
            |{"action":"open","app":"name"} {"action":"wait"} {"action":"vision"} (screen list is not enough) {"action":"done","say":"short result"} {"action":"fail","why":"..."}
            |Never tap pay, buy, order, book, confirm-payment or anything that spends money; reply done and tell the user to tap it.
            |Never type passwords, OTPs or card numbers.
        """.trimMargin()

        fun visionPrompt(goal: String, history: List<String>) = """
            |You see a phone screenshot. Goal: $goal. Done so far: ${history.takeLast(6).joinToString("; ").ifEmpty { "nothing" }}
            |Reply with ONE JSON action: {"action":"tap_xy","x":0-1,"y":0-1,"label":"text of what you tap"} or {"action":"scroll","dir":"down"} or {"action":"back"}
            |or {"action":"done","say":"..."} or {"action":"fail","why":"..."}. x,y are fractions of the screen.
            |Never tap pay, buy, order, book or anything that spends money.
        """.trimMargin()

        fun parse(text: String?): AgentStep? {
            val t = text ?: return null
            val s = t.indexOf('{'); val e = t.lastIndexOf('}')
            if (s < 0 || e <= s) return null
            val o = try { JSONObject(t.substring(s, e + 1)) } catch (x: Exception) { return null }
            return when (o.optString("action").lowercase()) {
                "tap", "click" -> if (o.has("id")) AgentStep.Tap(o.getInt("id")) else null
                "tap_xy" -> {
                    val x = o.optDouble("x", -1.0); val y = o.optDouble("y", -1.0)
                    if (x !in 0.0..1.0 || y !in 0.0..1.0) null else AgentStep.TapXY(x.toFloat(), y.toFloat(), o.optString("label"))
                }
                "type" -> if (o.has("id") && o.has("text")) AgentStep.Type(o.getInt("id"), o.getString("text")) else null
                "scroll" -> AgentStep.Scroll(!o.optString("dir").equals("up", true))
                "back" -> AgentStep.Back
                "home" -> AgentStep.Home
                "open" -> o.optString("app").takeIf { it.isNotBlank() }?.let { AgentStep.Open(it) }
                "wait" -> AgentStep.Wait(o.optLong("ms", 1500).coerceIn(300, 5000))
                "vision" -> AgentStep.Vision
                "done" -> AgentStep.Done(o.optString("say").ifBlank { "Done." })
                "fail" -> AgentStep.Fail(o.optString("why").ifBlank { "I got stuck." })
                else -> null
            }
        }
    }

    fun run(goal: String): AgentResult {
        val log = mutableListOf<String>()
        var useVision = false
        var badAnswers = 0
        for (step in 1..maxSteps) {
            if (io.stopRequested()) return AgentResult(false, Speakable.STOPPED, step - 1, log)
            val snap = io.snapshot()
            // too little in the node tree (games, some web views, custom UIs): ask the vision model
            val visionNow = useVision || snap == null || snap.useful < 3
            val next = if (visionNow) parse(io.look(visionPrompt(goal, log))) else parse(io.think(prompt(goal, snap!!, log)))
            useVision = false
            if (next == null) {
                if (++badAnswers >= 3) return AgentResult(false, "I couldn't work out the next step, boss. Stopping here.", step, log)
                continue
            }
            when (next) {
                is AgentStep.Done -> return AgentResult(true, next.say, step, log + "done")
                is AgentStep.Fail -> return AgentResult(false, next.why, step, log + "fail")
                is AgentStep.Vision -> { useVision = true; log += "looked at the screen" }
                is AgentStep.Tap -> {
                    val n = snap?.nodes?.firstOrNull { it.id == next.id }
                    if (n == null) { log += "tap ${next.id}: not on screen"; continue }
                    if (!guard(n.label, log)) return AgentResult(false, Speakable.CANT_PAY, step, log)
                    // a button with no text at all could be anything: ask first, same as a screenshot tap
                    val ok = if (n.label.isBlank()) io.confirm("That button has no label. Tap it anyway?") else allowed(n.label, log)
                    log += if (ok && io.tap(n.id)) "tapped ${n.label.ifBlank { "an unlabelled button" }.take(30)}" else "didn't tap ${n.label.ifBlank { "an unlabelled button" }.take(30)}"
                }
                is AgentStep.TapXY -> {
                    if (!guard(next.label, log)) return AgentResult(false, Speakable.CANT_PAY, step, log)
                    // a screenshot tap with no readable label always gets a yes first
                    val ok = if (next.label.isBlank()) io.confirm("I want to tap something I can't read. Go ahead?") else allowed(next.label, log)
                    log += if (ok && io.tapXY(next.x, next.y)) "tapped ${next.label.ifBlank { "a spot" }.take(30)}" else "skipped a tap"
                }
                is AgentStep.Type -> {
                    val n = snap?.nodes?.firstOrNull { it.id == next.id }
                    if (PhoneSafety.type(n, next.text) == PhoneSafety.Level.NEVER) {
                        log += "refused to type into ${n?.label ?: "a field"}"
                        return AgentResult(false, "That looks like a password, OTP or card field. I don't type those, boss.", step, log)
                    }
                    log += if (io.type(next.id, next.text)) "typed \"${next.text.take(30)}\"" else "couldn't type"
                }
                is AgentStep.Scroll -> { io.scroll(next.down); log += "scrolled ${if (next.down) "down" else "up"}" }
                is AgentStep.Back -> { io.back(); log += "back" }
                is AgentStep.Home -> { io.home(); log += "home" }
                is AgentStep.Open -> log += if (io.open(next.app)) "opened ${next.app}" else "couldn't open ${next.app}"
                is AgentStep.Wait -> { io.pause(next.ms); log += "waited" }
            }
            io.pause(700)
        }
        return AgentResult(false, "That took more than $maxSteps steps, so I stopped. Here's where I got to.", maxSteps, log)
    }

    /** false = NEVER level: stop the whole task. */
    private fun guard(label: String, log: MutableList<String>): Boolean {
        if (PhoneSafety.tap(label) == PhoneSafety.Level.NEVER) { log += "refused: ${label.take(30)}"; return false }
        return true
    }

    private fun allowed(label: String, log: MutableList<String>): Boolean {
        if (PhoneSafety.tap(label) != PhoneSafety.Level.ASK) return true
        val yes = io.confirm("Tap \"${label.take(40)}\"?")
        if (!yes) log += "you said no to ${label.take(30)}"
        return yes
    }
}
