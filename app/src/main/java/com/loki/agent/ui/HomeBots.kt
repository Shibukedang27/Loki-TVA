package com.loki.agent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.loki.agent.bots.Bot
import com.loki.agent.bots.BotStore
import com.loki.agent.bots.NewBot
import com.loki.agent.ui.hud.Hud
import com.loki.agent.ui.hud.HudBtn
import com.loki.agent.ui.hud.HudField
import com.loki.agent.ui.hud.HudFrame
import com.loki.agent.ui.hud.HudKind
import com.loki.agent.ui.hud.HudLabel
import com.loki.agent.ui.hud.HudSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Home card: every bot with an on/off switch, and Add bot right here. */
@Composable
fun ActiveBotsCard(open: (String) -> Unit = {}) {
    val ctx = LocalContext.current.applicationContext
    val store = remember { BotStore(File(ctx.filesDir, "bots")) }
    val scope = rememberCoroutineScope()
    var bots by remember { mutableStateOf<List<Bot>>(emptyList()) }
    var tick by remember { mutableIntStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(tick) { bots = withContext(Dispatchers.IO) { try { store.all() } catch (e: Exception) { emptyList() } } }
    HudFrame(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudLabel("active bots · ${bots.count { it.enabled }}/${bots.size}", Modifier.weight(1f))
            HudBtn("team", Modifier.padding(end = 6.dp)) { open("Bot:team") }
            HudBtn("+ add bot", kind = HudKind.Red) { adding = true }
        }
        Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (bots.isEmpty()) HudLabel("no bots yet")
            else HudLabel("tap a bot to chat · or type @name in the main chat", size = 10.sp)
            bots.forEach { b ->
                Row(Modifier.fillMaxWidth().clickable { open("Bot:" + b.id) }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${b.glyph} ${b.name}".take(28), style = Hud.mono.copy(color = if (b.enabled) Hud.Fg else Hud.Muted, fontSize = 13.sp), modifier = Modifier.weight(1f))
                    HudLabel(if (b.enabled) "on" else "off", Modifier.padding(end = 8.dp), color = if (b.enabled) Hud.RedText else Hud.Muted)
                    HudSwitch(b.enabled, { on ->
                        scope.launch { withContext(Dispatchers.IO) { try { store.save(b.copy(enabled = on)) } catch (e: Exception) {} }; tick++ }
                    }, enabled = !b.main)
                }
            }
        }
    }
    if (adding) AddBotFlow(onDone = { answers ->
        adding = false
        if (answers != null) scope.launch { withContext(Dispatchers.IO) { try { store.create(NewBot.build(answers)) } catch (e: Exception) {} }; tick++ }
    })
}

/** Step by step: name, tasks, rules, behaviour. Each step has Skip. Saves and switches the bot on. */
@Composable
fun AddBotFlow(onDone: (Map<String, String>?) -> Unit) {
    var step by remember { mutableIntStateOf(0) }
    val answers = remember { mutableStateMapOf<String, String>() }
    var text by remember { mutableStateOf("") }
    Dialog(onDismissRequest = { onDone(null) }) {
        HudFrame(Modifier.fillMaxWidth(), red = true) {
            val (key, question) = NewBot.STEPS[step]
            HudLabel("new bot · step ${step + 1} of ${NewBot.STEPS.size}")
            HudField(key, text, { text = it }, hint = question, maxLines = if (key == "name") 1 else 4)
            fun next(save: Boolean) {
                if (save && text.isNotBlank()) answers[key] = text.trim()
                text = ""
                if (step < NewBot.STEPS.lastIndex) step++ else onDone(answers.toMap())
            }
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HudBtn("skip") { next(false) }
                HudBtn(if (step == NewBot.STEPS.lastIndex) "save + turn on" else "next", kind = HudKind.Red) { next(true) }
                HudBtn("cancel") { onDone(null) }
            }
        }
    }
}
