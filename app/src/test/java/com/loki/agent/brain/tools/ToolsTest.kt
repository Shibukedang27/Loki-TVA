package com.loki.agent.brain.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class ToolParserTest {
    @Test fun plainJson() {
        val c = ToolParser.parse("""{"tool":"add_reminder","args":{"date":"tomorrow","time":"10:00","text":"Submit DBMS"}}""")!!
        assertEquals("add_reminder", c.name)
        assertEquals("10:00", c.args["time"])
        assertEquals("Submit DBMS", c.args["text"])
    }

    @Test fun jsonInsideTextAndFences() {
        val c = ToolParser.parse("Sure thing.\n```json\n{\"name\": \"Read_Agenda\", \"arguments\": {\"date\": \"today\"}}\n```")!!
        assertEquals("read_agenda", c.name)
        assertEquals("today", c.args["date"])
    }

    @Test fun bracesInsideStrings() {
        val c = ToolParser.parse("""{"tool":"make_image","args":{"prompt":"a desk with {curly} things"}}""")!!
        assertEquals("a desk with {curly} things", c.args["prompt"])
    }

    @Test fun topLevelArgsAndActionKey() {
        val c = ToolParser.parse("""{"action":"open_site","site":"pinterest"}""")!!
        assertEquals("open_site", c.name)
        assertEquals("pinterest", c.args["site"])
    }

    @Test fun noToolNoCall() {
        assertNull(ToolParser.parse("Nifty is an index of 50 big companies."))
        assertNull(ToolParser.parse("""{"answer": "hello"}"""))
        assertNull(ToolParser.parse("{broken json"))
    }

    @Test fun prettyLine() {
        assertEquals("> add_reminder(time=\"10:00\", text=\"x\")", ToolCall("add_reminder", linkedMapOf("time" to "10:00", "text" to "x")).pretty())
    }
}

class ToolRunnerTest {
    private val env = FakeToolEnv()

    @Test fun addReminderThenUndo() {
        val r = ToolRunner.run(ToolCall("add_reminder", mapOf("date" to "tomorrow", "time" to "10:00", "text" to "Submit DBMS")), env)
        assertTrue(r.reply, r.ok)
        assertEquals("OK · id r-118", r.status)
        assertEquals(LocalDateTime.of(2026, 12, 1, 10, 0) to "Submit DBMS", env.reminders[118L])
        assertTrue(r.reply.contains("tomorrow 10:00"))
        assertNotNull(r.undo)
        val u = ToolRunner.undo(r.undo!!, env)
        assertTrue(u.ok)
        assertTrue(env.reminders.isEmpty())
    }

    @Test fun timeWithoutDateRollsToTomorrowWhenPassed() {
        val r = ToolRunner.run(ToolCall("add_reminder", mapOf("time" to "8am", "text" to "Gym")), env)
        assertTrue(r.ok)
        assertEquals(LocalDateTime.of(2026, 12, 1, 8, 0), env.reminders.values.first().first)
    }

    @Test fun passedTimeWithDateIsRefused() {
        val r = ToolRunner.run(ToolCall("add_reminder", mapOf("date" to "today", "time" to "07:00", "text" to "x")), env)
        assertFalse(r.ok)
        assertTrue(r.status.contains("time passed"))
        assertTrue(env.reminders.isEmpty())
    }

    @Test fun badArgsDoNothing() {
        val r = ToolRunner.run(ToolCall("add_reminder", mapOf("time" to "25:99", "text" to "x")), env)
        assertFalse(r.ok)
        assertTrue(r.status.startsWith("BAD ARGS"))
        assertTrue(r.reply.contains("didn't do anything"))
        assertTrue(env.calls.isEmpty())
        assertFalse(ToolRunner.run(ToolCall("add_reminder", mapOf("time" to "10:00")), env).ok)
    }

    @Test fun unknownToolIsHonest() {
        val r = ToolRunner.run(ToolCall("send_email", mapOf("to" to "hod")), env)
        assertFalse(r.ok)
        assertTrue(r.status.startsWith("NOT AVAILABLE"))
        assertTrue(r.reply.contains("not going to pretend"))
        assertTrue(env.calls.isEmpty())
    }

    @Test fun cancelReminderAndRestore() {
        env.addReminder(LocalDateTime.of(2026, 12, 1, 10, 0), "Submit DBMS")
        env.calls.clear()
        val r = ToolRunner.run(ToolCall("cancel_reminder", mapOf("text" to "dbms")), env)
        assertTrue(r.ok)
        assertTrue(env.reminders.isEmpty())
        assertTrue(ToolRunner.undo(r.undo!!, env).ok)
        assertEquals("Submit DBMS", env.reminders.values.single().second)
    }

    @Test fun cancelWithTwoMatchesAsks() {
        env.addReminder(LocalDateTime.of(2026, 12, 1, 10, 0), "Call mom")
        env.addReminder(LocalDateTime.of(2026, 12, 1, 18, 0), "Call mom again")
        val r = ToolRunner.run(ToolCall("cancel_reminder", mapOf("text" to "call")), env)
        assertFalse(r.ok)
        assertEquals(2, env.reminders.size)
    }

    @Test fun postNeedsApproval() {
        env.postResult = "it's still waiting for your approval, and I don't skip that step" to ""
        val r = ToolRunner.run(ToolCall("post_next_pin", emptyMap()), env)
        assertFalse(r.ok)
        assertTrue(r.reply.contains("approval"))
    }

