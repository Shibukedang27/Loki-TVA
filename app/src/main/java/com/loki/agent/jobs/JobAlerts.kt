package com.loki.agent.jobs

import com.loki.agent.core.SensitiveFilter
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** What a notification looked like when it came in. */
data class JobNotif(val pkg: String, val appLabel: String, val title: String, val text: String)

enum class JobKind(val label: String, val urgent: Boolean) {
    OFFER("Offer", true),
    INTERVIEW("Interview", true),
    ASSIGNMENT("Assignment", true),
    SHORTLIST("Shortlist", true),
    REJECTION("Rejection", false),
    APPLICATION("Application", false),
    UPDATE("Update", false),
}

data class JobAlert(val time: Long, val source: String, val kind: JobKind, val title: String, val text: String, val key: String) {
    fun toJson(): JSONObject = JSONObject().put("time", time).put("source", source).put("kind", kind.name)
        .put("title", title).put("text", text).put("key", key)

    companion object {
        fun fromJson(o: JSONObject) = JobAlert(
            o.getLong("time"), o.optString("source"),
            runCatching { JobKind.valueOf(o.optString("kind")) }.getOrDefault(JobKind.UPDATE),
            o.optString("title"), o.optString("text"), o.optString("key"),
        )

        fun listToJson(l: List<JobAlert>) = JSONArray().also { a -> l.forEach { a.put(it.toJson()) } }.toString()
        fun listFromJson(s: String): List<JobAlert> = try {
            val a = JSONArray(s); (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
        } catch (e: Exception) { emptyList() }
    }
}

/**
 * Decides which notifications are about jobs. Reads only what the notification shows
 * (sender, subject, first line), never opens the mail.
 */
object JobAlerts {
    const val GMAIL = "com.google.android.gm"

    /** Job apps by package. Labels are checked too, in case a package name changes. */
    val JOB_APPS = mapOf(
        "com.linkedin.android" to "LinkedIn",
        "naukriApp.appModules.login" to "Naukri",
        "com.naukri.jobs" to "Naukri",
        "com.indeed.android.jobsearch" to "Indeed",
        "com.internshala.app" to "Internshala",
        "com.dare2compete.app" to "Unstop",
        "com.unstop.app" to "Unstop",
    )
    val BOARD_NAMES = listOf("Internshala", "LinkedIn", "Naukri", "Indeed", "Unstop", "Wellfound", "Glassdoor", "Instahyre", "Cutshort", "Foundit")

    // order matters: a rejection that mentions "interview" is still a rejection
    private val RULES: List<Pair<JobKind, List<String>>> = listOf(
        JobKind.REJECTION to listOf("unfortunately", "regret to inform", "not moving forward", "not be moving forward",
            "not been selected", "not selected", "other candidates", "decided not to proceed", "position has been filled"),
        JobKind.OFFER to listOf("offer letter", "job offer", "internship offer", "pleased to offer", "offer of employment",
            "you have been selected", "you've been selected", "selected for the", "welcome aboard", "congratulations on your selection"),
        JobKind.INTERVIEW to listOf("interview", "hr round", "technical round", "schedule a call", "scheduled a call",
            "meeting invite", "invitation to meet", "calendar invite"),
        JobKind.ASSIGNMENT to listOf("assignment", "assessment", "coding test", "online test", "coding challenge",
            "take-home", "take home task", "hackerrank", "codility", "hackerearth", "test link"),
        JobKind.SHORTLIST to listOf("shortlisted", "shortlist", "next round", "next stage", "moved forward", "moving forward with your",
            "next steps"),
        JobKind.APPLICATION to listOf("application received", "thank you for applying", "thanks for applying", "application submitted",
            "successfully applied", "you applied", "viewed your application", "application was viewed", "application status",
            "your application"),
    )

