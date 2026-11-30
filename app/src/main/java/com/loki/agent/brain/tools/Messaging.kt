package com.loki.agent.brain.tools

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class Contact(val name: String, val number: String)

/** Contacts lookup result. [granted] false = READ_CONTACTS not given yet. */
data class ContactLookup(val granted: Boolean, val all: List<Contact>)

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
    data class Sent(val chat: String, val text: String, val status: String) : WaOutcome()
    data class Ready(val chat: String, val text: String) : WaOutcome()
    data class Ambiguous(val names: List<String>) : WaOutcome()
    data class NotFound(val query: String) : WaOutcome()
    object NeedsLogin : WaOutcome()
    data class Failed(val why: String) : WaOutcome()
}

/**
 * WhatsApp Web in Loki Browser, the same WebView and login he uses by hand:
 * search the contact, open the chat, type the message, and (only when allowed) press send,
 * then read the last outgoing bubble back to prove it went.
 */
object WaWeb {
    const val HOME = "https://web.whatsapp.com/"

    /** Page side. Selectors cover the 2024-2026 layouts; every lookup has a text fallback. */
    const val JS = """
if(!window.__wa){window.__wa={
 box:function(){return document.querySelector('#side div[contenteditable=true],#side input[type=text],div[aria-label="Search input textbox"],[aria-placeholder*="Search"],input[aria-label*="Search"]')},
 compose:function(){return document.querySelector('#main footer div[contenteditable=true],div[aria-label="Type a message"],div[aria-placeholder="Type a message"],#main div[role=textbox][contenteditable=true]')},
 state:function(){if(document.querySelector('#side,#pane-side,[aria-label="Chat list"]'))return 'ready';
  var t=(document.body&&document.body.innerText||'').toLowerCase();
  if(document.querySelector('canvas[aria-label*="Scan"],[data-ref],div[data-testid=qrcode]')||t.indexOf('link with phone number')>=0||t.indexOf('log into whatsapp')>=0||t.indexOf('use whatsapp on your computer')>=0||t.indexOf('scan to log in')>=0)return 'login';
  return 'loading'},
 search:function(q){var b=__wa.box();if(!b)return 'nobox';__lb.type(b,'');__lb.type(b,q);return 'ok'},
 results:function(){var s=[].slice.call(document.querySelectorAll('#pane-side span[title],[aria-label="Search results."] span[title],[aria-label="Chat list"] span[title]')).filter(__lb.vis).map(function(e){return e.getAttribute('title')});
  var u=[];s.forEach(function(x){if(x&&u.indexOf(x)<0&&x.length<60)u.push(x)});return JSON.stringify(u.slice(0,15))},
 pick:function(title){var e=[].slice.call(document.querySelectorAll('#pane-side span[title],[aria-label="Search results."] span[title],[aria-label="Chat list"] span[title]')).filter(function(x){return __lb.vis(x)&&x.getAttribute('title')===title})[0];
  if(!e)return 'nf';var row=e.closest('[role=listitem],[role=row],[tabindex="-1"],[tabindex="0"]')||e;__lb.click(row);return 'ok'},
 header:function(){var h=document.querySelector('#main header span[title],#main header [dir=auto]');return h?(h.getAttribute('title')||h.innerText||''):''},
 type:function(s){var c=__wa.compose();if(!c)return 'nocompose';if(__lb.secret(c))return 'secret';return 'typed:'+__lb.type(c,s)},
 text:function(){var c=__wa.compose();return c?(c.innerText||'').trim():'nocompose'},
 outs:function(){return document.querySelectorAll('#main .message-out').length},
 send:function(){var i=document.querySelector('#main [data-icon="send"],#main [data-icon="wds-ic-send-filled"]');var b=i?(i.closest('button,[role=button]')||i):document.querySelector('#main button[aria-label="Send"],#main [data-testid="send"],#main [aria-label="Send"]');
  if(b){__lb.click(b);return 'ok'}var c=__wa.compose();if(!c)return 'nobtn';__lb.enter(c);return 'enter'},
 last:function(){var m=[].slice.call(document.querySelectorAll('#main .message-out'));var e=m[m.length-1];if(!e)return JSON.stringify({text:'',status:''});
  var t=e.querySelector('.copyable-text span.selectable-text,span.selectable-text,.copyable-text');var st='';
  if(e.querySelector('[data-icon="msg-dblcheck"],[data-icon="msg-dblcheck-ack"]'))st='delivered';else if(e.querySelector('[data-icon="msg-check"]'))st='sent';else if(e.querySelector('[data-icon="msg-time"]'))st='pending';
  return JSON.stringify({text:(t?t.innerText:e.innerText||'').trim(),status:st})},
 invalid:function(){var t=(document.body.innerText||'').toLowerCase();return (t.indexOf('phone number shared via url is invalid')>=0||t.indexOf('isn\'t on whatsapp')>=0)?'yes':'no'}
}};
"""

