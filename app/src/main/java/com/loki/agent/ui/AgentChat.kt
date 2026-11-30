package com.loki.agent.ui

import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.loki.agent.bots.Bot
import com.loki.agent.bots.BotHost
import com.loki.agent.bots.TaskProgress
import com.loki.agent.bots.TeamMsg
import com.loki.agent.brain.ToolLog
import com.loki.agent.ui.hud.Hud
import com.loki.agent.ui.hud.HudBtn
import com.loki.agent.ui.hud.HudInput
import com.loki.agent.ui.hud.HudKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.PI
import kotlin.math.sin

private val Orange = Color(0xFFFF8A00)
private val HM = DateTimeFormatter.ofPattern("HH:mm")

/** One line in an agent chat. [at] is null for older saved messages (no time was kept for them). */
data class AgentMsg(val role: String, val text: String, val at: Long? = null, val tool: ToolLog? = null)

/** "[task from manager] find jobs" -> ("manager", "find jobs"). */
fun handoffFrom(text: String): Pair<String, String>? =
    Regex("""^\[task from ([^\]]+)]\s*(.*)$""", RegexOption.DOT_MATCHES_ALL).find(text)?.let { it.groupValues[1] to it.groupValues[2] }

/** A bot's own chat: bubbles, tool cards, typing dots, quick chips, mic, and the orange progress tank. */
@Composable
fun AgentChat(modifier: Modifier, bot: Bot, back: () -> Unit, openTeam: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = remember { BotHost(ctx) }
    val msgs = remember { mutableStateListOf<AgentMsg>().apply { addAll(host.store.history(bot.id).takeLast(40).map { AgentMsg(it.role, it.content) }) } }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val pending = remember { mutableStateListOf<com.loki.agent.brain.Attach.File>() }
    val list = rememberLazyListState()
    LaunchedEffect(msgs.size, busy) { if (msgs.isNotEmpty()) list.animateScrollToItem(msgs.size - 1 + if (busy) 1 else 0) }

    fun send(text: String) {
        if (busy || (text.isBlank() && pending.isEmpty())) return
        val t = com.loki.agent.brain.Attach.compose(text, pending.toList()); pending.clear()
        input = ""; busy = true
        msgs += AgentMsg("user", t, System.currentTimeMillis())
        TaskProgress.start()
        scope.launch {
            val turn = try { withContext(Dispatchers.IO) { host.runner.respond(host.store.get(bot.id) ?: bot, t) } }
            catch (e: Exception) { null }
            msgs += AgentMsg("assistant", turn?.reply ?: "Something went wrong, nothing was done.", System.currentTimeMillis(), turn?.tool)
            TaskProgress.done(); busy = false
            delay(1500); if (!busy) TaskProgress.idle()
        }
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { input = it }
    }

    Column(modifier.fillMaxSize().imePadding()) {
        // header: back, avatar + name + state, progress tank in the corner
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            HudBtn("<", kind = HudKind.Ghost) { back() }
            Avatar(bot, 36)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(bot.name, style = Hud.mono.copy(color = Hud.Fg, fontSize = 15.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                Text(if (busy) "working…" else if (bot.enabled) "online" else "off", style = Hud.mono.copy(color = if (busy) Orange else Hud.Muted, fontSize = 11.sp))
            }
            LiquidTank(Modifier.size(width = 34.dp, height = 54.dp))
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).background(Hud.Line).size(1.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (msgs.isEmpty()) item { Text("Say hi to ${bot.name}. Tasks: ${bot.task.ifBlank { "none set" }}", style = Hud.mono.copy(color = Hud.Muted, fontSize = 12.sp)) }
            items(msgs) { m -> MessageRow(bot, m) }
            if (busy) item { TypingDots(bot) }
        }
        // quick actions
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (bot.task.isNotBlank()) Chip("▶ run my task") { send(bot.task) }
            Chip("what can you do?") { send("What can you do for me? Keep it short.") }
            Chip("status") { send("Quick status update on your tasks.") }
            Chip("ask a teammate") { input = "Ask the right teammate to " }
            Chip("team thread") { openTeam() }
        }
        // input bar
        PendingFiles(pending) { pending.remove(it) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AttachButton({ pending += it })
            Spacer(Modifier.width(8.dp))
            HudInput(input, { input = it }, Modifier.weight(1f), hint = "message ${bot.name.lowercase()}_", maxLines = 4)
            RoundIcon("🎙", Hud.Panel2) {
                try { mic.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)) } catch (e: Exception) {}
            }
            RoundIcon("➤", if ((input.isNotBlank() || pending.isNotEmpty()) && !busy) Hud.Red else Hud.Panel2) { send(input) }
        }
    }
}

