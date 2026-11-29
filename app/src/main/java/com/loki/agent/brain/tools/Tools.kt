package com.loki.agent.brain.tools

import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the tools are allowed to touch. The real one is AndroidToolEnv; tests use a fake. */
interface ToolEnv {
    val now: LocalDateTime
    fun addReminder(at: LocalDateTime, text: String): Long
    fun removeReminder(id: Long): Boolean
    fun reminders(): List<Triple<Long, LocalDateTime, String>>
    fun agenda(date: LocalDate): String
    fun jobs(days: Int): String
    /** Plans pins now, returns the ids that went into the review queue (or a reason in [message]). */
    fun planPins(): Pair<List<String>, String>
    fun skipPins(ids: List<String>)
    fun pinQueue(): String
    /** Starts the next approved pin. Null error = started. */
    fun postApprovedPin(): Pair<String?, String>
    fun makeImage(prompt: String): Pair<File?, String>
    fun deleteImage(path: String): Boolean
    fun openSite(url: String): Boolean
    /** Shopping / food / ride / maps apps. Null = not available (tests, other bots). */
    val apps: com.loki.agent.apps.AppEnv? get() = null
    /** The video editor. Null = not available (tests, SMS). */
    val editor: com.loki.agent.editor.EditorEnv? get() = null
}

sealed class Undo {
    data class RemoveReminder(val id: Long) : Undo()
    data class RestoreReminder(val at: LocalDateTime, val text: String) : Undo()
    data class SkipPins(val ids: List<String>) : Undo()
    data class DeleteImage(val path: String) : Undo()
}

data class ToolResult(
    val ok: Boolean,
    val status: String,          // short line for the log, e.g. "OK · id r-118"
    val reply: String,           // what Loki says
    val undo: Undo? = null,
    val detail: String? = null,  // one-line card text, e.g. "Tue 1 Dec · 10:00 · Submit DBMS"
    val image: String? = null,
    val lines: List<String> = emptyList(),                       // result rows shown under the tool log
    val card: com.loki.agent.apps.ConfirmCard? = null,          // prepared cart / ride, he does the last tap
)

/** The only things chat is allowed to do. Anything else gets an honest "can't". */
object ToolRunner {
    val SITES = linkedMapOf(
        "pinterest" to "https://www.pinterest.com/",
        "instagram" to "https://www.instagram.com/",
        "linkedin" to "https://www.linkedin.com/",
        "internshala" to "https://internshala.com/",
        "amazon" to "https://affiliate-program.amazon.in/",
        "upwork" to "https://www.upwork.com/",
        "whatsapp" to "https://web.whatsapp.com/",
    )

    val WHITELIST = listOf(
        "add_reminder", "cancel_reminder", "read_agenda", "list_jobs",
        "plan_pins", "pin_queue", "post_next_pin", "make_image", "open_site",
    )

    /** Every tool name there is (base + apps); bots pick a subset of these. */
    val ALL: List<String> get() = WHITELIST + com.loki.agent.apps.AppTools.NAMES + com.loki.agent.editor.EditorTools.NAMES

