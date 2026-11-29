package com.loki.agent.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.loki.agent.agent.Agent
import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.LlmClient
import com.loki.agent.brain.LlmResult
import com.loki.agent.comms.Sms
import com.loki.agent.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(modifier: Modifier) {
    val ctx = LocalContext.current.applicationContext
    val s = remember { Agent.settings(ctx) }
    val scope = rememberCoroutineScope()

    var owner by remember { mutableStateOf(s.ownerNumber) }
    var name by remember { mutableStateOf(s.ownerName) }
    var briefOn by remember { mutableStateOf(s.briefEnabled) }
    var brief by remember { mutableStateOf(s.briefTime) }
    var lead by remember { mutableStateOf(s.leadMinutes.toString()) }
    var repeats by remember { mutableStateOf(s.repeats.toString()) }
    var gap by remember { mutableStateOf(s.gapMinutes.toString()) }
    var ring by remember { mutableStateOf(s.ringSeconds.toString()) }
    var callOn by remember { mutableStateOf(s.callOnAlert) }
    var fwd by remember { mutableStateOf(s.forwardOtherSms) }
    var fwdSensitive by remember { mutableStateOf(s.forwardSensitive) }
    var rejectOwner by remember { mutableStateOf(s.rejectOwnerCalls) }
    var rejectOthers by remember { mutableStateOf(s.rejectOtherCalls) }
    var smsCallers by remember { mutableStateOf(s.smsOtherCallers) }
    var brainSms by remember { mutableStateOf(s.brainForOwnerSms) }
    var macUrl by remember { mutableStateOf(s.macUrl) }
    var macModel by remember { mutableStateOf(s.macModel) }
    var groqKey by remember { mutableStateOf(s.groqKey) }
    var groqModel by remember { mutableStateOf(s.groqModel) }
    var nvKey by remember { mutableStateOf(s.nvidiaKey) }
    var nvModel by remember { mutableStateOf(s.nvidiaModel) }
    var bridgeUrl by remember { mutableStateOf(s.bridgeUrl) }
    var bridgeToken by remember { mutableStateOf(s.bridgeToken) }
    var bridgeJobs by remember { mutableStateOf(s.bridgeJobs) }
    var autoLock by remember { mutableStateOf(s.vaultAutoLockSeconds.toString()) }
    var testResult by remember { mutableStateOf("") }

    fun save() {
        if (Settings.parseTime(brief) == null) {
            Toast.makeText(ctx, "Brief time must look like 07:00", Toast.LENGTH_SHORT).show(); return
        }
        s.ownerNumber = owner; s.ownerName = name.ifBlank { "Mithilesh" }
        s.briefEnabled = briefOn; s.briefTime = brief
        s.leadMinutes = lead.toIntOrNull()?.coerceIn(0, 240) ?: 10
        s.repeats = repeats.toIntOrNull()?.coerceIn(0, 5) ?: 2
        s.gapMinutes = gap.toIntOrNull()?.coerceIn(1, 60) ?: 5
        s.ringSeconds = ring.toIntOrNull()?.coerceIn(10, 90) ?: 30
        s.callOnAlert = callOn; s.forwardOtherSms = fwd; s.forwardSensitive = fwdSensitive
        s.rejectOwnerCalls = rejectOwner; s.rejectOtherCalls = rejectOthers; s.smsOtherCallers = smsCallers
        s.brainForOwnerSms = brainSms
        s.macUrl = macUrl; s.macModel = macModel; s.groqKey = groqKey; s.groqModel = groqModel
        s.nvidiaKey = nvKey; s.nvidiaModel = nvModel
        s.bridgeUrl = bridgeUrl; s.bridgeToken = bridgeToken; s.bridgeJobs = bridgeJobs
        s.vaultAutoLockSeconds = autoLock.toIntOrNull()?.coerceIn(15, 3600) ?: 120
        Agent.log(ctx).add("settings", "Settings saved")
        scope.launch(Dispatchers.IO) { Agent.tick(ctx) }
        Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show()
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        Section("You")
        Field("Owner number (feature phone, with +91)", owner, KeyboardType.Phone) { owner = it }
        Field("Your name (used in the auto-reply)", name) { name = it }

        Section("Reminders")
        Toggle("Morning brief SMS", briefOn) { briefOn = it }
        Field("Brief time (HH:MM)", brief) { brief = it }
        Field("Alert this many minutes before calendar events", lead, KeyboardType.Number) { lead = it }
        Field("Repeat alerts (times, until you reply OK)", repeats, KeyboardType.Number) { repeats = it }
        Field("Minutes between repeats", gap, KeyboardType.Number) { gap = it }
        Toggle("Ring my phone with each alert", callOn) { callOn = it }
        Field("Ring for (seconds)", ring, KeyboardType.Number) { ring = it }

        Section("Calls and texts")
        Toggle("Forward other people's SMS to me", fwd) { fwd = it }
        Toggle("Also forward OTP / bank SMS (not advised)", fwdSensitive) { fwdSensitive = it }
        Toggle("Reject my own calls (I get the schedule by SMS)", rejectOwner) { rejectOwner = it }
        Toggle("Reject calls from other numbers", rejectOthers) { rejectOthers = it }
        Toggle("Text callers to send a message instead", smsCallers) { smsCallers = it }
        Toggle("Answer my non-command SMS with the model", brainSms) { brainSms = it }

        Section("Model (OpenAI style endpoints, tried in this order)")
        Field("Mac Ollama URL, e.g. http://100.x.y.z:11434/v1", macUrl, KeyboardType.Uri) { macUrl = it }
        Field("Mac model", macModel) { macModel = it }
        Field("Groq API key (optional)", groqKey, secret = true) { groqKey = it }
        Field("Groq model", groqModel) { groqModel = it }
        Field("NVIDIA API key (optional)", nvKey, secret = true) { nvKey = it }
        Field("NVIDIA model", nvModel) { nvModel = it }

        Section("Mac bridge (mac/loki_bridge.py)")
        Field("Mac bridge URL, e.g. http://100.x.y.z:8765", bridgeUrl, KeyboardType.Uri) { bridgeUrl = it }
        Field("Mac bridge token (from ~/loki/config.json)", bridgeToken, secret = true) { bridgeToken = it }
        Toggle("Run browser jobs from the Mac (pins)", bridgeJobs) { bridgeJobs = it }

        Section("Vault")
        Field("Auto-lock after (seconds)", autoLock, KeyboardType.Number) { autoLock = it }

        Button(onClick = { save() }, modifier = Modifier.fillMaxWidth()) { Text("Save") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                save()
                testResult = "Testing…"
                scope.launch {
                    val r = withContext(Dispatchers.IO) {
                        LlmClient.chat(s.endpoints(), listOf(ChatMsg("user", "Reply with just: Loki online")))
                    }
                    testResult = when (r) {
                        is LlmResult.Ok -> "${r.endpoint}: ${r.text}"
                        is LlmResult.Fail -> r.errors.joinToString("\n")
                    }
                }
            }) { Text("Test model") }
            OutlinedButton(onClick = {
                save()
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        Sms.send(ctx, s.ownerNumber, "Loki test SMS. Send HELP for commands.").also {
                            Agent.log(ctx).add("test", if (it) "Test SMS sent to owner" else "Test SMS failed")
                        }
                    }
                    testResult = if (ok) "Test SMS sent" else "Couldn't send. Check SMS permission and owner number."
                }
            }) { Text("Send test SMS") }
        }
        if (testResult.isNotEmpty()) Text(testResult, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun Field(
    label: String, value: String, type: KeyboardType = KeyboardType.Text, secret: Boolean = false, onChange: (String) -> Unit
) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else type),
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
    )
}

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, onChange)
    }
}
