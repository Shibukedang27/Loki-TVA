package com.loki.agent.web

import com.loki.agent.brain.tools.FakeToolEnv
import com.loki.agent.brain.tools.Messaging
import com.loki.agent.brain.tools.Mode
import com.loki.agent.brain.tools.PageJs
import com.loki.agent.brain.tools.ToolCall
import com.loki.agent.brain.tools.Typer
import com.loki.agent.brain.tools.WaWeb
import com.loki.agent.brain.ChatCore
import com.loki.agent.testutil.ChromeBrowser
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * WhatsApp's message box is a Lexical editor, so these run against REAL Lexical (npm lexical 0.53 +
 * @lexical/rich-text, bundled into wa/lexical_mock.js from wa/lexical_mock.entry.js) inside the chat mock,
 * in headless Chrome set up like Loki's hidden browser (412 css px, phone DPR, narrow one-pane layout).
 *
 * The 1.7 failure on his phone ("couldn't type into the message box") reproduces here: Lexical applies
 * execCommand's text a tick later, so 1.7's same-call check saw an empty box, fired its fallbacks too and
 * the box ended up holding the message three times; the exact-text check then failed.
 */
class WhatsAppLexicalChromeTest {
    private var chrome: ChromeBrowser? = null
    private val c get() = chrome!!
    private val msg = "Welcome to India, boss!"

    private fun res(p: String) = javaClass.getResourceAsStream(p)!!.bufferedReader().readText()
    private fun mock(opts: String) = res("/wa/chat_mock.html")
        .replaceFirst("<head>", "<head><script>window.WA_OPT=${PageJs.q(opts)}</script>")
        .replace("<!--LEXICAL_HERE-->", "<script>" + res("/wa/lexical_mock.js") + "</script>")
    private fun serve(opts: String) { c.route("https://web.whatsapp.com/") { mock("lexical=1&layout=narrow&out=dataid&$opts") } }
    private fun sent(): List<Pair<String, String>> = JSONArray(c.js("JSON.stringify(window.__sent||[])") ?: "[]").let { a ->
        (0 until a.length()).map { a.getJSONObject(it).getString("to") to a.getJSONObject(it).getString("text") } }
    /** What Lexical itself holds (its editor state), not just what the DOM shows. */
    private fun model() = c.js("String(__composeModel())")
    private fun dom() = c.js(PageJs.wa("return __wa.text()"))
    private val wa = { body: String -> PageJs.wa(body) }

    @Before fun up() {
        assumeTrue("Chrome not installed", ChromeBrowser.chromePath() != null)
        chrome = ChromeBrowser.start(412, 915)
        ChatCore.pending = null
        com.loki.agent.brain.LastTask.store = null; com.loki.agent.brain.LastTask.clear()
    }
    @After fun down() { chrome?.close() }

    private fun openChat(opts: String = "") { serve("open=MITHILESH&$opts"); c.open(WaWeb.HOME)
        assertTrue("real Lexical loaded", c.js("window.LexicalMock&&LexicalMock.version")!!.startsWith("0.")) }

    /** Each way of typing, on its own, against real Lexical: the editor state must hold the text exactly once. */
    @Test fun everyTypingWayWorksOnRealLexical() {
        openChat()
        for (how in Typer.WAYS) {
            assertTrue(how, Typer.clear(c, wa, "__wa.composeEl()"))
            assertEquals("", model())
            c.js(wa("return __lk.prep(__wa.composeEl())")); Thread.sleep(150)
            when (how) {
                "ime" -> c.typeNative(msg)
                "keys" -> c.keysNative(msg)
                else -> c.js(wa("return __lk.insert(__wa.composeEl(),${PageJs.q(how)},${PageJs.q(msg)})"))
            }
            Thread.sleep(400)
            assertEquals(how, msg, model())
            assertEquals(how, msg, dom())
            assertEquals(how, "y", c.js(wa("return __wa.hasSend()")))
        }
    }

    /** The 1.7 bug: one-shot typing with same-call fallbacks put the text in three times. Now it's once. */
    @Test fun oneShotTypingNoLongerDoublesTheText() {
        openChat()
        c.js(wa("return __lk.type(__wa.composeEl(),${PageJs.q(msg)},true)")); Thread.sleep(400)
        assertEquals(msg, model())
        val log = mutableListOf<String>()
        assertEquals("exec", WaWeb.typeCompose(c, msg, log))
        assertEquals(msg, model())
    }

    /** Script input swallowed (and execCommand dead): it falls through to the WebView's own text input. */
    @Test fun scriptTypingIgnoredFallsBackToRealInput() {
        openChat("trustedinput=1")
        val log = mutableListOf<String>()
        assertEquals("ime", WaWeb.typeCompose(c, msg, log))
        assertEquals(msg, model())
        assertTrue(log.toString(), log.any { it.startsWith("exec didn't take") } && log.any { it.startsWith("paste didn't take") })
        // and with no IME commit either (a WebView where commitText does nothing): key events per character
        c.imeWorks = false
        assertEquals("keys", WaWeb.typeCompose(c, "Hi " + msg, log))
        assertEquals("Hi $msg", model())
        assertTrue(c.nativeKeyChars >= msg.length)
    }

