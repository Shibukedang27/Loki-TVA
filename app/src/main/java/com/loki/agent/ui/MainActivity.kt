package com.loki.agent.ui

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.loki.agent.agent.AgentService
import com.loki.agent.ui.hud.Hud
import com.loki.agent.ui.hud.HudTheme
import com.loki.agent.ui.hud.rememberHaptics
import com.loki.agent.ui.hud.scanlines

enum class Tab(val label: String) { Home("HOME"), Chat("CHAT"), Pins("PINS"), Config("CONFIG") }

// FragmentActivity because BiometricPrompt needs it
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AgentService.start(applicationContext)
        // the mic service can only start while the app is in front (Android 14), so bring it back here after a reboot
        val st = com.loki.agent.data.Settings(this)
        if (st.voiceOn && !com.loki.agent.voice.VoiceService.running) com.loki.agent.voice.VoiceService.start(applicationContext)
        val start = startTab(intent?.getStringExtra("tab"))
        val bot = intent?.getStringExtra("bot")
        setContent { HudTheme { LokiRoot(this, start.first, start.second, bot) } }
    }
}

/** Old notification extras ("Pins", "Agenda", ...) still land in the right place. */
fun startTab(extra: String?): Pair<Tab, String> {
    if (extra == null) return Tab.Home to ""
    Tab.entries.firstOrNull { it.name.equals(extra, true) }?.let { return it to "" }
    return CONFIG_PAGES.map { it.first }.firstOrNull { it.equals(extra, true) }?.let { Tab.Config to it } ?: (Tab.Home to "")
}

@Composable
fun LokiRoot(activity: FragmentActivity, start: Tab = Tab.Home, startPage: String = "", startBot: String? = null) {
    val appCtx = androidx.compose.ui.platform.LocalContext.current.applicationContext
    // first run, and once after upgrading to 1.7.3: the Boss profile before anything else
    var onboard by rememberSaveable { mutableStateOf(!com.loki.agent.profile.Profiles.seen(appCtx)) }
    if (onboard) {
        Box(Modifier.fillMaxSize().background(Hud.Black)) {
            ProfileScreen(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), firstRun = true) {
                com.loki.agent.profile.Profiles.markSeen(appCtx); onboard = false
            }
        }
        return
    }
    var tab by rememberSaveable { mutableStateOf(start) }
    var page by rememberSaveable { mutableStateOf(startPage) }
    var botSel by rememberSaveable { mutableStateOf<String?>(null) }
    // "Bot:<id>" opens that bot's chat (from the Home card), "Bot:team" the team thread
    val openPage: (String) -> Unit = { p -> if (p.startsWith("Bot:")) { botSel = p.removePrefix("Bot:"); page = "Bots" } else { botSel = null; page = p }; tab = Tab.Config }
    if (tab != Tab.Home && page.isEmpty()) BackHandler { tab = Tab.Home }
    Box(Modifier.fillMaxSize().background(Hud.Black)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            AnimatedContent(tab, Modifier.weight(1f), label = "tab",
                transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(90)) }) { t ->
                val m = Modifier.fillMaxSize()
                when (t) {
                    Tab.Home -> HomeScreen(m, openChat = { tab = Tab.Chat }, openPins = { tab = Tab.Pins }, openPage = openPage)
                    Tab.Chat -> ChatScreen(m)
                    Tab.Pins -> PinsScreen(m)
                    Tab.Config -> ConfigScreen(m, activity, page, botSel ?: startBot) { page = it }
                }
            }
            HudNav(tab) { t -> if (t == Tab.Config && tab == Tab.Config) page = ""; tab = t }
        }
        // faint CRT lines over everything, drawn last, ignores touches
        Box(Modifier.fillMaxSize().scanlines())
    }
}

@Composable
fun HudNav(current: Tab, onPick: (Tab) -> Unit) {
    val hx = rememberHaptics()
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).border(1.dp, Hud.Line).height(48.dp)) {
        Tab.entries.forEach { t ->
            val on = t == current
            Box(
                Modifier.weight(1f).fillMaxSize().background(if (on) Hud.Fg else Hud.Black)
                    .clickable(role = Role.Tab) { hx.tick(); onPick(t) },
                contentAlignment = Alignment.Center,
            ) { Text(t.label, style = Hud.mono.copy(fontSize = 12.sp, letterSpacing = 1.6.sp, color = if (on) Hud.Black else Hud.Soft)) }
        }
    }
}
