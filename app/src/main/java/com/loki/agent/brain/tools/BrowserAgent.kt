package com.loki.agent.brain.tools

import com.loki.agent.brain.ChatMsg
import org.json.JSONObject

/**
 * Loki's own browser agent, built like browser-use / Playwright agents:
 * every step it injects agent.js, takes an indexed snapshot of the interactive elements,
 * asks the model for ONE action by index, does it with real events (falling back to a native
 * tap / native key events when the page ignores synthetic ones), waits for the page to settle,
 * checks whether anything changed, and shows the step live. Up to [MAX_STEPS] steps.
 *
 * Rules in every mode: never type into password / OTP / PIN / card fields, never press pay / buy /
 * order / book. In "Ask for everything", pressing send / post / submit (or Enter in a message box)
 * stops and waits for his yes.
 */
object BrowserAgent {
    const val MAX_STEPS = 25
    val NAMES = listOf("browser_task")

    const val SPEC = """browser_task(goal)  - does a task in Loki Browser by itself, step by step (any website, his logins kept): open, search, click, type, read, scroll"""

    data class El(val i: Int, val role: String, val text: String, val aria: String, val editable: Boolean, val secret: Boolean,
                  val x: Int, val y: Int, val w: Int, val h: Int, val inView: Boolean, val kind: String = "") {
        val label: String get() = (text.ifBlank { aria }).take(80)
        val all: String get() = "$text $aria"
    }

    /** Actions that may legitimately repeat (scrolling down a long page, waiting for a load). */
    private val REPEATABLE = setOf("scroll", "wait", "back")

    data class Snap(val url: String, val title: String, val els: List<El>, val text: String, val scrollY: Int, val scrollH: Int, val vh: Int, val focused: String)

    data class Action(val name: String, val index: Int? = null, val text: String? = null, val url: String? = null, val key: String? = null,
                      val dir: String? = null, val seconds: Double? = null, val answer: String? = null, val success: Boolean = true, val enter: Boolean = false)

    data class Result(val ok: Boolean, val answer: String, val steps: List<String>, val sent: Boolean = false, val pending: Pending? = null, val login: Boolean = false)

    /** What carries over when an Ask-mode yes resumes the run. */
    class State(val goal: String) {
        val history = mutableListOf<String>()
        val steps = mutableListOf<String>()
        var step = 0
        var lastTyped: String? = null
        var sent = false
        var fails = 0
        var lastRead = ""
        var triedLogin = false
    }

    const val SYSTEM = """You control Loki Browser, a real Chrome browser where his logins are kept, to finish his goal.
Each turn you get the page: URL, title, numbered interactive elements and some page text.
Reply with ONE JSON object and nothing else. Actions:
{"action":"click","index":N}
{"action":"type","index":N,"text":"...","enter":false}   (replaces what's in the field; enter=true presses Enter after)
{"action":"clear","index":N}
{"action":"key","key":"Enter"}   (Enter, Escape, Tab, Backspace, ArrowDown, ArrowUp)
{"action":"scroll","direction":"down"}   (or "up"; add "index":N to scroll inside a list)
{"action":"wait","seconds":2}
{"action":"navigate","url":"https://..."}
{"action":"back"}
{"action":"read","index":N}   (index optional: whole page)
{"action":"fill_profile"}   (fills the owner's name, email, phone, username into the empty sign-up/login fields on this page)
{"action":"fill_login"}   (fills the owner's SAVED login for exactly this site, if they saved one; you never see or type passwords)
{"action":"done","success":true,"answer":"what you did or found, quoting the page"}
Boxes marked SEARCH-BOX are for finding things (a contact, a product); the words of a message go in the MESSAGE-BOX,
which usually appears only after you open the chat. Never repeat an action that didn't work; do something different.
Rules: only use indexes from the list. Never type into SECRET fields (passwords, OTPs, PINs, cards). Never press pay, buy, order or book.
On a login page try fill_login first, then click the sign-in button. If there's no saved login, or the page needs an OTP, a captcha or card details,
reply {"action":"ask_user","why":"login"} (or "otp" / "captcha"): Loki pings him,
waits while he does it, then you carry on. If an action did nothing, try another way
(a different element, Enter, scroll, wait). Say done as soon as the goal is met."""

