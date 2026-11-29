package com.loki.agent.jobs

import android.content.Context
import java.io.File

/** The applications list: every job notification Loki picked up. Local file only. */
class JobStore(context: Context) {
    private val file = File(context.filesDir, "job_alerts.json")
    private val p = context.getSharedPreferences("jobs", Context.MODE_PRIVATE)

    @Synchronized fun all(): List<JobAlert> = if (file.exists()) JobAlert.listFromJson(file.readText()) else emptyList()

    /** Adds the alert unless the same one came in during the last 12 hours. Returns false for a repeat. */
    @Synchronized fun add(a: JobAlert): Boolean {
        val list = all()
        if (list.any { it.key == a.key && a.time - it.time < 12 * 3_600_000L }) return false
        file.writeText(JobAlert.listToJson((list + a).takeLast(500)))
        return true
    }

    @Synchronized fun clear() { file.delete() }

    var lastSummaryDay: String
        get() = p.getString("last_summary", "") ?: ""
        set(v) = p.edit().putString("last_summary", v).apply()

    /** Instant texts sent today, so a flood of notifications can't send 100 SMS. */
    @Synchronized fun takeSmsSlot(day: String, max: Int = 25): Boolean {
        val d = p.getString("sms_day", "")
        val n = if (d == day) p.getInt("sms_count", 0) else 0
        if (n >= max) return false
        p.edit().putString("sms_day", day).putInt("sms_count", n + 1).apply()
        return true
    }
}