    /** Tool list for the system prompt. Kept short so the offline model's context isn't wasted. */
    val PROMPT_SPEC = """
        |add_reminder(date YYYY-MM-DD or today/tomorrow, time HH:mm 24h, text)
        |cancel_reminder(text)  - cancels the reminder whose text matches
        |read_agenda(date YYYY-MM-DD or today/tomorrow)
        |list_jobs(days)  - job/internship updates picked up from notifications
        |plan_pins()  - plans today's Pinterest pins into the review queue
        |pin_queue()  - what's waiting for review or approved
        |post_next_pin()  - posts the next APPROVED pin now (daily cap still applies)
        |make_image(prompt)
        |open_site(site: ${SITES.keys.joinToString("/")})
    """.trimMargin()

    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val HM = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    fun run(call: ToolCall, env: ToolEnv): ToolResult {
        if (call.name in com.loki.agent.apps.AppTools.NAMES) return com.loki.agent.apps.AppTools.run(call, env.apps)
        if (call.name in com.loki.agent.editor.EditorTools.NAMES) return com.loki.agent.editor.EditorTools.run(call, env.editor)
        if (call.name !in WHITELIST) return notAvailable(call.name)
        return try {
            when (call.name) {
                "add_reminder" -> addReminder(call, env)
                "cancel_reminder" -> cancelReminder(call, env)
                "read_agenda" -> {
                    val d = parseDate(call.args["date"] ?: "today", env.now.toLocalDate()) ?: return bad("date '${call.args["date"]}'")
                    ToolResult(true, "OK · ${d}", env.agenda(d).ifBlank { "Nothing on ${d.format(DAY)}." })
                }
                "list_jobs" -> {
                    val days = call.args["days"]?.filter { it.isDigit() }?.toIntOrNull()?.coerceIn(1, 30) ?: 7
                    ToolResult(true, "OK · last $days days", env.jobs(days))
                }
                "plan_pins" -> {
                    val (ids, msg) = env.planPins()
                    if (ids.isEmpty()) ToolResult(false, "FAILED · $msg", "Couldn't plan pins: $msg. Nothing was changed.")
                    else ToolResult(true, "OK · ${ids.size} in review", "Planned ${ids.size} pin(s), boss. They're in the review queue, and nothing posts until you approve.",
                        Undo.SkipPins(ids), "${ids.size} pin(s) · waiting for review")
                }
                "pin_queue" -> ToolResult(true, "OK", env.pinQueue())
                "post_next_pin" -> {
                    val (err, title) = env.postApprovedPin()
                    if (err != null) ToolResult(false, "FAILED · $err", "Can't post right now: $err.")
                    else ToolResult(true, "OK · started", "Posting '$title' now. I'll text you if Pinterest disagrees.", detail = "Posting · $title")
                }
                "make_image" -> {
                    val prompt = call.args["prompt"]?.takeIf { it.length >= 3 } ?: return bad("prompt")
                    val (f, err) = env.makeImage(prompt)
                    if (f == null) ToolResult(false, "FAILED · ${err.take(80)}", "The image didn't come out: ${err.take(160)}. Nothing was saved.")
                    else ToolResult(true, "OK · ${f.name}", "Done. Saved to Pictures/Loki as ${f.name}.", Undo.DeleteImage(f.path), f.name, f.path)
                }
                "open_site" -> {
                    val key = call.args["site"]?.lowercase()?.let { s -> SITES.keys.firstOrNull { s.contains(it) } }
                        ?: return ToolResult(false, "NOT ALLOWED · ${call.args["site"]}", "I only open the sites in Loki Browser's list: ${SITES.keys.joinToString(", ")}.")
                    if (env.openSite(SITES.getValue(key))) ToolResult(true, "OK · $key", "Opening ${key.replaceFirstChar { it.uppercase() }} in Loki Browser.")
                    else ToolResult(false, "FAILED · couldn't open", "Couldn't open Loki Browser.")
                }
                else -> notAvailable(call.name)
            }
        } catch (e: Exception) {
            ToolResult(false, "FAILED · ${e.javaClass.simpleName}", "That didn't work (${e.javaClass.simpleName}). Nothing was changed.")
        }
    }

    fun undo(u: Undo, env: ToolEnv): ToolResult = when (u) {
        is Undo.RemoveReminder -> if (env.removeReminder(u.id)) ToolResult(true, "OK · removed", "Undone. That reminder is gone.")
            else ToolResult(false, "FAILED · not found", "That reminder was already gone.")
        is Undo.RestoreReminder -> { val id = env.addReminder(u.at, u.text); ToolResult(true, "OK · id r-$id", "Put it back: ${u.at.format(HM)} ${u.text}.") }
        is Undo.SkipPins -> { env.skipPins(u.ids); ToolResult(true, "OK · ${u.ids.size} skipped", "Undone. Those pins are skipped.") }
        is Undo.DeleteImage -> if (env.deleteImage(u.path)) ToolResult(true, "OK · deleted", "Deleted the image.")
            else ToolResult(false, "FAILED · not found", "Couldn't find that image any more.")
    }

