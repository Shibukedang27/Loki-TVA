package com.loki.agent.web

import android.content.Context
import android.webkit.CookieManager
import com.loki.agent.agent.Agent
import com.loki.agent.comms.Sms
import com.loki.agent.flow.FlowFormatException
import com.loki.agent.flow.FlowParser
import com.loki.agent.flow.FlowResult
import com.loki.agent.flow.FlowRunner
import com.loki.agent.glyph.Glyph
import com.loki.agent.pins.Pins
import java.io.File

/**
 * Background jobs (posting an approved pin, jobs from the Mac bridge) run in their own hidden browser
 * tab: same logins, nothing on his screen, no "display over other apps" needed. Replaces the 1.6
 * FlowActivity, which opened a visible browser over the lock screen.
 */
object FlowJobs {
    @Volatile var running = false
    const val JOB_FILE = "job.json"

    /** Starts the job saved in [JOB_FILE]. False when one is already running or there's no job. */
    fun start(ctx: Context): Boolean {
        val app = ctx.applicationContext
        val jobFile = File(app.filesDir, JOB_FILE)
        synchronized(this) {
            if (running || !jobFile.exists()) return false
            running = true
        }
        val raw = jobFile.readText()
        jobFile.delete()
        BrowserService.start(app)
        Thread {
            Glyph.pulse(app, true)
            var id = ""
            var label = "Job"
            val tab = HiddenBrowser.newTab(app, "job")
            val r: FlowResult = try {
                if (tab == null) throw IllegalStateException("the hidden browser couldn't start")
                val job = FlowParser.parseJob(raw)
                id = job.id; label = job.label
                Agent.log(app).add("job", "Started in the background: $label")
                FlowRunner(WebViewPage(tab.web), Web.FLOW_HOSTS, log = { line -> HiddenBrowser.touch(); StepFeed.push("${label.take(30)} · $line") }).run(job)
            } catch (e: FlowFormatException) {
                if (id.isEmpty()) id = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(raw)?.groupValues?.get(1) ?: ""
                FlowResult(false, 0, "bad flow: ${e.message}", "")
            } catch (e: Exception) {
                FlowResult(false, 0, e.toString(), "")
            }
            CookieManager.getInstance().flush()
            tab?.let { t -> HiddenBrowser.onMain { t.destroy() } }
            Agent.log(app).add("job", if (r.ok) "Done: $label" else "Failed: $label at step ${r.step}: ${r.error}")
            if (id.startsWith("pin:")) {
                Pins.onJobResult(app, id, r.ok, "step ${r.step}: ${r.error}")
                if (!r.ok) Sms.send(app, Agent.settings(app).ownerNumber, "Loki: $label failed at step ${r.step}: ${r.error}".take(300))
            } else {
                val reported = try {
                    Agent.bridge(app)?.postResult(id, r.ok, r.step, r.error, r.url); id.isNotEmpty() && Agent.bridge(app) != null
                } catch (e: Exception) { false }
                if (!r.ok && !reported) Sms.send(app, Agent.settings(app).ownerNumber, "Loki: $label failed at step ${r.step}: ${r.error}".take(300))
            }
            running = false
            HiddenBrowser.touch()
            Glyph.pulse(app, false)
        }.start()
        return true
    }
}
