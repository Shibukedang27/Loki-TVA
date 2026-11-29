package com.loki.agent.core

import java.time.LocalDateTime
import java.time.LocalTime

sealed class Command {
    object Today : Command()
    object Tomorrow : Command()
    object Skip : Command()
    object Help : Command()
    object Ok : Command()
    object Sync : Command()
    object Status : Command()
    object Apps : Command()
    object PausePosts : Command()
    object ResumePosts : Command()
    data class Image(val prompt: String) : Command()
    data class Remind(val at: LocalDateTime, val text: String) : Command()
    data class Bad(val reason: String) : Command()
    data class Other(val text: String) : Command()
}

/** Parses the SMS commands the owner can send from his feature phone. */
object CommandParser {
    const val HELP_TEXT = "Loki commands: TODAY, TOMORROW, REMIND 18:30 call Ravi " +
        "(REMIND TOMORROW 08:00 text for tomorrow), SKIP = skip next reminder, " +
        "OK = stop a reminder, SYNC = reload calendar, STATUS, APPS = job updates, " +
        "IMAGE a cat on a bike = make a picture, PAUSE / RESUME = pin posting, HELP"

    private val remindRe = Regex(
        """^REMIND\s+(TOMORROW\s+)?(\d{1,2})(?:[:.](\d{2}))?\s*(AM|PM)?\s+(.+)$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    fun parse(raw: String, now: LocalDateTime): Command {
        val text = raw.trim()
        val word = text.uppercase().trimEnd('.', '!', ' ')
        when (word) {
            "TODAY" -> return Command.Today
            "TOMORROW", "TMRW" -> return Command.Tomorrow
            "SKIP" -> return Command.Skip
            "HELP", "?" -> return Command.Help
            "OK", "OKAY", "K", "DONE" -> return Command.Ok
            "SYNC" -> return Command.Sync
            "STATUS" -> return Command.Status
            "APPS", "APPLICATIONS" -> return Command.Apps
            "PAUSE", "PAUSE POSTS", "NOPOST" -> return Command.PausePosts
            "RESUME", "RESUME POSTS" -> return Command.ResumePosts
        }
        if (word == "REMIND" || word.startsWith("REMIND ")) return parseRemind(text, now)
        val img = Regex("""^(IMAGE|IMG|PICTURE)\b[:\s]*(.*)$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(text)
        if (img != null) {
            val prompt = img.groupValues[2].trim()
            return if (prompt.length < 3) Command.Bad("Use: IMAGE a cosy study desk at night") else Command.Image(prompt.take(1000))
        }
        return Command.Other(text)
    }

    private fun parseRemind(text: String, now: LocalDateTime): Command {
        val usage = "Use: REMIND 18:30 call Ravi"
        val m = remindRe.find(text) ?: return Command.Bad(usage)
        val tomorrow = m.groupValues[1].isNotBlank()
        var hour = m.groupValues[2].toInt()
        val minute = m.groupValues[3].ifEmpty { "0" }.toInt()
        val ampm = m.groupValues[4].uppercase()
        val what = m.groupValues[5].trim()
        if (ampm.isNotEmpty()) {
            if (hour !in 1..12) return Command.Bad(usage)
            if (ampm == "PM" && hour != 12) hour += 12
            if (ampm == "AM" && hour == 12) hour = 0
        }
        if (hour > 23 || minute > 59) return Command.Bad("Time must be HH:MM, like 07:30 or 18:45")
        if (what.isEmpty()) return Command.Bad(usage)
        var at = now.toLocalDate().atTime(LocalTime.of(hour, minute))
        if (tomorrow) at = at.plusDays(1)
        else if (!at.isAfter(now)) at = at.plusDays(1) // time already gone today -> tomorrow
        return Command.Remind(at, what)
    }
}