    fun sourceOf(n: JobNotif): String? {
        JOB_APPS[n.pkg]?.let { return it }
        val label = n.appLabel.lowercase()
        BOARD_NAMES.firstOrNull { label.contains(it.lowercase()) }?.let { return it }
        if (n.pkg == GMAIL) {
            val from = BOARD_NAMES.firstOrNull { (n.title + " " + n.text).contains(it, ignoreCase = true) }
            return if (from != null) "Gmail ($from)" else "Gmail"
        }
        return null
    }

    fun kindOf(text: String, extra: List<String> = emptyList()): JobKind? {
        val t = text.lowercase()
        for ((kind, words) in RULES) if (words.any { t.contains(it) }) return kind
        if (extra.any { it.isNotBlank() && t.contains(it.trim().lowercase()) }) return JobKind.UPDATE
        return null
    }

    fun parseExtra(csv: String) = csv.split(',').map { it.trim() }.filter { it.length >= 3 }

    /**
     * null = not a job notification. Gmail needs a keyword (or a job board as sender);
     * notifications from job apps are always kept, as UPDATE when no keyword matches.
     */
    fun classify(n: JobNotif, now: Long, extra: List<String> = emptyList()): JobAlert? {
        val source = sourceOf(n) ?: return null
        val all = "${n.title}\n${n.text}"
        if (SensitiveFilter.isSensitive(all)) return null // OTPs stay on the phone
        val kind = kindOf(all, extra) ?: when {
            n.pkg == GMAIL && source == "Gmail" -> return null // ordinary mail
            else -> JobKind.UPDATE                             // job app, or mail from a job board
        }
        val title = n.title.trim().take(120)
        val text = n.text.replace(Regex("\\s+"), " ").trim().take(300)
        val key = (n.pkg + "|" + title + "|" + text.take(120)).hashCode().toString(16)
        return JobAlert(now, source, kind, title, text, key)
    }

    /** Should this one go out as an SMS right away? */
    fun instant(a: JobAlert, everyJobNotif: Boolean) = a.kind.urgent || everyJobNotif

    fun smsLine(a: JobAlert): String {
        val s = "Loki: ${a.kind.label} - ${a.source}: ${a.title}" + if (a.text.isNotBlank()) ": ${a.text}" else ""
        return if (s.length <= 300) s else s.take(297) + "..."
    }

    private fun day(t: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()

    /** The 8 pm text. */
    fun summary(all: List<JobAlert>, date: LocalDate, zone: ZoneId, pinsPosted: Int, pinsWaiting: Int): String {
        val today = all.filter { day(it.time, zone) == date && it.kind != JobKind.UPDATE }
        val sb = StringBuilder("Loki 8pm: ")
        if (today.isEmpty()) sb.append("no job updates today.")
        else {
            sb.append("${today.size} job update${if (today.size == 1) "" else "s"} today. ")
            today.sortedBy { it.kind.ordinal }.take(6).forEach { sb.append("${it.kind.label}: ${it.title.take(40)} (${it.source}). ") }
            if (today.size > 6) sb.append("+${today.size - 6} more. ")
        }
        sb.append(" Pins posted: $pinsPosted.")
        if (pinsWaiting > 0) sb.append(" $pinsWaiting pin(s) waiting for review in the app.")
        return sb.toString().replace("  ", " ").trim()
    }

    /** Reply to the APPS command: last 7 days. */
    fun appsReply(all: List<JobAlert>, now: Long): String {
        val week = all.filter { now - it.time < 7 * 86_400_000L && it.kind != JobKind.UPDATE }
        if (week.isEmpty()) return "No job updates in the last 7 days."
        val counts = JobKind.entries.mapNotNull { k ->
            val n = week.count { it.kind == k }; if (n > 0) "$n ${k.label.lowercase()}" else null
        }
        val latest = week.sortedByDescending { it.time }.take(3).joinToString("; ") { "${it.kind.label}: ${it.title.take(35)} (${it.source})" }
        return "Last 7 days: ${counts.joinToString(", ")}. Latest: $latest"
    }
}
