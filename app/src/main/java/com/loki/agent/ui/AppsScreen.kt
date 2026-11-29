package com.loki.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.loki.agent.apps.AndroidAppEnv
import com.loki.agent.apps.AppId
import com.loki.agent.apps.AppKind
import com.loki.agent.apps.method
import com.loki.agent.data.Settings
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

/** CONFIG → Apps: which apps Loki may use, the accessibility helper, and the never-pay rule. */
@Composable
fun AppsScreen(modifier: Modifier) {
    val ctx = LocalContext.current
    val s = remember { Settings(ctx) }
    var tick by remember { mutableIntStateOf(0) }
    var helper by remember { mutableStateOf(AndroidAppEnv.helperOn()) }
    LaunchedEffect(Unit) { while (true) { helper = AndroidAppEnv.helperOn(); delay(1500) } }
    HudPage(modifier) {
        val on = remember(tick) { AppId.entries.count { s.appOn(it) } }
        HudHeader("config // apps", "APPS", "$on on", rightRed = on == 0)
        HudFrame(Modifier.fillMaxWidth(), red = true) {
            HudLabel("hard rule", color = Hud.RedText)
            HudLogLine("Loki searches, compares, fills the cart or picks the ride. It never taps Pay, Place order, Book or Confirm, " +
                "never enters OTPs or card details, and stores no payment data. The last tap is always yours, in the app. There is no setting to change this.", color = Hud.Fg)
        }
        Gap()
        HudFrame(Modifier.fillMaxWidth()) {
            HudLabel("accessibility helper")
            HudLogLine(if (helper) "✓ ON · Loki can read prices and tap ADD / pick a ride" else "✕ OFF · only links work (open search, cart, Maps, Uber drop)",
                color = if (helper) Hud.Fg else Hud.RedText)
            HudLogLine("Settings → Accessibility → Installed apps → Loki app helper → On. It only works inside the apps below.", color = Hud.Muted)
            Gap(6.dp)
            HudBtn(if (helper) "open accessibility settings" else "turn on helper", kind = if (helper) HudKind.Outline else HudKind.White) {
                AndroidAppEnv.openAccessibilitySettings(ctx)
            }
        }
        Gap()
        for (kind in AppKind.entries) {
            HudLabel(when (kind) {
                AppKind.SHOP -> "shopping"; AppKind.FOOD -> "food"; AppKind.QUICK -> "quick commerce"
                AppKind.MAPS -> "maps"; AppKind.RIDE -> "rides"
            })
            for (app in AppId.entries.filter { it.kind == kind }) {
                val installed = remember(tick) { AndroidAppEnv.isInstalled(ctx, app) }
                key(tick) {
                    HudToggleRow(app.label, (if (installed) "installed · " else "not installed · ") + app.method(), s.appOn(app)) {
                        s.setAppOn(app, it); tick++
                    }
                }
            }
            Gap(6.dp)
        }
        HudLabel("food default")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (a in AppId.entries.filter { it.kind == AppKind.FOOD }) key(tick) {
                HudChip(s.foodDefault == a.name, { s.foodDefault = a.name; tick++ }, { androidx.compose.material3.Text(a.label.uppercase()) })
            }
        }
        Gap()
        var tag by remember { mutableStateOf(s.amazonTag) }
        HudField("amazon associate tag (optional)", tag, { tag = it; s.amazonTag = it }, hint = "yourtag-21",
            note = "Added to Amazon search links only. Leave empty if you don't have one.")
    }
}

@Composable
private fun key(k: Any, content: @Composable () -> Unit) = androidx.compose.runtime.key(k) { content() }