    private fun js(b: BrowserEnv, body: String, timeout: Long = 15_000) = b.js(PageJs.call(JS + body), timeout)

    private fun waitFor(b: BrowserEnv, ms: Long, step: Long = 500, ok: () -> Boolean): Boolean {
        var left = ms
        while (left > 0) { if (ok()) return true; b.sleep(step); left -= step }
        return ok()
    }

    /**
     * [who] = name as he said it (searched in WhatsApp Web), or null when [number] is set.
     * [send] = press send (Bypass, or after his yes). [loginWaitMs] = how long to wait for him to log in.
     */
    fun message(b: BrowserEnv, who: String?, number: String?, text: String, send: Boolean, self: Boolean = false,
                ownerName: String = "", loginWaitMs: Long = 180_000, log: MutableList<String> = mutableListOf()): WaOutcome {
        if (!b.url().contains("web.whatsapp.com")) { if (!b.open(HOME)) return WaOutcome.Failed("Loki Browser didn't open"); log += "opened web.whatsapp.com" }
        if (!waitFor(b, 30_000) { js(b, "return __wa.state()") != "loading" }) return WaOutcome.Failed("WhatsApp Web didn't load")
        if (js(b, "return __wa.state()") == "login") {
            log += "not logged in, showing the login"
            if (!waitFor(b, loginWaitMs, 2000) { js(b, "return __wa.state()") == "ready" }) return WaOutcome.NeedsLogin
            log += "logged in"
        }
        var chat: String
        if (number != null) {
            b.open(HOME + "send?phone=$number")
            if (!waitFor(b, 25_000) { js(b, "return __wa.compose()?'y':(__wa.invalid()==='yes'?'bad':'n')") != "n" }) return WaOutcome.Failed("the chat didn't open")
            if (js(b, "return __wa.invalid()") == "yes") return WaOutcome.Failed("+$number isn't on WhatsApp")
            chat = js(b, "return __wa.header()")?.takeIf { it.isNotBlank() } ?: "+$number"
            log += "opened chat $chat"
        } else {
            val q = if (self) ownerName.ifBlank { "You" } else who!!.trim()
            if (!waitFor(b, 10_000) { js(b, "return __wa.box()?'y':'n'") == "y" }) return WaOutcome.Failed("couldn't find WhatsApp's search box")
            js(b, "return __wa.search(${PageJs.q(q)})"); log += "searched \"$q\""
            var titles = emptyList<String>()
            waitFor(b, 6_000, 700) { titles = parse(js(b, "return __wa.results()")); titles.isNotEmpty() }
            val picks = if (self) titles.filter { it.contains("(You)", true) || it.equals("You", true) }.ifEmpty { ContactMatch.pick(q, titles) { it } }
                else ContactMatch.pick(q, titles) { it }.let { p -> if (p.size > 1) p.filter { !it.contains("(You)") }.ifEmpty { p } else p }
            when {
                picks.isEmpty() -> return WaOutcome.NotFound(q)
                picks.size > 1 -> return WaOutcome.Ambiguous(picks.take(5))
            }
            chat = picks.first()
            if (js(b, "return __wa.pick(${PageJs.q(chat)})") != "ok") return WaOutcome.Failed("couldn't open the chat with $chat")
            if (!waitFor(b, 8_000) { js(b, "return __wa.compose()?'y':'n'") == "y" }) return WaOutcome.Failed("the chat with $chat didn't open")
            log += "opened chat $chat"
        }
        val typed = js(b, "return __wa.type(${PageJs.q(text)})") ?: return WaOutcome.Failed("the page stopped answering")
        if (typed == "secret") return WaOutcome.Failed("that box looks like a password field, so I left it")
        if (!typed.startsWith("typed:") || !sameText(js(b, "return __wa.text()") ?: "", text)) return WaOutcome.Failed("couldn't type into the message box")
        log += "typed \"${text.take(40)}\""
        if (!send) return WaOutcome.Ready(chat, text)
        return pressSend(b, chat, text, log)
    }

