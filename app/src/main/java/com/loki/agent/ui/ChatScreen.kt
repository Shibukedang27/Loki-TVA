package com.loki.agent.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.loki.agent.agent.Agent
import com.loki.agent.brain.ChatAgent
import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.ProviderId
import com.loki.agent.brain.ToolLog
import com.loki.agent.glyph.Glyph
import com.loki.agent.ui.hud.Hud
import com.loki.agent.ui.hud.HudBtn
import com.loki.agent.ui.hud.HudChip
import com.loki.agent.ui.hud.HudInput
import com.loki.agent.ui.hud.HudKind
import com.loki.agent.ui.hud.HudLabel
import com.loki.agent.ui.hud.HudLogLine
import com.loki.agent.ui.hud.MiniRing
import com.loki.agent.ui.hud.HudSpinner
import com.loki.agent.ui.hud.HudSwitch
import com.loki.agent.ui.hud.TypeText
import com.loki.agent.ui.hud.rememberHaptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One line in the chat. Loki's lines can carry a tool log, extra log lines (undo) and a note. */
data class ChatItem(
    val role: String,
    val text: String,
    val tool: ToolLog? = null,
    val note: String? = null,
    val extra: List<Pair<String, Boolean>> = emptyList(),
    val undone: Boolean = false,
    val fresh: Boolean = false,
    /** Waiting for his yes: shows Send it / Cancel under the line while it's the latest one. */
    val confirm: String? = null,
    /** A permission Loki needs to carry on ("contacts"). */
    val ask: String? = null,
)

/** Bypass permissions colour. */
private val Orange = androidx.compose.ui.graphics.Color(0xFFFF8A1F)

/** Chat history lives here so it survives switching tabs (cleared when the app is killed). */
object ChatHistory {
    val items = mutableStateListOf<ChatItem>()
    /** Text typed on the home screen, sent as soon as the chat opens. */
    @Volatile var pending: String? = null
    fun asMessages(max: Int = 12): List<ChatMsg> = items.takeLast(max).map { ChatMsg(it.role, it.text) }
}

private val LOADING = listOf(
    "calibrating sarcasm to 10%",
    "pretending this is hard",
    "consulting the toaster",
    "reading the fine print",
    "warming up the circuits",
)
private val HMS = DateTimeFormatter.ofPattern("HH:mm:ss")

