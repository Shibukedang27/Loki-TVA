package com.loki.agent.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.loki.agent.bots.Bot
import com.loki.agent.bots.BotHost
import com.loki.agent.bots.BotSchedule
import com.loki.agent.bots.BotScope
import com.loki.agent.bots.BotStore
import com.loki.agent.bots.BotTemplates
import com.loki.agent.brain.ProviderId
import com.loki.agent.brain.tools.ToolRunner
import com.loki.agent.ui.hud.Gap
import com.loki.agent.ui.hud.Hud
import com.loki.agent.ui.hud.HudBtn
import com.loki.agent.ui.hud.HudChip
import com.loki.agent.ui.hud.HudField
import com.loki.agent.ui.hud.HudFrame
import com.loki.agent.ui.hud.HudHeader
import com.loki.agent.ui.hud.HudInput
import com.loki.agent.ui.hud.HudKind
import com.loki.agent.ui.hud.HudLabel
import com.loki.agent.ui.hud.HudLogLine
import com.loki.agent.ui.hud.HudPage
import com.loki.agent.ui.hud.HudSpinner
import com.loki.agent.ui.hud.HudToggleRow
import com.loki.agent.ui.hud.HudWarn
import com.loki.agent.ui.hud.TypeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val HM = DateTimeFormatter.ofPattern("EEE HH:mm")
private val GLYPHS = listOf("◉", "▲", "◇", "◈", "◎", "▣", "■", "●", "◆", "✦", "⬢", "☰")

/** CONFIG → Bots: list, templates, editor, per-bot chat and the audit log. */
@Composable
fun BotsScreen(modifier: Modifier, startBot: String? = null) {
    val ctx = LocalContext.current
    val store = remember { BotStore(File(ctx.filesDir, "bots")) }
    var tick by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Bot?>(null) }
    var chatting by remember(startBot) { mutableStateOf(startBot?.takeIf { it != "team" }?.let { store.get(it) }) }
    var audit by remember { mutableStateOf(false) }
    var team by remember(startBot) { mutableStateOf(startBot == "team") }
    when {
        team -> { BackHandler { team = false }; TeamThread(modifier) { team = false }; return }
        editing != null -> { BackHandler { editing = null }; BotEditor(modifier, store, editing!!) { editing = null; tick++ }; return }
        chatting != null -> { BackHandler { chatting = null }; AgentChat(modifier, chatting!!, back = { chatting = null }, openTeam = { team = true }); return }
        audit -> { BackHandler { audit = false }; AuditView(modifier, store) { audit = false }; return }
    }
    val zone = ZoneId.systemDefault()
    val bots = remember(tick) { store.all() }
    HudPage(modifier) {
        HudHeader("config // bots", "BOTS", "${bots.size} bots")
        HudLogLine("Every bot follows the same rules: only its own tools, a daily action cap, no paying or booking, and every action in the audit log.", color = Hud.Muted)
        Gap()
        for (b in bots) {
            val used = remember(tick, b.id) { store.usedToday(b.id, zone) }
            val next = remember(tick, b.id) { if (b.enabled) BotSchedule.nextMillis(b.schedule, System.currentTimeMillis(), zone) else null }
            HudFrame(Modifier.fillMaxWidth().padding(bottom = 8.dp), red = b.main, onClick = { chatting = b }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(b.glyph, style = Hud.mono.copy(fontSize = 26.sp, color = if (b.main) Hud.Red else Hud.Fg), modifier = Modifier.width(40.dp))
                    Column(Modifier.weight(1f)) {
                        Text(b.name.uppercase() + if (!b.enabled) " · OFF" else "", style = Hud.mono.copy(color = Hud.Fg, fontSize = 15.sp, letterSpacing = 1.2.sp))
                        HudLogLine(
                            (if (b.main) "main · hands off to other bots" else "${BotScope.effective(b).size} tools") +
                                " · $used/${b.dailyCap} today" + (next?.let { " · next " + Instant.ofEpochMilli(it).atZone(zone).format(HM) } ?: ""),
                            color = Hud.Muted)
                    }
                    HudBtn("edit", kind = HudKind.Ghost) { editing = b }
                }
            }
        }
        Gap()
        HudLabel("new from template")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
            items(BotTemplates.ALL) { t -> HudBtn("${t.glyph} ${t.name}") { editing = t.copy(id = "") } }
            item { HudBtn("+ blank") { editing = Bot("", "New bot", "◆", "", tools = setOf("add_reminder", "read_agenda")) } }
        }
        Gap()
        HudBtn("audit log", Modifier.fillMaxWidth()) { audit = true }
    }
}

