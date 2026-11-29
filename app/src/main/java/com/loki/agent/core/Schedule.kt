package com.loki.agent.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** One thing on the agenda: a calendar event or an in-app reminder. */
data class AgendaItem(
    val key: String,
    val title: String,
    val start: Long,
    val allDay: Boolean = false,
    /** when to alert the owner; null means no alert (all-day events) */
    val notifyAt: Long? = start,
)

/** An alert that was sent and will repeat until the owner replies OK. */
data class PendingAlert(
    val key: String,
    val title: String,
    val start: Long,
    val attempts: Int,
    val nextAt: Long,
)

data class EngineState(
    val fired: Map<String, Long> = emptyMap(),
    val pending: List<PendingAlert> = emptyList(),
    val skipped: Set<String> = emptySet(),
    val lastBriefDate: String? = null,
)

data class EngineConfig(
    val repeats: Int = 2,
    val gapMinutes: Int = 5,
    /** alerts older than this (phone was off etc.) are dropped quietly */
    val staleMinutes: Int = 30,
    val briefEnabled: Boolean = true,
    val briefTime: LocalTime = LocalTime.of(7, 0),
    /** don't send the morning brief if we're more than this late */
    val briefWindowHours: Int = 3,
)

sealed class EngineAction {
    data class Alert(val key: String, val title: String, val start: Long, val attempt: Int, val isLast: Boolean) : EngineAction()
    data class Brief(val date: LocalDate) : EngineAction()
}

data class StepResult(val actions: List<EngineAction>, val state: EngineState, val nextWake: Long?)

/**
 * The scheduling logic, kept free of Android classes so it can be unit tested.
 * Call step() whenever an alarm fires; it says what to send and when to wake up next.
 */
object SchedulerEngine {
    private const val MIN = 60_000L
    private const val DAY = 24 * 60 * MIN

    fun firedKey(i: AgendaItem) = "${i.key}@${i.notifyAt}"

    fun step(now: Long, items: List<AgendaItem>, state: EngineState, cfg: EngineConfig, zone: ZoneId): StepResult {
        val actions = mutableListOf<EngineAction>()
        val fired = state.fired.toMutableMap()
        val gap = cfg.gapMinutes.coerceAtLeast(1) * MIN
        val pending = mutableListOf<PendingAlert>()

        // 1. repeat alerts that haven't been acknowledged
        for (p in state.pending) {
            if (p.nextAt <= now) {
                val attempt = p.attempts + 1
                val last = attempt >= 1 + cfg.repeats
                actions += EngineAction.Alert(p.key, p.title, p.start, attempt, last)
                if (!last) pending += p.copy(attempts = attempt, nextAt = now + gap)
            } else {
                pending += p
            }
        }

        // 2. new alerts that are due
        val skipped = state.skipped.toMutableSet()
        for (i in items.filter { it.notifyAt != null }.sortedBy { it.notifyAt }) {
            val n = i.notifyAt!!
            val fk = firedKey(i)
            if (fk in fired || n > now) continue
            fired[fk] = n
            if (skipped.remove(i.key)) continue
            if (now - n > cfg.staleMinutes * MIN) continue
            val last = cfg.repeats <= 0
            actions += EngineAction.Alert(i.key, i.title, i.start, 1, last)
            pending.removeAll { it.key == i.key }
            if (!last) pending += PendingAlert(i.key, i.title, i.start, 1, now + gap)
        }
        if (items.isNotEmpty()) skipped.retainAll(items.map { it.key }.toSet())

        // 3. morning brief
        var lastBrief = state.lastBriefDate
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val briefToday = today.atTime(cfg.briefTime).atZone(zone).toInstant().toEpochMilli()
        if (cfg.briefEnabled && now >= briefToday && now - briefToday <= cfg.briefWindowHours * 60 * MIN &&
            lastBrief != today.toString()
        ) {
            actions += EngineAction.Brief(today)
            lastBrief = today.toString()
        }

        // forget fired keys older than 3 days
        fired.entries.removeAll { now - it.value > 3 * DAY }

        val newState = EngineState(fired, pending, skipped, lastBrief)
        return StepResult(actions, newState, nextWake(now, items, newState, cfg, zone))
    }

    fun nextWake(now: Long, items: List<AgendaItem>, state: EngineState, cfg: EngineConfig, zone: ZoneId): Long? {
        val times = mutableListOf<Long>()
        items.forEach { i ->
            val n = i.notifyAt
            if (n != null && n > now && firedKey(i) !in state.fired) times += n
        }
        state.pending.forEach { times += it.nextAt }
        if (cfg.briefEnabled) {
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val t = today.atTime(cfg.briefTime).atZone(zone).toInstant().toEpochMilli()
            times += if (t > now && state.lastBriefDate != today.toString()) t
            else today.plusDays(1).atTime(cfg.briefTime).atZone(zone).toInstant().toEpochMilli()
        }
        return times.minOrNull()
    }

    /** Owner replied OK: stop all repeating alerts. Returns new state and how many were stopped. */
    fun ack(state: EngineState): Pair<EngineState, Int> =
        state.copy(pending = emptyList()) to state.pending.size

    /** Owner sent SKIP: stop repeats and skip the next alert that hasn't gone out yet. */
    fun skipNext(now: Long, items: List<AgendaItem>, state: EngineState): Pair<EngineState, AgendaItem?> {
        val next = items
            .filter { it.notifyAt != null && it.notifyAt > now && firedKey(it) !in state.fired && it.key !in state.skipped }
            .minByOrNull { it.notifyAt!! }
        val skipped = if (next != null) state.skipped + next.key else state.skipped
        return state.copy(pending = emptyList(), skipped = skipped) to next
    }
}