    /** A box that takes nothing: an honest failure that says what the box looked like, and nothing is sent. */
    @Test fun deadBoxFailsHonestly() {
        serve("deadbox=1")
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "Mithilesh", "message" to msg)), FakeToolEnv().apply { browser = c; mode = Mode.BYPASS })
        assertFalse(r.sent); assertTrue(sent().isEmpty())
        assertTrue(r.reply, r.reply.startsWith("Not sent, boss: couldn't type into the message box"))
        assertTrue(r.lines.toString(), r.lines.any { it.startsWith("message box: div[") && it.contains("data-tab=10") })
    }

    /** What his phone did (Bypass, to="Mithilesh", "Welcome to India, boss!"), now with real Lexical: sent and read back. */
    @Test fun hisFailedRunNowSendsAndReadsBack() {
        serve("")
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "Mithilesh", "message" to msg)), FakeToolEnv().apply { browser = c; mode = Mode.BYPASS })
        assertTrue(r.reply + r.lines, r.sent)
        assertEquals(listOf("MITHILESH" to msg), sent())
        assertTrue(r.reply, r.reply.startsWith("Sent \"$msg\" to MITHILESH on WhatsApp"))
        assertTrue(r.lines.toString(), r.lines.contains("typed with exec"))
        assertEquals("", model()) // the box is empty again after sending
    }

    /** Ask mode with real Lexical: typed, waits for his yes, then sends exactly once. */
    @Test fun askModeTypesWaitsThenSendsOnce() {
        serve("")
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "Mithilesh", "message" to msg)), FakeToolEnv().apply { browser = c; mode = Mode.ASK })
        assertFalse(r.sent); assertTrue(sent().isEmpty()); assertEquals(msg, model())
        val yes = r.pending!!.run()
        assertTrue(yes.reply, yes.sent)
        assertEquals(listOf("MITHILESH" to msg), sent())
    }

    /** Send pressed with Enter when there's no send button: Lexical's KEY_ENTER_COMMAND sends it. */
    @Test fun enterSendsThroughLexical() {
        openChat()
        assertEquals("exec", WaWeb.typeCompose(c, msg))
        c.js("document.querySelector('footer button[aria-label=Send]').remove();'ok'")
        val out = WaWeb.pressSend(c, "MITHILESH", msg)
        assertTrue(out.toString(), out is com.loki.agent.brain.tools.WaOutcome.Sent)
        assertEquals(listOf("MITHILESH" to msg), sent())
    }

    /** Logged out: it pings him (once), waits, and when he logs in it carries on and sends by itself. */
    @Test fun loginPingThenResumesAutomatically() {
        c.route("https://web.whatsapp.com/") { res("/wa/login_real_trimmed.html") }
        c.onAsk = { reason ->
            assertEquals(WaWeb.LOGIN_ASK, reason)
            // he opens the browser and logs in a few seconds later
            Thread {
                Thread.sleep(3_000)
                c.route("https://web.whatsapp.com/") { mock("lexical=1&layout=narrow&out=dataid") }
                c.js("location.reload();'ok'")
            }.start()
        }
        val log = mutableListOf<String>()
        val out = WaWeb.message(c, "Mithilesh", null, msg, send = true, loginWaitMs = 60_000, log = log)
        assertTrue("$out $log", out is com.loki.agent.brain.tools.WaOutcome.Sent)
        assertEquals(listOf(WaWeb.LOGIN_ASK), c.asked)
        assertEquals(1, c.cleared)
        assertTrue(log.toString(), log.contains("logged in, carrying on"))
        assertEquals(listOf("MITHILESH" to msg), sent())
        assertNull(null)
    }

    /** His two exact messages from the 1.7 phone test, through the chat, in Bypass. */
    @Test fun hisTwoMessagesEndToEnd() {
        val ask = com.loki.agent.brain.BackgroundRegressionTest.ASK
        val redo = com.loki.agent.brain.BackgroundRegressionTest.REDO
        val noModel: (List<com.loki.agent.brain.ChatMsg>) -> com.loki.agent.brain.LlmResult = { error("the model must not be needed") }
        val env = FakeToolEnv().apply { browser = c; mode = Mode.BYPASS }
        // 1st: the message box takes nothing (like his phone): an honest "not sent"
        serve("deadbox=1")
        val first = ChatCore.respond(ask, listOf(com.loki.agent.brain.ChatMsg("user", ask)), "sys", env, noModel)
        assertFalse(first.reply, first.tool!!.ok)
        assertTrue(first.tool!!.call, first.tool!!.call.contains("whatsapp_message(to=\"mithilesh\", text=\"Welcome to India!\")"))
        assertTrue(sent().isEmpty())
        // the box works again; his follow-up re-runs the same task by itself
        serve(""); c.js("location.reload();'ok'"); Thread.sleep(1_500)
        val again = ChatCore.respond(redo, listOf(com.loki.agent.brain.ChatMsg("user", ask), com.loki.agent.brain.ChatMsg("assistant", first.reply),
            com.loki.agent.brain.ChatMsg("user", redo)), "sys", env, noModel)
        assertTrue(again.reply, again.tool!!.ok)
        assertEquals(listOf("MITHILESH" to "Welcome to India!"), sent())
        assertTrue(again.reply, again.reply.contains("Sent \"Welcome to India!\" to MITHILESH"))
        assertTrue(again.reply, again.reply.contains("background"))
        assertFalse(again.openBrowser)
    }

    /** Logged out and he taps Skip on the card: stops at once, nothing typed or sent. */
    @Test fun loginPingSkipStopsAtOnce() {
        c.route("https://web.whatsapp.com/") { res("/wa/login_real_trimmed.html") }
        c.onAsk = { c.replies += "skip" }
        val t0 = System.currentTimeMillis()
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "Mithilesh", "message" to msg)), FakeToolEnv().apply { browser = c; mode = Mode.BYPASS })
        assertTrue(System.currentTimeMillis() - t0 < 20_000)
        assertFalse(r.sent)
        assertTrue(r.reply, r.reply.contains("you skipped the WhatsApp Web login"))
        assertEquals(1, c.cleared)
    }
}
