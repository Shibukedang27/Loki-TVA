package com.loki.agent.brain

import com.loki.agent.brain.tools.ContactMatch
import com.loki.agent.brain.tools.FakeToolEnv
import com.loki.agent.brain.tools.Guard
import com.loki.agent.brain.tools.Intents
import com.loki.agent.brain.tools.Messaging
import com.loki.agent.brain.tools.Phone
import com.loki.agent.brain.tools.ToolCall
import com.loki.agent.brain.tools.ToolResult
import com.loki.agent.brain.tools.ToolRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * His exact messages from the 1.6.1 / 1.6.2 recordings, parsed and routed without the model.
 * The browser side of the same messages runs in a real headless Chrome in WhatsAppWebChromeTest.
 */
class MessagingRegressionTest {
    companion object {
        /** Everything he typed in the 1.6.1 and 1.6.2 recordings that should end in a WhatsApp message. */
        val HIS = listOf(
            "now send hi message to mithilesh on whatsapp",
            "open whatsapp on your browser and send hi message to mithilesh",
            "send a message to mithilesh saying \"hi\" on whatsapp",
            "say hi to mithilesh on whatsapp",
            "say hi to mithilesh on whatsapp from your browser",
        )
    }

    @Before fun reset() { ChatCore.pending = null }

    @Test fun hisMessagesAllBecomeAWhatsAppMessageWithPlainHi() {
        HIS.forEach { m ->
            val c = Intents.message(m)
            assertNotNull(m, c)
            assertEquals(m, "whatsapp_message", c!!.name)
            assertEquals(m, "mithilesh", c.args["to"])
            // 1.6.2 sent the quotes too ("\"hi\""); the text is just hi
            assertEquals(m, "hi", c.args["text"])
        }
    }

    @Test fun hisMessagesNeverReachTheModelOrAPhoneApp() {
        HIS.forEach { m ->
            ChatCore.pending = null
            val ran = mutableListOf<ToolCall>()
            val env = FakeToolEnv()
            ChatCore.respond(m, listOf(ChatMsg("user", m)), "sys", env, { error("the model must not be needed for: $m") }) { c ->
                ran += c; ToolResult(false, "FAILED · test", "Not sent, boss: test.")
            }
            assertEquals(m, listOf("whatsapp_message"), ran.map { it.name })
            assertTrue(env.opened.isEmpty())
        }
    }

    @Test fun quotesAreStripped() {
        assertEquals("hi", Messaging.unquote("\"hi\""))
        assertEquals("hi there", Messaging.unquote("“hi there”"))
        assertEquals("it's fine", Messaging.unquote("it's fine"))
        assertEquals("hi", Messaging.unquote("'\"hi\"'"))
        assertEquals("hi", Intents.message("send \"hi\" to mithilesh on whatsapp")?.args?.get("text"))
        assertEquals("good morning", Intents.message("say 'good morning' to amma on whatsapp")?.args?.get("text"))
    }

    @Test fun otherPhrasings() {
        fun c(t: String) = Intents.message(t)
        assertEquals("whatsapp_message", c("message mithilesh hi on whatsapp")?.name)
        assertEquals("hi", c("message mithilesh hi on whatsapp")?.args?.get("text"))
        assertEquals("I'm running late", c("tell rahul that I'm running late")?.args?.get("text"))
        assertEquals("rahul", c("tell rahul that I'm running late")?.args?.get("to"))
        assertEquals("whatsapp_message", c("send hi to rahul on whatsapp web")?.name)
        assertEquals("whatsapp_message", c("say hello to rahul college using loki browser")?.name)
        assertEquals("rahul college", c("say hello to rahul college using loki browser")?.args?.get("to"))
        assertNull(c("say hi to me"))
        assertNull(c("say hi to rahul")) // no channel: could mean anything
        assertNull(c("tell me a joke"))
        assertNull(c("send it to me"))
        assertNull(c("what's the weather"))
    }

    @Test fun smsAndCallsAreHonestNos() {
        val env = FakeToolEnv()
        val t = ChatCore.respond("sms mom reached home", listOf(ChatMsg("user", "sms mom reached home")), "sys", env, { error("no model") })
        assertTrue(t.reply, t.reply.contains("don't send SMS"))
        assertFalse(Guard.claimsSent(t.reply))
        val call = ChatCore.respond("call 9876543210", listOf(ChatMsg("user", "call 9876543210")), "sys", env, { error("no model") })
        assertTrue(call.reply, call.reply.contains("can't dial"))
        // a model that still asks for the old phone tools gets no phone action
        val r = ToolRunner.run(ToolCall("dial", mapOf("number" to "9876543210")), env)
        assertFalse(r.ok)
        val o = ToolRunner.run(ToolCall("open_app", mapOf("app" to "whatsapp")), env)
        assertTrue(o.ok); assertEquals(listOf("https://web.whatsapp.com/"), env.opened)
        assertTrue(o.reply, o.reply.contains("my browser in the background"))
    }

    @Test fun contactMatching() {
        val names = listOf("Mithilesh Kodali", "Mithun", "Rahul Sharma", "Rahul Verma")
        assertEquals(listOf("Mithilesh Kodali"), ContactMatch.pick("mithilesh", names) { it })
        assertEquals(listOf("Mithilesh Kodali"), ContactMatch.pick("mithilsh", names) { it }) // one typo
        assertEquals(2, ContactMatch.pick("rahul", names) { it }.size)
        assertEquals(listOf("Rahul Verma"), ContactMatch.pick("rahul verma", names) { it })
        // his WhatsApp list in the recording: the chat called MITHILESH beats "Mithilesh Kodali (You)"
        assertEquals(listOf("MITHILESH"), ContactMatch.pick("mithilesh", listOf("Mithilesh Kodali (You)", "MITHILESH", "Mithila Rao")) { it })
        assertEquals("919876543210", Phone.e164("+91 98765 43210"))
        assertEquals("919876543210", Phone.e164("098765 43210"))
    }

    @Test fun replyCheckerNeverClaimsSent() {
        listOf("Sent! Your message is on its way.", "I've sent hi to Mithilesh.", "Message sent to Mithilesh.", "Your message has been delivered.").forEach {
            assertTrue(it, Guard.claimsSent(it))
            assertFalse(it, Guard.clean(it, toolRan = false, userText = HIS[0]) == it)
        }
        listOf("Nothing was sent.", "Tap send, boss.", "Send it, boss?").forEach { assertFalse(it, Guard.claimsSent(it)) }
    }
}
