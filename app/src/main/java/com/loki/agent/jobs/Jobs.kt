package com.loki.agent.jobs

import com.loki.agent.glyph.Glyph
import android.content.Context
import com.loki.agent.agent.Agent
import com.loki.agent.pins.Pins
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Glue for job alerts: store, instant SMS, the evening summary and the APPS reply. */
object Jobs {
    private val zone: ZoneId get() = ZoneId.systemDefault()

    fun store(ctx: Context) = JobStore(ctx)

    /** Returns the alert if it was new and kept (for tests and the log). */
    fun onNotification(ctx: Context, n: JobNotif, now: Long = System.currentTimeMillis()): JobAlert? {
        val s = Agent.settings(ctx)
        val a = JobAlerts.classify(n, now, JobAlerts.parseExtra(s.extraKeywords)) ?: return null
        if (!store(ctx).add(a)) return null
        Agent.log(ctx).add("jobs", "${a.kind.label} from ${a.source}: ${a.title}")
        if (a.kind.urgent) Glyph.jobFlash(ctx)
        if (JobAlerts.instant(a, s.smsEveryJobNotif)) {
            if (store(ctx).takeSmsSlot(LocalDate.now(zone).toString())) Agent.sendToOwner(ctx, JobAlerts.smsLine(a), "jobs")
            else Agent.log(ctx).add("jobs", "Daily SMS limit reached, not texted")
        }
        return a
    }

    /** Called from tick: sends the evening summary once a day after the set time. */
    fun maybeSummary(ctx: Context, now: LocalTime = LocalTime.now(zone), today: LocalDate = LocalDate.now(zone)): Boolean {
        val s = Agent.settings(ctx)
        if (!s.eveningSummary) return false
        val at = com.loki.agent.data.Settings.parseTime(s.summaryTime) ?: LocalTime.of(20, 0)
        val st = store(ctx)
        if (now.isBefore(at) || st.lastSummaryDay == today.toString()) return false
        st.lastSummaryDay = today.toString()
        val text = JobAlerts.summary(st.all(), today, zone, Pins.postedToday(ctx), Pins.waiting(ctx))
        Agent.sendToOwner(ctx, text, "summary")
        return true
    }

    fun appsReply(ctx: Context) = JobAlerts.appsReply(store(ctx).all(), System.currentTimeMillis())
}
