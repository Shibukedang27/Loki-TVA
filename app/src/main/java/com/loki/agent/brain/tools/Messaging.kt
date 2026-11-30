package com.loki.agent.brain.tools

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/** Fuzzy name matching, pure so it can be tested. */
object ContactMatch {
    private fun norm(s: String) = s.lowercase().replace(Regex("""\(you\)|[^\p{L}\p{N} ]"""), " ").replace(Regex("\\s+"), " ").trim()

    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) { val t = d[j]; d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1); prev = t }
        }
        return d[b.length]
    }

    /** 100 exact, 90 first-name exact, 80 word starts with, 60 contains, 40 one typo. 0 = no match. */
    fun score(query: String, name: String): Int {
        val q = norm(query); val n = norm(name)
        if (q.isEmpty() || n.isEmpty()) return 0
        if (q == n) return 100
        val words = n.split(' ')
        if (q.split(' ').size == 1 && words.first() == q) return 90
        if (q.split(' ').all { qw -> words.any { it == qw } }) return 85
        if (words.any { it.startsWith(q) } || n.startsWith(q)) return 80
        if (q.length >= 4 && n.contains(q)) return 60
        if (q.length >= 5 && words.any { lev(it, q) <= 1 }) return 40
        return 0
    }

    /** Best matches: one = clear winner; several = he has to choose. */
    fun <T> pick(query: String, items: List<T>, name: (T) -> String): List<T> {
        val scored = items.map { it to score(query, name(it)) }.filter { it.second > 0 }
        if (scored.isEmpty()) return emptyList()
        val top = scored.maxOf { it.second }
        return scored.filter { it.second == top }.map { it.first }.distinctBy { name(it).lowercase() }
    }
}

object Phone {
    /** +91 98765 43210, 098765 43210, 9876543210 -> 919876543210 (India default). Null = not a number. */
    fun e164(raw: String, country: String = "91"): String? {
        val plus = raw.trim().startsWith("+")
        var d = raw.filter { it.isDigit() }
        if (d.length < 7 || d.length > 15) return null
        if (plus) return d
        if (d.startsWith("00")) return d.drop(2)
        if (d.length == 11 && d.startsWith("0")) d = d.drop(1)
        return if (d.length == 10) country + d else d
    }

    fun isSelf(q: String) = Regex("""^(me|myself|my ?self|my own number|my number|self|you know me)$""", RegexOption.IGNORE_CASE).matches(q.trim())
}

/** What the WhatsApp Web recipe ended with. */
sealed class WaOutcome {
    /** Read back from the chat: the bubble is there with a tick. */
    data class Sent(val chat: String, val text: String, val status: String) : WaOutcome()
    /** The bubble is there but still shows the clock (no network yet). Not called "sent". */
    data class Queued(val chat: String, val text: String) : WaOutcome()
    data class Ready(val chat: String, val text: String) : WaOutcome()
    data class Ambiguous(val names: List<String>) : WaOutcome()
    data class NotFound(val query: String) : WaOutcome()
    object NeedsLogin : WaOutcome()
    data class Failed(val why: String) : WaOutcome()
}

/**
 * WhatsApp Web in Loki Browser, the same WebView and login he uses by hand. Fixed against the 1.6.2
 * screen recording: Loki Browser shows WhatsApp's narrow one-pane layout (chat list OR chat, no #main),
 * so nothing here depends on #main / .message-out. Steps: back to the list if a chat is open, search,
 * pick the best title, wait for the compose box, type with real input events (native keys if the
 * editor ignores them), press send, and only then read the new outgoing bubble back.
 */
object WaWeb {
    const val HOME = "https://web.whatsapp.com/"
    /** How long a task waits for him to log in after the ping, before giving up (10 minutes). */
    @Volatile var loginWait = 600_000L

    private fun js(b: BrowserEnv, body: String, timeout: Long = 15_000) = b.js(PageJs.wa(body), timeout)

    private fun waitFor(b: BrowserEnv, ms: Long, step: Long = 500, ok: () -> Boolean): Boolean {
        var left = ms
        while (left > 0) { if (ok()) return true; b.sleep(step); left -= step }
        return ok()
    }

    private fun state(b: BrowserEnv) = js(b, "return __wa.state()") ?: "loading"
    private fun obj(s: String?) = try { JSONObject(s ?: "{}") } catch (e: Exception) { JSONObject() }

