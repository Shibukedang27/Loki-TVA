package com.loki.agent.ui

import android.net.Uri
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.loki.agent.agent.Agent
import com.loki.agent.brain.Brain
import com.loki.agent.brain.ProviderId
import com.loki.agent.brain.local.LlamaNative
import com.loki.agent.brain.local.LocalLlm
import com.loki.agent.brain.local.ModelDownloadService
import com.loki.agent.brain.local.ModelDownloader
import com.loki.agent.brain.local.ModelPresets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun ModelScreen(modifier: Modifier) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext
    val s = remember { Agent.settings(app) }
    val scope = rememberCoroutineScope()
    val dl by ModelDownloadService.state.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    var msg by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    val current = remember(refresh, dl.running) { s.localModelPath }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true; msg = "Copying the model file… this takes a minute for 2 GB"
        scope.launch {
            msg = withContext(Dispatchers.IO) {
                try {
                    val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')?.takeIf { it.endsWith(".gguf", true) } ?: "imported.gguf"
                    val out = File(ModelDownloadService.modelDir(app), name)
                    app.contentResolver.openInputStream(uri)?.use { inp -> out.outputStream().use { inp.copyTo(it, 1 shl 20) } }
                    if (!ModelDownloader.looksLikeGguf(out)) { out.delete(); "That isn't a GGUF model file" }
                    else { s.localModelPath = out.path; LocalLlm.unload(); "Imported ${out.name} (${out.length() / 1_000_000} MB) and selected it" }
                } catch (e: Exception) { "Import failed: ${e.message}" }
            }
            importing = false; refresh++
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Offline model", style = MaterialTheme.typography.headlineSmall)
        Text("Runs fully on the phone with llama.cpp, no internet needed once downloaded. " +
            "Downloads use Wi-Fi only unless you change it in Settings. A stopped download resumes where it left off.",
            style = MaterialTheme.typography.bodySmall)
        if (!LlamaNative.available) Text("On-device runtime not available on this phone: ${LlamaNative.loadError}", color = MaterialTheme.colorScheme.error)
        Text("In use: " + (if (current.isBlank()) "none" else File(current).name), style = MaterialTheme.typography.titleSmall)

        ModelPresets.ALL.forEach { p ->
            val done = remember(refresh, dl.running) { ModelDownloadService.finishedFile(app, p) }
            val part = remember(refresh, dl.running, dl.done) { ModelDownloadService.partialBytes(app, p) }
            val active = dl.running && dl.presetId == p.id
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(p.label + if (p == ModelPresets.DEFAULT) "  (default)" else "", style = MaterialTheme.typography.titleSmall)
                    Text("${p.sizeText} · ${p.note}", style = MaterialTheme.typography.bodySmall)
                    if (active && dl.total > 0) {
                        LinearProgressIndicator(progress = { dl.done.toFloat() / dl.total }, modifier = Modifier.fillMaxWidth())
                        Text("${dl.done / 1_000_000} / ${dl.total / 1_000_000} MB · ${dl.message}", style = MaterialTheme.typography.bodySmall)
                    } else if (dl.presetId == p.id && dl.message.isNotEmpty()) Text(dl.message, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        when {
                            active -> OutlinedButton(onClick = { ModelDownloadService.stop() }) { Text("Pause") }
                            done != null -> {
                                if (done.path != current) Button(onClick = { s.localModelPath = done.path; LocalLlm.unload(); refresh++ }) { Text("Use this") }
                                OutlinedButton(onClick = {
                                    if (done.path == current) { s.localModelPath = ""; LocalLlm.unload() }
                                    done.delete(); refresh++
                                }) { Text("Delete") }
                            }
                            else -> Button(enabled = !dl.running, onClick = {
                                msg = ModelDownloadService.start(app, p, s.downloadWifiOnly) ?: ""
                            }) { Text(if (part > 0) "Resume (${part / 1_000_000} MB done)" else "Download ${p.sizeText}") }
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !importing, onClick = { importer.launch(arrayOf("*/*")) }) { Text("Import a .gguf file") }
            OutlinedButton(onClick = {
                msg = "Loading the model and asking it… first time takes 10–30 s"
                scope.launch { msg = withContext(Dispatchers.IO) { Brain.test(app, ProviderId.LOCAL) } }
            }) { Text("Test offline model") }
        }
        OutlinedButton(onClick = { LocalLlm.unload(); msg = "Model unloaded from memory" }) { Text("Free memory now") }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodyMedium)
        Text("Context ${LocalLlm.clampCtx(s.localContext)} tokens, ${LocalLlm.clampThreads(s.localThreads)} threads, " +
            "unloads after ${s.localIdleMinutes} idle min. Change in Settings.", style = MaterialTheme.typography.bodySmall)
    }
}