    @Test fun planPinsUndoSkips() {
        val r = ToolRunner.run(ToolCall("plan_pins", emptyMap()), env)
        assertTrue(r.ok)
        ToolRunner.undo(r.undo!!, env)
        assertEquals(listOf("p1", "p2"), env.skipped)
    }

    @Test fun imageFailAndSuccess() {
        assertFalse(ToolRunner.run(ToolCall("make_image", mapOf("prompt" to "a lamp")), env).ok)
        val f = File.createTempFile("loki", ".png")
        env.imageResult = f to ""
        val r = ToolRunner.run(ToolCall("make_image", mapOf("prompt" to "a lamp")), env)
        assertTrue(r.ok)
        assertEquals(f.path, r.image)
        ToolRunner.undo(r.undo!!, env)
        assertEquals(listOf(f.path), env.deleted)
        f.delete()
    }

    @Test fun openSiteOnlyFromList() {
        assertTrue(ToolRunner.run(ToolCall("open_site", mapOf("site" to "Pinterest")), env).ok)
        assertEquals(listOf("https://www.pinterest.com/"), env.opened)
        val r = ToolRunner.run(ToolCall("open_site", mapOf("site" to "mybank.com")), env)
        assertFalse(r.ok)
        assertEquals(1, env.opened.size)
    }

    @Test fun parseTimeAndDate() {
        assertEquals(LocalTime.of(18, 30), ToolRunner.parseTime("6:30 pm"))
        assertEquals(LocalTime.of(10, 0), ToolRunner.parseTime("10"))
        assertEquals(LocalTime.of(0, 15), ToolRunner.parseTime("12:15am"))
        assertEquals(LocalTime.of(18, 30), ToolRunner.parseTime("18.30"))
        assertNull(ToolRunner.parseTime("half past"))
        val today = LocalDate.of(2026, 11, 30) // Monday
        assertEquals(LocalDate.of(2026, 12, 1), ToolRunner.parseDate("tomorrow", today))
        assertEquals(LocalDate.of(2026, 12, 4), ToolRunner.parseDate("friday", today))
        assertEquals(LocalDate.of(2026, 12, 7), ToolRunner.parseDate("monday", today))
        assertEquals(LocalDate.of(2026, 12, 1), ToolRunner.parseDate("1 dec", today))
        assertEquals(LocalDate.of(2027, 1, 5), ToolRunner.parseDate("5 jan", today))
        assertEquals(LocalDate.of(2026, 12, 25), ToolRunner.parseDate("2026-12-25", today))
        assertNull(ToolRunner.parseDate("someday", today))
    }
}

class IntentsTest {
    private val now = LocalDateTime.of(2026, 11, 30, 9, 0)

    @Test fun remindMeToXTomorrowAtT() {
        val c = Intents.guess("Remind me to submit the DBMS assignment tomorrow at 10", now)!!
        assertEquals("add_reminder", c.name)
        assertEquals(mapOf("date" to "tomorrow", "time" to "10", "text" to "Submit the DBMS assignment"), c.args)
    }

    @Test fun remindMeAtTToX() {
        val c = Intents.guess("remind me at 6:30 pm to call home", now)!!
        assertEquals("6:30 pm", c.args["time"])
        assertEquals("Call home", c.args["text"])
        assertNull(c.args["date"])
    }

    @Test fun tonightMeansEvening() {
        val c = Intents.guess("remind me to water the plants tonight at 8", now)!!
        assertEquals("today", c.args["date"])
        assertEquals("8 pm", c.args["time"])
    }

    @Test fun agendaAndJobs() {
        assertEquals(ToolCall("read_agenda", mapOf("date" to "tomorrow")), Intents.guess("what's on tomorrow?", now))
        assertEquals("list_jobs", Intents.guess("any internship updates?", now)?.name)
    }

    @Test fun normalQuestionsGoToTheModel() {
        assertNull(Intents.guess("Gold or Nifty for 5k a month?", now))
        assertNull(Intents.guess("And email my HOD that I'll be late", now))
        assertNull(Intents.guess("explain the difference between a job and a process in OS, with examples and some context about schedulers", now))
    }
}

class GuardTest {
    @Test fun catchesFakeActions() {
        listOf(
            "Access granted.",
            "Reminders set for 10:00 AM.",
            "I've sent the email to your HOD.",
            "Done! Your reminder is ready.",
            "Your pin posted successfully. Pin posted.",
        ).forEach { assertTrue(it, Guard.claimsAction(it)) }
        assertEquals(Guard.HONEST, Guard.clean("Reminder set for 10.", toolRan = false))
    }

    @Test fun leavesNormalAnswersAlone() {
        listOf(
            "A reminder is a note that pops up at a set time.",
            "For 5k a month, a Nifty 50 index SIP is the usual core.",
            "You could set a reminder for that, boss. Want me to?",
        ).forEach { assertFalse(it, Guard.claimsAction(it)) }
        assertEquals("Reminder set.", Guard.clean("Reminder set.", toolRan = true))
    }
}

class FinanceNoteTest {
    @Test fun moneyQuestions() {
        listOf("Gold or Nifty for 5k a month?", "should I buy bitcoin", "best mutual fund for students", "how is income tax calculated",
            "is an FD better than PPF", "should I start a SIP").forEach { assertTrue(it, FinanceNote.applies(it)) }
    }

    @Test fun notMoney() {
        listOf("what's on tomorrow", "take a sip of water and relax", "explain process scheduling", "remind me at 10").forEach {
            assertFalse(it, FinanceNote.applies(it))
        }
    }

    @Test fun notTwice() {
        assertFalse(FinanceNote.applies("nifty?", "… talk to a SEBI-registered adviser."))
    }
}