    private fun addReminder(call: ToolCall, env: ToolEnv): ToolResult {
        val text = call.args["text"]?.trim()?.takeIf { it.isNotEmpty() } ?: return bad("text")
        val time = parseTime(call.args["time"] ?: return bad("time")) ?: return bad("time '${call.args["time"]}'")
        val dateArg = call.args["date"]
        val today = env.now.toLocalDate()
        var date = if (dateArg.isNullOrBlank()) today else parseDate(dateArg, today) ?: return bad("date '$dateArg'")
        if (dateArg.isNullOrBlank() && LocalDateTime.of(date, time) <= env.now) date = date.plusDays(1)
        val at = LocalDateTime.of(date, time)
        if (at <= env.now) return ToolResult(false, "FAILED · time passed", "That time has already gone, boss. Give me a later one.")
        if (at > env.now.plusDays(366)) return ToolResult(false, "FAILED · too far", "That's more than a year away. Put it in your calendar instead.")
        val id = env.addReminder(at, text.take(200))
        val whenTxt = whenText(at, today)
        val lines = listOf(
            "Done, boss. Reminder's set for $whenTxt: $text. Try not to snooze it this time.",
            "Set for $whenTxt: $text. I'll ring the feature phone too, so snoozing takes effort.",
            "Locked in for $whenTxt, boss: $text.",
        )
        return ToolResult(true, "OK · id r-$id", lines[Math.floorMod(text.hashCode(), lines.size)], Undo.RemoveReminder(id),
            "${at.format(DAY)} · ${at.format(HM)} · $text")
    }

    private fun cancelReminder(call: ToolCall, env: ToolEnv): ToolResult {
        val q = call.args["text"]?.lowercase()?.trim()?.takeIf { it.length >= 2 } ?: return bad("text")
        val hit = env.reminders().filter { it.third.lowercase().contains(q) || q.contains(it.third.lowercase()) }
        return when {
            hit.isEmpty() -> ToolResult(false, "FAILED · no match", "I don't have a reminder matching \"$q\". Nothing was cancelled.")
            hit.size > 1 -> ToolResult(false, "FAILED · ${hit.size} matches", "${hit.size} reminders match \"$q\". Which one? " +
                hit.take(4).joinToString("; ") { "${it.second.format(HM)} ${it.third}" })
            else -> {
                val (id, at, text) = hit.first()
                env.removeReminder(id)
                ToolResult(true, "OK · removed r-$id", "Cancelled: ${at.format(DAY)} ${at.format(HM)} $text.", Undo.RestoreReminder(at, text), "Cancelled · ${at.format(HM)} · $text")
            }
        }
    }

    private fun notAvailable(name: String) = ToolResult(false, "NOT AVAILABLE · $name isn't one of my tools",
        "I can't do that from here, boss, and I'm not going to pretend I did. I can set reminders, read your agenda, " +
            "handle pins and images, open Loki Browser and list job updates.")

    private fun bad(what: String) = ToolResult(false, "BAD ARGS · $what", "I didn't catch the $what properly, so I didn't do anything. Try saying it again?")

    private fun whenText(at: LocalDateTime, today: LocalDate): String = when (at.toLocalDate()) {
        today -> "today ${at.format(HM)}"
        today.plusDays(1) -> "tomorrow ${at.format(HM)}"
        else -> "${at.format(DAY)} ${at.format(HM)}"
    }

    /** "10:00", "10", "10am", "6:30 pm", "18.30". */
    fun parseTime(s: String): LocalTime? {
        val m = Regex("""^\s*(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?\s*$""", RegexOption.IGNORE_CASE).find(s) ?: return null
        var h = m.groupValues[1].toInt(); val min = m.groupValues[2].ifEmpty { "0" }.toInt()
        val ap = m.groupValues[3].lowercase().replace(".", "")
        if (ap == "pm" && h < 12) h += 12
        if (ap == "am" && h == 12) h = 0
        return if (h in 0..23 && min in 0..59) LocalTime.of(h, min) else null
    }

    /** "today", "tomorrow", "2026-12-01", "monday" (next one), "1 dec" (this year or next). */
    fun parseDate(s: String, today: LocalDate): LocalDate? {
        val t = s.trim().lowercase()
        if (t == "today" || t.isEmpty()) return today
        if (t == "tomorrow" || t == "tmrw") return today.plusDays(1)
        try { return LocalDate.parse(t) } catch (e: Exception) { }
        DayOfWeek.entries.firstOrNull { t.startsWith(it.name.lowercase().take(3)) }?.let { d ->
            var x = today.plusDays(1); while (x.dayOfWeek != d) x = x.plusDays(1); return x
        }
        val m = Regex("""^(\d{1,2})\s*([a-z]{3})""").find(t) ?: return null
        val month = listOf("jan","feb","mar","apr","may","jun","jul","aug","sep","oct","nov","dec").indexOf(m.groupValues[2]) + 1
        if (month == 0) return null
        return try {
            val d = LocalDate.of(today.year, month, m.groupValues[1].toInt())
            if (d < today) d.plusYears(1) else d
        } catch (e: Exception) { null }
    }
}
