package com.loki.agent.brain.tools

import org.json.JSONObject

/**
 * Loki's own browser as the agent sees it: a hidden WebView owned by the Loki app (same cookies and
 * storage as the Loki Browser screen he can open by hand). It never comes to the front during a task;
 * when he's needed (a login, QR, OTP or captcha) [needUser] pings him instead. Tests use headless Chrome.
 */
interface BrowserEnv {
    /** Loads [url] in the hidden browser (never shows it). */
    fun open(url: String): Boolean
    /** Runs JS in the page and returns the decoded result, or null on timeout / no browser. */
    fun js(code: String, timeoutMs: Long = 15_000): String?
    fun url(): String
    fun sleep(ms: Long) { Thread.sleep(ms) }
    /** A real finger tap (MotionEvent) at WebView pixel [x],[y]. For pages that ignore synthetic clicks. */
    fun tap(x: Int, y: Int): Boolean = false
    /** Real text input into whatever has focus, the way a keyboard commits it (InputConnection / IME). */
    fun typeNative(text: String): Boolean = false
    /** Real key events, one per character, into whatever has focus (KeyCharacterMap). */
    fun keysNative(text: String): Boolean = false
    /** A real key press: "Enter", "Escape", "Tab", "Backspace", "ArrowDown", "ArrowUp". */
    fun keyNative(key: String): Boolean = false
    /** WebView back. */
    fun back(): Boolean = js("history.back();'ok'") == "ok"
    /** One line of live progress for the chat tool log and the ongoing notification. */
    fun step(line: String) {}
    /**
     * He has to do something only he can (log in, scan a QR, an OTP, a captcha): a notification plus a
     * chat card with an "Open browser" button. Nothing is shown until he taps it. [userDone] clears it.
     */
    fun needUser(reason: String, url: String) {}
    fun userDone() {}
    /** His answer on the handoff card / notification since the last call: "done" (I'm done), "skip", or null. */
    fun userReply(): String? = null
}

/** Waiting for him after [BrowserEnv.needUser]: "ok" once [ok] holds, "skip" if he tapped Skip, else "timeout". */
fun BrowserEnv.waitForUser(maxMs: Long, stepMs: Long = 2_000, trustDone: Boolean = false, ok: () -> Boolean): String {
    var left = maxMs
    while (left > 0) {
        when (userReply()) {
            "skip" -> return "skip"
            "done" -> if (trustDone || ok()) return "ok" // "I'm done": check now (or take his word); else keep waiting
        }
        if (ok()) return "ok"
        val n = minOf(stepMs, left)
        var slept = 0L
        while (slept < n) { sleep(250); slept += 250; if (userReplyPeek()) break }
        left -= n
    }
    return if (ok()) "ok" else "timeout"
}

private fun BrowserEnv.userReplyPeek(): Boolean = this is PeekReply && peekReply()

/** A BrowserEnv that can say whether an answer is waiting without taking it (so waits react at once). */
interface PeekReply { fun peekReply(): Boolean }

/** "Ask for everything" (default) or "Bypass permissions". */
enum class Mode { ASK, BYPASS }

/** Something waiting for his yes. Runs only when he says yes (or taps Send it). */
data class Pending(val question: String, val run: () -> ToolResult)

/**
 * The injected page scripts, kept as plain .js files under resources/loki so the app, the JVM tests
 * and the headless-Chrome harness all run the exact same code.
 */
object Scripts {
    private fun load(name: String): String =
        (Scripts::class.java.getResourceAsStream("/loki/$name") ?: error("missing script $name")).bufferedReader().use { it.readText() }
    val AGENT: String by lazy { load("agent.js") }
    val WHATSAPP: String by lazy { load("whatsapp.js") }
}

