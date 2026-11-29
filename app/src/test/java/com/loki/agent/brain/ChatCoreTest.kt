package com.loki.agent.brain

import com.loki.agent.brain.tools.FakeToolEnv
import com.loki.agent.brain.tools.FinanceNote
import com.loki.agent.brain.tools.Guard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCoreTest {
    private val env = FakeToolEnv()
    private var asked = 0
    private fun model(reply: String): (List<ChatMsg>) -> LlmResult = { asked++; LlmResult.Ok(reply, "Groq") }
    private val down: (List<ChatMsg>) -> LlmResult = { asked++; LlmResult.Fail(listOf("offline")) }
    private fun hist(t: String) = listOf(ChatMsg("user", t))

    @Test fun obviousReminderSkipsTheModel() {
        val t = "Remind me to submit the DBMS assignment tomorrow at 10"
        val turn = ChatCore.respond(t, hist(t), "sys", env, model("Reminder set!"), clock = { 5L })
        assertEquals(0, asked)
        assertTrue(turn.tool!!.ok)
        assertTrue(turn.tool!!.call.startsWith("> add_reminder("))
        assertTrue(turn.reply.startsWith("Done, boss") || turn.reply.contains("tomorrow 10:00"))
        assertEquals(1, env.reminders.size)
        assertEquals(5L, turn.tool!!.at)
    }

    @Test fun modelToolCallRuns() {
        val turn = ChatCore.respond("make me a pin picture of a lamp", hist("x"), "sys", env,
            model("""{"tool":"plan_pins","args":{}}"""))
        assertTrue(turn.tool!!.ok)
        assertEquals("Groq", turn.via)
        assertTrue(turn.reply.contains("review queue"))
    }

    @Test fun modelAsksForMissingToolGetsHonestNo() {
        val turn = ChatCore.respond("And email my HOD that I'll be late", hist("x"), "sys", env,
            model("""{"tool":"send_email","args":{"to":"HOD"}}"""))
        assertFalse(turn.tool!!.ok)
        assertTrue(turn.tool!!.status.startsWith("NOT AVAILABLE"))
        assertTrue(env.calls.isEmpty())
    }

    @Test fun fakeClaimIsReplaced() {
        val turn = ChatCore.respond("give me access to the admin panel", hist("x"), "sys", env, model("Access granted. You're in."))
        assertEquals(Guard.HONEST, turn.reply)
        assertNull(turn.tool)
    }

    @Test fun normalAnswerPassesThrough() {
        val turn = ChatCore.respond("what is a deadlock", hist("x"), "sys", env, model("Two processes waiting on each other, boss. Forever."))
        assertEquals("Two processes waiting on each other, boss. Forever.", turn.reply)
        assertNull(turn.note)
    }

    @Test fun financeGetsNote() {
        val turn = ChatCore.respond("Gold or Nifty for 5k a month?", hist("x"), "sys", env, model("For 5k a month over 5+ years, a Nifty 50 index SIP is the usual core."))
        assertEquals(FinanceNote.NOTE, turn.note)
    }

    @Test fun noModelSaysSo() {
        val turn = ChatCore.respond("hi", hist("hi"), "sys", env, down)
        assertTrue(turn.failed)
        assertTrue(turn.reply.startsWith("No model answered"))
        assertNull(turn.tool)
    }

    @Test fun systemPromptGoesFirst() {
        var seen: List<ChatMsg> = emptyList()
        ChatCore.respond("hi", hist("hi"), "SYSTEM", env, { seen = it; LlmResult.Ok("Hey boss.", "x") })
        assertEquals(ChatMsg("system", "SYSTEM"), seen.first())
        assertEquals("hi", seen.last().content)
    }
}

class PersonaTest {
    @Test fun chatPersonaIsToneOnly() {
        val p = Persona.chat("Mithilesh", "2026-11-30T09:00", "")
        assertTrue(p.contains("boss"))
        assertTrue(p.contains("\"tool\""))
        listOf("friday", "marvel", "stark", "jarvis", "avengers").forEach { assertFalse(it, p.lowercase().contains(it)) }
    }

    @Test fun smsStaysShortAndSarcasmIsOptional() {
        val plain = Persona.sms("Mithilesh", "now", "", sarcastic = false)
        val dry = Persona.sms("Mithilesh", "now", "", sarcastic = true)
        assertTrue(plain.contains("300"))
        assertTrue(dry.contains("sarcastic"))
        assertFalse(plain.contains("sarcastic"))
    }

    @Test fun cannedLines() {
        listOf("ack", "unknown", "nothing_to_skip", "paused", "resumed").forEach { k ->
            assertTrue(Persona.line(k, false).isNotBlank())
            assertTrue(Persona.line(k, true).isNotBlank())
            assertTrue(Persona.line(k, true).length <= 160)
        }
        assertTrue(Persona.line("paused", false).contains("RESUME"))
        assertTrue(Persona.line("paused", true).contains("RESUME"))
    }
}
