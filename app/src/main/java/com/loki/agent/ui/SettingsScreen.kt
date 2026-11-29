package com.loki.agent.ui

import com.loki.agent.ui.hud.*
import androidx.compose.ui.unit.sp
import com.loki.agent.glyph.Glyph
import androidx.compose.foundation.layout.Box
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import com.loki.agent.brain.Brain
import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.LlmResult
import com.loki.agent.brain.ProviderChain
import com.loki.agent.brain.ProviderId
import com.loki.agent.images.ImageGen
import com.loki.agent.images.ImageProviderId
import com.loki.agent.pins.PinText
import com.loki.agent.comms.Sms
import com.loki.agent.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(modifier: Modifier, openPage: (String) -> Unit = {}) {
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

    var order by remember { mutableStateOf(s.providerOrder) }
    val keys = remember { mutableStateMapOf<ProviderId, String>().apply { ProviderId.entries.forEach { put(it, s.key(it)) } } }
    val models = remember { mutableStateMapOf<ProviderId, String>().apply { ProviderId.entries.forEach { put(it, s.model(it)) } } }
    var customUrl by remember { mutableStateOf(s.customUrl) }
    var ctxSize by remember { mutableStateOf(s.localContext.toString()) }
    var threads by remember { mutableStateOf(s.localThreads.toString()) }
    var idle by remember { mutableStateOf(s.localIdleMinutes.toString()) }
    var wifiOnly by remember { mutableStateOf(s.downloadWifiOnly) }

    var imgOrder by remember { mutableStateOf(s.imageOrder) }
    var gemImg by remember { mutableStateOf(s.geminiImageModel) }
    var nvImg by remember { mutableStateOf(s.nvidiaImageModel) }
    var cImgUrl by remember { mutableStateOf(s.customImageUrl) }
    var cImgKey by remember { mutableStateOf(s.customImageKey) }
    var cImgModel by remember { mutableStateOf(s.customImageModel) }

    var tag by remember { mutableStateOf(s.amazonTag) }
    var disclosure by remember { mutableStateOf(s.disclosure) }
    var board by remember { mutableStateOf(s.pinBoard) }
    var brand by remember { mutableStateOf(s.pinBrand) }
    var perDay by remember { mutableStateOf(s.pinsPerDay.toString()) }
    var mode by remember { mutableStateOf(s.pinImageMode) }
    var style by remember { mutableStateOf(s.pinStyle) }
    var writeModel by remember { mutableStateOf(s.pinWriteWithModel) }

    var watch by remember { mutableStateOf(s.watchNotifications) }
    var smsEvery by remember { mutableStateOf(s.smsEveryJobNotif) }
    var extra by remember { mutableStateOf(s.extraKeywords) }
    var summaryOn by remember { mutableStateOf(s.eveningSummary) }
    var summaryAt by remember { mutableStateOf(s.summaryTime) }

    var autoLock by remember { mutableStateOf(s.vaultAutoLockSeconds.toString()) }
    var bridgeOn by remember { mutableStateOf(s.bridgeEnabled) }
    var bridgeUrl by remember { mutableStateOf(s.bridgeUrl) }
    var bridgeToken by remember { mutableStateOf(s.bridgeToken) }
    var bridgeJobs by remember { mutableStateOf(s.bridgeJobs) }
    var testResult by remember { mutableStateOf("") }
    val provTest = remember { mutableStateMapOf<ProviderId, String>() }
    var smsSarcastic by remember { mutableStateOf(s.smsSarcastic) }
    var chatTools by remember { mutableStateOf(s.chatTools) }
    var chatHaptics by remember { mutableStateOf(s.chatHaptics) }
    var glyphOn by remember { mutableStateOf(s.glyphEnabled) }
    var glyphProgress by remember { mutableStateOf(s.glyphProgress) }
    var glyphJob by remember { mutableStateOf(s.glyphJobFlash) }
    var glyphCount by remember { mutableStateOf(s.glyphCountdown) }
    var glyphPulse by remember { mutableStateOf(s.glyphPulse) }
    var glyphMins by remember { mutableStateOf(s.glyphCountdownMinutes.toString()) }

    fun save(quiet: Boolean = false): Boolean {
        if (Settings.parseTime(brief) == null || Settings.parseTime(summaryAt) == null) {
            Toast.makeText(ctx, "Times must look like 07:00", Toast.LENGTH_SHORT).show(); return false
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
        s.providerOrder = order
        ProviderId.entries.forEach { id -> s.setKey(id, keys[id] ?: ""); s.setModel(id, models[id] ?: "") }
        s.customUrl = customUrl
        s.localContext = if ((ctxSize.toIntOrNull() ?: 2048) >= 4096) 4096 else 2048
        s.localThreads = threads.toIntOrNull()?.coerceIn(4, 6) ?: 4
        s.localIdleMinutes = idle.toIntOrNull()?.coerceIn(1, 60) ?: 5
        s.downloadWifiOnly = wifiOnly
        s.imageOrder = imgOrder; s.geminiImageModel = gemImg; s.nvidiaImageModel = nvImg
        s.customImageUrl = cImgUrl; s.customImageKey = cImgKey; s.customImageModel = cImgModel
        s.amazonTag = tag; s.disclosure = disclosure; s.pinBoard = board; s.pinBrand = brand
        s.pinsPerDay = perDay.toIntOrNull()?.coerceIn(0, 10) ?: 2
        s.pinImageMode = mode; s.pinStyle = style; s.pinWriteWithModel = writeModel
        s.watchNotifications = watch; s.smsEveryJobNotif = smsEvery; s.extraKeywords = extra
        s.eveningSummary = summaryOn; s.summaryTime = summaryAt
        s.vaultAutoLockSeconds = autoLock.toIntOrNull()?.coerceIn(15, 3600) ?: 120
        s.smsSarcastic = smsSarcastic; s.chatTools = chatTools; s.chatHaptics = chatHaptics
        s.glyphEnabled = glyphOn; s.glyphProgress = glyphProgress; s.glyphJobFlash = glyphJob
        s.glyphCountdown = glyphCount; s.glyphPulse = glyphPulse
        s.glyphCountdownMinutes = glyphMins.toIntOrNull()?.coerceIn(1, 30) ?: 5
        if (!glyphOn) { Glyph.off(); Glyph.reset() }
        s.bridgeEnabled = bridgeOn; s.bridgeUrl = bridgeUrl; s.bridgeToken = bridgeToken; s.bridgeJobs = bridgeJobs
        Agent.log(ctx).add("settings", "Settings saved")
        scope.launch(Dispatchers.IO) { Agent.tick(ctx) }
        if (!quiet) Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show()
        return true
    }

    fun runTest(label: String, block: () -> String) {
        if (!save(quiet = true)) return
        testResult = "$label: testing…"
        scope.launch { testResult = withContext(Dispatchers.IO) { try { block() } catch (e: Exception) { "$label: ${e.message}" } } }
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HudHeader("config // provider chain", "Config", "top = first")
        Text("Ring shows response speed. Keys stay encrypted on this phone, boss.", style = Hud.body.copy(color = Hud.Soft, fontSize = 14.sp))
        HudButton(onClick = { save() }, modifier = Modifier.fillMaxWidth()) { Text("SAVE") }
        if (testResult.isNotEmpty()) HudLogLine("> $testResult")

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

        Section("Chat models (tried top to bottom)")
        Text("Keys are stored encrypted on this phone and never logged.", style = MaterialTheme.typography.bodySmall)
        order.forEachIndexed { i, id ->
            HudCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val res = provTest[id]
                        val ms = res?.let { Regex("(\\d+)\\s*ms").find(it)?.groupValues?.get(1)?.toFloatOrNull() }
                        HudGauge("${i + 1}", ms?.let { (1f - it / 3000f).coerceIn(0.08f, 1f) } ?: 0f, "", size = 44.dp, red = res != null && ms == null)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(id.label.uppercase(), style = Hud.mono.copy(color = Hud.Fg, fontSize = 15.sp, letterSpacing = 1.4.sp))
                            val model = (models[id] ?: "").ifBlank { if (id == ProviderId.LOCAL) java.io.File(s.localModelPath).name.ifBlank { "no model" } else id.defaultModel }
                            val keyText = if (id == ProviderId.LOCAL) "no key" else if ((keys[id] ?: "").isBlank()) "no key" else "key ····"
                            HudLabel("${model.take(24)} · $keyText", size = 10.sp)
                            HudLabel(res?.take(40) ?: if (id != ProviderId.LOCAL && (keys[id] ?: "").isBlank() && id != ProviderId.CUSTOM) "no key · tap to add" else "not tested",
                                size = 10.sp, color = if (res != null && ms != null) Hud.Fg else Hud.RedText)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            HudBtn("test") {
                                provTest[id] = "testing…"
                                runTest(id.label) { Brain.test(ctx, id).also { r -> provTest[id] = r.replace('\n', ' ') } }
                            }
                            Row {
                                HudTextButton(enabled = i > 0, onClick = { order = ProviderChain.moveUp(order, id) }) { Text("▲") }
                                HudTextButton(enabled = i < order.size - 1, onClick = { order = ProviderChain.moveDown(order, id) }) { Text("▼") }
                            }
                        }
                    }
                    when (id) {
                        ProviderId.LOCAL -> HudTextButton(onClick = { openPage("Model") }) {
                            Text(if (s.localModelPath.isBlank()) "No model yet: download one" else "Model: ${java.io.File(s.localModelPath).name}")
                        }
                        ProviderId.CUSTOM -> {
                            Field("URL, e.g. http://192.168.1.5:11434/v1", customUrl, KeyboardType.Uri) { customUrl = it }
                            Field("Key (if it needs one)", keys[id] ?: "", secret = true) { keys[id] = it }
                            Field("Model", models[id] ?: "") { models[id] = it }
                        }
                        else -> {
                            Field("${id.label} API key", keys[id] ?: "", secret = true) { keys[id] = it }
                            Field("Model (default ${id.defaultModel})", models[id] ?: "") { models[id] = it }
                        }
                    }
                }
            }
        }

        Section("Offline model")
        Field("Context size (2048 or 4096)", ctxSize, KeyboardType.Number) { ctxSize = it }
        Field("CPU threads (4 to 6)", threads, KeyboardType.Number) { threads = it }
        Field("Free memory after idle minutes", idle, KeyboardType.Number) { idle = it }
        Toggle("Download models on Wi-Fi only", wifiOnly) { wifiOnly = it }

        Section("Image chain (tried top to bottom)")
        HudLogLine(imgOrder.joinToString(" ▸ ") { it.label.uppercase() }, color = Hud.Fg)
        Text("Gemini and NVIDIA use the same keys as above.", style = MaterialTheme.typography.bodySmall)
        imgOrder.forEachIndexed { i, id ->
            HudCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}. ${id.label}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        HudTextButton(enabled = i > 0, onClick = { imgOrder = imgOrder.toMutableList().also { l -> l[i] = l[i - 1]; l[i - 1] = id } }) { Text("Up") }
                        HudTextButton(onClick = {
                            runTest(id.label) {
                                val r = ImageGen.generate(ctx, "a small potted plant on a wooden desk, soft light", 1024, 1024, toPictures = false, only = id)
                                if (r.file != null) "${r.provider}: image OK (${r.file.length() / 1000} KB), it's in CONFIG > Images" else r.errors.joinToString("; ")
                            }
                        }) { Text("Test") }
                    }
                    when (id) {
                        ImageProviderId.GEMINI -> Field("Model (gemini-2.5-flash-image or imagen-4.0-generate-001)", gemImg) { gemImg = it }
                        ImageProviderId.NVIDIA -> Field("Model (black-forest-labs/flux.1-schnell or stabilityai/stable-diffusion-xl)", nvImg) { nvImg = it }
                        ImageProviderId.CUSTOM -> {
                            Field("URL ending in /v1 (we add /images/generations)", cImgUrl, KeyboardType.Uri) { cImgUrl = it }
                            Field("Key", cImgKey, secret = true) { cImgKey = it }
                            Field("Model", cImgModel) { cImgModel = it }
                        }
                    }
                }
            }
        }

        Section("Pins")
        Field("Amazon Associates tag (like yourtag-21)", tag) { tag = it }
        Field("Disclosure (added to affiliate pins)", disclosure) { disclosure = it }
        Field("Default board", board) { board = it }
        Field("Brand line on the image (optional)", brand) { brand = it }
        Field("Pins per day (cap)", perDay, KeyboardType.Number) { perDay = it }
        Text("Pin picture", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("PHOTO" to "Product photo", "GENERATED" to "Generated", "GENERATED_BG_PHOTO" to "Generated bg + photo").forEach { (k, l) ->
                HudChip(mode == k, { mode = k }, label = { Text(l) })
            }
        }
        Text("Style for generated pictures", style = MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PinText.STYLES.keys.forEach { k -> HudChip(style == k, { style = k }, label = { Text(k) }) }
        }
        Toggle("Write pin title, description and hashtags with the model", writeModel) { writeModel = it }

        Section("Job alerts (from notifications)")
        Toggle("Watch Gmail and job app notifications", watch) { watch = it }
        Toggle("Text me every job app notification (not just interview/offer/test/shortlist)", smsEvery) { smsEvery = it }
        Field("Extra keywords, comma separated", extra) { extra = it }
        Toggle("Evening summary SMS", summaryOn) { summaryOn = it }
        Field("Summary time (HH:MM)", summaryAt) { summaryAt = it }

        Section("Persona and tools")
        HudToggleRow("SMS sarcasm", "Short SMS replies get a dry edge. Off = plain and polite.", smsSarcastic) { smsSarcastic = it }
        HudToggleRow("Chat tools · confirm after run", "Chat can set reminders, read the agenda, plan pins, make images, open sites. It only says done after the tool worked.", chatTools) { chatTools = it }
        HudToggleRow("Haptics in chat", "Small buzz when a tool works or fails.", chatHaptics) { chatHaptics = it }

        Section("Glyph lights (Nothing phones)")
        val glyphHere = remember { Glyph.available() }
        Text(
            if (glyphHere) "Nothing phone found. Lights only work while Loki is open on screen (Nothing's rule for apps)."
            else "No Glyph lights on this phone, so these switches do nothing here.",
            style = Hud.body.copy(color = if (glyphHere) Hud.Soft else Hud.Muted, fontSize = 13.sp),
        )
        HudToggleRow("Use the Glyph lights", null, glyphOn) { glyphOn = it }
        if (glyphOn) {
            HudToggleRow("Progress bar", "Model download and image making on the camera ring.", glyphProgress) { glyphProgress = it }
            HudToggleRow("Job alert flash", "Interview, offer, test or shortlist updates.", glyphJob) { glyphJob = it }
            HudToggleRow("Reminder countdown", "Ring empties in the last minutes before an alert.", glyphCount) { glyphCount = it }
            Field("Countdown minutes (1 to 30)", glyphMins, KeyboardType.Number) { glyphMins = it }
            HudToggleRow("Pulse while busy", "Slow light while a pin posts or the model thinks.", glyphPulse) { glyphPulse = it }
            HudBtn("test lights", enabled = glyphHere) {
                if (save(quiet = true)) {
                    testResult = "Glyph: progress, then a flash"
                    scope.launch {
                        for (p in 0..100 step 10) { Glyph.progress(ctx, p); kotlinx.coroutines.delay(150) }
                        Glyph.progressDone(ctx); kotlinx.coroutines.delay(1800); Glyph.jobFlash(ctx)
                    }
                }
            }
        }

        Section("Vault")
        Field("Auto-lock after (seconds)", autoLock, KeyboardType.Number) { autoLock = it }

        Section("Advanced: Mac bridge")
        Toggle("Use a Mac bridge (not needed, everything runs on the phone)", bridgeOn) { bridgeOn = it }
        if (bridgeOn) {
            Field("Mac bridge URL, e.g. http://100.x.y.z:8765", bridgeUrl, KeyboardType.Uri) { bridgeUrl = it }
            Field("Mac bridge token", bridgeToken, secret = true) { bridgeToken = it }
            Toggle("Run browser jobs from the Mac", bridgeJobs) { bridgeJobs = it }
        }

        HudButton(onClick = { save() }, modifier = Modifier.fillMaxWidth()) { Text("SAVE") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HudOutlineButton(onClick = {
                runTest("Model chain") {
                    when (val r = Brain.chat(ctx, listOf(ChatMsg("user", "Reply with just: Loki online")), 20)) {
                        is LlmResult.Ok -> "${r.endpoint}: ${r.text}"
                        is LlmResult.Fail -> r.errors.joinToString("\n")
                    }
                }
            }) { Text("Test model chain") }
            HudOutlineButton(onClick = {
                runTest("SMS") {
                    val ok = Sms.send(ctx, s.ownerNumber, "Loki test SMS. Send HELP for commands.")
                    Agent.log(ctx).add("test", if (ok) "Test SMS sent to owner" else "Test SMS failed")
                    if (ok) "Test SMS sent" else "Couldn't send. Check SMS permission and owner number."
                }
            }) { Text("Send test SMS") }
        }
        if (testResult.isNotEmpty()) Text(testResult, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Section(title: String) {
    Column(Modifier.padding(top = 14.dp)) {
        HudLabel("// " + title, color = Hud.RedText, size = 12.sp)
        HudDivider()
    }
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
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) = HudToggleRow(label, null, value, onChange)
