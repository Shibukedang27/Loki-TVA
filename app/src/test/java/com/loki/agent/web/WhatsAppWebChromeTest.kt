package com.loki.agent.web

import com.loki.agent.brain.ChatCore
import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.MessagingRegressionTest
import com.loki.agent.brain.tools.FakeToolEnv
import com.loki.agent.brain.tools.Guard
import com.loki.agent.brain.tools.Messaging
import com.loki.agent.brain.tools.Mode
import com.loki.agent.brain.tools.PageJs
import com.loki.agent.brain.tools.ToolCall
import com.loki.agent.brain.tools.WaOutcome
import com.loki.agent.brain.tools.WaWeb
import com.loki.agent.testutil.ChromeBrowser
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * The WhatsApp Web recipe and its injected scripts, run for real in headless Chrome set up like
 * Loki Browser on his phone. Pages:
 *  - the real WhatsApp Web login page (saved from web.whatsapp.com, scripts stripped, QR token redacted)
 *  - chat_mock.html: a logged-in WhatsApp stand-in with Lexical-style editors that ignore plain DOM edits,
 *    in the narrow one-pane layout the recording showed (no #main, no .message-out) and the wide one.
 * Served at https://web.whatsapp.com/ through request interception; nothing touches the network.
 */
class WhatsAppWebChromeTest {
    private var chrome: ChromeBrowser? = null
    private val c get() = chrome!!

    private fun res(p: String) = javaClass.getResourceAsStream(p)!!.bufferedReader().readText()
    private fun mock(opts: String) = res("/wa/chat_mock.html").replaceFirst("<head>", "<head><script>window.WA_OPT=${PageJs.q(opts)}</script>")

    @Before fun up() {
        assumeTrue("Chrome not installed", ChromeBrowser.chromePath() != null)
        chrome = ChromeBrowser.start()
        ChatCore.pending = null
    }
    @After fun down() { chrome?.close() }

    private fun serve(opts: String) { c.route("https://web.whatsapp.com/") { mock(opts) } }
    private fun sent(): List<Pair<String, String>> = JSONArray(c.js("JSON.stringify(window.__sent||[])") ?: "[]").let { a ->
        (0 until a.length()).map { a.getJSONObject(it).getString("to") to a.getJSONObject(it).getString("text") } }
    private fun env(mode: Mode) = FakeToolEnv().apply { browser = c; this.mode = mode }

    @Test fun realLoginPageIsSeenAsLoginAndNothingIsTyped() {
        c.route("https://web.whatsapp.com/") { res("/wa/login_real_trimmed.html") }
        c.open(WaWeb.HOME)
        assertEquals("login", c.js(PageJs.wa("return __wa.state()")))
        val log = mutableListOf<String>()
        val out = WaWeb.message(c, "mithilesh", null, "hi", send = true, loginWaitMs = 1_000, log = log)
        assertEquals(WaOutcome.NeedsLogin, out)
        assertTrue(log.toString(), log.contains("not logged in: asked you to log in (notification)"))
        // he was pinged once (notification + chat card) and the ping was cleared when Loki stopped waiting
        assertEquals(listOf(WaWeb.LOGIN_ASK), c.asked)
        assertEquals(1, c.cleared)
    }

    @Test fun narrowLayoutBypassSendsAndReadsBack() {
        serve("layout=narrow&out=dataid")
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "mithilesh", "text" to "hi")), env(Mode.BYPASS))
        assertTrue(r.reply, r.sent)
        assertEquals(listOf("MITHILESH" to "hi"), sent())
        assertTrue(r.reply, r.reply.startsWith("Sent \"hi\" to MITHILESH on WhatsApp"))
        assertTrue(r.status, r.status == "SENT · sent" || r.status == "SENT · delivered")
        assertTrue(r.lines.toString(), r.lines.any { it.startsWith("read back") })
        // the 1.6.2 selectors would have failed here: there's no #main and no .message-out at all
        assertEquals("0", c.js("String(document.querySelectorAll('#main .message-out').length)"))
        assertTrue(c.stepsSeen.any { it.startsWith("WhatsApp · ") })
    }

    @Test fun chatAlreadyOpenGoesBackToTheListFirst() {
        serve("layout=narrow&out=dataid&open=Amma")
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "mithilesh", "text" to "hi")), env(Mode.BYPASS))
        assertTrue(r.reply, r.sent)
        assertEquals(listOf("MITHILESH" to "hi"), sent())
        assertTrue(r.lines.toString(), r.lines.contains("back to the chat list"))
    }

    @Test fun wideLayoutAndOtherBubbleMarkings() {
        for (opts in listOf("layout=wide&out=class", "layout=wide&out=ticks", "layout=narrow&out=ticks", "layout=narrow&out=class")) {
            ChatCore.pending = null
            serve(opts); c.open("about:blank")
            val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "rahul college", "text" to "notes bhej de")), env(Mode.BYPASS))
            assertTrue("$opts: ${r.reply} ${r.lines}", r.sent)
            assertEquals(opts, listOf("Rahul College" to "notes bhej de"), sent())
        }
    }

    @Test fun offlineStaysOnTheClockAndIsNotCalledSent() {
        serve("layout=narrow&out=dataid&offline=1")
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "amma", "text" to "reached")), env(Mode.BYPASS))
        assertFalse(r.sent)
        assertTrue(r.status, r.status.startsWith("QUEUED"))
        assertFalse(r.reply, Guard.claimsSent(r.reply))
    }

    @Test fun askModeTypesThenSendsOnlyAfterYes() {
        serve("layout=narrow&out=dataid")
        val e = env(Mode.ASK)
        val t = ChatCore.respond(MessagingRegressionTest.HIS[0], listOf(ChatMsg("user", MessagingRegressionTest.HIS[0])), "sys", e, { error("no model") })
        assertNotNull(t.confirm)
        assertTrue(t.reply, t.reply.contains("with \"hi\" typed"))
        assertTrue(sent().isEmpty())
        assertEquals("hi", c.js(PageJs.wa("return __wa.text()")))
        val yes = ChatCore.respond("yes", listOf(ChatMsg("user", "yes")), "sys", e, { error("no model") })
        assertEquals(listOf("MITHILESH" to "hi"), sent())
        assertTrue(yes.reply, yes.reply.startsWith("Sent \"hi\" to MITHILESH"))
    }

    @Test fun askModeNoCancelsAndSendsNothing() {
        serve("layout=narrow&out=dataid")
        val e = env(Mode.ASK)
        ChatCore.respond(MessagingRegressionTest.HIS[3], listOf(ChatMsg("user", MessagingRegressionTest.HIS[3])), "sys", e, { error("no model") })
        val no = ChatCore.respond("no", listOf(ChatMsg("user", "no")), "sys", e, { error("no model") })
        assertTrue(no.reply.contains("Nothing was sent"))
        assertTrue(sent().isEmpty())
    }

    /** Every message from his recordings, start to finish, Bypass on, no model involved. */
    @Test fun hisExactMessagesEndToEnd() {
        MessagingRegressionTest.HIS.forEach { m ->
            ChatCore.pending = null
            serve("layout=narrow&out=dataid"); c.open("about:blank")
            val t = ChatCore.respond(m, listOf(ChatMsg("user", m)), "sys", env(Mode.BYPASS), { error("model must not be needed for: $m") })
            assertEquals(m, listOf("MITHILESH" to "hi"), sent())
            assertTrue("$m -> ${t.reply}", t.reply.startsWith("Sent \"hi\" to MITHILESH on WhatsApp"))
            assertEquals(m, "tool", t.via)
        }
    }

    @Test fun nativeTapFallbackWhenRowsIgnoreScriptClicks() {
        serve("layout=narrow&out=dataid&trustedonly=1")
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "mithilesh", "text" to "hi")), env(Mode.BYPASS))
        assertTrue(r.reply + r.lines, r.sent)
        assertTrue("a real tap was needed", c.taps >= 1)
        assertTrue(r.lines.toString(), r.lines.contains("tapped the chat row"))
    }

    @Test fun slowChatOpenIsWaitedFor() {
        serve("layout=narrow&out=dataid&slow=1")
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "mithilesh", "text" to "hi")), env(Mode.BYPASS))
        assertTrue(r.reply + r.lines, r.sent)
    }

    @Test fun byNumber() {
        serve("layout=narrow&out=dataid")
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "+91 98765 43210", "text" to "test")), env(Mode.BYPASS))
        assertTrue(r.reply + r.lines, r.sent)
        assertEquals(listOf("+919876543210" to "test"), sent())
        assertTrue(c.url().contains("send?phone=919876543210"))
    }

    @Test fun ambiguousAndUnknownNamesSendNothing() {
        serve("layout=narrow&out=dataid")
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "mithi", "text" to "hi")), env(Mode.BYPASS))
        assertFalse(r.sent); assertTrue(r.reply, r.reply.contains("Which one") || r.reply.contains("couldn't find"))
        val r2 = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "zebra person", "text" to "hi")), env(Mode.BYPASS))
        assertFalse(r2.sent); assertTrue(r2.reply, r2.reply.contains("couldn't find"))
        assertTrue(sent().isEmpty())
    }

    /** A Lexical-style box throws away plain DOM edits; insertText gets through; real keyboard input always does. */
    @Test fun lexicalEditorIgnoresPlainEditsButTakesRealInput() {
        serve("layout=narrow&out=dataid&open=MITHILESH"); c.open(WaWeb.HOME)
        c.js("(function(){var e=document.querySelector('footer [contenteditable]');e.innerText='plain set';return 'ok'})()")
        Thread.sleep(200)
        assertEquals("", c.js(PageJs.wa("return __wa.text()")))
        val log = mutableListOf<String>()
        assertEquals("exec", WaWeb.typeCompose(c, "real input", log))
        assertEquals("real input", c.js(PageJs.wa("return __wa.text()")))
        // typing again replaces, never appends
        assertEquals("exec", WaWeb.typeCompose(c, "from keyboard", log))
        assertEquals("from keyboard", c.js(PageJs.wa("return __wa.text()")))
    }

    /** Editors that ignore execCommand: the next way (a keyboard-like beforeinput event) takes it and it still sends. */
    @Test fun strictEditorsFallBackToTheNextWay() {
        serve("layout=narrow&out=dataid&strict=1")
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "mithilesh", "text" to "hi")), env(Mode.BYPASS))
        assertTrue(r.reply + r.lines, r.sent)
        assertEquals(listOf("MITHILESH" to "hi"), sent())
        assertTrue(r.lines.toString(), r.lines.any { it.startsWith("exec didn't take") })
        assertTrue(r.lines.toString(), r.lines.contains("typed with beforeinput"))
    }

    @Test fun scriptsReportNothingFromTheLoginPage() {
        c.route("https://web.whatsapp.com/") { res("/wa/login_real_trimmed.html") }
        c.open(WaWeb.HOME)
        assertEquals("n", c.js(PageJs.wa("return __wa.box()")))
        assertEquals("n", c.js(PageJs.wa("return __wa.compose()")))
        assertNull(null)
    }
}
