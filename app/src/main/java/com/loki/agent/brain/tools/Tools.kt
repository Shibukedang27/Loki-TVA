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
    /** Any http(s) page in Loki Browser. */
    fun openUrl(url: String): Boolean = openSite(url)
    /** Opens an installed app: first of [packages] that launches, else the first [links] that resolves. */
    fun openApp(packages: List<String>, links: List<String>): Boolean = false
    /** Opens the dialer with [number] filled in. Never places the call. */
    fun dial(number: String): Boolean = false
    /** What's switched on right now (accessibility, notification access). */
    val caps: Caps get() = Caps()
    /** Loki Browser (same WebView and logins he uses by hand). Null = not available. */
    val browser: BrowserEnv? get() = null
    /** Ask for everything (default) or Bypass permissions. */
    val mode: Mode get() = Mode.ASK
    val ownerName: String get() = ""
    val ownerNumber: String get() = ""
    fun contacts(): ContactLookup = ContactLookup(false, emptyList())
    /** Opens the SMS app with [text] typed for [number]. Never sends. */
    fun openSms(number: String, text: String): Boolean = false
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
    val sent: Boolean = false,                                    // a message really went (read back from the page)
    val pending: Pending? = null,                                 // waiting for his yes
    val ask: String? = null,                                      // a permission to ask for ("contacts")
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
        "open_app", "open_url", "web_search", "dial",
    )

    /** Tools that open something; their target is checked against what he actually asked for. */
    val OPENERS = setOf("open_site", "open_app", "open_url", "web_search")

    /** Every tool name there is (base + apps); bots pick a subset of these. */
    val ALL: List<String> get() = WHITELIST + Messaging.NAMES + BrowserTools.NAMES + com.loki.agent.apps.AppTools.NAMES + com.loki.agent.editor.EditorTools.NAMES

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
        |open_app(app: whatsapp/youtube/instagram/gmail/telegram/spotify/maps/linkedin/..., to: phone number for a WhatsApp chat, optional)  - opens the app on his phone
        |open_url(url)  - opens any website in Loki Browser, e.g. https://web.whatsapp.com/
        |web_search(query)  - Google search in Loki Browser
        |dial(number)  - opens the dialer with the number; he taps Call
        |open_site(site: ${SITES.keys.joinToString("/")})
    """.trimMargin()

    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val HM = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    fun run(call: ToolCall, env: ToolEnv): ToolResult {
        if (call.name in com.loki.agent.apps.AppTools.NAMES) return com.loki.agent.apps.AppTools.run(call, env.apps)
        if (call.name in com.loki.agent.editor.EditorTools.NAMES) return com.loki.agent.editor.EditorTools.run(call, env.editor)
        if (call.name in Messaging.NAMES) return safe { Messaging.run(call, env) }
        if (call.name in BrowserTools.NAMES) return safe { BrowserTools.run(call, env.browser, env.mode) }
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
                "open_app" -> openApp(call, env)
                "open_url" -> openUrl(call, env)
                "web_search" -> {
                    val q = (call.args["query"] ?: call.args["q"] ?: call.args["text"])?.trim()?.takeIf { it.length >= 2 }
                        ?: return ToolResult(false, "BAD ARGS · query", "What should I search for, boss?")
                    if (env.openUrl(Targets.search(q))) ToolResult(true, "OK · google \"${q.take(40)}\"", "Searching Google for \"$q\" in Loki Browser, boss.", detail = "Google · $q")
                    else ToolResult(false, "FAILED · couldn't open", "Couldn't open Loki Browser, so nothing was searched.")
                }
                "dial" -> {
                    val n = (call.args["number"] ?: call.args["to"] ?: "").filter { it.isDigit() || it == '+' }
                    if (n.count { it.isDigit() } !in 3..15) return ToolResult(false, "BAD ARGS · number", "Which number should I put in the dialer, boss?")
                    if (env.dial(n)) ToolResult(true, "OK · dialer $n", "Dialer's open with $n, boss. Tap Call yourself; I don't place calls.", detail = "Dialer · $n")
                    else ToolResult(false, "FAILED · no dialer", "Couldn't open the dialer. Nothing was called.")
                }
                else -> notAvailable(call.name)
            }
        } catch (e: Exception) {
            ToolResult(false, "FAILED · ${e.javaClass.simpleName}", "That didn't work (${e.javaClass.simpleName}). Nothing was changed.")
        }
    }

    private fun safe(f: () -> ToolResult): ToolResult = try { f() } catch (e: Exception) {
        ToolResult(false, "FAILED · ${e.javaClass.simpleName}", "That didn't work (${e.javaClass.simpleName}). Nothing was sent or changed.")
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
            "handle pins and images, open apps and websites, search the web and list job updates.")

    private fun openApp(call: ToolCall, env: ToolEnv): ToolResult {
        val name = call.args["app"] ?: call.args["name"] ?: call.args["package"]
        val t = Targets.byKey(name)
            ?: return ToolResult(false, "UNKNOWN APP · ${name ?: "?"}", "I don't know an app called \"${name ?: ""}\", boss. I can open " +
                Targets.ALL.filter { it.packages.isNotEmpty() }.joinToString(", ") { it.label } + ", or any website.")
        val to = call.args["to"]?.filter { it.isDigit() }?.takeIf { it.length in 8..15 }
        val links = if (t.key == "whatsapp" && to != null) listOf("whatsapp://send?phone=$to") else t.deep
        val privacy = if (t.private) " I can't read what's in it; that part is yours." else ""
        if (t.packages.isNotEmpty() && env.openApp(t.packages, links))
            return ToolResult(true, "OK · app ${t.key}", "Opening ${t.label} on your phone, boss.$privacy", detail = "Opened · ${t.label}")
        val web = if (t.key == "whatsapp" && to != null) "https://web.whatsapp.com/send?phone=$to" else t.web
        if (web != null && env.openUrl(web))
            return ToolResult(true, "OK · web ${t.host}", "${t.label} didn't open as an app (not installed?), so I opened ${t.host} in Loki Browser instead.$privacy" +
                loginHint(t), detail = "Loki Browser · ${t.host}")
        return ToolResult(false, "FAILED · ${t.key} not installed", "${t.label} isn't installed and has no web version I can open, boss. Nothing was opened.")
    }

    private fun openUrl(call: ToolCall, env: ToolEnv): ToolResult {
        val raw = (call.args["url"] ?: call.args["site"] ?: call.args["link"] ?: "").trim()
        val direct = if (raw.isEmpty()) null else Targets.url(raw) ?: Targets.normalize(raw)
        val named = if (raw.isEmpty() || direct != null) null else Targets.byKey(raw)
        val url = direct ?: named?.web
            ?: return ToolResult(false, "BAD ARGS · url", if (raw.isEmpty()) "Which site should I open, boss? Give me a name or a link." else "\"$raw\" doesn't look like a website, boss. Nothing was opened.")
        val host = url.substringAfter("://").substringBefore('/')
        val t = named
        if (!env.openUrl(url)) return ToolResult(false, "FAILED · couldn't open", "Couldn't open Loki Browser. Nothing was opened.")
        val tt = t ?: Targets.ALL.firstOrNull { it.host == host }
        val privacy = if (tt?.private == true) " I can't read what's in it; that part is yours." else ""
        return ToolResult(true, "OK · $host", "Opening $host in Loki Browser, boss.${tt?.let { loginHint(it) } ?: ""}$privacy", detail = "Loki Browser · $host")
    }

    private fun loginHint(t: Target) = if (t.key == "whatsapp") " Log in there yourself: on the same phone use \"Link with phone number\" instead of the QR code." else ""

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
