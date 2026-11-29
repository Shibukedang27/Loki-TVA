package com.loki.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class SchedulerEngineTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val min = 60_000L
    private fun t(h: Int, m: Int, day: Int = 29) =
        LocalDateTime.of(2026, 11, day, h, m).atZone(zone).toInstant().toEpochMilli()
    private val noBrief = EngineConfig(briefEnabled = false)

    @Test fun nothingDueBeforeTime() {
        val items = listOf(AgendaItem("rem:1", "Call Ravi", t(18, 30)))
        val r = SchedulerEngine.step(t(18, 0), items, EngineState(), noBrief, zone)
        assertTrue(r.actions.isEmpty())
        assertEquals(t(18, 30), r.nextWake)
    }

    @Test fun firesOnceThenRepeatsTwiceUntilDone() {
        val items = listOf(AgendaItem("rem:1", "Call Ravi", t(18, 30)))
        var r = SchedulerEngine.step(t(18, 30), items, EngineState(), noBrief, zone)
        assertEquals(1, r.actions.size)
        assertEquals(1, (r.actions[0] as EngineAction.Alert).attempt)
        assertEquals(t(18, 35), r.nextWake)

        // same minute again: no duplicate
        r = SchedulerEngine.step(t(18, 31), items, r.state, noBrief, zone)
        assertTrue(r.actions.isEmpty())

        r = SchedulerEngine.step(t(18, 35), items, r.state, noBrief, zone)
        assertEquals(2, (r.actions.single() as EngineAction.Alert).attempt)
        r = SchedulerEngine.step(t(18, 40), items, r.state, noBrief, zone)
        val last = r.actions.single() as EngineAction.Alert
        assertEquals(3, last.attempt)
        assertTrue(last.isLast)
        assertTrue(r.state.pending.isEmpty())
        r = SchedulerEngine.step(t(18, 50), items, r.state, noBrief, zone)
        assertTrue(r.actions.isEmpty())
    }

    @Test fun okStopsRepeats() {
        val items = listOf(AgendaItem("rem:1", "Call Ravi", t(18, 30)))
        val r = SchedulerEngine.step(t(18, 30), items, EngineState(), noBrief, zone)
        val (acked, n) = SchedulerEngine.ack(r.state)
        assertEquals(1, n)
        val r2 = SchedulerEngine.step(t(18, 36), items, acked, noBrief, zone)
        assertTrue(r2.actions.isEmpty())
    }

    @Test fun calendarLeadTimeUsesNotifyAt() {
        val item = AgendaItem("cal:5:1", "DBMS lab", t(10, 0), notifyAt = t(9, 50))
        val r = SchedulerEngine.step(t(9, 50), listOf(item), EngineState(), noBrief, zone)
        val a = r.actions.single() as EngineAction.Alert
        assertEquals(t(10, 0), a.start)
    }

    @Test fun staleAlertsAreDroppedAfterReboot() {
        val items = listOf(AgendaItem("rem:1", "Old thing", t(8, 0)))
        val r = SchedulerEngine.step(t(12, 0), items, EngineState(), noBrief, zone)
        assertTrue(r.actions.isEmpty())
        assertTrue(r.state.fired.isNotEmpty())
    }

    @Test fun allDayEventsNeverAlert() {
        val items = listOf(AgendaItem("cal:9:1", "Holiday", t(0, 0), allDay = true, notifyAt = null))
        val r = SchedulerEngine.step(t(0, 1), items, EngineState(), noBrief, zone)
        assertTrue(r.actions.isEmpty())
    }

    @Test fun skipSkipsTheNextOne() {
        val items = listOf(AgendaItem("rem:1", "A", t(15, 0)), AgendaItem("rem:2", "B", t(16, 0)))
        val (st, skipped) = SchedulerEngine.skipNext(t(14, 0), items, EngineState())
        assertEquals("A", skipped!!.title)
        var r = SchedulerEngine.step(t(15, 0), items, st, noBrief, zone)
        assertTrue(r.actions.isEmpty())
        r = SchedulerEngine.step(t(16, 0), items, r.state, noBrief, zone)
        assertEquals("B", (r.actions.single() as EngineAction.Alert).title)
    }

    @Test fun skipWithNothingLeft() {
        val (_, skipped) = SchedulerEngine.skipNext(t(14, 0), emptyList(), EngineState())
        assertNull(skipped)
    }

    @Test fun morningBriefOncePerDay() {
        val cfg = EngineConfig(briefEnabled = true, briefTime = LocalTime.of(7, 0))
        var r = SchedulerEngine.step(t(6, 0), emptyList(), EngineState(), cfg, zone)
        assertTrue(r.actions.isEmpty())
        assertEquals(t(7, 0), r.nextWake)
        r = SchedulerEngine.step(t(7, 0), emptyList(), r.state, cfg, zone)
        assertTrue(r.actions.single() is EngineAction.Brief)
        assertEquals(t(7, 0, day = 30), r.nextWake)
        r = SchedulerEngine.step(t(7, 30), emptyList(), r.state, cfg, zone)
        assertTrue(r.actions.isEmpty())
    }

    @Test fun briefSkippedIfPhoneWasOffAllMorning() {
        val cfg = EngineConfig(briefEnabled = true, briefTime = LocalTime.of(7, 0))
        val r = SchedulerEngine.step(t(13, 0), emptyList(), EngineState(), cfg, zone)
        assertTrue(r.actions.isEmpty())
    }

    @Test fun zeroRepeatsMeansSingleAlert() {
        val cfg = noBrief.copy(repeats = 0)
        val items = listOf(AgendaItem("rem:1", "A", t(15, 0)))
        val r = SchedulerEngine.step(t(15, 0), items, EngineState(), cfg, zone)
        assertTrue((r.actions.single() as EngineAction.Alert).isLast)
        assertTrue(r.state.pending.isEmpty())
    }

    @Test fun stateSurvivesJson() {
        val items = listOf(AgendaItem("rem:1", "A", t(15, 0)), AgendaItem("rem:2", "B", t(16, 0)))
        val r = SchedulerEngine.step(t(15, 0), items, EngineState(lastBriefDate = "2026-11-29"), noBrief, zone)
        val (st, _) = SchedulerEngine.skipNext(t(15, 1), items, r.state)
        val back = StateCodec.decode(StateCodec.encode(st.copy(pending = r.state.pending)))
        assertEquals(st.copy(pending = r.state.pending), back)
        assertEquals(EngineState(), StateCodec.decode("garbage"))
    }

    @Test fun smsTexts() {
        val now = t(18, 20)
        assertEquals("Loki: 18:30 Call Ravi (in 10 min). Reply OK to stop.", AgendaText.alert("Call Ravi", t(18, 30), now, zone, 1))
        assertTrue(AgendaText.alert("X", t(18, 20), now, zone, 2).startsWith("Again (2): "))
        val items = listOf(
            AgendaItem("a", "Lab", t(14, 30)), AgendaItem("b", "Class", t(9, 0)),
            AgendaItem("c", "Holiday", t(0, 0), allDay = true, notifyAt = null),
            AgendaItem("d", "Other day", t(9, 0, day = 30)),
        )
        assertEquals(
            "Today Sun 29 Nov: All day Holiday | 09:00 Class | 14:30 Lab",
            AgendaText.day("Today", java.time.LocalDate.of(2026, 11, 29), items, zone)
        )
        assertEquals("Today Tue 1 Dec: nothing scheduled.", AgendaText.day("Today", java.time.LocalDate.of(2026, 12, 1), items, zone))
        assertTrue(AgendaText.clip("x".repeat(1000)).length <= AgendaText.MAX_SMS)
    }
}