@Composable
private fun Avatar(bot: Bot, size: Int) = Box(
    Modifier.size(size.dp).clip(CircleShape).background(Hud.Panel2).border(1.dp, Hud.Red, CircleShape), contentAlignment = Alignment.Center,
) { Text(bot.glyph.ifBlank { bot.name.take(1) }, style = Hud.mono.copy(color = Hud.RedText, fontSize = (size / 2.4).sp)) }

@Composable
private fun RoundIcon(text: String, bg: Color, onClick: () -> Unit) = Box(
    Modifier.padding(start = 8.dp).size(42.dp).clip(CircleShape).background(bg).clickable(onClick = onClick), contentAlignment = Alignment.Center,
) { Text(text, style = Hud.mono.copy(color = Color.White, fontSize = 16.sp)) }

@Composable
private fun Chip(text: String, onClick: () -> Unit) = Text(
    text, style = Hud.mono.copy(color = Hud.Fg, fontSize = 12.sp),
    modifier = Modifier.clip(RoundedCornerShape(16.dp)).border(1.dp, Hud.Line, RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
)

@Composable
private fun MessageRow(bot: Bot, m: AgentMsg) {
    val time = m.at?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(HM) }
    if (m.role == "user") {
        handoffFrom(m.text)?.let { (from, task) -> HandoffCard(from, bot.name, task, null); return }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            MessageFiles(m.text)
            val words = com.loki.agent.brain.Attach.strip(m.text)
            if (words.isNotEmpty()) Text(words, style = Hud.mono.copy(color = Color.White, fontSize = 14.sp),
                modifier = Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)).background(Color(0xFF3A0D10)).padding(horizontal = 12.dp, vertical = 9.dp))
            time?.let { Text(it, style = Hud.mono.copy(color = Hud.Muted, fontSize = 10.sp), modifier = Modifier.padding(top = 2.dp, end = 4.dp)) }
        }
        return
    }
    Row(verticalAlignment = Alignment.Top) {
        Avatar(bot, 28)
        Column(Modifier.padding(start = 8.dp).widthIn(max = 300.dp)) {
            Text(bot.name, style = Hud.mono.copy(color = Hud.RedText, fontSize = 11.sp))
            m.tool?.let { ToolCard(bot, it) }
            Text(m.text, style = Hud.mono.copy(color = Hud.Fg, fontSize = 14.sp),
                modifier = Modifier.padding(top = 3.dp).clip(RoundedCornerShape(4.dp, 16.dp, 16.dp, 16.dp)).background(Hud.Panel2).padding(horizontal = 12.dp, vertical = 9.dp))
            time?.let { Text(it, style = Hud.mono.copy(color = Hud.Muted, fontSize = 10.sp), modifier = Modifier.padding(top = 2.dp, start = 4.dp)) }
        }
    }
}

/** A tool step: one line, tap to see the details. Handoffs show as "bot → other bot". */
@Composable
private fun ToolCard(bot: Bot, t: ToolLog) {
    if (t.status.startsWith("HANDOFF")) {
        HandoffCard(bot.name, t.status.substringAfter("· ").substringBefore(" ·"), t.call.substringAfter("task=\"", "").substringBefore('"'), t.ok)
        return
    }
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(top = 3.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, Hud.Line, RoundedCornerShape(10.dp)).clickable { open = !open }.padding(10.dp)) {
        Row {
            Text((if (t.ok) "✓ " else "✕ ") + t.status, style = Hud.mono.copy(color = if (t.ok) Hud.Soft else Hud.RedText, fontSize = 12.sp), modifier = Modifier.weight(1f), maxLines = 1)
            Text(if (open) "▴" else "▾", style = Hud.mono.copy(color = Hud.Muted, fontSize = 12.sp))
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(top = 6.dp)) {
                Text(t.call, style = Hud.mono.copy(color = Hud.Muted, fontSize = 11.sp))
                t.lines.forEach { Text("· $it", style = Hud.mono.copy(color = Hud.Muted, fontSize = 11.sp)) }
                t.detail?.let { Text(it, style = Hud.mono.copy(color = Hud.Muted, fontSize = 11.sp)) }
            }
        }
    }
}