    /**
     * [who] = name as he said it (searched in WhatsApp Web), or null when [number] is set.
     * [send] = press send (Bypass, or after his yes). [loginWaitMs] = how long to wait for him to log in.
     */
    fun message(b: BrowserEnv, who: String?, number: String?, text: String, send: Boolean, self: Boolean = false,
                ownerName: String = "", loginWaitMs: Long = loginWait, log: MutableList<String> = mutableListOf()): WaOutcome {
        fun say(s: String) { log += s; b.step("WhatsApp · $s") }
        if (!b.url().contains("web.whatsapp.com")) { if (!b.open(HOME)) return WaOutcome.Failed("Loki Browser didn't open"); say("opened web.whatsapp.com") }
        if (!waitFor(b, 45_000, 700) { state(b) != "loading" }) return WaOutcome.Failed("WhatsApp Web didn't finish loading")
        if (state(b) == "login") {
            // the only time he's needed: ping him (notification + chat card), wait, then carry on by itself
            say("not logged in: asked you to log in (notification)")
            b.needUser(LOGIN_ASK, HOME)
            val r = try { b.waitForUser(loginWaitMs) { state(b) == "ready" } } finally { b.userDone() }
            if (r == "skip") return WaOutcome.Failed("you skipped the WhatsApp Web login, so I stopped")
            if (r != "ok") return WaOutcome.NeedsLogin
            say("logged in, carrying on")
        }
        val chat: String
        if (number != null) {
            b.open(HOME + "send?phone=$number")
            say("opening the chat with +$number")
            if (!waitFor(b, 30_000, 700) { js(b, "return __wa.compose()==='y'?'y':(__wa.invalid()==='yes'?'bad':'n')") != "n" }) return WaOutcome.Failed("the chat didn't open")
            if (js(b, "return __wa.invalid()") == "yes") return WaOutcome.Failed("+$number isn't on WhatsApp")
            chat = js(b, "return __wa.header()")?.takeIf { it.isNotBlank() && !it.startsWith("err:") } ?: "+$number"
            say("opened chat $chat")
        } else {
            val q = if (self) ownerName.ifBlank { "You" } else who!!.trim()
            // narrow layout: a chat may be open with no search box on screen; go back to the list
            if (!waitFor(b, 4_000) { js(b, "return __wa.box()") == "y" }) {
                js(b, "return __wa.back()"); say("back to the chat list")
                if (!waitFor(b, 5_000) { js(b, "return __wa.box()") == "y" }) {
                    b.open(HOME)
                    if (!waitFor(b, 30_000, 700) { js(b, "return __wa.box()") == "y" }) return WaOutcome.Failed("couldn't find WhatsApp's search box")
                }
            }
            val slog = mutableListOf<String>()
            val sh = Typer.type(b, { body -> PageJs.wa(body) }, "__wa.boxEl()", q, slog)
            if (sh == null) return WaOutcome.Failed("couldn't type \"$q\" into WhatsApp's search box (${slog.lastOrNull() ?: ""})")
            if (sh != "exec") log += "typed the search with $sh"
            say("searched \"$q\"")
            var titles = emptyList<String>()
            waitFor(b, 8_000, 700) { titles = parse(js(b, "return __wa.results()")); ContactMatch.pick(q, titles) { it }.isNotEmpty() }
            // the list re-renders as search results arrive: wait until it holds still before picking a row
            var stable = 0
            waitFor(b, 3_000, 400) { val now = parse(js(b, "return __wa.results()")); if (now == titles) stable++ else { stable = 0; titles = now }; stable >= 1 }
            val picks = if (self) titles.filter { it.contains("(You)", true) || it.equals("You", true) }.ifEmpty { ContactMatch.pick(q, titles) { it } }
                else ContactMatch.pick(q, titles) { it }.let { p -> if (p.size > 1) p.filter { !it.contains("(You)") }.ifEmpty { p } else p }
            when {
                picks.isEmpty() -> return WaOutcome.NotFound(q)
                picks.size > 1 -> return WaOutcome.Ambiguous(picks.take(5))
            }
            chat = picks.first()
            fun opened() = js(b, "return __wa.opened(${PageJs.q(chat)})") == "y"
            // 1) row-level pointer/mouse events on the row, 2) ArrowDown+Enter from the search box, 3) a native tap
            val pr = js(b, "return __wa.pick(${PageJs.q(chat)})") ?: "nf"
            if (pr == "nf" || pr.startsWith("err:")) return WaOutcome.Failed("couldn't find the row for $chat to open it")
            say("opening chat $chat")
            if (!waitFor(b, 4_000) { opened() }) {
                val k = js(b, "return __wa.keyPick(${PageJs.q(chat)})")
                say("row didn't open; tried arrow keys + Enter ($k)")
                if (!waitFor(b, 4_000) { opened() }) {
                    val p = obj(js(b, "return __wa.pick(${PageJs.q(chat)})") ?: pr)
                    b.tap(p.optInt("x"), p.optInt("y")); say("tapped the chat row")
                    if (!waitFor(b, 8_000) { opened() }) {
                        val h = js(b, "return __wa.header()").orEmpty()
                        return WaOutcome.Failed(if (js(b, "return __wa.compose()") == "y" && h.isNotBlank()) "a different chat opened ($h), not $chat, so I stopped"
                            else "the chat with $chat didn't open (no message box showed up)")
                    }
                }
            }
            say("chat $chat is open")
        }
        val how = typeCompose(b, text, log) ?: return WaOutcome.Failed("couldn't type into the message box (${log.lastOrNull() ?: ""})")
        log += "typed with $how"
        say("typed \"${text.take(40)}\"")
        if (number == null && js(b, "return __wa.opened(${PageJs.q(chat)})") != "y")
            return WaOutcome.Failed("the open chat isn't $chat any more (header says \"${js(b, "return __wa.header()").orEmpty()}\"), so I didn't send")
        if (!send) return WaOutcome.Ready(chat, text)
        return pressSend(b, chat, text, log)
    }

