package com.loki.agent.brain

import com.loki.agent.brain.tools.BrowserEnv
import com.loki.agent.brain.tools.BrowserTools
import com.loki.agent.brain.tools.Contact
import com.loki.agent.brain.tools.ContactLookup
import com.loki.agent.brain.tools.ContactMatch
import com.loki.agent.brain.tools.FakeToolEnv
import com.loki.agent.brain.tools.FakeWhatsAppWeb
import com.loki.agent.brain.tools.Guard
import com.loki.agent.brain.tools.Intents
import com.loki.agent.brain.tools.Mode
import com.loki.agent.brain.tools.Phone
import com.loki.agent.brain.tools.ToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Real messages from 1.6.1 on his phone. Both only opened WhatsApp / web.whatsapp.com and never did
 * the actual job. He's logged in to WhatsApp Web inside Loki Browser, so that's where it happens now.
 */
class MessagingRegressionTest {
    private val m1 = "now send hi message to mithilesh on whatsapp"
    private val m2 = "open whatsapp on your browser and send hi message to mithilesh"

    @Before fun reset() { ChatCore.pending = null }

    private fun env(mode: Mode, wa: FakeWhatsAppWeb = FakeWhatsAppWeb()) = FakeToolEnv().apply { browser = wa; this.mode = mode; installed += "com.whatsapp" }
    private fun say(env: FakeToolEnv, text: String, history: List<ChatMsg> = listOf(ChatMsg("user", text))) =
        ChatCore.respond(text, history, "sys", env, { error("the model must not be needed for: $text") })

    @Test fun bothMessagesRouteToWhatsAppWeb() {
        listOf(m1, m2).forEach { m ->
            val c = Intents.message(m)
            assertNotNull(m, c)
            assertEquals(m, "whatsapp_message", c!!.name)
            assertEquals(m, "mithilesh", c.args["to"])
            assertEquals(m, "hi", c.args["text"])
        }
    }

    @Test fun askModeTypesThenSendsOnlyAfterYes() {
        listOf(m1, m2).forEach { m ->
            ChatCore.pending = null
            val wa = FakeWhatsAppWeb(); val env = env(Mode.ASK, wa)
            val t = say(env, m)
            assertTrue(t.reply, t.reply.contains("Opened your chat with Mithilesh (You) in Loki Browser with \"hi\" typed"))
            assertTrue(t.reply, t.reply.contains("Send it, boss?"))
            assertNotNull(t.confirm)
            assertTrue(wa.sent.isEmpty())
            assertEquals("hi", wa.compose)
            // never the native app or a wa.me link
            assertTrue(env.appsOpened.isEmpty()); assertTrue(env.opened.isEmpty())
            assertTrue(wa.opened.none { it.contains("wa.me") })
            assertFalse(Guard.claimsSent(t.reply))
            val yes = say(env, "yes")
            assertEquals(listOf("Mithilesh (You)" to "hi"), wa.sent)
            assertTrue(yes.reply, yes.reply.startsWith("Sent \"hi\" to Mithilesh (You) on WhatsApp"))
            assertTrue(yes.tool!!.status.startsWith("SENT"))
        }
    }

    @Test fun askModeNoCancels() {
        val wa = FakeWhatsAppWeb(); val env = env(Mode.ASK, wa)
        say(env, m1)
        val no = say(env, "no")
        assertTrue(no.reply, no.reply.contains("Nothing was sent"))
        assertTrue(wa.sent.isEmpty())
        // a later "yes" doesn't send the old one
        ChatCore.respond("yes", listOf(ChatMsg("user", "yes")), "sys", env, { LlmResult.Ok("Yes what, boss?", "On-device") })
        assertTrue(wa.sent.isEmpty())
    }

    @Test fun bypassSendsByItselfAndReadsItBack() {
        listOf(m1, m2).forEach { m ->
            val wa = FakeWhatsAppWeb(); val env = env(Mode.BYPASS, wa)
            val t = say(env, m)
            assertEquals(listOf("Mithilesh (You)" to "hi"), wa.sent)
            assertTrue(t.reply, t.reply.startsWith("Sent \"hi\" to Mithilesh (You) on WhatsApp, boss. It shows as delivered."))
            assertNull(t.confirm)
            assertTrue(t.tool!!.lines.any { it.startsWith("read back") })
            assertTrue(env.appsOpened.isEmpty())
        }
    }

