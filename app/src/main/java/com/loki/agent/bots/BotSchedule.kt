package com.loki.agent.bots

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Bot schedules. Accepts plain forms and simple cron:
 *   "daily 07:30", "weekdays 18:00", "weekends 10:00", "mon,wed,fri 09:15", "every 2h", "every 30m",
 *   "30 7 * * *" (min hour day-of-month month day-of-week; numbers, *, lists, ranges and steps).
 * Anything faster than every 15 minutes is refused so a bot can't hammer the battery.
 */
sealed class BotSchedule {
    abstract fun next(after: LocalDateTime): LocalDateTime?
    abstract fun describe(): String

    data class AtTimes(val days: Set<DayOfWeek>, val time: LocalTime) : BotSchedule() {
        override fun next(after: LocalDateTime): LocalDateTime? {
            var d = after.toLocalDate()
            repeat(8) {
                val at = d.atTime(time)
                if (d.dayOfWeek in days && at.isAfter(after)) return at
                d = d.plusDays(1)
            }
            return null
        }
        override fun describe(): String {
            val dd = when (days) {
                DayOfWeek.entries.toSet() -> "daily"
                WEEKDAYS -> "weekdays"
                WEEKENDS -> "weekends"
                else -> DayOfWeek.entries.filter { it in days }.joinToString(",") { it.name.take(3).lowercase() }
            }
            return "$dd ${"%02d:%02d".format(time.hour, time.minute)}"
        }
    }

    data class Every(val minutes: Int) : BotSchedule() {
        override fun next(after: LocalDateTime): LocalDateTime {
            // aligned to the start of the day so runs stay at round times
            val start = after.toLocalDate().atStartOfDay()
            val mins = ChronoUnit.MINUTES.between(start, after)
            val k = mins / minutes + 1
            return start.plusMinutes(k * minutes)
        }
        override fun describe() = if (minutes % 60 == 0) "every ${minutes / 60}h" else "every ${minutes}m"
    }