    fun parseSnap(s: String?): Snap? {
        if (s == null || s.startsWith("err:")) return null
        return try {
            val o = JSONObject(s); val a = o.getJSONArray("els")
            Snap(o.optString("url"), o.optString("title"), (0 until a.length()).map { k ->
                val e = a.getJSONObject(k)
                El(e.getInt("i"), e.optString("role"), e.optString("text"), e.optString("aria"), e.optBoolean("editable"), e.optBoolean("secret"),
                    e.optInt("x"), e.optInt("y"), e.optInt("w"), e.optInt("h"), e.optBoolean("inView", true), e.optString("kind"))
            }, o.optString("text"), o.optInt("scrollY"), o.optInt("scrollH"), o.optInt("vh"), o.optString("focused"))
        } catch (e: Exception) { null }
    }

    /** The page as the model sees it: in-view elements first, then the rest, then a text excerpt. */
    fun render(goal: String, st: State, snap: Snap, maxEls: Int = 70): String {
        val els = (snap.els.filter { it.inView } + snap.els.filter { !it.inView }).take(maxEls)
        val lines = els.joinToString("\n") { e ->
            val extra = buildList {
                if (e.aria.isNotBlank() && e.aria != e.text) add("aria=\"${e.aria.take(50)}\"")
                if (e.editable) add(when (e.kind) { "search" -> "EDITABLE SEARCH-BOX"; "compose" -> "EDITABLE MESSAGE-BOX"; else -> "EDITABLE" })
                if (e.secret) add("SECRET")
                if (!e.inView) add(if (e.y > 0) "below" else "above")
            }.joinToString(" ")
            "[${e.i}] ${e.role} \"${e.text.take(60)}\" $extra".trimEnd()
        }
        val more = if (snap.scrollY + snap.vh < snap.scrollH - 20) " (more page below)" else ""
        val hist = st.history.takeLast(8).joinToString("\n").ifBlank { "(none yet)" }
        return "GOAL: $goal\nSTEP ${st.step + 1} of $MAX_STEPS\nDONE SO FAR:\n$hist\n\nPAGE: ${snap.title.take(80)} · ${snap.url.take(120)}$more\n" +
            "ELEMENTS:\n${lines.ifBlank { "(no interactive elements yet; maybe still loading: wait)" }}\n\nTEXT:\n${snap.text.take(1200)}\n\nYour one JSON action:"
    }

    private val KEYS = mapOf("enter" to "Enter", "return" to "Enter", "esc" to "Escape", "escape" to "Escape", "tab" to "Tab",
        "backspace" to "Backspace", "down" to "ArrowDown", "arrowdown" to "ArrowDown", "up" to "ArrowUp", "arrowup" to "ArrowUp", "space" to "Space",
        "pagedown" to "PageDown", "pageup" to "PageUp")

