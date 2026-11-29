package com.loki.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import com.loki.agent.apps.AndroidAppEnv
import com.loki.agent.data.Settings
import com.loki.agent.game.Game
import com.loki.agent.game.GameSessionService
import com.loki.agent.game.GameSessions
import com.loki.agent.ui.hud.Gap
import com.loki.agent.ui.hud.Hud
import com.loki.agent.ui.hud.HudBtn
import com.loki.agent.ui.hud.HudChip
import com.loki.agent.ui.hud.HudField
import com.loki.agent.ui.hud.HudFrame
import com.loki.agent.ui.hud.HudHeader
import com.loki.agent.ui.hud.HudKind
import com.loki.agent.ui.hud.HudLabel
import com.loki.agent.ui.hud.HudLogLine
import com.loki.agent.ui.hud.HudPage
import com.loki.agent.ui.hud.HudToggleRow
import kotlinx.coroutines.delay

/** CONFIG → Game: opt-in, the Clash of Clans warning, session length, vision model, start / stop. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun GameScreen(modifier: Modifier) {
    val ctx = LocalContext.current
    val s = remember { Settings(ctx) }
    var tick by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(GameSessionService.running) }
    var status by remember { mutableStateOf(GameSessionService.status) }
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { while (true) { running = GameSessionService.running; status = GameSessionService.status; delay(1000) } }
    HudPage(modifier) {
        HudHeader("config // game", "GAME", if (running) "recording" else "idle", rightRed = running)
        androidx.compose.runtime.key(tick) {
            HudToggleRow("game sessions", "Loki plays, records the screen and cuts a 30-60s vertical short into Movies/Loki. Never posts anything.", s.gameEnabled) { s.gameEnabled = it; tick++ }
            Gap()
            HudFrame(Modifier.fillMaxWidth(), red = true) {
                HudLabel("clash of clans · ban risk", color = Hud.RedText)
                HudLogLine("Supercell's Terms of Service ban bots and automation. Accounts caught using them can be suspended or banned for good. " +
                    "Use it on an account you can afford to lose. Minecraft has no such rule for single-player.", color = Hud.Fg)
                HudToggleRow("I understand, allow CoC", null, s.gameCocRiskOk) { s.gameCocRiskOk = it; tick++ }
            }
            Gap()
            var mins by remember { mutableStateOf(s.gameMinutes.toString()) }
            HudField("session length (minutes)", mins, { v -> mins = v.filter { it.isDigit() }.take(2); mins.toIntOrNull()?.let { s.gameMinutes = it.coerceIn(1, 60) } },
                note = "1-60. The stop button is in the notification.")
            HudToggleRow("vision model", "Sends a screenshot every few seconds to the model below to pick taps. Off = simple built-in routines.", s.gameVision) { s.gameVision = it; tick++ }
            if (s.gameVision) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (p in listOf("GEMINI", "NVIDIA")) HudChip(s.gameVisionProvider == p, { s.gameVisionProvider = p; tick++ }, { Text(p) })
                }
                val key = if (s.gameVisionProvider == "NVIDIA") s.nvidiaKey else s.geminiKey
                HudLogLine(if (key.isBlank()) "✕ no ${s.gameVisionProvider.lowercase()} key in Settings → falls back to the routines" else "✓ key set", color = if (key.isBlank()) Hud.RedText else Hud.Fg)
                var model by remember { mutableStateOf(s.gameVisionModel) }
                HudField("vision model id (optional)", model, { model = it; s.gameVisionModel = it },
                    hint = if (s.gameVisionProvider == "NVIDIA") "meta/llama-3.2-11b-vision-instruct" else "gemini-2.5-flash")
            }
            HudLogLine(if (AndroidAppEnv.helperOn()) "✓ app helper on (needed for taps and screenshots)" else "✕ app helper off: turn it on in CONFIG → Apps",
                color = if (AndroidAppEnv.helperOn()) Hud.Fg else Hud.RedText)
        }
        Gap()
        HudLabel("start now")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (g in Game.entries) HudBtn(g.label, kind = HudKind.White, enabled = !running) {
                msg = GameSessions.start(ctx, g) ?: "Waiting for Android's screen-record prompt…"
            }
        }
        if (running) HudBtn("stop session", Modifier.fillMaxWidth()) { GameSessionService.requestStop() }
        if (msg.isNotBlank()) HudLogLine(msg, color = Hud.Muted)
        if (status.isNotBlank()) HudLogLine("> $status", color = Hud.Fg)
        Gap()
        HudLogLine("Daily runs: make a bot from the Game Session template in CONFIG → Bots and give it a schedule. " +
            "Android asks for screen-record permission each session, so a daily run waits for your tap on the prompt.", color = Hud.Muted)
    }
}