object PageJs {
    fun q(s: String): String = JSONObject.quote(s)
    /** agent.js, then [body] as a function body. Errors come back as "err:...". */
    fun call(body: String) = Scripts.AGENT + "\n(function(){try{" + body + "}catch(x){return 'err:'+x}})()"
    /** agent.js + whatsapp.js, then [body]. */
    fun wa(body: String) = Scripts.AGENT + "\n" + Scripts.WHATSAPP + "\n(function(){try{" + body + "}catch(x){return 'err:'+x}})()"
}

/** The words of a button that Loki must never press (money), or must ask about first in Ask mode (send). */
object NeverPress {
    val MONEY = Regex("""\b(pay|pay now|place order|buy now|buy|checkout|check out|book now|book|confirm (?:order|booking|payment)|purchase|transfer|delete account|subscribe|add money|recharge)\b""", RegexOption.IGNORE_CASE)
    val SEND = Regex("""\b(send|post|submit|publish|share|reply|tweet|comment)\b""", RegexOption.IGNORE_CASE)
}

/**
 * Typing into a page field, checked step by step. Click + focus, then execCommand insertText, then a
 * keyboard-like beforeinput event, then a synthetic paste, then the WebView's own text input (IME
 * commit), then real key events per character. After each way the field must hold exactly the text
 * (not twice, not half) before Loki moves on; between ways it's emptied again.
 *
 * [lib] wraps a JS body with the page scripts (PageJs.call or PageJs.wa); [ref] is the JS for the
 * element (an index like `3` or an expression like `__wa.composeEl()`).
 */
object Typer {
    val WAYS = listOf("exec", "beforeinput", "paste", "ime", "keys")

    fun norm(s: String) = s.replace(Regex("\\s+"), " ").trim()

    fun value(b: BrowserEnv, lib: (String) -> String, ref: String): String? = b.js(lib("return __lk.value($ref)"))

    /** Empties the field: select all, give the editor a moment to see the selection, delete. */
    fun clear(b: BrowserEnv, lib: (String) -> String, ref: String): Boolean {
        fun empty() = (value(b, lib, ref) ?: "x").isEmpty()
        if (empty()) return true
        b.js(lib("return __lk.wipe($ref,'select')")); b.sleep(120)
        b.js(lib("return __lk.wipe($ref,'delete')"))
        if (wait(b, 800) { empty() }) return true
        b.js(lib("return __lk.wipe($ref,'select')")); b.sleep(120); b.keyNative("Backspace")
        return wait(b, 800) { empty() }
    }

    private fun wait(b: BrowserEnv, ms: Long, ok: () -> Boolean): Boolean {
        var left = ms
        while (left > 0) { if (ok()) return true; b.sleep(150); left -= 150 }
        return ok()
    }

    /** Returns the way that worked ("exec", "paste", ...), "secret" when the field is a password/OTP/card one, or null. */
    fun type(b: BrowserEnv, lib: (String) -> String, ref: String, text: String, log: MutableList<String> = mutableListOf()): String? {
        val want = norm(text)
        for (how in WAYS) {
            if (!clear(b, lib, ref)) { log += "couldn't empty the field before $how"; continue }
            val f = try { JSONObject(b.js(lib("return __lk.prep($ref)")) ?: "{}") } catch (e: Exception) { JSONObject() }
            if (f.optString("why") == "secret") return "secret"
            if (!f.optBoolean("ok")) { log += "the field is gone (${f.optString("why")})"; return null }
            b.sleep(120) // editors pick the caret up on selectionchange
            val tried = when (how) {
                "ime" -> { b.tap(f.optInt("x"), f.optInt("y")); b.sleep(150); b.typeNative(text) }
                "keys" -> { b.tap(f.optInt("x"), f.optInt("y")); b.sleep(150); b.keysNative(text) }
                else -> { b.js(lib("return __lk.insert($ref,${PageJs.q(how)},${PageJs.q(text)})")); true }
            }
            if (!tried) continue
            if (wait(b, 1_200) { norm(value(b, lib, ref) ?: "") == want }) return how
            log += "$how didn't take (field: \"${(value(b, lib, ref) ?: "").take(40)}\")"
        }
        clear(b, lib, ref)
        return null
    }
}
