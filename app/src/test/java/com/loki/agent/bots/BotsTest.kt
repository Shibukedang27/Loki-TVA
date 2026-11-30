package com.loki.agent.bots

import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.LlmResult
import com.loki.agent.brain.tools.FakeToolEnv
import com.loki.agent.brain.tools.ToolResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId

class BotsTest {
    private val dir: File = Files.createTempDirectory("bots").toFile()
    private var now = LocalDateTime.of(2026, 11, 30, 9, 0).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
    private val zone = ZoneId.of("Asia/Kolkata")
    private val store = BotStore(dir) { now }
    private val env = FakeToolEnv()

    @After fun clean() { dir.deleteRecursively() }

    /** model that answers each bot from a script: bot id -> replies in order */
    private val scripts = mutableMapOf<String, ArrayDeque<String>>()
    private val asked = mutableListOf<String>()
    private fun runner(game: ((Bot, Map<String, String>) -> ToolResult)? = null) = BotRunner(store, env, zone,
        llmFor = { b -> { msgs -> asked += b.id; LlmResult.Ok(scripts[b.id]?.removeFirstOrNull() ?: "Okay.", "m") } },
        systemFor = { b -> "you are ${b.name}" }, game = game, clock = { now })

    @Test fun mainBotAlwaysThereAndCantBeDeleted() {
        assertEquals(Bot.MAIN_ID, store.all().single().id)
        assertTrue(store.main().main)
        assertFalse(store.delete(Bot.MAIN_ID))
        assertNull(store.clone(Bot.MAIN_ID))
    }

    @Test fun createEditCloneDelete() {
        val pins = store.create(BotTemplates.byKey("pins")!!)
        assertEquals("pin-maker", pins.id)
        assertEquals("pin-maker-2", store.create(BotTemplates.byKey("pins")!!).id)
        store.save(pins.copy(name = "Pins!", dailyCap = 9999, tools = pins.tools + "handoff" + "rm_rf", schedule = "every 1m"))
        val edited = store.get("pin-maker")!!
        assertEquals("Pins!", edited.name)
        assertEquals(Bot.MAX_CAP, edited.dailyCap)
        assertTrue(BotScope.allowed(edited, "handoff"))   // 1.7.5: every bot can ask the team (hops capped)
        assertFalse("rm_rf" in edited.tools)
        assertEquals("", edited.schedule)              // too frequent -> dropped
        val copy = store.clone("pin-maker")!!
        assertEquals("Pins! copy", copy.name)
        assertEquals(edited.tools, copy.tools)
        store.appendHistory(copy.id, ChatMsg("user", "hi"))
        store.remember(copy.id, "likes blue")
        assertTrue(store.delete(copy.id))
        assertNull(store.get(copy.id))
        assertFalse(File(dir, "bots/${copy.id}").exists())
        // survives a reload
        assertEquals(3, BotStore(dir) { now }.all().size)
    }

    @Test fun historyAndMemoryArePerBot() {
        val a = store.create(BotTemplates.byKey("study")!!)
        store.appendHistory(a.id, ChatMsg("user", "q"), ChatMsg("assistant", "a"))
        assertEquals(2, store.history(a.id).size)
        assertTrue(store.history(Bot.MAIN_ID).isEmpty())
        repeat(250) { store.remember(a.id, "n$it") }
        assertEquals(com.loki.agent.brain.ChatMemory.MAX_FACTS, store.memory(a.id).size)
    }

    @Test fun toolScope() {
        val shop = store.create(BotTemplates.byKey("shop")!!)
        assertTrue(BotScope.allowed(shop, "browser_task"))
        assertFalse(BotScope.allowed(shop, "compare_prices"))
        assertFalse(BotScope.allowed(shop, "post_next_pin"))
        assertTrue(BotScope.allowed(shop, "handoff"))
        assertTrue(BotScope.allowed(store.main(), "handoff"))
        assertTrue(BotScope.allowed(store.main(), "add_reminder"))
        assertFalse(BotScope.allowed(store.main(), BotScope.GAME))
        val r = runner().tool(shop, com.loki.agent.brain.tools.ToolCall("post_next_pin", emptyMap()))
        assertFalse(r.ok)
        assertTrue(r.status.startsWith("NOT ALLOWED"))
        assertTrue(env.calls.isEmpty())
        assertEquals("not allowed", store.auditLog(shop.id).single().status)
    }

    @Test fun dailyCap() {
        val jobs = store.create(BotTemplates.byKey("jobs")!!.copy(dailyCap = 2))
        val r = runner()
        val call = com.loki.agent.brain.tools.ToolCall("list_jobs", mapOf("days" to "2"))
        assertTrue(r.tool(jobs, call).ok)
        assertTrue(r.tool(jobs, call).ok)
        val third = r.tool(jobs, call)
        assertFalse(third.ok)
        assertTrue(third.status.startsWith("CAP"))
        assertEquals(2, store.usedToday(jobs.id, zone))
        now += 24 * 3600_000L   // next day the cap resets
        assertTrue(r.tool(jobs, call).ok)
    }