@Composable
private fun BotEditor(modifier: Modifier, store: BotStore, start: Bot, done: () -> Unit) {
    val isNew = start.id.isBlank()
    var b by remember { mutableStateOf(start) }
    var cap by remember { mutableStateOf(start.dailyCap.toString()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val sched = b.schedule.trim()
    val parsed = if (sched.isEmpty()) null else BotSchedule.parse(sched)
    val gameTpl = BotScope.GAME in b.tools
    HudPage(modifier) {
        HudHeader("bots // ${if (isNew) "new" else b.id}", if (isNew) "NEW BOT" else "EDIT", b.glyph)
        HudField("name", b.name, { b = b.copy(name = it.take(30)) })
        HudLabel("avatar glyph", Modifier.padding(top = 6.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
            items(GLYPHS) { g -> HudChip(b.glyph == g, { b = b.copy(glyph = g) }, { Text(g, fontSize = 18.sp) }) }
        }
        if (!b.main) HudField("persona", b.persona, { b = b.copy(persona = it.take(1200)) }, hint = "How it talks and what it's for", maxLines = 5)
        else HudLogLine("FRIDAY keeps Loki's own voice. You can still pick its model, tools and cap.", color = Hud.Muted)

        HudLabel("model", Modifier.padding(top = 8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
            item { HudChip(b.provider.isBlank(), { b = b.copy(provider = "") }, { Text("CHAIN") }) }
            items(ProviderId.entries) { p -> HudChip(b.provider == p.name, { b = b.copy(provider = p.name) }, { Text(p.label.uppercase()) }) }
        }
        if (b.provider.isNotBlank() && b.provider != ProviderId.LOCAL.name)
            HudField("model id (optional)", b.model, { b = b.copy(model = it.trim()) }, hint = ProviderId.entries.firstOrNull { it.name == b.provider }?.defaultModel ?: "")

        HudLabel("tools", Modifier.padding(top = 8.dp))
        if (b.main) HudToggleRow("all tools", "Every chat tool plus handoff", b.tools.isEmpty()) {
            b = b.copy(tools = if (it) emptySet() else ToolRunner.ALL.toSet() + Bot.HANDOFF)
        }
        if (!b.main || b.tools.isNotEmpty()) {
            val list = ToolRunner.ALL + (if (b.main) listOf(Bot.HANDOFF) else emptyList())
            for (t in list) HudToggleRow(t, null, t in b.tools) { on -> b = b.copy(tools = if (on) b.tools + t else b.tools - t) }
        }

        HudField("schedule", b.schedule, { b = b.copy(schedule = it) }, hint = "daily 09:00 · weekdays 18:30 · every 2h · 0 7 * * *",
            error = if (sched.isNotEmpty() && parsed == null) "not understood (or faster than every 15 min)" else null,
            note = parsed?.let { p -> "next: " + (p.next(java.time.LocalDateTime.now())?.format(HM) ?: "-") + " · " + p.describe() } ?: "empty = only when you talk to it")
        if (sched.isNotEmpty()) HudField("scheduled task", b.task, { b = b.copy(task = it.take(600)) }, hint = "What it should do each run", maxLines = 3)
        HudField("daily action cap", cap, { v -> cap = v.filter { it.isDigit() }.take(3) }, note = "Tool actions per day, 0-${Bot.MAX_CAP}. Refusals don't count.")
        HudToggleRow("enabled", null, b.enabled) { b = b.copy(enabled = it) }
        if (gameTpl) HudWarn("Game sessions were removed in 1.7 (Loki has no phone control any more).")
        Gap()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HudBtn("save", kind = HudKind.White, enabled = b.name.isNotBlank() && (sched.isEmpty() || parsed != null)) {
                val c = b.copy(dailyCap = cap.toIntOrNull() ?: b.dailyCap)
                if (isNew) store.create(c) else store.save(c)
                done()
            }
            HudBtn("cancel", kind = HudKind.Ghost) { done() }
            if (!isNew && !b.main) {
                HudBtn("clone") { store.clone(b.id); done() }
                HudBtn(if (confirmDelete) "sure? delete" else "delete", kind = if (confirmDelete) HudKind.Red else HudKind.Outline) {
                    if (confirmDelete) { store.delete(b.id); done() } else confirmDelete = true
                }
            }
        }
        if (!isNew) {
            Gap()
            HudBtn("clear its chat history", kind = HudKind.Ghost) { store.clearHistory(b.id) }
        }
    }
}

@Composable
private fun BotChat(modifier: Modifier, bot: Bot, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = remember { BotHost(ctx) }
    val msgs = remember { mutableStateListOf<Triple<String, String, String?>>().apply { addAll(host.store.history(bot.id).takeLast(30).map { Triple(it.role, it.content, null) }) } }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    HudPage(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudBtn("< bots", kind = HudKind.Ghost) { back() }
            Text("${bot.glyph} ${bot.name.uppercase()}", style = Hud.mono.copy(fontSize = 16.sp, color = Hud.Fg), modifier = Modifier.weight(1f).padding(start = 8.dp))
            if (busy) HudSpinner()
        }
        if (bot.main) HudLogLine("This is the main chat's bot. Talking here keeps a separate history.", color = Hud.Muted)
        Gap()
        for ((role, text, log) in msgs) {
            if (role == "user") HudLogLine("> $text", color = Hud.Fg)
            else HudFrame(Modifier.fillMaxWidth().padding(vertical = 4.dp), pad = 10.dp) {
                log?.let { HudLogLine(it, color = if (it.startsWith("✕")) Hud.RedText else Hud.Muted) }
                TypeText(text, animate = false)
            }
        }
        Gap()
        HudInput(input, { input = it }, Modifier.fillMaxWidth(), hint = "talk to ${bot.name.lowercase()}")
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HudBtn("send", kind = HudKind.White, enabled = !busy && input.isNotBlank()) {
                val t = input.trim(); input = ""; busy = true
                msgs += Triple("user", t, null)
                scope.launch {
                    val turn = withContext(Dispatchers.IO) { host.runner.respond(host.store.get(bot.id) ?: bot, t) }
                    val log = turn.tool?.let { (if (it.ok) "✓ " else "✕ ") + it.call + " · " + it.status + it.lines.joinToString("") { l -> "\n  $l" } }
                    msgs += Triple("assistant", turn.reply, log)
                    busy = false
                }
            }
            if (bot.schedule.isNotBlank()) HudBtn("run task now", enabled = !busy) {
                busy = true
                scope.launch {
                    val turn = withContext(Dispatchers.IO) { host.runner.respond(bot, bot.task.ifBlank { "Do your scheduled check." }) }
                    msgs += Triple("assistant", turn.reply, turn.tool?.let { (if (it.ok) "✓ " else "✕ ") + it.call + " · " + it.status })
                    busy = false
                }
            }
        }
    }
}

@Composable
private fun AuditView(modifier: Modifier, store: BotStore, back: () -> Unit) {
    val zone = ZoneId.systemDefault()
    val rows = remember { store.auditLog(limit = 300).reversed() }
    val fmt = remember { DateTimeFormatter.ofPattern("d MMM HH:mm:ss") }
    HudPage(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudBtn("< bots", kind = HudKind.Ghost) { back() }
            HudLabel("audit // ${rows.size} entries", Modifier.weight(1f).padding(start = 8.dp))
        }
        if (rows.isEmpty()) HudLogLine("Nothing yet.", color = Hud.Muted)
        for (e in rows) HudLogLine(
            Instant.ofEpochMilli(e.at).atZone(zone).format(fmt) + "  ${e.bot} › ${e.tool}  " + (if (e.ok) "✓ " else "✕ ") + e.status,
            color = if (e.ok) Hud.Soft else Hud.RedText,
        )
    }
}