    /** The model's reply as an action. Tolerant: JSON (any key spelling), or click(3) / type(4, "hi"). */
    fun parseAction(reply: String): Action? {
        val t = reply.trim()
        val start = t.indexOf('{')
        if (start >= 0) {
            var depth = 0; var end = -1; var inStr = false; var esc = false
            for (k in start until t.length) {
                val c = t[k]
                if (inStr) { if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false; continue }
                if (c == '"') inStr = true else if (c == '{') depth++ else if (c == '}') { depth--; if (depth == 0) { end = k; break } }
            }
            if (end > start) try {
                var o = JSONObject(t.substring(start, end + 1))
                // {"name":"browser_task","args":{...}} or {"tool":"click","args":{...}} shapes
                val inner = o.optJSONObject("args") ?: o.optJSONObject("arguments") ?: o.optJSONObject("params")
                val name0 = (o.optString("action").ifBlank { o.optString("name").ifBlank { o.optString("tool").ifBlank { o.optString("type") } } }).lowercase()
                if (inner != null) { inner.put("action", name0); o = inner }
                val name = normName(o.optString("action").ifBlank { name0 })
                val idx = listOf("index", "i", "element", "id", "idx").firstNotNullOfOrNull { k -> if (o.has(k)) o.optString(k).filter { it.isDigit() }.toIntOrNull() else null }
                return Action(name ?: return null, idx,
                    text = if (o.has("text")) o.optString("text") else if (o.has("value")) o.optString("value") else null,
                    url = o.optString("url").ifBlank { null }, key = KEYS[o.optString("key").lowercase()] ?: o.optString("key").ifBlank { null },
                    dir = o.optString("direction").ifBlank { o.optString("dir").ifBlank { null } },
                    seconds = if (o.has("seconds")) o.optDouble("seconds") else if (o.has("ms")) o.optDouble("ms") / 1000 else null,
                    answer = o.optString("answer").ifBlank { o.optString("result").ifBlank { o.optString("text").ifBlank { o.optString("why").ifBlank { null } } } },
                    success = if (o.has("success")) o.optBoolean("success", true) else true,
                    enter = o.optBoolean("enter", false) || o.optBoolean("submit", false))
            } catch (e: Exception) { }
        }
        val m = Regex("""\b(click|type|clear|key|press|scroll|wait|navigate|goto|open|back|read|done)\s*\(\s*(.*?)\s*\)""", RegexOption.IGNORE_CASE).find(t) ?: return null
        val name = normName(m.groupValues[1]) ?: return null
        val args = m.groupValues[2]
        val num = Regex("""^\s*(\d+)""").find(args)?.groupValues?.get(1)?.toIntOrNull()
        val str = Regex(""""([^"]*)"|'([^']*)'""").find(args)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        return when (name) {
            "key" -> Action(name, key = KEYS[(str ?: args).trim().lowercase()] ?: (str ?: args).trim())
            "scroll" -> Action(name, num, dir = if (args.contains("up", true)) "up" else "down")
            "wait" -> Action(name, seconds = args.filter { it.isDigit() || it == '.' }.toDoubleOrNull() ?: 2.0)
            "navigate" -> Action(name, url = str ?: args.trim())
            "done" -> Action(name, answer = str ?: args.trim(), success = !args.contains("false", true))
            else -> Action(name, num, text = str)
        }
    }

    private fun normName(n: String): String? = when (n.lowercase().trim().removePrefix("browser_")) {
        "click", "tap", "press_button", "click_element" -> "click"
        "type", "input", "fill", "type_text", "input_text" -> "type"
        "clear" -> "clear"
        "key", "press", "press_key", "keypress", "send_keys", "press_enter" -> "key"
        "scroll", "scroll_down", "scroll_up" -> "scroll"
        "wait", "sleep" -> "wait"
        "navigate", "goto", "go_to", "open", "open_url", "go_to_url", "load" -> "navigate"
        "back", "go_back" -> "back"
        "ask_user", "ask_human", "need_user", "handoff", "take_over", "ask" -> "ask_user"
        "read", "read_text", "extract", "extract_content", "get_text" -> "read"
        "fill_profile", "autofill", "fill_details", "fill_form" -> "fill_profile"
        "fill_login", "login", "sign_in", "fill_password", "autofill_login" -> "fill_login"
        "done", "finish", "answer", "complete", "stop" -> "done"
        else -> null
    }

    /** browser_task as a chat tool. */
    fun tool(call: ToolCall, env: ToolEnv): ToolResult {
        val goal = (call.args["goal"] ?: call.args["task"] ?: call.args["text"] ?: call.args.values.firstOrNull() ?: "").trim()
        if (goal.isEmpty()) return ToolResult(false, "BAD ARGS · goal", "What should I do in the browser, boss?")
        // messages always take the WhatsApp Web recipe: deterministic, read back before "sent"
        Intents.message(goal)?.takeIf { it.name == "whatsapp_message" }?.let { return Messaging.run(it, env) }
        val b = env.browser ?: return ToolResult(false, "NOT AVAILABLE · browser", "Loki Browser isn't available here, so I did nothing.")
        val think = env.think ?: return ToolResult(false, "NOT AVAILABLE · model", "No model is loaded to drive the browser, boss. Nothing was done.")
        // start on the site he named (gmail -> mail.google.com) when the call says where
        call.args["url"]?.let { Targets.normalize(it) }?.let { try { env.openUrl(it) } catch (e: Exception) { false } }
        return toTool(run(goal, b, env.mode, think), b, env.mode, think)
    }

