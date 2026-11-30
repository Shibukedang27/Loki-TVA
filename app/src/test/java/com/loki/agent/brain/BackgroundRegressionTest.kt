package com.loki.agent.brain

import com.loki.agent.brain.tools.FakeToolEnv
import com.loki.agent.brain.tools.Intents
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
 * His exact messages from the 1.7 phone test. The first failed at typing (fixed in WaWeb, tested against
 * real Lexical in WhatsAppLexicalChromeTest); the follow-up got "Boss, what do you need?" because a
 * redo wasn't understood. Now it re-runs the last task.
 */
class BackgroundRegressionTest {
    companion object {
        const val ASK = "yeah mate can you send a message on whatsapp on your browser to mithilesh which greets him welcome to India"
        const val REDO = "don't open you just do it in background redo the task"
    }

    @Before fun reset() { ChatCore.pending = null; LastTask.store = null; LastTask.clear() }

    private val noModel: (List<ChatMsg>) -> LlmResult = { error("the model must not be needed") }

    @Test fun hisRequestIsAWhatsAppGreetingWithoutTheModel() {
        val c = Intents.message(ASK)
        assertEquals(ToolCall("whatsapp_message", linkedMapOf("to" to "mithilesh", "text" to "Welcome to India!")), c)
        assertEquals("Welcome to India!", Intents.greeting("welcome to India"))
        assertEquals("Happy birthday!", Intents.greeting("happy birthday."))
    }

    @Test fun redoWordsAreUnderstood() {
        listOf(REDO, "redo the task", "try again", "try it again", "retry", "do it again", "do it in background", "do it in the background",
            "just do it in background", "run it again", "Redo it mate", "re-do that", "send it in the background").forEach {
            assertTrue(it, LastTask.isRedo(it))
        }
        listOf("hi", "what can you do", "send hi to mithilesh on whatsapp", "open youtube", "is it raining").forEach {
            assertFalse(it, LastTask.isRedo(it))
        }
    }

    @Test fun followUpRedoReRunsTheFailedTaskInsteadOfAGreeting() {
        val env = FakeToolEnv()
        val ran = mutableListOf<ToolCall>()
        var works = false
        val runner: (ToolCall) -> ToolResult = { call ->
            ran += call
            if (works) ToolResult(true, "SENT · sent", "Sent \"Welcome to India!\" to MITHILESH on WhatsApp, boss. I read it back in the chat: sent.", sent = true)
            else ToolResult(false, "FAILED · couldn't type", "Not sent, boss: couldn't type into the message box.")
        }
        val first = ChatCore.respond(ASK, listOf(ChatMsg("user", ASK)), "sys", env, noModel, runner0 = runner)
        assertFalse(first.tool!!.ok)
        works = true
        val again = ChatCore.respond(REDO, listOf(ChatMsg("user", ASK), ChatMsg("assistant", first.reply), ChatMsg("user", REDO)), "sys", env, noModel, runner0 = runner)
        assertEquals(2, ran.size)
        assertEquals(ran[0], ran[1])
        assertEquals("whatsapp_message", ran[1].name)
        assertTrue(again.reply, again.reply.contains("hidden browser in the background"))
        assertTrue(again.reply, again.reply.contains("Sent \"Welcome to India!\" to MITHILESH"))
        assertFalse(again.reply.contains("what do you need"))
    }

    @Test fun redoAfterASendAsksFirstAndNeverResendsByItself() {
        val env = FakeToolEnv()
        var n = 0
        val runner: (ToolCall) -> ToolResult = { n++; ToolResult(true, "SENT · sent", "Sent \"hi\" to MITHILESH on WhatsApp, boss.", sent = true) }
        ChatCore.respond("send hi to mithilesh on whatsapp", emptyList(), "sys", env, noModel, runner0 = runner)
        assertEquals(1, n)
        val t = ChatCore.respond("try again", emptyList(), "sys", env, noModel, runner0 = runner)
        assertEquals(1, n)
        assertNotNull(t.confirm)
        assertTrue(t.reply, t.reply.contains("already went through"))
        ChatCore.respond("yes", emptyList(), "sys", env, noModel, runner0 = runner)
        assertEquals(2, n)
    }

    @Test fun redoWithNothingToRedoSaysSo() {
        val t = ChatCore.respond(REDO, emptyList(), "sys", FakeToolEnv(), noModel)
        assertNull(t.tool)
        assertTrue(t.reply, t.reply.contains("nothing to redo"))
    }

    @Test fun lastTaskSurvivesARestart() {
        var saved: String? = null
        LastTask.store = object : LastTask.Store { override fun save(json: String?) { saved = json }; override fun load() = saved }
        val call = ToolCall("whatsapp_message", linkedMapOf("to" to "mithilesh", "text" to "Welcome to India!"))
        LastTask.remember(call, ToolResult(false, "FAILED · x", "Not sent"))
        assertNotNull(saved)
        LastTask.reload()
        val e = LastTask.get()!!
        assertEquals(call, e.call); assertFalse(e.ok); assertFalse(e.sent)
        // reminders and plain lookups aren't "the task"
        LastTask.remember(ToolCall("add_reminder", mapOf("text" to "x")), ToolResult(true, "OK", "ok"))
        assertEquals(call, LastTask.get()!!.call)
    }

    /** The browser only comes on screen when he asks in his own words. */
    @Test fun onlyHisWordsOpenTheBrowserScreen() {
        val env = FakeToolEnv()
        listOf("open your browser", "show me the browser", "open loki browser mate", "show me your browser").forEach { m ->
            val t = ChatCore.respond(m, emptyList(), "sys", env, noModel)
            assertTrue(m, t.openBrowser)
        }
        // a model asking for it only gets the button
        val t = ChatCore.respond("what's up", emptyList(), "sys", env, { LlmResult.Ok("""{"tool":"show_browser","args":{"by":"him"}}""", "test") })
        assertFalse(t.openBrowser)
        // tasks never open it
        val w = ToolRunner.run(ToolCall("open_url", mapOf("url" to "https://web.whatsapp.com/")), env)
        assertFalse(w.openBrowser); assertTrue(w.showBrowser)
    }
}