@Composable
fun ChatScreen(modifier: Modifier) {
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val hx = rememberHaptics()
    var input by remember { mutableStateOf("") }
    val attached = remember { androidx.compose.runtime.mutableStateListOf<com.loki.agent.brain.Attach.File>() }
    var busy by remember { mutableStateOf(false) }
    var withSchedule by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(LOADING[0]) }
    val settings = remember { Agent.settings(ctx) }
    var provider by remember { mutableStateOf(settings.chatProvider) }
    val list = rememberLazyListState()
    val items = ChatHistory.items

    fun send(text: String) {
        if (text.isBlank() || busy) return
        items.replaceAll { it.copy(fresh = false) }
        items += ChatItem("user", text.trim())
        busy = true
        com.loki.agent.web.StepFeed.clear()
        loading = LOADING.random()
        status = ""
        Glyph.pulse(ctx, true)
        scope.launch {
            val turn = try {
                withContext(Dispatchers.IO) {
                    // "@job watcher find internships" goes to that bot, which answers here with its own name
                    val host = if (text.trimStart().startsWith("@")) com.loki.agent.bots.BotHost(ctx) else null
                    val m = host?.let { com.loki.agent.bots.BotMention.parse(text, it.store.all()) }
                    if (host != null && m != null) host.runner.respond(m.first, m.second.ifBlank { "Hi, what are you up to?" }).let { it.copy(reply = "${m.first.glyph} ${m.first.name}: ${it.reply}") }
                    else ChatAgent.respond(ctx, ChatHistory.asMessages(), ProviderId.entries.firstOrNull { it.name == provider }, withSchedule)
                }
            } finally { Glyph.pulse(ctx, false) }
            items += ChatItem("assistant", turn.reply, turn.tool, turn.note, fresh = true, confirm = turn.confirm, ask = turn.ask)
            // only when he asked for it in his own words ("open your browser")
            if (turn.openBrowser) try { ctx.startActivity(com.loki.agent.web.Handoff.openIntent(ctx)) } catch (e: Exception) { }
            if (settings.chatHaptics) when {
                turn.tool?.ok == true -> hx.confirm()
                turn.tool != null || turn.failed -> hx.reject()
            }
            status = turn.via?.let { "via $it" } ?: ""
            busy = false
        }
    }

    fun undo(index: Int) {
        val item = items.getOrNull(index) ?: return
        val u = item.tool?.undo ?: return
        if (item.undone) return
        scope.launch {
            val r = withContext(Dispatchers.IO) { ChatAgent.undo(ctx, u) }
            if (settings.chatHaptics) { if (r.ok) hx.confirm() else hx.reject() }
            items[index] = item.copy(undone = true, extra = item.extra + ((if (r.ok) "✓ UNDO · ${r.status}" else "✕ UNDO · ${r.status}") to r.ok))
            items += ChatItem("assistant", r.reply)
        }
    }

    var mode by remember { mutableStateOf(settings.chatMode) }
    // live steps ("3/25 · click [5] "Send" ✓") while Loki works in its hidden browser; shown here only
    val liveStep by com.loki.agent.web.StepFeed.now.collectAsState()
    // "Loki needs you": a login / QR / OTP / captcha only he can do
    val needYou by com.loki.agent.web.Handoff.now.collectAsState()

    LaunchedEffect(items.size, busy) { if (items.isNotEmpty()) list.animateScrollToItem(items.size - 1 + if (busy) 1 else 0) }
    LaunchedEffect(Unit) { ChatHistory.pending?.let { ChatHistory.pending = null; send(it) } }

    Column(modifier.fillMaxSize().imePadding().padding(horizontal = 14.dp)) {
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            MiniRing(36.dp, busy)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text("CHANNEL // LOKI", style = Hud.mono.copy(color = Hud.Fg, fontSize = 15.sp, letterSpacing = 1.6.sp))
                val local = provider == "LOCAL" || (provider == "" && settings.providerOrder.firstOrNull() == ProviderId.LOCAL)
                HudLabel(
                    (if (provider.isEmpty()) "auto chain" else provider.lowercase()) + " · " + (if (local) "local" else "cloud") +
                        " · " + if (settings.chatTools) "tools armed" else "tools off",
                    size = 10.sp,
                )
            }
            HudBtn("clear", kind = HudKind.Ghost) { items.clear(); status = "" }
        }
        // permission mode: always visible, orange when Bypass is on
        Row(Modifier.padding(top = 8.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            listOf("ask" to "ASK FOR EVERYTHING", "bypass" to "BYPASS PERMISSIONS").forEach { (k, label) ->
                val on = mode == k
                val col = if (k == "bypass") Orange else Hud.Fg
                Box(
                    Modifier.padding(end = 8.dp).background(if (on) col else Hud.Panel)
                        .drawBehind { drawRect(col, style = Stroke(2f)) }
                        .clickable { mode = k; settings.chatMode = k; hx.confirm() }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                ) { Text(label, style = Hud.mono.copy(color = if (on) Hud.Black else col, fontSize = 11.sp, letterSpacing = 1.sp)) }
            }
        }
        if (mode == "bypass") HudLabel("bypass: loki sends whatsapp messages, presses send/post and fills your profile details and saved logins (only on the exact site you saved them for) in loki browser without asking. otps, captchas, card details go to you (take over / i'm done / skip); pay and order buttons stay off-limits.",
            Modifier.padding(top = 4.dp), color = Orange, size = 10.sp)
        Row(Modifier.padding(vertical = 8.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            (listOf("" to "AUTO") + settings.providerOrder.map { it.name to it.label.uppercase() }).forEach { (k, label) ->
                HudChip(provider == k, { provider = k; settings.chatProvider = k }, label = { Text(label) }, modifier = Modifier.padding(end = 6.dp))
            }
            HudLabel("schedule", Modifier.padding(start = 6.dp, end = 6.dp))
            HudSwitch(withSchedule, { withSchedule = it })
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (items.isEmpty()) item {
                HudLogLine("> channel open. ask anything, or try \"remind me to call home tomorrow at 7\".", Modifier.padding(top = 12.dp), Hud.Muted)
            }
            itemsIndexed(items) { i, m -> Column {
                ChatRow(m) { undo(i) }
                val latest = i == items.lastIndex && !busy
                if (latest && m.confirm != null) Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudBtn("send it", kind = HudKind.Red) { send("yes") }
                    HudBtn("cancel") { send("no") }
                }
            } }
            if (busy) item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HudSpinner(14.dp)
                    Text("  PROCESSING… ${loading.uppercase()}", style = Hud.mono.copy(color = Hud.RedText, fontSize = 11.sp, letterSpacing = 1.2.sp))
                }
                liveStep?.let {
                    com.loki.agent.web.StepFeed.recent().takeLast(5).forEach { l -> HudLogLine("hidden browser › $l", Modifier.padding(top = 2.dp), if (l == it) Hud.Fg else Hud.Muted) }
                }
            }
        }
        needYou?.let { ask ->
            com.loki.agent.ui.hud.HudFrame(Modifier.fillMaxWidth().padding(top = 6.dp), red = true, pad = 10.dp) {
                com.loki.agent.ui.hud.HudLabel("loki needs you", color = Hud.RedText)
                HudLogLine(ask.reason, color = Hud.Fg)
                HudLogLine("Loki's browser stays hidden unless you take over. Do the step there, then tap I'm done (or just close it); Loki carries on by itself. Skip stops this task.", color = Hud.Muted)
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudBtn("take over", kind = HudKind.Red) { try { ctx.startActivity(com.loki.agent.web.Handoff.openIntent(ctx)) } catch (e: Exception) { } }
                    HudBtn("i'm done") { com.loki.agent.web.Handoff.answer(ctx, "done") }
                    HudBtn("skip") { com.loki.agent.web.Handoff.answer(ctx, "skip") }
                }
            }
        }
        if (status.isNotEmpty()) HudLabel(status, Modifier.padding(top = 4.dp), size = 10.sp)
        // bot picker: tap a bot to address it (@name ...)
        val pickBots = remember { try { com.loki.agent.bots.BotStore(java.io.File(ctx.filesDir, "bots")).all().filter { it.enabled && !it.main } } catch (e: Exception) { emptyList() } }
        if (pickBots.isNotEmpty()) Row(Modifier.padding(top = 6.dp).horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            pickBots.forEach { b -> HudBtn("@" + b.name.lowercase(), kind = HudKind.Ghost) { input = "@${b.name.lowercase()} " + (if (input.startsWith("@")) input.substringAfter(' ', "") else input) } }
        }
        PendingFiles(attached) { attached.remove(it) }
        Row(Modifier.padding(vertical = 8.dp).height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
            AttachButton({ attached += it })
            HudInput(input, { input = it }, Modifier.weight(1f).padding(start = 8.dp), hint = "_", enabled = true)
            HudBtn("send", Modifier.padding(start = 8.dp).fillMaxHeight(), kind = HudKind.Red, enabled = !busy && (input.isNotBlank() || attached.isNotEmpty())) {
                val t = com.loki.agent.brain.Attach.compose(input, attached.toList()); input = ""; attached.clear(); send(t)
            }
        }
    }
}

