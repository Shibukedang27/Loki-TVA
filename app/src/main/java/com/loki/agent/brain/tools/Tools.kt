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
    /** Loads [url] in Loki's hidden browser (never shown on his screen). */
    fun openSite(url: String): Boolean
    /** Any http(s) page in Loki's hidden browser. */
    fun openUrl(url: String): Boolean = openSite(url)
    /** What Loki can do (browser-only since 1.7). */
    val caps: Caps get() = Caps()
    /** Loki Browser (same WebView and logins he uses by hand). Null = not available. */
    val browser: BrowserEnv? get() = null
    /** Ask for everything (default) or Bypass permissions. */
    val mode: Mode get() = Mode.ASK
    val ownerName: String get() = ""
    val ownerNumber: String get() = ""
    /** Plain-text model call for the browser agent's steps. Null = no model here. */
    val think: ((List<com.loki.agent.brain.ChatMsg>) -> String?)? get() = null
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
    val showBrowser: Boolean = false,                             // an "Open browser" button on the card (he decides)
    val openBrowser: Boolean = false,                             // he asked to see the browser: open it now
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
        "open_url", "web_search",
    )

    /** Phone-control tools that existed before 1.7. A model that still asks for them gets the browser way instead. */
    val RETIRED = setOf("open_app", "dial", "sms_message", "call", "open_whatsapp")

    /** Tools that open something; their target is checked against what he actually asked for. */
    val OPENERS = setOf("open_site", "open_app", "open_url", "web_search")

    /** Every tool name there is (base + apps); bots pick a subset of these. */
    val ALL: List<String> get() = WHITELIST + Messaging.NAMES + BrowserAgent.NAMES + com.loki.agent.editor.EditorTools.NAMES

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
        |open_url(url)  - opens any website in Loki Browser, e.g. https://web.whatsapp.com/ (there are no phone apps, only Loki Browser)
        |web_search(query)  - Google search in Loki Browser
        |open_site(site: ${SITES.keys.joinToString("/")})
    """.trimMargin()

    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val HM = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    fun run(call: ToolCall, env: ToolEnv): ToolResult {
        if (call.name in com.loki.agent.editor.EditorTools.NAMES) return com.loki.agent.editor.EditorTools.run(call, env.editor)
        if (call.name in Messaging.NAMES) return safe { Messaging.run(call, env) }
        if (call.name in BrowserAgent.NAMES) return safe { BrowserAgent.tool(call, env) }
        if (call.name in RETIRED) return retired(call, env)
        // only his own words ("open your browser") open the screen; a model asking just gets the button
        if (call.name == "show_browser") return if (call.args["by"] == "him")
            ToolResult(true, "OK · opened for you", "Here's my browser, boss. Close it when you're done; I keep working in it hidden.", openBrowser = true)
            else ToolResult(true, "OK · button", "Tap Open browser if you want to look, boss.", showBrowser = true)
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
                    if (env.openSite(SITES.getValue(key))) ToolResult(true, "OK · $key", "Loaded ${key.replaceFirstChar { it.uppercase() }} in my browser in the background. Tap Open browser if you want to look.", showBrowser = true)
                    else ToolResult(false, "FAILED · couldn't open", "My browser couldn't load it.")
                }
                "open_url" -> openUrl(call, env)
                "web_search" -> {
                    val q = (call.args["query"] ?: call.args["q"] ?: call.args["text"])?.trim()?.takeIf { it.length >= 2 }
                        ?: return ToolResult(false, "BAD ARGS · query", "What should I search for, boss?")
                    if (!env.openUrl(Targets.search(q))) ToolResult(false, "FAILED · couldn't open", "My browser couldn't load Google, so nothing was searched.")
                    else {
                        val top = topResults(env.browser)
                        if (top.isEmpty()) ToolResult(true, "OK · google \"${q.take(40)}\"", "Searched Google for \"$q\" in my browser in the background. Tap Open browser to see the results.", detail = "Google · $q", showBrowser = true)
                        else ToolResult(true, "OK · google \"${q.take(40)}\" · ${top.size} results", "Top results for \"$q\":\n" + top.mapIndexed { i, r -> "${i + 1}. $r" }.joinToString("\n"),
                            detail = "Google · $q", lines = top, showBrowser = true)
                    }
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
            "handle pins and images, use any website in Loki Browser (WhatsApp Web too), search the web and list job updates.")

    /**
     * open_app / dial / sms from a model that still remembers them. Loki has no phone control since 1.7:
     * an app with a website opens in Loki Browser, the rest is an honest no.
     */
    private fun retired(call: ToolCall, env: ToolEnv): ToolResult {
        if (call.name == "dial" || call.name == "call") return ToolResult(false, "NOT AVAILABLE · calls",
            "I don't control the phone any more, boss, so I can't place or dial calls. Tap the number yourself.")
        if (call.name == "sms_message") return ToolResult(false, "NOT AVAILABLE · SMS",
            "I don't send SMS any more, boss (no phone control). I can send it on WhatsApp through WhatsApp Web instead: say \"send it on WhatsApp\".")
        val name = call.args["app"] ?: call.args["name"] ?: call.args["package"] ?: "whatsapp"
        val t = Targets.byKey(name)
        val to = call.args["to"]?.filter { it.isDigit() }?.takeIf { it.length in 8..15 }
        val web = if (t?.key == "whatsapp" && to != null) "https://web.whatsapp.com/send?phone=$to" else t?.web
            ?: return ToolResult(false, "NOT AVAILABLE · ${name}", "I can't open phone apps any more, boss; I only work in Loki Browser, and \"$name\" has no website I know.")
        if (!env.openUrl(web)) return ToolResult(false, "FAILED · couldn't open", "My browser couldn't load it. Nothing was opened.")
        val host = web.substringAfter("://").substringBefore('/')
        return ToolResult(true, "OK · web $host", "Loaded $host in my browser in the background, boss (I don't open phone apps). Tell me what to do there, or tap Open browser to look.${t?.let { loginHint(it) } ?: ""}", detail = "Loki Browser · $host", showBrowser = true)
    }

    private fun openUrl(call: ToolCall, env: ToolEnv): ToolResult {
        val raw = (call.args["url"] ?: call.args["site"] ?: call.args["link"] ?: "").trim()
        val direct = if (raw.isEmpty()) null else Targets.url(raw) ?: Targets.normalize(raw)
        val named = if (raw.isEmpty() || direct != null) null else Targets.byKey(raw)
        val url = direct ?: named?.web
            ?: return ToolResult(false, "BAD ARGS · url", if (raw.isEmpty()) "Which site should I open, boss? Give me a name or a link." else "\"$raw\" doesn't look like a website, boss. Nothing was opened.")
        val host = url.substringAfter("://").substringBefore('/')
        val t = named
        if (!env.openUrl(url)) return ToolResult(false, "FAILED · couldn't open", "My browser couldn't load it. Nothing was opened.")
        val tt = t ?: Targets.ALL.firstOrNull { it.host == host }
        return ToolResult(true, "OK · $host", "Loaded $host in my browser in the background, boss. Tell me what to do there, or tap Open browser to look.${tt?.let { loginHint(it) } ?: ""}", detail = "Loki Browser · $host", showBrowser = true)
    }

    private fun loginHint(t: Target) = if (t.key == "whatsapp") " If it isn't logged in yet, tap Open browser and log in once (on this phone use \"Link with phone number\"); after that I work in it by myself." else ""

    /** The first Google result titles, read from the hidden page. */
    private fun topResults(b: BrowserEnv?): List<String> {
        b ?: return emptyList()
        val raw = b.js("JSON.stringify([].slice.call(document.querySelectorAll('#search a h3, a h3')).map(function(h){return (h.innerText||'').trim()}).filter(function(x){return x}).slice(0,5))", 5_000) ?: return emptyList()
        return try { org.json.JSONArray(raw).let { a -> (0 until a.length()).map { a.getString(it) }.distinct() } } catch (e: Exception) { emptyList() }
    }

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
