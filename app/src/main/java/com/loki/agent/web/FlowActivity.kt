package com.loki.agent.web

import com.loki.agent.glyph.Glyph
import android.os.Bundle
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.loki.agent.agent.Agent
import com.loki.agent.comms.Sms
import com.loki.agent.flow.FlowFormatException
import com.loki.agent.flow.FlowParser
import com.loki.agent.flow.FlowResult
import com.loki.agent.flow.FlowRunner
import com.loki.agent.pins.Pins
import java.io.File

/**
 * Opens by itself when a job is due (posting an approved pin), runs the flow in a real WebView,
 * records the result and closes. Shows over the lock screen, so the phone can keep its PIN.
 * Jobs from the optional Mac bridge go through here too.
 */
class FlowActivity : ComponentActivity() {
    companion object {
        @Volatile var running = false
        const val JOB_FILE = "job.json"
    }

    private lateinit var status: TextView
    private lateinit var web: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(HudViews.BLACK) }
        status = HudViews.status(TextView(this)).apply { text = "> LOKI IS WORKING…"; setPadding(24, 24, 24, 24) }
        root.addView(status)
        web = WebView(this)
        Web.setup(web, desktop = true)
        root.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom); insets
        }
        setContentView(root)

        val jobFile = File(filesDir, JOB_FILE)
        if (!jobFile.exists() || running) { finish(); return }
        val raw = jobFile.readText()
        jobFile.delete()
        running = true
        val app = applicationContext
        Glyph.pulse(app, true)

        Thread {
            var id = ""
            var label = "Job"
            val r: FlowResult = try {
                val job = FlowParser.parseJob(raw)
                id = job.id; label = job.label
                Agent.log(app).add("job", "Started: $label")
                FlowRunner(WebViewPage(web), Web.FLOW_HOSTS, log = { line ->
                    runOnUiThread { status.text = "> ${label.uppercase()}\n$line" }
                }).run(job)
            } catch (e: FlowFormatException) {
                if (id.isEmpty()) id = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").find(raw)?.groupValues?.get(1) ?: ""
                FlowResult(false, 0, "bad flow: ${e.message}", "")
            } catch (e: Exception) {
                FlowResult(false, 0, e.toString(), "")
            }
            CookieManager.getInstance().flush()
            Agent.log(app).add("job", if (r.ok) "Done: $label" else "Failed: $label at step ${r.step}: ${r.error}")
            if (id.startsWith("pin:")) {
                Pins.onJobResult(app, id, r.ok, "step ${r.step}: ${r.error}")
                if (!r.ok) Sms.send(app, Agent.settings(app).ownerNumber, "Loki: $label failed at step ${r.step}: ${r.error}".take(300))
            } else {
                val reported = try {
                    Agent.bridge(app)?.postResult(id, r.ok, r.step, r.error, r.url); id.isNotEmpty() && Agent.bridge(app) != null
                } catch (e: Exception) { false }
                // the Mac texts failures itself; only text from here if it couldn't be told
                if (!r.ok && !reported) {
                    Sms.send(app, Agent.settings(app).ownerNumber, "Loki: $label failed at step ${r.step}: ${r.error}".take(300))
                }
            }
            running = false
            Glyph.pulse(app, false)
            runOnUiThread { finish() }
        }.start()
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }
}
