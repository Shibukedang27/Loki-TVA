package com.loki.agent.ui

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.loki.agent.agent.Agent
import com.loki.agent.data.LogLine
import com.loki.agent.jobs.Jobs
import com.loki.agent.pins.Pins
import com.loki.agent.ui.hud.DotText
import com.loki.agent.ui.hud.Hud
import com.loki.agent.ui.hud.HudBtn
import com.loki.agent.ui.hud.HudFrame
import com.loki.agent.ui.hud.HudGauge
import com.loki.agent.ui.hud.HudInput
import com.loki.agent.ui.hud.HudKind
import com.loki.agent.ui.hud.HudLabel
import com.loki.agent.ui.hud.HudLogLine
import com.loki.agent.ui.hud.HudPage
import com.loki.agent.ui.hud.HudRing
import com.loki.agent.ui.hud.TypeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Everything the home screen shows, read off the main thread. */
data class HomeData(
    val nextTitle: String?,
    val nextAt: Long?,
    val pinsDone: Int,
    val pinsCap: Int,
    val pinsWaiting: Int,
    val jobsToday: Int,
    val lastJob: String?,
    val battery: Int,
    val modelReady: Boolean,
    val log: List<LogLine>,
)

private val HM = DateTimeFormatter.ofPattern("HH:mm")

fun loadHome(ctx: Context, now: Long = System.currentTimeMillis()): HomeData {
    val zone = ZoneId.systemDefault()
    val s = Agent.settings(ctx)
    val next = try { Agent.agenda(ctx, now).firstOrNull { !it.allDay && it.start > now } } catch (e: Exception) { null }
    val dayStart = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
    val jobs = try { Jobs.store(ctx).all().filter { it.time >= dayStart }.sortedBy { it.time } } catch (e: Exception) { emptyList() }
    val last = jobs.lastOrNull()?.let { "${it.title.ifBlank { it.source }} at ${Instant.ofEpochMilli(it.time).atZone(zone).format(HM)}" }
    val batt = try {
        ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
            val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val sc = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (l < 0) -1 else l * 100 / sc
        } ?: -1
    } catch (e: Exception) { -1 }
    return HomeData(
        next?.title, next?.start,
        try { Pins.postedToday(ctx) } catch (e: Exception) { 0 }, s.pinsPerDay.coerceAtLeast(1),
        try { Pins.waiting(ctx) } catch (e: Exception) { 0 },
        jobs.size, last, batt,
        s.localModelPath.isNotBlank() && File(s.localModelPath).exists(),
        Agent.log(ctx).recent(6),
    )
}

/** The greeting in the "LOKI >" box, built from real numbers, never made up. */
fun homeGreeting(d: HomeData): String {
    val parts = mutableListOf<String>()
    parts += when {
        d.jobsToday == 1 -> "Standing by, boss. One job update came in: ${d.lastJob}."
        d.jobsToday > 1 -> "Standing by, boss. ${d.jobsToday} job updates today, the latest is ${d.lastJob}."
        else -> "Standing by, boss. Quiet on the job front today."
    }
    if (d.pinsWaiting > 0) parts += if (d.pinsWaiting == 1) "One pin is waiting for your approval." else "${d.pinsWaiting} pins are waiting for your approval."
    if (d.nextTitle == null) parts += "Nothing else on the calendar."
    return parts.joinToString(" ")
}

fun tMinus(ms: Long): String {
    val m = (ms / 60_000).coerceAtLeast(0)
    return if (m >= 24 * 60) "T-${m / (24 * 60)}D ${(m % (24 * 60)) / 60}H" else "T-%02d:%02d".format(m / 60, m % 60)
}

