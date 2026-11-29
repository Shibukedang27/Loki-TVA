package com.loki.agent.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.loki.agent.data.Settings
import com.loki.agent.ui.hud.Gap
import com.loki.agent.ui.hud.Hud
import com.loki.agent.ui.hud.HudBtn
import com.loki.agent.ui.hud.HudCells
import com.loki.agent.ui.hud.HudChip
import com.loki.agent.ui.hud.HudFrame
import com.loki.agent.ui.hud.HudHeader
import com.loki.agent.ui.hud.HudKind
import com.loki.agent.ui.hud.HudLabel
import com.loki.agent.ui.hud.HudLogLine
import com.loki.agent.ui.hud.HudPage
import com.loki.agent.ui.hud.HudToggleRow
import com.loki.agent.voice.HandsFreeAccess
import com.loki.agent.voice.Speech
import com.loki.agent.voice.SpeechModel
import com.loki.agent.voice.VoiceService
import kotlinx.coroutines.delay

/** CONFIG → Voice: speech model, mic, "Hey Loki" on/off, the hands-free helper, battery rules. */
@Composable
fun VoiceScreen(modifier: Modifier) {
    val ctx = LocalContext.current
    val s = remember { Settings(ctx) }
    var tick by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf(VoiceService.state) }
    var heard by remember { mutableStateOf(VoiceService.lastHeard) }
    var said by remember { mutableStateOf(VoiceService.lastSaid) }
    var dl by remember { mutableStateOf("") }
    var done by remember { mutableLongStateOf(0L) }
    var downloading by remember { mutableStateOf(false) }
    var stopDl by remember { mutableStateOf(false) }
    val model = remember { Speech.files(ctx) }
    LaunchedEffect(Unit) { while (true) { state = VoiceService.state; heard = VoiceService.lastHeard; said = VoiceService.lastSaid; delay(700); if (!downloading) tick++ } }
    val micOk = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val helper = HandsFreeAccess.instance != null

    HudPage(modifier) {
        androidx.compose.runtime.key(tick) {
            HudHeader("config // voice", "VOICE", if (VoiceService.running) "listening" else "off", rightRed = VoiceService.running)
            HudLogLine("Say \"Hey Loki\", wait for the beep, then talk. Wake word and speech recognition run offline on the phone; " +
                "only the command text goes to your chat model, same as typing it.")
            Gap()
            HudFrame(Modifier.fillMaxWidth(), red = VoiceService.running) {
                HudLabel("status")
                HudLogLine(state, color = Hud.White)
                if (heard.isNotBlank()) HudLogLine("heard: \"$heard\"")
                if (said.isNotBlank()) HudLogLine("said: \"${said.take(120)}\"")
            }
            Gap()
            HudLabel("1 · offline speech model")
            if (model.ready) HudLogLine("✓ ${SpeechModel.LABEL} (Apache 2.0) installed", color = Hud.Fg)
            else {
                HudLogLine("✕ not downloaded: ${SpeechModel.LABEL}, from alphacephei.com, checked by SHA-256", color = Hud.RedText)
                if (downloading) { HudCells(done / SpeechModel.SIZE.toFloat()); HudLogLine(dl) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudBtn(if (downloading) "downloading…" else "download", kind = HudKind.Red, enabled = !downloading) {
                        downloading = true; stopDl = false; dl = "starting…"
                        Thread {
                            val r = model.install({ d, t -> done = d; dl = "${d / 1_048_576} / ${(if (t > 0) t else SpeechModel.SIZE) / 1_048_576} MB" }, { stopDl })
                            dl = r?.let { "failed: $it (tap download to resume)" } ?: "installed"; downloading = false; tick++
                        }.start()
                    }
                    if (downloading) HudBtn("stop", kind = HudKind.Ghost) { stopDl = true }
                }
                if (!downloading && dl.isNotBlank()) HudLogLine(dl)
            }
            if (model.ready) HudBtn("remove model (frees ~57 MB)", kind = HudKind.Ghost) { VoiceService.stop(ctx); s.voiceOn = false; model.remove(); tick++ }
            Gap()
            HudLabel("2 · microphone")
            if (micOk) HudLogLine("✓ allowed", color = Hud.Fg) else HudBtn("allow microphone", kind = HudKind.White) { askMic.launch(Manifest.permission.RECORD_AUDIO) }
            Gap()
            HudLabel("3 · hands-free")
            HudToggleRow("\"Hey Loki\"", "Listens while the notification is showing. Tap Stop listening there to turn it off.", s.voiceOn) { on ->
                s.voiceOn = on
                if (on) VoiceService.start(ctx)?.let { p -> s.voiceOn = false; state = "can't start: $p" } else VoiceService.stop(ctx)
                tick++
            }
            HudToggleRow("spoken replies", "FRIDAY answers out loud (phone's text-to-speech, Indian or British English voice if installed).", s.voiceSpeak) { s.voiceSpeak = it; tick++ }
            Gap()
            HudLabel("4 · phone control")
            HudToggleRow("let Loki tap, scroll and type", "Off = talk only (questions, reminders, app searches through chat).", s.voiceControl) { s.voiceControl = it; tick++ }
            HudLogLine(if (helper) "✓ hands-free helper on" else "✕ hands-free helper off: Accessibility → Loki hands-free → on", color = if (helper) Hud.Fg else Hud.RedText)
            HudBtn("open accessibility settings", kind = HudKind.White) { ctx.startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            HudToggleRow("screenshot fallback", "When an app's screen can't be read (games, some custom views), a screenshot goes to the vision model set in CONFIG → Game. Off = node tree only.", s.voiceVision) { s.voiceVision = it; tick++ }
            Gap()
            HudLabel("5 · battery")
            HudToggleRow("only while charging", null, s.voiceOnlyCharging) { s.voiceOnlyCharging = it; tick++ }
            HudLabel("pause below")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (b in listOf(0, 15, 20, 30, 50)) HudChip(s.voiceMinBattery == b, { s.voiceMinBattery = b; tick++ }, { Text(if (b == 0) "never" else "$b%") })
            }
            HudLogLine("Also pauses while battery saver is on. The wake word uses a tiny grammar, but an always-on mic still costs a few % a day.", color = Hud.Muted)
            Gap()
            HudFrame(Modifier.fillMaxWidth(), red = true) {
                HudLabel("hard rules", color = Hud.RedText)
                for (l in listOf(
                    "Never taps pay, buy, place order, book, request ride, subscribe, add money, UPI, or anything with a price on it. No \"yes\" unlocks these.",
                    "Never types into password, OTP, PIN, CVV or card fields, or anything that looks like an OTP or card number.",
                    "Asks out loud first for send, post, share, delete, call, install, allow, log out, add to cart. Only a clear \"yes\" counts.",
                    "Say \"stop\" or \"cancel\" any time; it stops after the current step.",
                    "At most 12 steps per task, then it stops and says where it got to.",
                )) HudLogLine("• $l", color = Hud.Fg)
            }
            Gap()
            HudLabel("try saying")
            for (l in listOf("Hey Loki · open YouTube", "Hey Loki · scroll down / go back / go home", "Hey Loki · read the screen", "Hey Loki · tap subscribe",
                "Hey Loki · open YouTube and search lofi beats", "Hey Loki · remind me to call mom at 6", "Hey Loki · find milk on Blinkit and Zepto"))
                HudLogLine(l)
        }
    }
}
