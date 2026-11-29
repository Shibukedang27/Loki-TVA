package com.loki.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class CommandParserTest {
    private val now = LocalDateTime.of(2026, 11, 29, 14, 0)

    @Test fun simpleWords() {
        assertEquals(Command.Today, CommandParser.parse("today", now))
        assertEquals(Command.Today, CommandParser.parse("  TODAY. ", now))
        assertEquals(Command.Tomorrow, CommandParser.parse("Tomorrow", now))
        assertEquals(Command.Skip, CommandParser.parse("skip", now))
        assertEquals(Command.Help, CommandParser.parse("HELP", now))
        assertEquals(Command.Help, CommandParser.parse("?", now))
        assertEquals(Command.Ok, CommandParser.parse("ok", now))
        assertEquals(Command.Ok, CommandParser.parse("Okay!", now))
    }

    @Test fun imageCommand() {
        assertEquals(Command.Image("a cosy study desk at night"), CommandParser.parse("IMAGE a cosy study desk at night", now))
        assertEquals(Command.Image("red mug"), CommandParser.parse("img: red mug", now))
        assertTrue(CommandParser.parse("image", now) is Command.Bad)
    }

    @Test fun phoneCommands() {
        assertEquals(Command.Sync, CommandParser.parse("sync", now))
        assertEquals(Command.Status, CommandParser.parse("Status", now))
        assertEquals(Command.Apps, CommandParser.parse("APPS", now))
        assertEquals(Command.Apps, CommandParser.parse("applications", now))
        assertEquals(Command.PausePosts, CommandParser.parse("pause", now))
        assertEquals(Command.ResumePosts, CommandParser.parse("resume", now))
        // SKIP still means "skip the next reminder", not posting
        assertEquals(Command.Skip, CommandParser.parse("skip", now))
    }

    @Test fun remindLaterToday() {
        val c = CommandParser.parse("REMIND 18:30 call Ravi", now)
        assertEquals(Command.Remind(LocalDateTime.of(2026, 11, 29, 18, 30), "call Ravi"), c)
    }

    @Test fun remindPastTimeGoesToTomorrow() {
        val c = CommandParser.parse("remind 9:05 gym", now)
        assertEquals(Command.Remind(LocalDateTime.of(2026, 11, 30, 9, 5), "gym"), c)
    }

    @Test fun remindTomorrowKeyword() {
        val c = CommandParser.parse("REMIND TOMORROW 18:30 lab record", now)
        assertEquals(Command.Remind(LocalDateTime.of(2026, 11, 30, 18, 30), "lab record"), c)
    }

    @Test fun remindDotAndAmPm() {
        assertEquals(Command.Remind(LocalDateTime.of(2026, 11, 29, 18, 30), "x"), CommandParser.parse("REMIND 18.30 x", now))
        assertEquals(Command.Remind(LocalDateTime.of(2026, 11, 29, 18, 30), "x"), CommandParser.parse("REMIND 6:30 pm x", now))
        assertEquals(Command.Remind(LocalDateTime.of(2026, 11, 30, 0, 15), "x"), CommandParser.parse("REMIND 12:15am x", now))
    }

    @Test fun remindBadInput() {
        assertTrue(CommandParser.parse("REMIND", now) is Command.Bad)
        assertTrue(CommandParser.parse("REMIND 25:00 x", now) is Command.Bad)
        assertTrue(CommandParser.parse("REMIND 10:75 x", now) is Command.Bad)
        assertTrue(CommandParser.parse("REMIND tomorrow", now) is Command.Bad)
    }

    @Test fun otherText() {
        assertEquals(Command.Other("what is due this week?"), CommandParser.parse("what is due this week?", now))
        // words that only start like a command are not commands
        assertEquals(Command.Other("reminder app"), CommandParser.parse("reminder app", now))
    }
}
