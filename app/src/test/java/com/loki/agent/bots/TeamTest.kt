package com.loki.agent.bots

import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.LlmResult
import com.loki.agent.brain.tools.FakeToolEnv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId

class TeamTest {
    private val dir: File = Files.createTempDirectory("team").toFile()
    private val store = BotStore(dir)

    private fun bot(name: String) = store.create(Bot("", name, "◆", "You are $name."))

    @Test fun mentionsPickTheLongestName() {
        val bots = listOf(Bot("job", "Job", "◆", ""), Bot("job-watcher", "Job Watcher", "◆", ""), Bot("m", "manager", "◆", ""))
        assertEquals("Job Watcher" to "find android internships", BotMention.parse("@job watcher find android internships", bots)!!.let { it.first.name to it.second })
        assertEquals("manager" to "status?", BotMention.parse("@Manager: status?", bots)!!.let { it.first.name to it.second })
        assertNull(BotMention.parse("hey @manager", bots))
        assertNull(BotMention.parse("@jobwatcherx hi", bots.drop(1)))
    }

    @Test fun botsDelegateAndTheTeamThreadKeepsIt() {
        val mgr = bot("manager"); val jw = bot("Job Watcher")
        var calls = 0
        val runner = BotRunner(store, FakeToolEnv(), ZoneId.of("Asia/Kolkata"), llmFor = { b -> { msgs ->
            calls++
            if (b.id == mgr.id && msgs.last().content.contains("jobs")) LlmResult.Ok("""{"tool":"handoff","args":{"bot":"${jw.id}","task":"list new android jobs"}}""", "t")
            else LlmResult.Ok("Two new Android internships today.", "t")
        } }, systemFor = { "sys" })
        val turn = runner.respond(store.get(mgr.id)!!, "any new jobs?")
        assertTrue(turn.reply, turn.reply.contains("Two new Android internships"))
        assertEquals("HANDOFF · Job Watcher", turn.tool!!.status)
        val team = store.team().single()
        assertEquals("manager" to "Job Watcher", team.from to team.to)
        assertTrue(store.history(jw.id).first().content.startsWith("[task from manager]"))
        assertEquals(2, calls)
    }

    @Test fun loopsAndHopsAreCapped() {
        val a = bot("alpha"); val b = bot("beta"); val c = bot("gamma")
        val next = mapOf(a.id to b.id, b.id to c.id, c.id to a.id)
        var calls = 0
        val runner = BotRunner(store, FakeToolEnv(), ZoneId.of("Asia/Kolkata"), llmFor = { bot -> { _ ->
            calls++
            LlmResult.Ok("""{"tool":"handoff","args":{"bot":"${next[bot.id]}","task":"pass it on"}}""", "t")
        } }, systemFor = { "sys" })
        runner.respond(store.get(a.id)!!, "start")
        assertTrue("calls=$calls", calls <= BotRunner.MAX_DEPTH + 1)
        assertTrue(store.team().size <= BotRunner.MAX_DEPTH)
    }

    @Test fun everyBotMayAskTheTeam() {
        assertTrue(BotScope.allowed(Bot("x", "x", "◆", "", tools = setOf("web_search")), Bot.HANDOFF))
    }

    @Test fun progressRisesAndResets() {
        TaskProgress.start()
        val a = TaskProgress.value.value
        TaskProgress.step(3); val b = TaskProgress.value.value
        TaskProgress.step(20); val c = TaskProgress.value.value
        assertTrue(a < b && b < c && c <= 0.95f)
        TaskProgress.done(); assertEquals(1f, TaskProgress.value.value)
        TaskProgress.idle(); assertEquals(0f, TaskProgress.value.value)
    }

    @Test fun handoffMessagesAreRecognised() {
        assertEquals("manager" to "find jobs", com.loki.agent.ui.handoffFrom("[task from manager] find jobs"))
        assertNull(com.loki.agent.ui.handoffFrom("hello"))
    }
}