    const val LOGIN_ASK = "Loki needs you to log in to WhatsApp Web"

    /** Puts [text] in WhatsApp's message box (Lexical) with [Typer]; null + a log line describing the box if nothing took. */
    fun typeCompose(b: BrowserEnv, text: String, log: MutableList<String> = mutableListOf()): String? {
        val lib = { body: String -> PageJs.wa(body) }
        if (js(b, "return __wa.compose()") != "y") { log += "no message box"; return null }
        val how = Typer.type(b, lib, "__wa.composeEl()", text, log)
        if (how == "secret") { log += "the message box looks like a password field"; return null }
        if (how == null) log += "message box: " + (js(b, "return __wa.composeInfo()") ?: "?")
        return how
    }

    /** Presses send in the open chat and proves it: a NEW outgoing bubble with this exact text and a tick. */
    fun pressSend(b: BrowserEnv, chat: String, text: String, log: MutableList<String> = mutableListOf()): WaOutcome {
        fun say(s: String) { log += s; b.step("WhatsApp · $s") }
        if (!sameText(js(b, "return __wa.text()") ?: "", text)) return WaOutcome.Failed("the message box doesn't hold \"$text\" any more")
        val before = js(b, "return String(__wa.count(${PageJs.q(text)}))")?.toIntOrNull() ?: 0
        val r = obj(js(b, "return __wa.send()"))
        if (!r.optBoolean("ok")) return WaOutcome.Failed("couldn't find the send button")
        say("pressed send (${r.optString("how")})")
        fun count() = js(b, "return String(__wa.count(${PageJs.q(text)}))")?.toIntOrNull() ?: 0
        if (!waitFor(b, 4_000, 500) { count() > before }) {
            // still in the box: the page ignored the synthetic press, so press for real
            if (sameText(js(b, "return __wa.text()") ?: "", text)) {
                if (r.has("x")) b.tap(r.optInt("x"), r.optInt("y")) else b.keyNative("Enter")
                say("pressed send again (native)")
            }
        }
        var last = JSONObject()
        waitFor(b, 20_000, 700) {
            last = obj(js(b, "return __wa.last(${PageJs.q(text)})"))
            count() > before && last.optString("status").let { it.isNotEmpty() && it != "pending" }
        }
        val grew = count() > before
        val status = last.optString("status")
        return when {
            grew && status.isNotEmpty() && status != "pending" -> {
                say("read back: \"${last.optString("text").take(40)}\" · $status")
                WaOutcome.Sent(chat, last.optString("text"), status)
            }
            grew -> { say("read back: \"${text.take(40)}\" · still a clock"); WaOutcome.Queued(chat, text) }
            else -> WaOutcome.Failed("I pressed send but can't see \"$text\" in the chat")
        }
    }

    private fun sameText(a: String, b: String) = a.replace(Regex("\\s+"), " ").trim() == b.replace(Regex("\\s+"), " ").trim()
    private fun parse(s: String?): List<String> = try { JSONArray(s ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) } } } catch (e: Exception) { emptyList() }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

/**
 * whatsapp_message. WhatsApp always goes through Loki Browser (his WhatsApp Web login).
 * Ask mode stops with the text typed and waits for his yes; Bypass presses send itself.
 * "Sent" is only said when the new bubble was read back with a tick.
 */
object Messaging {
    val NAMES = listOf("whatsapp_message")
    const val SPEC = """whatsapp_message(to: contact name, "me", or number, text)  - WhatsApp Web in Loki Browser: finds the chat and types it@MODE@"""

