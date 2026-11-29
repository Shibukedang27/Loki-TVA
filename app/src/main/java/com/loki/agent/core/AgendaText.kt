package com.loki.agent.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Builds the short SMS texts. Feature phones show long texts badly, so keep it tight. */
object AgendaText {
    const val MAX_SMS = 480
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

    fun itemsOn(date: LocalDate, items: List<AgendaItem>, zone: ZoneId): List<AgendaItem> =
        items.filter { Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() == date }
            .sortedWith(compareBy({ !it.allDay }, { it.start }))

    fun day(label: String, date: LocalDate, items: List<AgendaItem>, zone: ZoneId): String {
        val list = itemsOn(date, items, zone)
        val head = "$label ${date.format(dayFmt)}:"
        if (list.isEmpty()) return "$head nothing scheduled."
        val parts = list.map {
            if (it.allDay) "All day ${it.title}"
            else "${Instant.ofEpochMilli(it.start).atZone(zone).format(timeFmt)} ${it.title}"
        }
        return clip("$head " + parts.joinToString(" | "))
    }

    fun alert(title: String, start: Long, now: Long, zone: ZoneId, attempt: Int): String {
        val time = Instant.ofEpochMilli(start).atZone(zone).format(timeFmt)
        val mins = (start - now) / 60_000L
        val whenTxt = when {
            mins > 1 -> "in $mins min"
            mins >= -1 -> "now"
            else -> "started ${-mins} min ago"
        }
        val again = if (attempt > 1) "Again ($attempt): " else ""
        return clip("${again}Loki: $time $title ($whenTxt). Reply OK to stop.")
    }

    fun clip(s: String, max: Int = MAX_SMS) = if (s.length <= max) s else s.take(max - 1) + "…"
}
