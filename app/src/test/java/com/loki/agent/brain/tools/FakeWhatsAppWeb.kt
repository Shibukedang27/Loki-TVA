package com.loki.agent.brain.tools

import org.json.JSONArray
import org.json.JSONObject

/**
 * A pretend WhatsApp Web in Loki Browser. Answers the recipe's __wa.* calls the way the real page
 * does, and records what really got sent.
 */
class FakeWhatsAppWeb(
    var chats: List<String> = listOf("Mithilesh (You)", "Rahul Sharma", "Mom"),
    var loggedIn: Boolean = true,
    /** state checks before he finishes logging in (simulates scanning / linking once) */
    var loginAfter: Int = -1,
    var sendWorks: Boolean = true,
) : BrowserEnv {
    var url = ""
    val opened = mutableListOf<String>()
    var query = ""
    var chat: String? = null
    var compose = ""
    val sent = mutableListOf<Pair<String, String>>()
    private var stateCalls = 0

    override fun open(url: String): Boolean { this.url = url; opened += url
        Regex("""send\?phone=(\d+)""").find(url)?.let { chat = "+" + it.groupValues[1]; compose = "" }
        return true }
    override fun url() = url
    override fun sleep(ms: Long) {}

    override fun js(code: String, timeoutMs: Long): String? {
        val body = code.substringAfterLast("}};").substringAfter("return ", "")
        fun arg() = Regex("""\((".*")\)""").find(body)?.groupValues?.get(1)?.let { JSONArray("[$it]").getString(0) } ?: ""
        return when {
            body.startsWith("__wa.state()") -> { stateCalls++; if (!loggedIn && loginAfter >= 0 && stateCalls > loginAfter) loggedIn = true; if (loggedIn) "ready" else "login" }
            body.startsWith("__wa.box()") -> "y"
            body.startsWith("__wa.search(") -> { query = arg(); "ok" }
            body.startsWith("__wa.results()") -> JSONArray(chats.filter { c -> query.lowercase().split(' ').all { c.lowercase().contains(it) } }).toString()
            body.startsWith("__wa.pick(") -> { val t = arg(); if (t in chats) { chat = t; compose = ""; "ok" } else "nf" }
            body.startsWith("__wa.compose()") -> if (chat != null) "y" else "n"
            body.startsWith("__wa.invalid()") -> "no"
            body.startsWith("__wa.header()") -> chat ?: ""
            body.startsWith("__wa.type(") -> { compose = arg(); "typed:$compose" }
            body.startsWith("__wa.text()") -> compose
            body.startsWith("__wa.outs()") -> sent.size.toString()
            body.startsWith("__wa.send()") -> { if (sendWorks && compose.isNotEmpty()) { sent += chat!! to compose; compose = "" }; "ok" }
            body.startsWith("__wa.last()") -> JSONObject().put("text", sent.lastOrNull()?.second ?: "").put("status", if (sent.isEmpty()) "" else "delivered").toString()
            else -> null
        }
    }
}
