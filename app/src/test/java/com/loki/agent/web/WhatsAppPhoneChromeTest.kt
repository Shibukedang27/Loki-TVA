package com.loki.agent.web

import com.loki.agent.brain.ChatCore
import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.LlmResult
import com.loki.agent.brain.WaTextTest
import com.loki.agent.brain.tools.FakeToolEnv
import com.loki.agent.brain.tools.Messaging
import com.loki.agent.brain.tools.Mode
import com.loki.agent.brain.tools.PageJs
import com.loki.agent.brain.tools.ToolCall
import com.loki.agent.brain.tools.WaWeb
import com.loki.agent.testutil.ChromeBrowser
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * The whole WhatsApp job, from his words to the bubble, against wa/phone_mock.html: WhatsApp Web's late-2026
 * phone layout with real Lexical editors, rows that only open on a row-level mousedown, debounced search
 * results, stale search text and a decoy editable in the chat header. Chrome is set to his Nothing Phone 2
 * (412x915 css px, DPR 2.625). The model is never called: these must run on the recipe alone.
 */
class WhatsAppPhoneChromeTest {
    private var chrome: ChromeBrowser? = null
    private val c get() = chrome!!
    private val noModel: (List<ChatMsg>) -> LlmResult = { error("the model must not be needed") }

    private fun res(p: String) = javaClass.getResourceAsStream(p)!!.bufferedReader().readText()
    private fun serve(opts: String) = c.route("https://web.whatsapp.com/") {
        res("/wa/phone_mock.html").replaceFirst("<head>", "<head><script>window.WA_OPT=${PageJs.q(opts)}</script>")
            .replace("<!--LEXICAL_HERE-->", "<script>" + res("/wa/lexical_mock.js") + "</script>")
    }
    private fun sent(): List<Pair<String, String>> = JSONArray(c.js("JSON.stringify(window.__sent||[])") ?: "[]").let { a ->
        (0 until a.length()).map { a.getJSONObject(it).getString("to") to a.getJSONObject(it).getString("text") } }
    private fun fresh(opts: String) {
        serve(opts); c.open("about:blank"); c.open(WaWeb.HOME); Thread.sleep(400)
        Regex("stale=([^&]+)").find(opts)?.let { assertEquals("stale search text is in the box", it.groupValues[1], c.js(PageJs.wa("return __wa.boxText()"))) }
    }
    private fun env() = FakeToolEnv().apply { browser = c; mode = Mode.BYPASS }
    private fun say(m: String) = ChatCore.respond(m, listOf(ChatMsg("user", m)), "sys", env(), noModel)

    @Before fun up() {
        assumeTrue("Chrome not installed", ChromeBrowser.chromePath() != null)
        chrome = ChromeBrowser.start(412, 915)
        assertEquals(2.625, c.dpr, 0.0)
        ChatCore.pending = null
        com.loki.agent.brain.LastTask.store = null; com.loki.agent.brain.LastTask.clear()
    }
    @After fun down() { chrome?.close() }

    @Test fun viewportIsHisPhone() {
        fresh("")
        assertEquals("412x915@2.625", c.js("innerWidth+'x'+innerHeight+'@'+devicePixelRatio"))
    }

    /** His two exact 1.7.1 messages, with last time's search text still in the box. */
    @Test fun hisTwoMessagesSendTheRightWordsToTheRightPerson() {
        for ((m, want) in WaTextTest.HIS_171) {
            fresh("stale=Rahul")
            val r = say(m)
            assertTrue(m + " -> " + r.reply, r.tool!!.ok)
            assertEquals(m, listOf("Mithilesh" to want.second), sent())
            assertFalse(r.openBrowser)
        }
    }

    /** All the phrasings, end to end: one message, the exact words, to the chat whose name matches. */
    @Test fun everyPhrasingSendsEndToEnd() {
        for ((m, want) in WaTextTest.VARIANTS) {
            fresh("")
            val r = say(m)
            assertTrue(m + " -> " + r.reply, r.tool!!.ok)
            val s = sent()
            assertEquals(m, 1, s.size)
            assertEquals(m, want.second, s[0].second)
            assertTrue(m + " went to " + s[0].first, s[0].first.lowercase().startsWith(want.first.lowercase().split(' ')[0]))
        }
    }

    /** Rows that ignore mouse events entirely: the ArrowDown+Enter fallback opens the chat. */
    @Test fun rowsThatOnlyTakeKeysStillOpen() {
        fresh("keysonly=1&stale=Amma")
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "mithilesh", "text" to "welcome home mate")), env())
        assertTrue(r.reply, r.sent)
        assertEquals(listOf("Mithilesh" to "welcome home mate"), sent())
        assertTrue(c.js("JSON.stringify(__events)")!!.contains("enter:Mithilesh"))
    }

    /** The row opens from the row-level mousedown on the first try (no tap, no keys needed). */
    @Test fun rowOpensOnRowLevelMousedown() {
        fresh("")
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "akhil", "text" to "hi")), env())
        assertTrue(r.reply, r.sent)
        assertTrue(c.js("JSON.stringify(__events)")!!.contains("mousedown:Akhil"))
        assertFalse(c.js("JSON.stringify(__events)")!!.contains("enter:"))
    }

    /** Stale search text is cleared, and the message box is the #main footer one, never the search or the header decoy. */
    @Test fun staleSearchClearedAndComposeIsTheFooterBox() {
        fresh("stale=Project")
        assertEquals("Project", c.js(PageJs.wa("return __wa.boxText()")))
        val r = Messaging.run(ToolCall("whatsapp_message", mapOf("to" to "amma", "text" to "coming home")), env().apply { mode = Mode.ASK })
        assertFalse(r.sent)
        assertEquals("y", c.js(PageJs.wa("return __wa.composeEl().closest('#main footer')?'y':'n'")))
        assertEquals("coming home", c.js("String(__composeModel())"))
        assertEquals("Amma", c.js("String(__open())"))
        assertTrue(sent().isEmpty())
    }

    /** What the generic agent loop sees on WhatsApp: the search box marked SEARCH, the footer box marked MESSAGE (the header decoy is SEARCH). */
    @Test fun agentSnapshotMarksSearchAndMessageBoxes() {
        fresh("open=")
        val list = org.json.JSONObject(c.js(PageJs.call("return __lk.snap(150)"))!!).getJSONArray("els")
        val kinds = (0 until list.length()).map { list.getJSONObject(it) }.filter { it.optBoolean("editable") }.map { it.optString("aria") + "=" + it.optString("kind") }
        assertTrue(kinds.toString(), kinds.any { it.startsWith("Search input textbox") && it.endsWith("=search") })
        c.js(PageJs.wa("return __wa.pick('Amma')")); Thread.sleep(500)
        val chat = org.json.JSONObject(c.js(PageJs.call("return __lk.snap(150)"))!!).getJSONArray("els")
        val k2 = (0 until chat.length()).map { chat.getJSONObject(it) }.filter { it.optBoolean("editable") }.map { it.optString("aria") + "=" + it.optString("kind") }
        assertTrue(k2.toString(), k2.any { it.startsWith("Type a message") && it.endsWith("=compose") })
        assertTrue(k2.toString(), k2.filter { it.startsWith("Search") }.all { it.endsWith("=search") })
    }
}