    /** Presses send in the open chat and proves it from the last outgoing bubble. */
    fun pressSend(b: BrowserEnv, chat: String, text: String, log: MutableList<String> = mutableListOf()): WaOutcome {
        if (!sameText(js(b, "return __wa.text()") ?: "", text)) return WaOutcome.Failed("the message box doesn't hold \"$text\" any more")
        val before = js(b, "return __wa.outs()")?.toIntOrNull() ?: 0
        val r = js(b, "return __wa.send()")
        if (r != "ok" && r != "enter") return WaOutcome.Failed("couldn't find the send button")
        log += "pressed send"
        var last = JSONObject()
        val ok = waitFor(b, 12_000, 600) {
            last = try { JSONObject(js(b, "return __wa.last()") ?: "{}") } catch (e: Exception) { JSONObject() }
            (js(b, "return __wa.outs()")?.toIntOrNull() ?: 0) > before && sameText(last.optString("text"), text) && last.optString("status") != "pending"
        }
        if (!ok) return WaOutcome.Failed("I pressed send but can't see \"$text\" in the chat yet")
        log += "read back: \"${last.optString("text").take(40)}\" · ${last.optString("status").ifBlank { "sent" }}"
        return WaOutcome.Sent(chat, last.optString("text"), last.optString("status").ifBlank { "sent" })
    }

    private fun sameText(a: String, b: String) = a.replace(Regex("\\s+"), " ").trim() == b.replace(Regex("\\s+"), " ").trim()
    private fun parse(s: String?): List<String> = try { JSONArray(s ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) } } } catch (e: Exception) { emptyList() }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

/**
 * whatsapp_message / sms_message. WhatsApp always goes through Loki Browser (his WhatsApp Web login).
 * Ask mode stops with the text typed and waits for his yes; Bypass presses send itself.
 * "Sent" is only said when the sent bubble was read back.
 */
object Messaging {
    val NAMES = listOf("whatsapp_message", "sms_message")
    const val SPEC = """whatsapp_message(to: contact name, "me", or number, text)  - WhatsApp Web in Loki Browser: finds the chat and types it@MODE@
sms_message(to: contact name or number, text)  - opens his SMS app with the text typed; he taps send"""

    fun spec(mode: Mode) = SPEC.replace("@MODE@", if (mode == Mode.BYPASS) "; Bypass is on, so it also presses send" else "; he says yes before it's sent")

    fun run(call: ToolCall, env: ToolEnv): ToolResult {
        val to = (call.args["to"] ?: call.args["contact"] ?: call.args["name"] ?: call.args["number"] ?: "").trim()
        val text = (call.args["text"] ?: call.args["message"] ?: call.args["body"] ?: "").trim()
        if (to.isEmpty()) return ToolResult(false, "BAD ARGS · to", "Who should I message, boss?")
        if (text.isEmpty()) return ToolResult(false, "BAD ARGS · text", "What should the message say, boss?")
        return if (call.name == "sms_message") sms(to, text, env) else whatsapp(to, text, env)
    }