    data class Cron(val min: Set<Int>, val hour: Set<Int>, val dom: Set<Int>?, val month: Set<Int>?, val dow: Set<Int>?, val text: String) : BotSchedule() {
        override fun next(after: LocalDateTime): LocalDateTime? {
            var t = after.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1)
            val limit = after.plusDays(366)
            while (t.isBefore(limit)) {
                if (month != null && t.monthValue !in month) { t = t.withDayOfMonth(1).toLocalDate().plusMonths(1).atStartOfDay(); continue }
                val domOk = dom == null || t.dayOfMonth in dom
                val dowOk = dow == null || (t.dayOfWeek.value % 7) in dow
                // cron rule: if both day fields are set, either one matching is enough
                val dayOk = if (dom != null && dow != null) (t.dayOfMonth in dom || (t.dayOfWeek.value % 7) in dow) else domOk && dowOk
                if (!dayOk) { t = t.toLocalDate().plusDays(1).atStartOfDay(); continue }
                if (t.hour !in hour) { t = t.truncatedTo(ChronoUnit.HOURS).plusHours(1); continue }
                if (t.minute in min) return t
                t = t.plusMinutes(1)
            }
            return null
        }
        override fun describe() = "cron $text"
    }

    companion object {
        val WEEKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
        val WEEKENDS = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
        const val MIN_GAP = 15
        private val DAYS = mapOf("mon" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY,
            "thu" to DayOfWeek.THURSDAY, "fri" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY, "sun" to DayOfWeek.SUNDAY)
        private val TIME = Regex("""^(\d{1,2})(?::(\d{2}))?\s*(am|pm)?$""", RegexOption.IGNORE_CASE)

        private fun time(s: String): LocalTime? {
            val m = TIME.find(s.trim()) ?: return null
            var h = m.groupValues[1].toInt(); val mi = m.groupValues[2].ifEmpty { "0" }.toInt()
            val ap = m.groupValues[3].lowercase()
            if (ap == "pm" && h < 12) h += 12
            if (ap == "am" && h == 12) h = 0
            if (h !in 0..23 || mi !in 0..59) return null
            return LocalTime.of(h, mi)
        }

        private fun field(s: String, lo: Int, hi: Int): Set<Int>? {
            if (s == "*") return null
            val out = sortedSetOf<Int>()
            for (part in s.split(',')) {
                val (range, step) = part.split('/').let { it[0] to (it.getOrNull(1)?.toIntOrNull() ?: 1) }
                if (step < 1) throw IllegalArgumentException(part)
                val (a, b) = when {
                    range == "*" -> lo to hi
                    '-' in range -> range.split('-').let { it[0].toInt() to it[1].toInt() }
                    else -> range.toInt().let { it to (if (part.contains('/')) hi else it) }
                }
                if (a < lo || b > hi || a > b) throw IllegalArgumentException(part)
                for (v in a..b step step) out += v
            }
            return out
        }

        /** Null when empty or not understood. */
        fun parse(text: String): BotSchedule? {
            val t = text.trim().lowercase().replace(Regex("\\s+"), " ")
            if (t.isEmpty() || t == "off" || t == "none") return null
            Regex("""^every (\d{1,4}) ?(m|min|mins|minutes|h|hr|hrs|hours?)$""").find(t)?.let {
                val n = it.groupValues[1].toInt() * (if (it.groupValues[2].startsWith("h")) 60 else 1)
                return if (n < MIN_GAP || n > 24 * 60) null else Every(n)
            }
            if (t == "hourly") return Every(60)
            val parts = t.split(' ')
            if (parts.size == 5 && parts.all { p -> p.all { it.isDigit() || it in "*,-/" } }) {
                return try {
                    val min = field(parts[0], 0, 59) ?: (0..59).toSet()
                    val hour = field(parts[1], 0, 23) ?: (0..23).toSet()
                    val dowRaw = field(parts[4], 0, 7)?.map { it % 7 }?.toSet()
                    val c = Cron(min, hour, field(parts[2], 1, 31), field(parts[3], 1, 12), dowRaw, t)
                    // refuse anything that fires more often than every 15 min
                    var at = c.next(LocalDateTime.of(2026, 1, 1, 0, 0)) ?: return null
                    repeat(100) {
                        val n = c.next(at) ?: return c
                        if (ChronoUnit.MINUTES.between(at, n) < MIN_GAP) return null
                        at = n
                    }
                    c
                } catch (e: Exception) { null }
            }
            if (parts.size == 2 || parts.size == 3) {
                val tm = time(parts.drop(1).joinToString("")) ?: return null
                val days: Set<DayOfWeek> = when (parts[0]) {
                    "daily", "everyday", "every-day" -> DayOfWeek.entries.toSet()
                    "weekdays" -> WEEKDAYS
                    "weekends" -> WEEKENDS
                    else -> parts[0].split(',').map { DAYS[it.take(3)] ?: return null }.toSet()
                }
                return AtTimes(days, tm)
            }
            if (parts.size == 1) time(parts[0])?.let { return AtTimes(DayOfWeek.entries.toSet(), it) }
            return null
        }

        fun nextMillis(text: String, after: Long, zone: ZoneId): Long? {
            val s = parse(text) ?: return null
            val n = s.next(LocalDateTime.ofInstant(Instant.ofEpochMilli(after), zone)) ?: return null
            return n.atZone(zone).toInstant().toEpochMilli()
        }
    }
}

/** Which scheduled bots are due. Pure: the service calls it from its alarm tick. */
object BotScheduler {
    /** [lastRun] = bot id -> last run millis. A run that was missed by more than [graceMs] is skipped, not caught up. */
    fun due(bots: List<Bot>, lastRun: Map<String, Long>, now: Long, zone: ZoneId, graceMs: Long = 30 * 60_000L): List<Bot> =
        bots.filter { b ->
            if (!b.enabled || b.schedule.isBlank()) return@filter false
            val from = lastRun[b.id] ?: (now - graceMs)
            val next = BotSchedule.nextMillis(b.schedule, from, zone) ?: return@filter false
            next <= now && now - next <= graceMs
        }

    fun nextWake(bots: List<Bot>, now: Long, zone: ZoneId): Long? =
        bots.filter { it.enabled && it.schedule.isNotBlank() }.mapNotNull { BotSchedule.nextMillis(it.schedule, now, zone) }.minOrNull()
}