@Composable
fun HomeScreen(modifier: Modifier, openChat: () -> Unit, openPins: () -> Unit, openPage: (String) -> Unit) {
    val ctx = LocalContext.current.applicationContext
    var data by remember { mutableStateOf<HomeData?>(null) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var input by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            data = withContext(Dispatchers.IO) { loadHome(ctx, now) }
            delay(20_000)
        }
    }
    val d = data
    HudPage(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudLabel("loki // sys online", Modifier.weight(1f))
            HudLabel("● rec", color = Hud.RedText)
        }
        // big ring with the next event
        val zone = ZoneId.systemDefault()
        val left = d?.nextAt?.let { it - now }
        val dayFrac = (Instant.ofEpochMilli(now).atZone(zone).toLocalTime().toSecondOfDay() / 86400f)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            HudRing(
                outer = dayFrac,
                red = left?.let { 1f - (it / (6 * 3_600_000f)).coerceIn(0f, 1f) } ?: 0f,
                inner = d?.let { it.pinsDone / it.pinsCap.toFloat() }?.coerceIn(0f, 1f) ?: 0f,
                modifier = Modifier.size(260.dp),
                busy = d == null,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    HudLabel("next event", size = 10.sp)
                    if (d?.nextAt != null) {
                        DotText(Instant.ofEpochMilli(d.nextAt).atZone(zone).format(HM), 46.sp, Modifier.padding(vertical = 4.dp))
                        Text(d.nextTitle!!.uppercase().take(22), style = Hud.mono.copy(color = Hud.Fg, fontSize = 12.sp), textAlign = TextAlign.Center, maxLines = 1)
                        Text(tMinus(left!!), style = Hud.mono.copy(color = Hud.RedText, fontSize = 12.sp))
                    } else {
                        DotText("--:--", 46.sp, Modifier.padding(vertical = 4.dp), color = Hud.Muted)
                        Text("ALL CLEAR", style = Hud.mono.copy(color = Hud.Fg, fontSize = 12.sp))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val g = 70.dp
            HudGauge(d?.let { "${it.pinsDone}/${it.pinsCap}" } ?: "-", d?.let { it.pinsDone / it.pinsCap.toFloat() } ?: 0f, "pins", size = g, onClick = openPins)
            HudGauge(d?.let { "%02d".format(it.jobsToday) } ?: "-", d?.let { (it.jobsToday / 5f).coerceAtMost(1f) } ?: 0f, "jobs", red = true, size = g) { openPage("Jobs") }
            HudGauge(d?.battery?.takeIf { it >= 0 }?.toString() ?: "-", (d?.battery ?: 0).coerceAtLeast(0) / 100f, "batt", size = g)
            HudGauge(if (d?.modelReady == true) "ON" else "OFF", if (d?.modelReady == true) 1f else 0f, "model", size = g) { openPage("Model") }
        }
        HudFrame(Modifier.fillMaxWidth(), red = true) {
            HudLabel("loki >", color = Hud.RedText)
            if (d != null) TypeText(homeGreeting(d), Modifier.padding(vertical = 8.dp)) else HudLabel("reading sensors…")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HudBtn("today") { openPage("Agenda") }
                HudBtn("open alert") { openPage("Jobs") }
                HudBtn("plan pins") { openPins() }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudInput(input, { input = it }, Modifier.weight(1f), hint = "tell me what you need_", maxLines = 2)
            HudBtn("send", Modifier.padding(start = 8.dp), kind = HudKind.Red, enabled = input.isNotBlank()) {
                ChatHistory.pending = input.trim(); input = ""; openChat()
            }
        }
        ActiveBotsCard(openPage)
        HudLabel("event log")
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val lines = d?.log ?: emptyList()
            if (lines.isEmpty()) HudLogLine("> nothing logged yet")
            lines.forEach { l ->
                val t = Instant.ofEpochMilli(l.time).atZone(zone).format(HM)
                val bad = l.text.contains("fail", true) || l.text.contains("error", true)
                HudLogLine("> $t ${l.tag} · ${l.text}".take(90), color = if (bad) Hud.RedText else Hud.Soft)
            }
        }
    }
}