@Composable
private fun ChatRow(m: ChatItem, onUndo: () -> Unit) {
    if (m.role == "user") {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Column(horizontalAlignment = Alignment.End) {
                MessageFiles(m.text)
                val words = com.loki.agent.brain.Attach.strip(m.text)
                if (words.isNotEmpty()) Text(words, Modifier.widthIn(max = 300.dp).background(Hud.Fg).padding(horizontal = 12.dp, vertical = 10.dp),
                    style = Hud.body.copy(color = Hud.Black, fontSize = 15.sp))
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth().padding(end = 28.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        m.tool?.let { t -> ToolBox(t, m, onUndo) }
        Row(Modifier.height(IntrinsicSize.Min).background(Hud.Panel)) {
            Box(Modifier.width(2.dp).fillMaxHeight().background(Hud.Red))
            Column(Modifier.padding(12.dp)) {
                TypeText(m.text, animate = m.fresh, style = Hud.body.copy(fontSize = 15.sp, lineHeight = 21.sp))
                m.note?.let {
                    Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(1.dp).background(Hud.Line))
                    Text(it, Modifier.padding(top = 6.dp), style = Hud.body.copy(color = Hud.Muted, fontSize = 12.5.sp))
                }
            }
        }
    }
}

@Composable
private fun ToolBox(t: ToolLog, m: ChatItem, onUndo: () -> Unit) {
    val dash = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) }
    val time = remember(t.at) { Instant.ofEpochMilli(t.at).atZone(ZoneId.systemDefault()).format(HMS) }
    Column(
        Modifier.fillMaxWidth().drawBehind { drawRect(Hud.Muted, style = Stroke(1.5f, pathEffect = dash)) }.padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        HudLogLine(t.call, color = Hud.Fg)
        HudLogLine((if (t.ok) "✓ " else "✕ ") + t.status + " · " + time, color = if (t.ok) Hud.Fg else Hud.RedText)
        t.detail?.let { HudLogLine(it, color = Hud.Muted) }
        t.lines.forEach { HudLogLine("  › $it", color = Hud.Soft) }
        m.extra.forEach { (line, ok) -> HudLogLine(line, color = if (ok) Hud.Fg else Hud.RedText) }
        t.card?.let { ConfirmCardView(it) }
        t.image?.let { p ->
            rememberThumb(p, 600)?.let { img ->
                Image(img, null, Modifier.padding(top = 4.dp).fillMaxWidth().height(200.dp), contentScale = ContentScale.Crop)
            }
        }
        if (t.ok && t.undo != null && !m.undone) Row(Modifier.padding(top = 4.dp)) { HudBtn("undo") { onUndo() } }
        if (t.showBrowser) {
            val c = LocalContext.current
            Row(Modifier.padding(top = 4.dp)) { HudBtn("open browser") { try { c.startActivity(com.loki.agent.web.Handoff.openIntent(c)) } catch (e: Exception) { } } }
        }
    }
}