    private fun whatsapp(to: String, text: String, env: ToolEnv): ToolResult {
        val b = env.browser ?: return ToolResult(false, "NOT AVAILABLE · browser", "Loki Browser isn't available here, so nothing was sent.")
        val self = Phone.isSelf(to)
        val number = if (self) env.ownerNumber.takeIf { it.isNotBlank() }?.let { Phone.e164(it) } else Phone.e164(to)?.takeIf { to.count { c -> c.isDigit() } >= 7 }
        val bypass = env.mode == Mode.BYPASS
        val log = mutableListOf<String>()
        val out = WaWeb.message(b, if (number == null) to else null, number, text, send = bypass, self = self, ownerName = env.ownerName, log = log)
        return result(out, text, log, b, bypass)
    }

    private fun result(out: WaOutcome, text: String, log: List<String>, b: BrowserEnv, bypass: Boolean): ToolResult = when (out) {
        is WaOutcome.Sent -> ToolResult(true, "SENT · ${out.status}", "Sent \"${out.text}\" to ${out.chat} on WhatsApp, boss. It shows as ${out.status}.",
            detail = "WhatsApp Web · ${out.chat} · ${out.status}", lines = log, sent = true)
        is WaOutcome.Ready -> ToolResult(true, "WAITING · your yes", "Opened your chat with ${out.chat} in Loki Browser with \"${out.text}\" typed. Send it, boss?",
            detail = "WhatsApp Web · ${out.chat} · typed, not sent", lines = log,
            pending = Pending("Send \"${out.text}\" to ${out.chat}?") {
                val l = mutableListOf<String>()
                result(WaWeb.pressSend(b, out.chat, out.text, l), out.text, l, b, true)
            })
        is WaOutcome.Ambiguous -> ToolResult(false, "ASK · ${out.names.size} matches", "A few chats match, boss: ${out.names.joinToString("; ")}. Which one? Say the full name.", lines = log)
        is WaOutcome.NotFound -> ToolResult(false, "NOT FOUND · ${out.query}", "I couldn't find a WhatsApp chat called \"${out.query}\". Nothing was sent. Try the full name or the number.", lines = log)
        WaOutcome.NeedsLogin -> ToolResult(false, "LOGIN · WhatsApp Web", "WhatsApp Web in Loki Browser isn't logged in. It's open now: log in once (on this phone use \"Link with phone number\"), then ask me again. Nothing was sent.", lines = log)
        is WaOutcome.Failed -> ToolResult(false, "FAILED · ${out.why.take(50)}", "Not sent, boss: ${out.why}.", lines = log)
    }

    private fun sms(to: String, text: String, env: ToolEnv): ToolResult {
        val number = (if (Phone.isSelf(to)) env.ownerNumber.takeIf { it.isNotBlank() }
            else if (to.count { it.isDigit() } >= 7) to.filter { it.isDigit() || it == '+' }
            else {
                val look = env.contacts()
                if (!look.granted) return ToolResult(false, "PERMISSION · contacts", "I need Contacts access to find $to's number. Tap \"allow contacts\" and I'll carry on.", ask = "contacts")
                val m = ContactMatch.pick(to, look.all) { it.name }.distinctBy { it.number.filter { c -> c.isDigit() }.takeLast(10) }
                when {
                    m.isEmpty() -> return ToolResult(false, "NOT FOUND · $to", "No contact called \"$to\", boss. Nothing was sent.")
                    m.size > 1 -> return ToolResult(false, "ASK · ${m.size} matches", "Which one, boss: ${m.take(5).joinToString("; ") { "${it.name} (…${it.number.filter { c -> c.isDigit() }.takeLast(4)})" }}?")
                    else -> m.first().number
                }
            }) ?: return ToolResult(false, "BAD ARGS · number", "I don't have your own number set, boss (CONFIG → Owner).")
        if (!env.openSms(number, text)) return ToolResult(false, "FAILED · no SMS app", "Couldn't open the SMS app. Nothing was sent.")
        return ToolResult(true, "OK · SMS typed", "Opened your SMS to $to with \"$text\" typed. Tap send, boss; I don't send SMS myself.", detail = "SMS · $to · typed, not sent")
    }
}
