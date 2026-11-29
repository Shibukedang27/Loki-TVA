package com.loki.agent.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.loki.agent.ui.hud.Hud
import com.loki.agent.ui.hud.HudBtn
import com.loki.agent.ui.hud.HudFrame
import com.loki.agent.ui.hud.HudHeader
import com.loki.agent.ui.hud.HudKind
import com.loki.agent.ui.hud.HudLabel
import com.loki.agent.ui.hud.HudPage
import com.loki.agent.web.BrowserActivity

val CONFIG_PAGES = listOf(
    "Settings" to "Owner number, reminders, model chain and keys, pins, Glyph",
    "Setup" to "Permissions and first-run checks",
    "Apps" to "Shopping, food, rides and Maps: what Loki may open, the app helper",
    "Bots" to "Your bots: tools, schedules, caps, audit log",
    "Game" to "Game sessions: record, play and cut a short",
    "Editor" to "Video editor: timeline, speed ramps, captions, music, export",
    "Voice" to "Hands-free: \"Hey Loki\", spoken replies, phone control",
    "Agenda" to "Calendar and reminders for the next few days",
    "Vault" to "Passwords, locked with your fingerprint",
    "Images" to "Make pictures with Gemini / NVIDIA, gallery and share",
    "Jobs" to "Job updates from Gmail and job app notifications",
    "Model" to "Download or import the offline model",
    "Log" to "Everything Loki did",
    "Browser" to "Loki Browser: log in to Pinterest and other sites",
    "Licences" to "Fonts and libraries inside the app",
)

/** CONFIG tab: a list of pages; each opens full screen with a back line on top. */
@Composable
fun ConfigScreen(modifier: Modifier, activity: FragmentActivity, page: String, botArg: String? = null, open: (String) -> Unit) {
    val ctx = LocalContext.current
    if (page.isNotEmpty()) {
        BackHandler { open("") }
        Column(modifier) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                HudBtn("< back", kind = HudKind.Ghost) { open("") }
                HudLabel("config // ${page.lowercase()}", Modifier.weight(1f).padding(end = 12.dp), align = androidx.compose.ui.text.style.TextAlign.End)
            }
            val m = Modifier.weight(1f)
            when (page) {
                "Settings" -> SettingsScreen(m) { open(it) }
                "Setup" -> SetupScreen(m, openSettings = { open("Settings") }, openPage = { open(it) })
                "Apps" -> AppsScreen(m)
                "Bots" -> BotsScreen(m, botArg)
                "Game" -> GameScreen(m)
                "Editor" -> EditorScreen(m)
                "Voice" -> VoiceScreen(m)
                "Agenda" -> AgendaScreen(m)
                "Vault" -> VaultScreen(m, activity)
                "Images" -> ImagesScreen(m)
                "Jobs" -> JobsScreen(m)
                "Model" -> ModelScreen(m)
                "Log" -> LogScreen(m)
                "Licences" -> LicencesScreen(m)
                else -> open("")
            }
        }
        return
    }
    HudPage(modifier) {
        HudHeader("config // system", "CONFIG", "${CONFIG_PAGES.size} modules")
        CONFIG_PAGES.forEachIndexed { i, (name, about) ->
            HudFrame(Modifier.fillMaxWidth(), onClick = {
                if (name == "Browser") ctx.startActivity(Intent(ctx, BrowserActivity::class.java)) else open(name)
            }, pad = 12.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("%02d".format(i + 1), style = Hud.mono.copy(color = Hud.Muted, fontSize = 13.sp), modifier = Modifier.width(34.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name.uppercase(), style = Hud.mono.copy(color = Hud.Fg, fontSize = 15.sp, letterSpacing = 1.4.sp))
                        Text(about, style = Hud.body.copy(color = Hud.Soft, fontSize = 13.sp))
                    }
                    Text("▸", style = Hud.mono.copy(color = Hud.RedText))
                }
            }
        }
    }
}

@Composable
fun LicencesScreen(modifier: Modifier) {
    val ctx = LocalContext.current
    val files = remember { ctx.assets.list("licenses")?.sorted() ?: emptyList() }
    HudPage(modifier) {
        HudHeader("config // licences", "LICENCES")
        HudFrame(Modifier.fillMaxWidth()) {
            Text(
                "Fonts: Doto, Space Grotesk and Share Tech Mono, all under the SIL Open Font License 1.1 (full text below).\n\n" +
                    "Offline model runner: llama.cpp, MIT License.\n\n" +
                    "Glyph lights: Nothing's Glyph Developer Kit (glyph-matrix-sdk), downloaded from Nothing's public GitHub at build time and used only to talk to the Glyph service on Nothing phones.\n\n" +
                    "Video editing: AndroidX Media3 (Transformer, Effect), Apache License 2.0.\n\n" +
                    "Offline speech: Vosk (vosk-android, Alpha Cephei), Apache License 2.0, using JNA (Java Native Access), Apache License 2.0 (dual-licensed with LGPL 2.1; used under Apache 2.0). " +
                    "Speech model vosk-model-small-en-in-0.4 (downloaded in CONFIG → Voice, not bundled), Apache License 2.0.",
                style = Hud.body.copy(color = Hud.Fg, fontSize = 14.sp),
            )
        }
        files.forEach { f ->
            val text = remember(f) { try { ctx.assets.open("licenses/$f").bufferedReader().readText() } catch (e: Exception) { "" } }
            HudFrame(Modifier.fillMaxWidth()) {
                HudLabel(f.removeSuffix(".txt"), color = Hud.RedText)
                Text(text, style = Hud.mono.copy(color = Hud.Soft, fontSize = 11.sp, lineHeight = 15.sp), modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}