    @Test fun bypassWaitsForLoginOnceThenCarriesOn() {
        val wa = FakeWhatsAppWeb(loggedIn = false, loginAfter = 3); val env = env(Mode.BYPASS, wa)
        val t = say(env, m1)
        assertEquals(1, wa.sent.size)
        assertTrue(t.tool!!.lines.contains("not logged in, showing the login"))
        assertTrue(t.reply.startsWith("Sent"))
        // never logs in: honest, nothing sent
        val wa2 = FakeWhatsAppWeb(loggedIn = false); val t2 = say(env(Mode.BYPASS, wa2), m1)
        assertTrue(t2.reply, t2.reply.contains("isn't logged in"))
        assertFalse(Guard.claimsSent(t2.reply))
    }

    @Test fun neverSaysSentWhenSendFailed() {
        val wa = FakeWhatsAppWeb(sendWorks = false); val env = env(Mode.BYPASS, wa)
        val t = say(env, m1)
        assertTrue(t.reply, t.reply.startsWith("Not sent, boss"))
        assertFalse(t.reply, Guard.claimsSent(t.reply))
        assertTrue(wa.sent.isEmpty())
    }

    @Test fun ambiguousNameAsks() {
        val wa = FakeWhatsAppWeb(chats = listOf("Rahul Sharma", "Rahul Verma")); val env = env(Mode.BYPASS, wa)
        val t = say(env, "send hi message to rahul on whatsapp")
        assertTrue(t.reply, t.reply.contains("Which one"))
        assertTrue(wa.sent.isEmpty())
        val t2 = say(env, "send hi message to rahul verma on whatsapp")
        assertEquals(listOf("Rahul Verma" to "hi"), wa.sent)
        assertTrue(t2.reply.startsWith("Sent"))
    }

    @Test fun meAndNumbers() {
        val wa = FakeWhatsAppWeb(); val env = env(Mode.BYPASS, wa).apply { ownerNumber = "98765 43210" }
        say(env, "send test message to me on whatsapp")
        assertTrue(wa.opened.last(), wa.opened.last().endsWith("send?phone=919876543210"))
        assertEquals("+919876543210" to "test", wa.sent.last())
        assertEquals("919876543210", Phone.e164("+91 98765 43210"))
        assertEquals("919876543210", Phone.e164("098765 43210"))
    }

    @Test fun otherPhrasings() {
        fun c(t: String) = Intents.message(t)
        assertEquals("whatsapp_message", c("message mithilesh hi on whatsapp")?.name)
        assertEquals("hi", c("message mithilesh hi on whatsapp")?.args?.get("text"))
        assertEquals("I'm running late", c("tell rahul that I'm running late")?.args?.get("text"))
        assertEquals("rahul", c("tell rahul that I'm running late")?.args?.get("to"))
        assertEquals("sms_message", c("sms mom reached home")?.name)
        assertEquals("sms_message", c("send a text to mom saying reached home")?.name)
        assertEquals("reached home", c("send a text to mom saying reached home")?.args?.get("text"))
        assertNull(c("tell me a joke"))
        assertNull(c("send it to me"))
        assertNull(c("what's the weather"))
    }

    @Test fun smsAsksForContactsThenTypesNeverSends() {
        val env = FakeToolEnv()
        val t = say(env, "sms mom reached home")
        assertEquals("contacts", t.ask)
        env.contactList = ContactLookup(true, listOf(Contact("Mom", "+91 90000 11111")))
        val t2 = say(env, "sms mom reached home")
        assertEquals(listOf("+91 90000 11111" to "reached home"), env.sms)
        assertTrue(t2.reply.contains("Tap send"))
        assertFalse(Guard.claimsSent(t2.reply))
    }