    fun spec(mode: Mode) = SPEC.replace("@MODE@", if (mode == Mode.BYPASS) "; Bypass is on, so it also presses send" else "; he says yes before it's sent")

    /** "\"hi\"" -> "hi": quotes he typed around the message aren't part of it. */
    fun unquote(s: String): String {
        var t = s.trim()
        val pairs = listOf('"' to '"', '“' to '”', '\'' to '\'', '‘' to '’', '`' to '`')
        var again = true
        while (again && t.length >= 2) {
            again = false
            for ((o, c) in pairs) if (t.first() == o && t.last() == c && t.length >= 2) { t = t.substring(1, t.length - 1).trim(); again = true; break }
        }
        return t
    }

    fun run(call: ToolCall, env: ToolEnv): ToolResult {
        val to = unquote(call.args["to"] ?: call.args["contact"] ?: call.args["name"] ?: call.args["number"] ?: "")
        val text = unquote(call.args["text"] ?: call.args["message"] ?: call.args["body"] ?: "")
        if (to.isEmpty()) return ToolResult(false, "BAD ARGS · to", "Who should I message, boss?")
        if (text.isEmpty()) return ToolResult(false, "BAD ARGS · text", "What should the message say, boss?")
        return whatsapp(to, text, env)
    }

    private fun whatsapp(to0: String, text: String, env: ToolEnv): ToolResult {
        val b = env.browser ?: return ToolResult(false, "NOT AVAILABLE · browser", "Loki Browser isn't available here, so nothing was sent.")
        val prof = com.loki.agent.profile.Boss.p
        // "mom" -> the chat name they gave for that nickname in their profile
        val to = prof.nickname(to0) ?: to0
        val self = Phone.isSelf(to)
        val selfChat = prof.selfChat.trim()
        val selfNumber = env.ownerNumber.ifBlank { prof.phone }
        val number = if (self) (if (selfChat.isNotEmpty()) null else selfNumber.takeIf { it.isNotBlank() }?.let { Phone.e164(it) })
            else Phone.e164(to)?.takeIf { to.count { c -> c.isDigit() } >= 7 }
        val bypass = env.mode == Mode.BYPASS
        val log = mutableListOf<String>()
        val out = WaWeb.message(b, if (number == null) to else null, number, text, send = bypass, self = self, ownerName = selfChat.ifBlank { prof.name.ifBlank { env.ownerName } }, log = log)
        return result(out, log, b)
    }

    private fun result(out: WaOutcome, log: List<String>, b: BrowserEnv): ToolResult = when (out) {
        is WaOutcome.Sent -> ToolResult(true, "SENT · ${out.status}", "Sent \"${out.text}\" to ${out.chat} on WhatsApp, boss. I read it back in the chat: ${out.status}.",
            detail = "WhatsApp Web · ${out.chat} · ${out.status}", lines = log, sent = true)
        is WaOutcome.Queued -> ToolResult(false, "QUEUED · clock", "\"${out.text}\" is in your chat with ${out.chat} but still shows the clock, so it hasn't gone out yet (network?). WhatsApp will send it when it can.",
            detail = "WhatsApp Web · ${out.chat} · waiting to send", lines = log)
        is WaOutcome.Ready -> ToolResult(true, "WAITING · your yes", "Your chat with ${out.chat} is open in my browser with \"${out.text}\" typed. Send it, boss?",
            detail = "WhatsApp Web · ${out.chat} · typed, not sent", lines = log,
            pending = Pending("Send \"${out.text}\" to ${out.chat}?") {
                val l = mutableListOf<String>()
                result(WaWeb.pressSend(b, out.chat, out.text, l), l, b)
            })
        is WaOutcome.Ambiguous -> ToolResult(false, "ASK · ${out.names.size} matches", "A few chats match, boss: ${out.names.joinToString("; ")}. Which one? Say the full name.", lines = log)
        is WaOutcome.NotFound -> ToolResult(false, "NOT FOUND · ${out.query}", "I couldn't find a WhatsApp chat called \"${out.query}\". Nothing was sent. Try the full name or the number.", lines = log)
        WaOutcome.NeedsLogin -> ToolResult(false, "LOGIN · WhatsApp Web", "WhatsApp Web isn't logged in in my browser. I pinged you and waited, but no login came. Tap \"Open browser\" in Loki, log in once (on this phone use \"Link with phone number\"), then say \"try again\". Nothing was sent.", lines = log)
        is WaOutcome.Failed -> ToolResult(false, "FAILED · ${out.why.take(50)}", "Not sent, boss: ${out.why}.", lines = log)
    }
}