    fun toTool(r: Result, b: BrowserEnv, mode: Mode, think: (List<ChatMsg>) -> String?): ToolResult {
        val status = when {
            r.pending != null -> "WAITING · your yes"
            r.login -> "LOGIN · needed"
            r.ok -> "OK · ${r.steps.size} steps"
            else -> "STOPPED · ${r.steps.size} steps"
        }
        return ToolResult(r.ok || r.pending != null, status, r.answer, detail = "Loki Browser · ${b.url().substringAfter("://").substringBefore('/')}",
            lines = r.steps, sent = r.sent, pending = r.pending)
    }

    /** Where to start when the browser isn't on a page yet. */
    fun startUrl(goal: String): String =
        Targets.url(goal) ?: Targets.find(goal)?.web ?: "https://www.google.com/"

    fun run(goal: String, b: BrowserEnv, mode: Mode, think: (List<ChatMsg>) -> String?, st: State = State(goal), maxSteps: Int = MAX_STEPS): Result {
        if (st.step == 0) {
            val here = b.url()
            val want = Targets.url(goal) ?: Targets.find(goal)?.web
            if (here.isBlank() || here.startsWith("about:") || (want != null && !here.contains(want.substringAfter("://").substringBefore('/')))) {
                val u = want ?: startUrl(goal)
                b.step("opening ${u.substringAfter("://").substringBefore('/')}")
                if (!b.open(u)) return Result(false, "Couldn't open Loki Browser, boss. Nothing was done.", st.steps)
                st.history += "opened $u"
            }
        }
        var nullSnaps = 0; var invalid = 0; var lastSig = ""; var repeats = 0; var blocked = 0
        while (st.step < maxSteps) {
            com.loki.agent.bots.TaskProgress.step(st.step)
            settle(b)
            val snap = parseSnap(b.js(PageJs.call("return __lk.snap(150)")))
            if (snap == null) {
                if (++nullSnaps >= 3) return Result(false, "Loki Browser stopped answering, so I stopped. Nothing else was done.", st.steps)
                b.sleep(1200); continue
            }
            nullSnaps = 0
            // a QR / captcha gate is certain enough to ping him straight away; logins and OTPs the model asks for (ask_user)
            val block = b.js(PageJs.call("return __lk.blocker()")).orEmpty().let { if (it == "qr" || it == "captcha") it else "" }
            if (block.isNotEmpty() || whatsAppLogin(snap)) {
                if (!handOff(b, st, if (block.isEmpty()) "qr" else block, snap.url, handoffWaitMs))
                    return if (lastSkipped) Result(false, "Okay, you skipped that, so I stopped there. Nothing was done.", st.steps, login = true)
                    else Result(false, "${needText(if (block.isEmpty()) "qr" else block, host(snap.url))} I pinged you and waited, but it's still there, so I stopped. Tap \"Open browser\" in Loki, do it, then say \"try again\". Nothing was done.", st.steps, login = true)
                continue
            }
            val reply = think(listOf(ChatMsg("system", SYSTEM), ChatMsg("user", render(goal, st, snap))))
                ?: return Result(false, "The model didn't answer, so I stopped after ${st.step} steps.", st.steps)
            val act = parseAction(reply)
            st.step++
            if (act == null) {
                st.history += "step ${st.step}: (your reply wasn't one JSON action; reply with exactly one)"
                if (++invalid >= 3) return Result(false, "The model kept answering in the wrong format, so I stopped after ${st.step} steps.", st.steps)
                continue
            }
            invalid = 0
            val sig = "${act.name}|${act.index}|${act.text}|${act.key}|${act.url}|${act.dir}|${act.seconds}"
            repeats = if (sig == lastSig) repeats + 1 else 0; lastSig = sig
            // the same action twice already and it's asked for a third time: don't do it, make the model replan
            if (repeats >= 2 && act.name !in REPEATABLE) {
                blocked++
                line(b, st, "same step 3 times · changing approach")
                st.history += "step ${st.step}: NOT DONE: ${describe(act, snap)} was already done twice in a row and didn't get closer. " +
                    "REPLAN: think about why it failed, then use a DIFFERENT element or way (the MESSAGE-BOX not the SEARCH-BOX, press Enter, a row in the list, scroll, open a URL)."
                if (blocked >= 3) return Result(false, "I kept getting stuck on the same step (${describe(act, snap)}), so I stopped after ${st.step} steps. " +
                    if (st.sent) "The send did go through." else "Nothing was sent or bought.", st.steps, sent = st.sent)
                repeats = 0; lastSig = ""
                continue
            }
            if (act.name == "done") {
                val ans = act.answer?.trim().orEmpty().ifBlank { if (act.success) "Done." else "I couldn't finish that." }
                line(b, st, "done · ${ans.take(60)}")
                var text = ans
                if (!st.sent && Guard.claimsSent(text)) text = Guard.NOT_SENT
                return Result(act.success, text, st.steps, sent = st.sent)
            }
            if (act.name == "ask_user") {
                val kind = act.answer?.lowercase()?.let { w -> listOf("captcha", "otp", "qr").firstOrNull { w.contains(it) } } ?: "login"
                // a login they saved for exactly this site: fill it instead of pinging them
                if (kind == "login" && !st.triedLogin && com.loki.agent.web.LoginVault.forUrl(b.url()) != null) {
                    st.triedLogin = true
                    val o = fillLogin(b)
                    st.history += "step ${st.step}: fill_login → ${o.note}"
                    line(b, st, "fill_login ${if (o.ok) "✓" else "✕"} ${o.note.take(50)}")
                    if (o.ok) continue
                }
                val ok = handOff(b, st, kind, snap.url, handoffWaitMs, untilMoved = true)
                st.history += "step ${st.step}: ask_user($kind) → " + if (ok) "he did it; carry on" else "he didn't"
                if (!ok && lastSkipped) return Result(false, "Okay, you skipped that, so I stopped there. Nothing was done.", st.steps, login = true)
                if (!ok) return Result(false, "${needText(kind, host(snap.url))} I pinged you and waited, but nothing changed, so I stopped. Tap \"Open browser\" in Loki, do it, then say \"try again\". Nothing was done.", st.steps, login = true)
                continue
            }
            val out = act(act, snap, b, mode, st, think, maxSteps)
            if (out is Out.Wait) return Result(true, out.question + " Say yes and I'll carry on.", st.steps, pending = out.pending)
            out as Out.Done
            st.history += "step ${st.step}: ${describe(act, snap)} → ${out.note}" + if (repeats >= 1) " (you've now done this twice in a row; if it didn't work, do something different next)" else ""
            line(b, st, "${describe(act, snap)} ${if (out.ok) "✓" else "✕"} ${out.note.take(50)}")
            st.fails = if (out.ok) 0 else st.fails + 1
            if (st.fails >= 5 || repeats >= 6) return Result(false, "I got stuck after ${st.step} steps (last: ${out.note}), so I stopped. " +
                if (st.sent) "The send did go through." else "Nothing was sent or bought.", st.steps, sent = st.sent)
        }
        return Result(false, "I used all $maxSteps steps without finishing, boss." + if (st.sent) " The send did go through." else " Nothing was sent.", st.steps, sent = st.sent)
    }

    @Volatile private var lastSkipped = false

    /** How long a task waits for him after a "Loki needs you" ping before giving up. */
    @Volatile var handoffWaitMs = 600_000L

    fun needText(kind: String, host: String) = when (kind) {
        "qr" -> "Loki needs you to log in on $host (scan the QR or link with your phone number)."
        "captcha" -> "Loki needs you to solve a captcha on $host."
        "otp" -> "Loki needs you to enter a code (OTP) on $host."
        else -> "Loki needs you to log in on $host."
    }

    /** Pings him (notification + chat card with Open browser), waits until the page no longer needs him. */
    private fun handOff(b: BrowserEnv, st: State, kind: String, url: String, maxMs: Long, untilMoved: Boolean = false): Boolean {
        val why = needText(kind, host(url))
        line(b, st, "waiting for you: ${why.removePrefix("Loki needs you to ").removeSuffix(".")}")
        b.needUser(why, url)
        lastSkipped = false
        try {
            val first = b.js(PageJs.call("return __lk.blocker()")).orEmpty().let { if (it.startsWith("err:")) "" else it }
            var skipped = false
            val r = b.waitForUser(maxMs, trustDone = untilMoved) {
                val k = b.js(PageJs.call("return __lk.blocker()"))
                if (k == null || k.startsWith("err:")) false else {
                    // done when the gate he was asked about is gone, or (when the model asked) the page moved on
                    val moved = untilMoved && b.url().let { it.isNotEmpty() && it != url }
                    moved || (if (first.isNotEmpty()) k != first else !untilMoved && k.isEmpty())
                }
            }
            if (r == "ok") { st.history += "he did the $kind step himself; carry on"; line(b, st, "you're done there, carrying on"); return true }
            if (r == "skip") { skipped = true; st.history += "he skipped the $kind step"; line(b, st, "you skipped it") }
            lastSkipped = skipped
            return false
        } finally { b.userDone() }
    }

    private fun line(b: BrowserEnv, st: State, s: String) {
        val l = "${st.step}/$MAX_STEPS · $s"
        st.steps += l; b.step(l)
    }

    private fun describe(a: Action, snap: Snap): String {
        val el = a.index?.let { i -> snap.els.firstOrNull { it.i == i } }
        val who = el?.let { "[${it.i}] \"${it.label.take(30)}\"" } ?: a.index?.let { "[$it]" } ?: ""
        return when (a.name) {
            "type" -> "type \"${a.text?.take(30)}\" into $who"
            "key" -> "press ${a.key}"
            "scroll" -> "scroll ${a.dir ?: "down"}"
            "navigate" -> "go to ${a.url?.take(50)}"
            "wait" -> "wait ${a.seconds ?: 2}s"
            else -> "${a.name} $who".trim()
        }
    }

    sealed class Out {
        data class Done(val ok: Boolean, val note: String) : Out()
        data class Wait(val question: String, val pending: Pending) : Out()
    }

    private fun fp(b: BrowserEnv) = b.js(PageJs.call("return __lk.fp()"), 5_000) ?: ""

    /** Waits until the page stops changing (or 4 s). */
    fun settle(b: BrowserEnv, maxMs: Long = 4_000) {
        var last = fp(b); var waited = 0L
        while (waited < maxMs) {
            b.sleep(400); waited += 400
            val now = fp(b)
            if (now == last && now.isNotEmpty()) return
            last = now
        }
    }

    private fun whatsAppLogin(s: Snap): Boolean = s.url.contains("web.whatsapp.com") &&
        Regex("""scan to log in|link with phone number|log in with phone number|use whatsapp on your computer""", RegexOption.IGNORE_CASE).containsMatchIn(s.text)

    private fun chatty(url: String) = Regex("""whatsapp|telegram|messenger|instagram\.com/direct|linkedin\.com/messaging|mail\.google|outlook|x\.com|twitter|discord|slack""").containsMatchIn(url)

    /** The owner's own details into empty sign-up/login fields. Never passwords, OTPs or cards (agent.js skips those). */
    fun fillProfile(b: BrowserEnv): Out.Done {
        val p = com.loki.agent.profile.Boss.p
        if (p.isEmpty && p.username.isBlank()) return Out.Done(false, "the owner hasn't filled in their profile (CONFIG > Profile), so there's nothing to fill")
        val j = JSONObject().put("name", p.name).put("first", p.firstName).put("last", p.lastName).put("email", p.email).put("phone", p.phone).put("username", p.username)
        val r = try { JSONObject(b.js(PageJs.call("return __lk.fillProfile(" + j + ")")) ?: "{}") } catch (e: Exception) { JSONObject() }
        val f = r.optJSONArray("filled")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        return if (f.isEmpty()) Out.Done(false, "no empty name/email/phone/username fields here") else Out.Done(true, "filled " + f.joinToString(", "))
    }

    /**
     * A saved login, only on exactly its own site (registrable domain, https), checked here on the real URL and
     * again inside the page. Nothing the page says can change where it goes. The password never reaches the model or the log.
     */
    fun fillLogin(b: BrowserEnv): Out.Done {
        val url = b.url()
        val site = com.loki.agent.web.Domains.registrable(com.loki.agent.web.Domains.host(url)) ?: return Out.Done(false, "this page has no proper web address")
        val l = com.loki.agent.web.LoginVault.forUrl(url) ?: return Out.Done(false, "no saved login for $site (or it isn't https); use ask_user with why=login")
        val r = try { JSONObject(b.js(PageJs.call("return __lk.fillLogin(${PageJs.q(site)},${PageJs.q(l.username)},${PageJs.q(l.password)})")) ?: "{}") } catch (e: Exception) { JSONObject() }
        if (r.optString("why") == "domain") return Out.Done(false, "the page isn't on $site any more, so I didn't fill anything")
        if (!r.optBoolean("ok")) return Out.Done(false, "couldn't find the login fields on $site")
        return Out.Done(true, "filled the saved login for $site (" + listOfNotNull("username".takeIf { r.optBoolean("user") }, "password".takeIf { r.optBoolean("pass") }).joinToString(" + ") + "); now press the sign-in button")
    }

    private fun act(a: Action, snap: Snap, b: BrowserEnv, mode: Mode, st: State, think: (List<ChatMsg>) -> String?, maxSteps: Int): Out {
        val el = a.index?.let { i -> snap.els.firstOrNull { it.i == i } }
        fun needEl(): Out.Done? = if (a.index == null) Out.Done(false, "no index given") else if (el == null) Out.Done(false, "there's no element [${a.index}] on this page") else null
        return when (a.name) {
            "fill_profile" -> fillProfile(b)
            "fill_login" -> fillLogin(b)
            "click" -> {
                needEl()?.let { return it }
                el!!
                if (NeverPress.MONEY.containsMatchIn(el.all)) return Out.Done(false, "BLOCKED: \"${el.label}\" is a pay/buy/order/book button; that tap is always his")
                val sendy = NeverPress.SEND.containsMatchIn(el.all) || (el.aria.isBlank() && el.text.isBlank())
                val doIt = { click(b, el, st, sendy && NeverPress.SEND.containsMatchIn(el.all)) }
                if (mode == Mode.ASK && NeverPress.SEND.containsMatchIn(el.all))
                    return Out.Wait("That button is \"${el.label}\" on ${host(snap.url)}. Press it, boss?", Pending("Press \"${el.label}\"?") {
                        val o = doIt()
                        st.history += "step ${st.step}: click [${el.i}] \"${el.label}\" (he said yes) → ${o.note}"
                        line(b, st, "click [${el.i}] \"${el.label.take(30)}\" ${if (o.ok) "✓" else "✕"} ${o.note.take(40)}")
                        toTool(run(st.goal, b, mode, think, st, maxSteps), b, mode, think)
                    })
                doIt()
            }
            "type" -> {
                needEl()?.let { return it }
                el!!
                val text = a.text ?: return Out.Done(false, "no text given")
                if (el.secret) return Out.Done(false, "BLOCKED: that's a password/OTP/card field; I never type there")
                val tlog = mutableListOf<String>()
                val way = Typer.type(b, { body -> PageJs.call(body) }, "${el.i}", text, tlog)
                if (way == "secret") return Out.Done(false, "BLOCKED: secret field")
                val ok = way != null
                val how = when (way) { null, "exec" -> "typed"; "ime", "keys" -> "typed (native $way)"; else -> "typed ($way)" }
                if (ok) st.lastTyped = text
                if (ok && a.enter) {
                    val k = key(b, "Enter", mode, snap, el, st, think, maxSteps)
                    if (k is Out.Wait) return k
                    return Out.Done(true, "$how and pressed Enter")
                }
                Out.Done(ok, if (ok) how else "the field didn't take the text")
            }
            "clear" -> {
                needEl()?.let { return it }
                if (el!!.secret) return Out.Done(false, "BLOCKED: secret field")
                Out.Done(Typer.clear(b, { body -> PageJs.call(body) }, "${el.i}"), "cleared")
            }
            "key" -> key(b, a.key ?: "Enter", mode, snap, null, st, think, maxSteps)
            "scroll" -> {
                val r = obj(b.js(PageJs.call("return __lk.scroll(${PageJs.q(a.dir ?: "down")},${a.index ?: "null"})")))
                Out.Done(r?.optBoolean("ok") == true, if (r?.optBoolean("ok") == true) "scrolled" else "couldn't scroll further")
            }
            "wait" -> { b.sleep(((a.seconds ?: 2.0).coerceIn(0.5, 5.0) * 1000).toLong()); Out.Done(true, "waited") }
            "navigate" -> {
                val u = a.url?.let { Targets.url(it) ?: Targets.normalize(it) } ?: return Out.Done(false, "not a web address")
                Out.Done(b.open(u), "loaded ${host(u)}")
            }
            "back" -> Out.Done(b.back(), "went back")
            "read" -> {
                val r = obj(b.js(PageJs.call("return __lk.read(${a.index ?: "null"})")))
                val t = r?.optString("text").orEmpty()
                st.lastRead = t
                Out.Done(r?.optBoolean("ok") == true, if (t.isBlank()) "nothing readable" else "read: " + t.replace("\n", " | ").take(900))
            }
            else -> Out.Done(false, "unknown action ${a.name}")
        }
    }

    /** JS click, then a native tap at the same spot if the page didn't react. */
    private fun click(b: BrowserEnv, el: El, st: State, isSend: Boolean): Out.Done {
        val before = fp(b)
        val r = obj(b.js(PageJs.call("return __lk.click(${el.i})"))) ?: return Out.Done(false, "the page stopped answering")
        if (!r.optBoolean("ok")) return Out.Done(false, "element [${el.i}] is gone (page changed); look again")
        settle(b, 2_500)
        var changed = fp(b) != before
        var how = "clicked"
        if (!changed && b.tap(r.optInt("x"), r.optInt("y"))) {
            settle(b, 2_500); changed = fp(b) != before; how = "clicked (native tap)"
        }
        if (isSend && changed) {
            // read back: the typed text should now be on the page and out of the box
            val typed = st.lastTyped
            if (typed != null) {
                val page = obj(b.js(PageJs.call("return __lk.read()")))?.optString("text").orEmpty()
                val stillInBox = b.js(PageJs.call("var a=document.activeElement;return a?((a.isContentEditable?a.innerText:a.value)||''):''")).orEmpty()
                if (page.contains(typed.trim()) && !stillInBox.contains(typed.trim())) { st.sent = true; return Out.Done(true, "$how; read back \"${typed.take(30)}\" on the page") }
            }
        }
        return Out.Done(true, if (changed) how else "$how, but the page didn't visibly change")
    }

    private fun key(b: BrowserEnv, k: String, mode: Mode, snap: Snap, el: El?, st: State, think: (List<ChatMsg>) -> String?, maxSteps: Int): Out {
        val focusedEditable = el?.editable ?: snap.els.firstOrNull { it.i.toString() == snap.focused }?.editable ?: false
        val press = {
            val before = fp(b)
            val r = b.js(PageJs.call("return __lk.key(${PageJs.q(k)})"))
            if (r?.contains("secret") == true) Out.Done(false, "BLOCKED: secret field")
            else {
                settle(b, 2_000)
                var how = "pressed $k"
                if (fp(b) == before && b.keyNative(k)) { settle(b, 2_000); how = "pressed $k (native key)" }
                Out.Done(true, how)
            }
        }
        if (k == "Enter" && mode == Mode.ASK && focusedEditable && chatty(snap.url))
            return Out.Wait("Pressing Enter here sends it on ${host(snap.url)}. Go ahead, boss?", Pending("Press Enter (sends)?") {
                val o = press()
                st.history += "step ${st.step}: press Enter (he said yes) → ${o.note}"
                toTool(run(st.goal, b, mode, think, st, maxSteps), b, mode, think)
            })
        return press()
    }

    private fun host(u: String) = u.substringAfter("://").substringBefore('/')
    private fun obj(s: String?): JSONObject? = try { if (s == null || s.startsWith("err:")) null else JSONObject(s) } catch (e: Exception) { null }
}