    @Test fun contactMatching() {
        val names = listOf("Mithilesh Kodali", "Mithun", "Rahul Sharma", "Rahul Verma")
        assertEquals(listOf("Mithilesh Kodali"), ContactMatch.pick("mithilesh", names) { it })
        assertEquals(listOf("Mithilesh Kodali"), ContactMatch.pick("mithilsh", names) { it }) // one typo
        assertEquals(2, ContactMatch.pick("rahul", names) { it }.size)
        assertEquals(listOf("Rahul Verma"), ContactMatch.pick("rahul verma", names) { it })
    }

    @Test fun replyCheckerNeverClaimsSent() {
        listOf("Sent! Your message is on its way.", "I've sent hi to Mithilesh.", "Message sent to Mithilesh.", "Your message has been delivered.").forEach {
            assertTrue(it, Guard.claimsSent(it))
            assertFalse(it, Guard.clean(it, toolRan = false, userText = m1) == it)
        }
        listOf("Nothing was sent.", "Tap send, boss.", "Send it, boss?").forEach { assertFalse(it, Guard.claimsSent(it)) }
    }

    /** Generic Loki Browser control: model steps through a page; no fake "sent". */
    private class Page(var field: String = "text", var button: String = "Search") : BrowserEnv {
        val did = mutableListOf<String>()
        var u = "https://example.com/"
        override fun open(url: String): Boolean { u = url; did += "open $url"; return true }
        override fun url() = u
        override fun sleep(ms: Long) {}
        override fun js(code: String, timeoutMs: Long): String? {
            val b = code.substringAfterLast("}};")
            return when {
                b.contains("__lb.read()") -> """{"title":"Example","url":"$u","text":["Hello"],"controls":[{"tag":"button","label":"$button","secret":false}]}"""
                b.contains("__lb.type(") -> if (field == "password") "secret" else { did += "type"; "typed:x" }
                b.contains("__lb.click(e)") -> { did += "click $button"; "ok" }
                b.contains("__lb.lab(e)") -> button
                b.contains("__lb.enter") -> { did += "enter"; "ok" }
                b.contains("scrollBy") -> "ok"
                else -> null
            }
        }
    }

    @Test fun browserToolsSafety() {
        val pw = Page(field = "password")
        val r = BrowserTools.run(ToolCall("browser_type", mapOf("text" to "hunter2", "into" to "Password")), pw, Mode.BYPASS)
        assertFalse(r.ok); assertTrue(r.status.startsWith("BLOCKED")); assertFalse(pw.did.contains("type"))
        val pay = Page(button = "Pay ₹499")
        val r2 = BrowserTools.run(ToolCall("browser_click", mapOf("text" to "Pay")), pay, Mode.BYPASS)
        assertTrue(r2.status.startsWith("BLOCKED")); assertTrue(pay.did.isEmpty())
        val send = Page(button = "Send")
        val ask = BrowserTools.run(ToolCall("browser_click", mapOf("text" to "Send")), send, Mode.ASK)
        assertNotNull(ask.pending); assertTrue(send.did.isEmpty())
        val by = BrowserTools.run(ToolCall("browser_click", mapOf("text" to "Send")), send, Mode.BYPASS)
        assertTrue(by.ok); assertEquals(listOf("click Send"), send.did)
        assertTrue(BrowserTools.run(ToolCall("browser_read", emptyMap()), send, Mode.ASK).reply.contains("Hello"))
    }

    @Test fun modelDrivenBrowserLoopCantFakeASend() {
        val page = Page()
        val env = FakeToolEnv().apply { browser = page }
        val steps = ArrayDeque(listOf(
            """{"tool":"browser_open","args":{"url":"example.com"}}""",
            """{"tool":"browser_read","args":{}}""",
            """{"tool":"browser_type","args":{"text":"lofi","into":"search"}}""",
            "Done boss, message sent!",
        ))
        val t = ChatCore.respond("do the lofi thing on example", listOf(ChatMsg("user", "x")), "sys", env,
            { LlmResult.Ok(steps.removeFirst(), "On-device") })
        assertEquals(Guard.NOT_SENT, t.reply)
        assertEquals(3, t.tool!!.lines.size)
        assertTrue(page.did.contains("type"))
    }
}
