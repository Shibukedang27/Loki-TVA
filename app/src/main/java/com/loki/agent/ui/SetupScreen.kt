package com.loki.agent.ui

import com.loki.agent.ui.hud.*
import androidx.compose.foundation.layout.Box
import android.Manifest
import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.loki.agent.agent.Agent
import com.loki.agent.agent.AgentService
import com.loki.agent.agent.AlarmScheduler
import com.loki.agent.brain.local.LocalLlm
import com.loki.agent.jobs.NotifWatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun granted(ctx: Context, vararg perms: String) =
    perms.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

private val SMS_PERMS = arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
private val PHONE_PERMS = arrayOf(
    Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE,
    Manifest.permission.READ_CALL_LOG, Manifest.permission.ANSWER_PHONE_CALLS,
)

@SuppressLint("BatteryLife")
@Composable
fun SetupScreen(modifier: Modifier, openSettings: () -> Unit, openPage: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var bridgeMsg by remember { mutableStateOf("") }
    LifecycleResumeEffect(Unit) { refresh++; onPauseOrDispose { } }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refresh++
        if (it.values.any { ok -> !ok }) Toast.makeText(
            ctx, "Some permissions were denied. If it says 'Restricted setting', use App info below.", Toast.LENGTH_LONG
        ).show()
    }
    val activityLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }

    // read status every time refresh changes
    if (refresh < 0) return
    val settings = Agent.settings(ctx)
    val pm = ctx.getSystemService(PowerManager::class.java)
    val roleManager = ctx.getSystemService(RoleManager::class.java)
    val notifOk = Build.VERSION.SDK_INT < 33 || granted(ctx, Manifest.permission.POST_NOTIFICATIONS)
    val ownerOk = settings.ownerNumber.isNotBlank()

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HudHeader("loki // loki setup", "Loki setup")
        Text("Do these once, top to bottom. Green ticks mean done. Everything runs on this phone, no computer needed.", style = MaterialTheme.typography.bodyMedium)

        StepRow("1. Owner number (your feature phone)", ownerOk, if (ownerOk) "Change" else "Set") { openSettings() }
        StepRow("2. Notifications", notifOk, "Allow") {
            if (Build.VERSION.SDK_INT >= 33) permLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
        StepRow("3. SMS (read commands, send replies)", granted(ctx, *SMS_PERMS), "Allow") { permLauncher.launch(SMS_PERMS) }
        StepRow("4. Phone (ring you, see who calls)", granted(ctx, *PHONE_PERMS), "Allow") { permLauncher.launch(PHONE_PERMS) }
        StepRow("5. Calendar", granted(ctx, Manifest.permission.READ_CALENDAR), "Allow") {
            permLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR))
        }
        StepRow("6. Call screening role", roleManager.isRoleHeld(RoleManager.ROLE_CALL_SCREENING), "Request") {
            activityLauncher.launch(roleManager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING))
        }
        StepRow("7. Exact alarms", AlarmScheduler.canExact(ctx), "Open") {
            if (Build.VERSION.SDK_INT >= 31) activityLauncher.launch(
                Intent(AndroidSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}"))
            )
        }
        StepRow("8. Battery optimisation off", pm.isIgnoringBatteryOptimizations(ctx.packageName), "Open") {
            activityLauncher.launch(
                Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
            )
        }
        StepRow(if (Build.MANUFACTURER.equals("Nothing", true)) "8b. Run in background (Nothing OS: Battery → Unrestricted)" else "8b. Run in background (Battery → Unrestricted, Autostart on)",
            !com.loki.agent.agent.Background.backgroundRestricted(ctx) && com.loki.agent.agent.Background.batteryUnrestricted(ctx), "Open") {
            activityLauncher.launch(com.loki.agent.agent.Background.batteryPage(ctx))
        }
        StepRow("9. Display over other apps (lets approved pins post by themselves)", AndroidSettings.canDrawOverlays(ctx), "Open") {
            activityLauncher.launch(
                Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
            )
        }
        StepRow("10. Notification access (job alerts from Gmail, LinkedIn, Naukri...)", NotifWatcher.enabled(ctx), "Open") {
            activityLauncher.launch(Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        val modelOk = LocalLlm.problem(settings.localModelPath) == null
        StepRow("11. Offline model (about 2 GB, on Wi-Fi)", modelOk, if (modelOk) "Change" else "Download") { openPage("Model") }
        val keysOk = listOf(settings.groqKey, settings.geminiKey, settings.nvidiaKey).any { it.isNotBlank() }
        StepRow("12. Cloud keys: Groq / Gemini / NVIDIA (optional, faster)", keysOk, if (keysOk) "Change" else "Add") { openSettings() }
        StepRow("13. App helper (accessibility: prices, ADD to cart, ride fares; never Pay or Book)",
            com.loki.agent.apps.AndroidAppEnv.helperOn(), "Open") {
            activityLauncher.launch(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        StepRow("14. Pick which apps Loki may use (all off by default)",
            com.loki.agent.apps.AppId.entries.any { settings.appOn(it) }, "Apps") { openPage("Apps") }
        StepRow("15. Voice: speech model (38 MB, offline), microphone, \"Hey Loki\"",
            com.loki.agent.voice.Speech.files(ctx).ready && settings.voiceOn, "Voice") { openPage("Voice") }
        StepRow("16. Hands-free helper (accessibility: open apps, tap, scroll, type by voice; never Pay or Book)",
            com.loki.agent.voice.HandsFreeAccess.instance != null, "Open") {
            activityLauncher.launch(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        HudCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("17. Loki Browser", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Log in to Pinterest once here with email and password (not 'Continue with Google'). " +
                        "Pins are posted from this login. No computer needed.",
                    style = MaterialTheme.typography.bodySmall
                )
                HudOutlineButton(onClick = {
                    ctx.startActivity(Intent(ctx, com.loki.agent.web.BrowserActivity::class.java))
                }) { Text("Open Loki Browser") }
            }
        }
        if (settings.bridgeEnabled) HudCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Advanced: Mac bridge (optional)", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudOutlineButton(onClick = {
                        bridgeMsg = "Asking the Mac…"
                        scope.launch {
                            bridgeMsg = withContext(Dispatchers.IO) {
                                val b = Agent.bridge(ctx.applicationContext)
                                if (b == null) "Set the Mac URL and token in Settings first."
                                else try { "Mac says: " + b.ping() } catch (e: Exception) { "No answer: ${e.message}" }
                            }
                        }
                    }) { Text("Test: Mac bridge") }
                    HudOutlineButton(onClick = {
                        bridgeMsg = "Checking…"
                        scope.launch {
                            bridgeMsg = withContext(Dispatchers.IO) { Agent.pollMac(ctx.applicationContext, force = true) }
                        }
                    }) { Text("Check Mac now") }
                }
                if (bridgeMsg.isNotEmpty()) Text(bridgeMsg, style = MaterialTheme.typography.bodySmall)
            }
        }
        HudCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("16. App info", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Set Battery to 'Unrestricted'. If SMS, phone or notification access says 'Restricted setting', " +
                        "tap the 3 dots here and choose 'Allow restricted settings', then come back.",
                    style = MaterialTheme.typography.bodySmall
                )
                HudOutlineButton(onClick = {
                    activityLauncher.launch(
                        Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                    )
                }) { Text("Open app info") }
            }
        }

        Text(
            if (AgentService.running) "Agent service: running" else "Agent service: not running",
            style = MaterialTheme.typography.titleSmall
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HudButton(onClick = { AgentService.start(ctx.applicationContext); refresh++ }) { Text("START AGENT") }
            HudButton(onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) { Agent.addTestReminder(ctx.applicationContext) }
                    Toast.makeText(ctx, "Test reminder in 1 minute. Your other phone should get a text and a ring.", Toast.LENGTH_LONG).show()
                }
            }) { Text("Test: reminder in 1 min") }
        }
        Text(
            "Note: Loki can ring your phone but can't talk on SIM calls without root. Details come by SMS.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun StepRow(label: String, done: Boolean, button: String, onClick: () -> Unit) {
    HudCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                (if (done) "✓ " else "○ ") + label,
                Modifier.weight(1f),
                color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )
            if (done) HudOutlineButton(onClick = onClick) { Text(button) } else HudButton(onClick = onClick) { Text(button) }
        }
    }
}