@Composable
fun HandoffCard(from: String, to: String, task: String, ok: Boolean?, reply: String? = null) {
    Column(Modifier.padding(vertical = 3.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xFF1A1206)).border(1.dp, Orange.copy(alpha = 0.6f), RoundedCornerShape(10.dp)).padding(10.dp)) {
        Text("$from → $to" + when (ok) { true -> "  ✓"; false -> "  ✕"; null -> "" }, style = Hud.mono.copy(color = Orange, fontSize = 12.sp, fontWeight = FontWeight.Bold))
        if (task.isNotBlank()) Text(task.take(200), style = Hud.mono.copy(color = Hud.Fg, fontSize = 12.sp), modifier = Modifier.padding(top = 3.dp))
        reply?.let { Text("$to: ${it.take(400)}", style = Hud.mono.copy(color = Hud.Soft, fontSize = 12.sp), modifier = Modifier.padding(top = 4.dp)) }
    }
}

@Composable
private fun TypingDots(bot: Bot) {
    val t = rememberInfiniteTransition(label = "typing")
    val phase by t.animateFloat(0f, 3f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "p")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Avatar(bot, 28)
        Row(Modifier.padding(start = 8.dp).clip(RoundedCornerShape(16.dp)).background(Hud.Panel2).padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (i in 0..2) {
                val on = phase.toInt() == i
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (on) Hud.RedText else Hud.Muted.copy(alpha = 0.5f)))
            }
        }
    }
}

/** Orange liquid that fills the tank from the bottom as the task's steps complete, with a moving wave on top. */
@Composable
fun LiquidTank(modifier: Modifier) {
    val target by TaskProgress.value.collectAsState()
    val p by animateFloatAsState(target, tween(700), label = "fill")
    val wave = rememberInfiniteTransition(label = "wave")
    val phase by wave.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "phase")
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = CornerRadius(8.dp.toPx())
            val tank = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height, r)) }
            clipPath(tank) {
                drawRect(Color(0xFF140C02))
                if (p > 0.001f) {
                    val top = size.height * (1f - p)
                    val amp = if (p >= 0.999f) 0f else 3.dp.toPx()
                    val path = Path().apply {
                        moveTo(0f, size.height)
                        var x = 0f
                        while (x <= size.width) { lineTo(x, top + amp * sin(phase + x / size.width * 2f * PI.toFloat())); x += 2f }
                        lineTo(size.width, size.height); close()
                    }
                    drawPath(path, Orange)
                    drawPath(path, Color.White.copy(alpha = 0.08f), style = Stroke(1.dp.toPx()))
                }
            }
            drawRoundRect(Orange.copy(alpha = 0.8f), cornerRadius = r, style = Stroke(1.5.dp.toPx()))
        }
        Text("${(p * 100).toInt()}%", style = Hud.mono.copy(color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold))
    }
}

/** Everything the bots said to each other. */
@Composable
fun TeamThread(modifier: Modifier, back: () -> Unit) {
    val ctx = LocalContext.current
    var rows by remember { mutableStateOf<List<TeamMsg>>(emptyList()) }
    LaunchedEffect(Unit) { rows = withContext(Dispatchers.IO) { BotHost(ctx).store.team().reversed() } }
    Column(modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudBtn("<", kind = HudKind.Ghost) { back() }
            Text("TEAM THREAD", style = Hud.mono.copy(color = Hud.Fg, fontSize = 15.sp, fontWeight = FontWeight.Bold), modifier = Modifier.padding(start = 8.dp).weight(1f))
            LiquidTank(Modifier.size(width = 34.dp, height = 54.dp))
        }
        Spacer(Modifier.size(8.dp))
        if (rows.isEmpty()) Text("No bot-to-bot messages yet. Ask a bot to check with another one.", style = Hud.mono.copy(color = Hud.Muted, fontSize = 12.sp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(rows) { m ->
                Column {
                    Text(Instant.ofEpochMilli(m.at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM HH:mm")),
                        style = Hud.mono.copy(color = Hud.Muted, fontSize = 10.sp))
                    HandoffCard(m.from, m.to, m.task, m.ok, m.reply)
                }
            }
        }
    }
}
