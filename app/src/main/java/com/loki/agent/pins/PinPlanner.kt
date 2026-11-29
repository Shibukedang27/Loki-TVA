package com.loki.agent.pins

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.random.Random

/** Picks what to pin and when. No Android here, so it is easy to test. */
object PinPlanner {
    const val START_HOUR = 10
    const val END_HOUR = 20
    const val MAX_PER_DAY = 10

    /**
     * [count] random times between 10:00 and 20:00 on [date], sorted, at least [gapMin] minutes
     * apart. Times already gone (before [now]) are not used.
     */
    fun times(date: LocalDate, count: Int, zone: ZoneId, now: Long, rnd: Random = Random.Default, gapMin: Int = 45): List<Long> {
        val start = maxOf(date.atTime(LocalTime.of(START_HOUR, 0)).atZone(zone).toInstant().toEpochMilli(), now + 10 * 60_000L)
        val end = date.atTime(LocalTime.of(END_HOUR, 0)).atZone(zone).toInstant().toEpochMilli()
        if (count <= 0 || end <= start) return emptyList()
        val gap = gapMin * 60_000L
        val fit = minOf(count, ((end - start) / gap + 1).toInt())
        repeat(200) {
            val picks = List(fit) { rnd.nextLong(start, end) }.sorted()
            if (picks.zipWithNext().all { (a, b) -> b - a >= gap }) return picks
        }
        // couldn't place them randomly, spread evenly instead
        val step = (end - start) / fit
        return List(fit) { start + it * step + rnd.nextLong(0, maxOf(1L, step / 3)) }
    }

    /** Least recently pinned first, never the same product twice in a day, skip ones pinned in the last [restDays]. */
    fun pick(products: List<Product>, count: Int, now: Long, restDays: Int = 3, rnd: Random = Random.Default): List<Product> {
        val fresh = products.filter { now - it.lastPinned > restDays * 86_400_000L }
        val pool = (if (fresh.size >= count) fresh else products).shuffled(rnd).sortedBy { it.lastPinned }
        return pool.distinctBy { it.id }.take(count)
    }

    fun dayOf(t: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()

    fun postedOn(queue: List<PinItem>, date: LocalDate, zone: ZoneId) =
        queue.count { it.status == PinStatus.POSTED && dayOf(it.postedAt, zone) == date }

    fun plannedFor(queue: List<PinItem>, date: LocalDate, zone: ZoneId) =
        queue.filter { dayOf(it.at, zone) == date && it.status != PinStatus.SKIPPED }

    /** How many new pins to plan for [date] so planned + posted stays under the cap. */
    fun toPlan(queue: List<PinItem>, date: LocalDate, zone: ZoneId, cap: Int): Int =
        (cap.coerceIn(0, MAX_PER_DAY) - plannedFor(queue, date, zone).size).coerceAtLeast(0)

    /** The approved pin to post now, if any (and the daily cap allows it). */
    fun due(queue: List<PinItem>, now: Long, zone: ZoneId, cap: Int): PinItem? {
        val today = dayOf(now, zone)
        if (postedOn(queue, today, zone) >= cap) return null
        if (queue.any { it.status == PinStatus.POSTING }) return null
        return queue.filter { it.status == PinStatus.APPROVED && it.at <= now && dayOf(it.at, zone) == today }.minByOrNull { it.at }
    }

    /** Old finished pins are dropped after [keepDays] so the list stays short. */
    fun prune(queue: List<PinItem>, now: Long, keepDays: Int = 14): List<PinItem> =
        queue.filter { now - it.at < keepDays * 86_400_000L || it.status == PinStatus.REVIEW }
}
