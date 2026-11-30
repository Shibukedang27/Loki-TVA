package com.loki.agent.brain

import com.loki.agent.brain.tools.FakeToolEnv
import com.loki.agent.brain.tools.ToolCall
import com.loki.agent.brain.tools.ToolResult
import com.loki.agent.bots.NewBot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MemoryAndRecoverTest {
    @Before fun reset() { Recover.store = null; Recover.clear(); ChatCore.pending = null; LastTask.store = null; LastTask.clear() }

    private fun turn(text: String, model: String, ran: MutableList<ToolCall>, bad: (ToolCall) -> Boolean = { false }) =
        ChatCore.respond(text, listOf(ChatMsg("user", text)), "sys", FakeToolEnv(), { LlmResult.Ok(model, "test") }) { c ->
            ran += c
            if (bad(c)) ToolResult(false, "BAD ARGS · url", "Which site should I open, boss?") else ToolResult(true, "OK · ran", "Done it.")
        }

    @Test fun emptyOpenUrlIsFilledFromHisMessage() {
        val ran = mutableListOf<ToolCall>()
        turn("mate analyze my mails and give me a suggestion on how to clean them", """{"tool":"open_url","args":{}}""", ran)
        assertEquals(1, ran.size)
        assertEquals("browser_task", ran[0].name)
        assertTrue(ran[0].args["url"]!!.contains("mail.google.com"))
        assertTrue(ran[0].args["goal"]!!.contains("analyze my mails"))
    }

    @Test fun siteNamesResolve() {
        for ((name, host) in listOf("gmail" to "mail.google.com", "whatsapp" to "web.whatsapp.com", "linkedin" to "linkedin.com",
            "instagram" to "instagram.com", "pinterest" to "pinterest.com", "internshala" to "internshala.com", "youtube" to "youtube.com", "my mails" to "mail.google.com"))
            assertTrue(name, Recover.site(name)!!.contains(host))
        assertNull(Recover.site("hello there"))
    }

    @Test fun shortFollowUpFinishesTheEarlierRequest() {
        val ran = mutableListOf<ToolCall>()
        val first = turn("mate analyze something and suggest how to clean it up", """{"tool":"open_url","args":{}}""", ran) { it.args["url"].isNullOrBlank() }
        assertTrue(first.reply, first.reply.contains("Which site"))
        assertNotNull(Recover.pending(System.currentTimeMillis()))
        ran.clear()
        turn("gmail", """{"tool":"nothing"}""", ran)
        assertEquals("browser_task", ran.single().name)
        assertTrue(ran.single().args["goal"]!!.contains("analyze something"))
        assertTrue(ran.single().args["url"]!!.contains("mail.google.com"))
        assertNull(Recover.pending(System.currentTimeMillis()))
    }

    @Test fun plainOpenStaysOpen() {
        assertEquals("open_url", Recover.fill(ToolCall("open_url", emptyMap()), "open gmail")!!.name)
        assertNull(Recover.fill(ToolCall("open_url", mapOf("url" to "https://x.com")), "open x"))
    }

    @Test fun memoryKeepsTwentyTurnsAndSummarisesOlder() {
        val h = (1..30).flatMap { listOf(ChatMsg("user", "question $it"), ChatMsg("assistant", "answer $it")) }
        assertEquals(40, ChatMemory.window(h).size)
        assertEquals("question 11", ChatMemory.window(h).first().content)
        val s = ChatMemory.summarize(ChatMemory.older(h))
        assertTrue(s, s.contains("He: question 10") && s.contains("He: question 1\n"))
        assertEquals("", ChatMemory.summarize(emptyList()))
    }

    @Test fun factsAreExtractedAndRecalled() {
        assertTrue(ChatMemory.extract("my name is Mithilesh").contains("His name is Mithilesh"))
        assertTrue(ChatMemory.extract("I study at VIT Chennai").any { it.contains("VIT Chennai") })
        assertTrue(ChatMemory.extract("remember that my exam is on 12 December").any { it.contains("12 December") })
        assertTrue(ChatMemory.extract("my password is hunter2").isEmpty())
        assertTrue(ChatMemory.extract("what is my name?").isEmpty())
        val facts = listOf("His name is M", "He studies/works at VIT Chennai", "His exam is on 12 December", "He likes cricket")
        assertEquals("His exam is on 12 December", ChatMemory.recall(facts, "when is my exam")[0])
        val b = ChatMemory.block("He: hi", facts, Recover.PendingTask("analyze my mails", "open_url", "url", 0))
        assertTrue(b.contains("WHAT YOU KNOW") && b.contains("EARLIER IN THIS CHAT") && b.contains("UNFINISHED REQUEST"))
    }

    @Test fun webViewMarkersAreStripped() {
        val wv = "Mozilla/5.0 (Linux; Android 15; A065 Build/AP3A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.135 Mobile Safari/537.36"
        val ua = com.loki.agent.web.Web.cleanUa(wv)
        assertFalse(ua, ua.contains("; wv") || ua.contains("Version/"))
        assertEquals("Mozilla/5.0 (Linux; Android 15; A065 Build/AP3A) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36", ua)
        assertTrue(com.loki.agent.web.Web.googleBlocked("https://accounts.google.com/v3/signin/rejected?x=1"))
        assertFalse(com.loki.agent.web.Web.googleBlocked("https://mail.google.com/mail/u/0/"))
    }

    @Test fun quickBotFlow() {
        val b = NewBot.build(mapOf("name" to "Mail Helper", "tasks" to "sort my mail", "behaviour" to "short and funny"))
        assertEquals("Mail Helper", b.name)
        assertTrue(b.enabled && b.persona.contains("short and funny") && b.persona.contains("sort my mail"))
        assertEquals("New bot", NewBot.build(emptyMap()).name)
    }
}