    @Test fun handoffRunsTheOtherBotAndReportsBack() {
        store.create(BotTemplates.byKey("jobs")!!)
        scripts[Bot.MAIN_ID] = ArrayDeque(listOf("""{"tool":"handoff","args":{"bot":"job-watcher","task":"any new internships?"}}"""))
        scripts["job-watcher"] = ArrayDeque(listOf("""{"tool":"list_jobs","args":{"days":"2"}}"""))
        val t = runner().respond(store.main(), "ask the job bot what's new")
        assertEquals(listOf(Bot.MAIN_ID, "job-watcher"), asked)
        assertTrue(t.tool!!.ok)
        assertTrue(t.tool!!.status.startsWith("HANDOFF · Job Watcher"))
        assertTrue(t.reply, t.reply.startsWith("Job Watcher: Jobs for 2 days"))
        val log = store.auditLog()
        assertEquals(listOf("job-watcher" to "list_jobs", Bot.MAIN_ID to "handoff"), log.map { it.bot to it.tool })
        assertTrue(store.history("job-watcher").first().content.startsWith("[task from FRIDAY]"))
    }

    @Test fun handoffEdgeCases() {
        val r = runner()
        fun h(bot: String) = r.tool(store.main(), com.loki.agent.brain.tools.ToolCall("handoff", mapOf("bot" to bot, "task" to "x")))
        assertTrue(h("nobody").status.startsWith("NO BOT"))
        assertTrue(h("friday").status.startsWith("NO"))
        val off = store.create(BotTemplates.byKey("study")!!.copy(enabled = false))
        assertTrue(h(off.id).status.startsWith("OFF"))
        // too many hops are blocked
        assertTrue(r.tool(store.main(), com.loki.agent.brain.tools.ToolCall("handoff", mapOf("bot" to "x", "task" to "y")), depth = BotRunner.MAX_DEPTH).status.contains("max hops"))
    }

    @Test fun botsCantFakeOrdersEither() {
        val shop = store.create(BotTemplates.byKey("shop")!!)
        scripts[shop.id] = ArrayDeque(listOf("Done boss, I've placed your order on Blinkit, ETA 10 mins."))
        val t = runner().respond(shop, "get milk")
        assertFalse(t.reply.contains("placed your order"))
    }

    @Test fun noGameBotAnyMore() {
        // 1.7: game sessions needed screen recording and phone control, so the template is gone
        assertNull(BotTemplates.byKey("game"))
    }

    @Test fun scheduleParsing() {
        val t = LocalDateTime.of(2026, 11, 30, 9, 0) // a Monday
        assertEquals(DayOfWeek.MONDAY, t.dayOfWeek)
        assertEquals(LocalDateTime.of(2026, 11, 30, 9, 30), BotSchedule.parse("daily 09:30")!!.next(t))
        assertEquals(LocalDateTime.of(2026, 12, 1, 8, 0), BotSchedule.parse("daily 8am")!!.next(t))
        assertEquals(LocalDateTime.of(2026, 12, 5, 10, 0), BotSchedule.parse("weekends 10:00")!!.next(t))
        assertEquals(LocalDateTime.of(2026, 11, 30, 9, 15), BotSchedule.parse("mon,wed 9:15")!!.next(t))
        assertEquals(LocalDateTime.of(2026, 12, 2, 9, 0), BotSchedule.parse("mon,wed 9:00")!!.next(t))
        assertEquals(LocalDateTime.of(2026, 11, 30, 10, 0), BotSchedule.parse("every 2h")!!.next(t))
        assertEquals(LocalDateTime.of(2026, 11, 30, 18, 30), BotSchedule.parse("30 18 * * 1-5")!!.next(t))
        assertEquals(LocalDateTime.of(2026, 12, 1, 7, 0), BotSchedule.parse("0 7 1 * *")!!.next(t))
        assertEquals(LocalDateTime.of(2026, 11, 30, 9, 30), BotSchedule.parse("*/30 * * * *")!!.next(t))
        assertEquals("weekdays 18:30", BotSchedule.parse("weekdays 6:30pm")!!.describe())
        listOf("", "off", "every 5m", "* * * * *", "*/5 * * * *", "daily 25:00", "blah 10:00", "60 7 * * *").forEach { assertNull(it, BotSchedule.parse(it)) }
    }

    @Test fun schedulerRunsDueBotsOnceAndSkipsStaleOnes() {
        val pins = store.create(BotTemplates.byKey("pins")!!) // daily 09:00
        val r = runner()
        now = at(9, 5)
        assertEquals(listOf(pins.id), r.runScheduled(now).map { it.first.id })
        assertTrue(r.runScheduled(at(9, 10)).isEmpty())       // already ran
        assertEquals(1, store.history(pins.id).count { it.role == "user" })
        // phone was off: 3 hours late -> skipped, not caught up
        val study = store.create(BotTemplates.byKey("study")!!) // daily 20:00
        assertTrue(BotScheduler.due(listOf(study), emptyMap(), at(23, 0), zone).isEmpty())
        assertEquals(at(20, 0), BotScheduler.nextWake(listOf(study), at(10, 0), zone))
        // switched-off bots never run
        store.save(store.get(pins.id)!!.copy(enabled = false))
        assertTrue(BotScheduler.due(store.all(), emptyMap(), at(9, 1) + 86_400_000L, zone).isEmpty())
    }

    @Test fun handoffSpecListsOnlyActiveBots() {
        store.create(BotTemplates.byKey("jobs")!!)
        store.create(BotTemplates.byKey("study")!!.copy(enabled = false))
        val s = BotPrompt.handoffSpec(store.main(), store.all())
        assertTrue(s.contains("job-watcher"))
        assertFalse(s.contains("study-buddy"))
        val jw = BotPrompt.handoffSpec(store.get("job-watcher")!!, store.all())
        assertTrue(jw.contains("friday") && !jw.contains("job-watcher (") && !jw.contains("study-buddy"))
    }

    private fun at(h: Int, m: Int) = LocalDateTime.of(2026, 11, 30, h, m).atZone(zone).toInstant().toEpochMilli()
}
