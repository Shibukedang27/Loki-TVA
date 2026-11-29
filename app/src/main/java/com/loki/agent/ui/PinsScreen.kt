package com.loki.agent.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.loki.agent.agent.Agent
import com.loki.agent.pins.Csv
import com.loki.agent.pins.PinItem
import com.loki.agent.pins.PinStatus
import com.loki.agent.pins.Pins
import com.loki.agent.pins.Product
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@Composable
fun PinsScreen(modifier: Modifier) {
    var tab by remember { mutableIntStateOf(0) }
    Column(modifier.fillMaxSize()) {
        TabRow(tab) {
            Tab(tab == 0, { tab = 0 }, text = { Text("Review queue") })
            Tab(tab == 1, { tab = 1 }, text = { Text("Products") })
        }
        if (tab == 0) QueueTab(Modifier.weight(1f)) else ProductsTab(Modifier.weight(1f))
    }
}

@Composable
private fun QueueTab(modifier: Modifier) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext
    val s = remember { Agent.settings(app) }
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var enabled by remember { mutableStateOf(s.pinsEnabled) }
    var paused by remember { mutableStateOf(s.pinsPaused) }
    var auto by remember { mutableStateOf(s.pinAutoApprove) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val pins = remember(refresh) { Pins.queue(app).all().sortedWith(compareBy<PinItem> { it.status.ordinal }.thenByDescending { it.at }) }
    val fmt = remember { SimpleDateFormat("EEE HH:mm", Locale.ENGLISH) }

    val flowPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = try { app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: "" } catch (e: Exception) { "" }
        msg = Pins.loadFlow(app, text)?.let { "Flow not loaded: $it" } ?: "Updated flow loaded, it is used from the next pin"
    }

    LazyColumn(modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 8.dp)) {
                ToggleRow("Pin planner on (plans ${s.pinsPerDay} a day, 10:00–20:00)", enabled) { enabled = it; s.pinsEnabled = it }
                ToggleRow("Paused (same as SMS PAUSE)", paused) { paused = it; s.pinsPaused = it }
                ToggleRow("Auto-approve new pins (skip review)", auto) { auto = it; s.pinAutoApprove = it }
                Text("Posted today: ${Pins.postedToday(app)} of ${s.pinsPerDay}. Waiting for review: ${Pins.waiting(app)}.",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy, onClick = {
                        busy = true; msg = "Making today's pins (text + images)…"
                        scope.launch {
                            msg = withContext(Dispatchers.IO) { Pins.planToday(app, force = true) }
                            busy = false; refresh++
                        }
                    }) { Text("Plan today now") }
                    OutlinedButton(onClick = { refresh++ }) { Text("Refresh") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { flowPicker.launch(arrayOf("application/json", "text/*", "*/*")) }) { Text("Load flow file") }
                    OutlinedButton(onClick = { Pins.resetFlow(app); msg = "Using the flow that came with the app" }) { Text("Built-in flow") }
                }
                if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodyMedium)
                if (pins.isEmpty()) Text("No pins yet. Add products, then tap Plan today now.", style = MaterialTheme.typography.bodySmall)
            }
        }
        items(pins, key = { it.id }) { p ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val img = rememberThumb(p.image, 300)
                    if (img != null) Image(img, null, Modifier.size(90.dp, 135.dp), contentScale = ContentScale.Crop)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${p.status.name.lowercase()} · ${fmt.format(Date(p.at))}" + if (p.board.isNotBlank()) " · ${p.board}" else "",
                            style = MaterialTheme.typography.labelMedium)
                        Text(p.title, style = MaterialTheme.typography.titleSmall)
                        Text(p.description, style = MaterialTheme.typography.bodySmall, maxLines = 5)
                        if (p.link.isNotBlank()) Text(p.link, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        if (p.error.isNotBlank()) Text(p.error, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        Row {
                            fun set(st: PinStatus) { Pins.queue(app).update(p.id) { it.copy(status = st, error = "") }; refresh++ }
                            when (p.status) {
                                PinStatus.REVIEW -> { TextButton(onClick = { set(PinStatus.APPROVED) }) { Text("Approve") }; TextButton(onClick = { set(PinStatus.SKIPPED) }) { Text("Skip") } }
                                PinStatus.APPROVED -> {
                                    TextButton(onClick = {
                                        scope.launch { msg = withContext(Dispatchers.IO) { Pins.postNext(app, pinId = p.id) }; refresh++ }
                                    }) { Text("Post now") }
                                    TextButton(onClick = { set(PinStatus.SKIPPED) }) { Text("Skip") }
                                }
                                PinStatus.FAILED, PinStatus.SKIPPED -> TextButton(onClick = { set(PinStatus.APPROVED) }) { Text("Approve again") }
                                else -> {}
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProductsTab(modifier: Modifier) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext
    val store = remember { Pins.products(app) }
    var refresh by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Product?>(null) }
    val list = remember(refresh) { store.all() }

    val csvPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = try { app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: "" } catch (e: Exception) { "" }
        val (items, problems) = Csv.products(text) { UUID.randomUUID().toString().take(8) }
        if (items.isNotEmpty()) store.save(store.all() + items)
        Toast.makeText(ctx, "Imported ${items.size}" + if (problems.isNotEmpty()) ". " + problems.take(3).joinToString("; ") else "", Toast.LENGTH_LONG).show()
        refresh++
    }

    Column(modifier.padding(horizontal = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            Button(onClick = { editing = Product(UUID.randomUUID().toString().take(8), "") }) { Text("Add product") }
            OutlinedButton(onClick = { csvPicker.launch(arrayOf("text/*", "*/*")) }) { Text("Import CSV") }
        }
        Text("CSV columns: title, description, link, board, tags. Photos are added per product from the gallery.",
            style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(list, key = { it.id }) { p ->
                Card(onClick = { editing = p }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (p.photo.isNotBlank()) rememberThumb(p.photo, 200)?.let { Image(it, null, Modifier.size(56.dp), contentScale = ContentScale.Crop) }
                        Column(Modifier.weight(1f)) {
                            Text(p.title, style = MaterialTheme.typography.titleSmall)
                            Text((if (p.link.isBlank()) "no link (idea pin)" else p.link), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            if (p.photo.isBlank()) Text("no photo: needs image generation", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
    editing?.let { p -> ProductDialog(p, onDone = { editing = null; refresh++ }) }
}

@Composable
private fun ProductDialog(start: Product, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext
    val store = remember { Pins.products(app) }
    var title by remember { mutableStateOf(start.title) }
    var desc by remember { mutableStateOf(start.description) }
    var link by remember { mutableStateOf(start.link) }
    var board by remember { mutableStateOf(start.board) }
    var tags by remember { mutableStateOf(start.tags) }
    var photo by remember { mutableStateOf(start.photo) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            val out = File(store.photoDir, "${start.id}_${System.currentTimeMillis()}.jpg")
            try {
                app.contentResolver.openInputStream(uri)?.use { inp -> out.outputStream().use { inp.copyTo(it) } }
                if (photo.startsWith(store.photoDir.path) && photo != out.path) File(photo).delete()
                photo = out.path
            } catch (e: Exception) { Toast.makeText(ctx, "Couldn't copy the photo", Toast.LENGTH_SHORT).show() }
        }
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (start.title.isEmpty()) "New product" else "Edit product") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true)
                OutlinedTextField(desc, { desc = it }, label = { Text("Description") }, maxLines = 4)
                OutlinedTextField(link, { link = it }, label = { Text("Amazon or shop link (optional)") }, singleLine = true)
                OutlinedTextField(board, { board = it }, label = { Text("Board (blank = default)") }, singleLine = true)
                OutlinedTextField(tags, { tags = it }, label = { Text("Tags, comma separated") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                        Text(if (photo.isBlank()) "Pick photo" else "Change photo")
                    }
                    if (photo.isNotBlank()) rememberThumb(photo, 200)?.let { Image(it, null, Modifier.size(48.dp), contentScale = ContentScale.Crop) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank(), onClick = {
                store.upsert(start.copy(title = title.trim(), description = desc.trim(), link = link.trim(), board = board.trim(), tags = tags.trim(), photo = photo))
                onDone()
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (start.title.isNotEmpty()) TextButton(onClick = { store.remove(start.id); onDone() }) { Text("Delete") }
                TextButton(onClick = onDone) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(value, onChange)
    }
}