/** Prepared cart / ride. Loki stops here: the Pay / Book tap happens in the real app, by him. */
@Composable
private fun ConfirmCardView(c: com.loki.agent.apps.ConfirmCard) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    com.loki.agent.ui.hud.HudFrame(Modifier.fillMaxWidth().padding(top = 6.dp), red = true, pad = 10.dp) {
        com.loki.agent.ui.hud.HudLabel("ready in ${c.app.label} · your tap", color = Hud.RedText)
        HudLogLine(c.title, color = Hud.Fg)
        c.lines.forEach { HudLogLine("  $it", color = Hud.Soft) }
        c.total?.let { HudLogLine("  total ₹$it (check fees and coupons in the app)", color = Hud.Fg) }
        HudLogLine("Loki hasn't ${if (c.action == "Book") "booked" else "paid or ordered"} anything. Open ${c.app.label} and tap ${c.action} yourself if it looks right.", color = Hud.Muted)
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HudBtn("open ${c.app.label}") {
                val i = c.link?.let { android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(it)).setPackage(c.app.pkg) }
                    ?: ctx.packageManager.getLaunchIntentForPackage(c.app.pkg)
                try { i?.let { ctx.startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } } catch (e: Exception) {
                    ctx.packageManager.getLaunchIntentForPackage(c.app.pkg)?.let { ctx.startActivity(it) }
                }
            }
        }
    }
}
