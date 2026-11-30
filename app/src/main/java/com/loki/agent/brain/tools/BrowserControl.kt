package com.loki.agent.brain.tools

import org.json.JSONObject

/**
 * Loki Browser as the agent sees it: the same WebView (same cookies and storage) he logs in with
 * by hand. The real one drives BrowserActivity; tests and the desktop harness use fakes.
 */
interface BrowserEnv {
    /** Brings Loki Browser up and loads [url]. */
    fun open(url: String): Boolean
    /** Runs JS in the page and returns the decoded result, or null on timeout / no browser. */
    fun js(code: String, timeoutMs: Long = 15_000): String?
    fun url(): String
    fun sleep(ms: Long) { Thread.sleep(ms) }
    /** A real finger tap (MotionEvent) at WebView pixel [x],[y]. For pages that ignore synthetic clicks. */
    fun tap(x: Int, y: Int): Boolean = false
    /** Real key events for [text] into whatever has focus (InputConnection / KeyCharacterMap). */
    fun typeNative(text: String): Boolean = false
    /** A real key press: "Enter", "Escape", "Tab", "Backspace", "ArrowDown", "ArrowUp". */
    fun keyNative(key: String): Boolean = false
    /** WebView back. */
    fun back(): Boolean = js("history.back();'ok'") == "ok"
    /** One line of live progress for the chat status line and the browser overlay. */
    fun step(line: String) {}
}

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
