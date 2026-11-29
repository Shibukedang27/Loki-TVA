package com.loki.agent.ui

import com.loki.agent.ui.hud.*
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
    val app = LocalContext.current.applicationContext
    Column(modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            HudLabel("target queue // pins", Modifier.weight(1f))
            HudLabel("${remember(tab) { Pins.waiting(app) }} pending", color = Hud.RedText)
        }
        Row(Modifier.padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HudChip(tab == 0, { tab = 0 }, label = { Text("QUEUE") })
            HudChip(tab == 1, { tab = 1 }, label = { Text("PRODUCTS") })
        }
        if (tab == 0) QueueTab(Modifier.weight(1f)) else ProductsTab(Modifier.weight(1f))
    }
}

/** The big card for the next pin waiting for review, laid out like the D mockup. */
@Composable
private fun ReviewCard(p: PinItem, posted: Int, cap: Int, busy: Boolean, onApprove: () -> Unit, onSkip: () -> Unit, onRedo: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val s = remember { Agent.settings(app) }
    val slot = remember(p.at) { SimpleDateFormat("HH:mm", Locale.ENGLISH).format(Date(p.at)) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1.25f).aspectRatio(2f / 3f).brackets(Hud.Fg).padding(4.dp)) {
                val img = rememberThumb(p.image, 700)
                if (img != null) Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Box(Modifier.fillMaxSize().background(Hud.Panel2), contentAlignment = Alignment.Center) { HudLabel("no image") }
                Text(p.title, Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Hud.Black.copy(alpha = 0.82f)).padding(8.dp),
                    style = Hud.body.copy(color = Hud.White, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), maxLines = 3)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                HudGauge("$posted/$cap", posted / cap.coerceAtLeast(1).toFloat(), "daily cap", red = true, size = 80.dp)
                HudLabel("slot")
                DotText(slot, 30.sp)
                HudLabel("mode"); Text(s.pinImageMode.replace('_', ' ').uppercase(), style = Hud.mono.copy(color = Hud.Fg, fontSize = 12.sp))
                HudLabel("style"); Text(s.pinStyle.uppercase(), style = Hud.mono.copy(color = Hud.Fg, fontSize = 12.sp))
                HudLabel("board"); Text(p.board.ifBlank { "default" }.uppercase(), style = Hud.mono.copy(color = Hud.Fg, fontSize = 12.sp), maxLines = 2)
            }
        }
        HudFrame(Modifier.fillMaxWidth(), pad = 12.dp) {
            HudLabel("payload")
            Text(p.description, Modifier.padding(top = 4.dp), style = Hud.body.copy(color = Hud.Fg, fontSize = 14.sp), maxLines = 8)
            if (p.link.isNotBlank()) HudLogLine(p.link, color = Hud.Muted)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HudBtn("approve ▸", Modifier.weight(1.3f), kind = HudKind.Red, enabled = !busy, onClick = onApprove)
            HudBtn("skip", Modifier.weight(1f), enabled = !busy, onClick = onSkip)
            HudBtn("redo", Modifier.weight(0.8f), enabled = !busy, onClick = onRedo)
        }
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
        val next = pins.filter { it.status == PinStatus.REVIEW }.minByOrNull { it.at }
        if (next != null) item(key = "review") {
            val hx = rememberHaptics()
            Column(Modifier.padding(top = 10.dp)) {
                ReviewCard(next, Pins.postedToday(app), s.pinsPerDay, busy,
                    onApprove = { Pins.queue(app).update(next.id) { it.copy(status = PinStatus.APPROVED, error = "") }; hx.confirm(); msg = "Approved: ${next.title}"; refresh++ },
                    onSkip = { Pins.queue(app).update(next.id) { it.copy(status = PinStatus.SKIPPED) }; msg = "Skipped: ${next.title}"; refresh++ },
                    onRedo = {
                        busy = true; msg = "Making a new version…"
                        scope.launch { msg = withContext(Dispatchers.IO) { Pins.redo(app, next.id) }; busy = false; refresh++ }
                    })
            }
        }
        item(key = "stats") {
            val all = pins
            val products = remember(refresh) { Pins.products(app).all() }
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                all.filter { it.status == PinStatus.REVIEW || it.status == PinStatus.APPROVED }.take(3).forEach {
                    HudLogLine("> ${fmt.format(Date(it.at))} · ${it.title.take(28)} · " + if (it.status == PinStatus.REVIEW) "PENDING" else "APPROVED",
                        color = if (it.status == PinStatus.REVIEW) Hud.RedText else Hud.Soft)
                }
                HudLogLine("> posts only after approval. i checked.", color = Hud.Muted)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val posted = all.count { it.status == PinStatus.POSTED }
                    val noPhoto = products.count { it.photo.isBlank() }
                    val skipped = all.count { it.status == PinStatus.SKIPPED }
                    val tot = all.size.coerceAtLeast(1).toFloat()
                    HudGauge("$posted", posted / tot, "posted", size = 70.dp)
                    HudGauge("${products.size}", if (products.isEmpty()) 0f else 1f, "products", size = 70.dp)
                    HudGauge("%02d".format(noPhoto), noPhoto / products.size.coerceAtLeast(1).toFloat(), "no photo", red = true, size = 70.dp)
                    HudGauge("%02d".format(skipped), skipped / tot, "skipped", size = 70.dp)
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 8.dp)) {
                ToggleRow("Pin planner on (plans ${s.pinsPerDay} a day, 10:00–20:00)", enabled) { enabled = it; s.pinsEnabled = it }
                ToggleRow("Paused (same as SMS PAUSE)", paused) { paused = it; s.pinsPaused = it }
                ToggleRow("Auto-approve new pins (skip review)", auto) { auto = it; s.pinAutoApprove = it }
                Text("Posted today: ${Pins.postedToday(app)} of ${s.pinsPerDay}. Waiting for review: ${Pins.waiting(app)}.",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudButton(enabled = !busy, onClick = {
                        busy = true; msg = "Making today's pins (text + images)…"
                        scope.launch {
                            msg = withContext(Dispatchers.IO) { Pins.planToday(app, force = true) }
                            busy = false; refresh++
                        }
                    }) { Text("Plan today now") }
                    HudOutlineButton(onClick = { refresh++ }) { Text("REFRESH") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudOutlineButton(onClick = { flowPicker.launch(arrayOf("application/json", "text/*", "*/*")) }) { Text("LOAD FLOW FILE") }
                    HudOutlineButton(onClick = { Pins.resetFlow(app); msg = "Using the flow that came with the app" }) { Text("BUILT-IN FLOW") }
                }
                if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodyMedium)
                if (pins.isEmpty()) Text("No pins yet. Add products, then tap Plan today now.", style = MaterialTheme.typography.bodySmall)
            }
        }
        item { HudLabel("all pins", Modifier.padding(top = 8.dp)) }
        items(pins, key = { it.id }) { p ->
            HudCard(Modifier.fillMaxWidth()) {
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
                                PinStatus.REVIEW -> { HudTextButton(onClick = { set(PinStatus.APPROVED) }) { Text("Approve") }; HudTextButton(onClick = { set(PinStatus.SKIPPED) }) { Text("SKIP") } }
                                PinStatus.APPROVED -> {
                                    HudTextButton(onClick = {
                                        scope.launch { msg = withContext(Dispatchers.IO) { Pins.postNext(app, pinId = p.id) }; refresh++ }
                                    }) { Text("Post now") }
                                    HudTextButton(onClick = { set(PinStatus.SKIPPED) }) { Text("SKIP") }
                                }
                                PinStatus.FAILED, PinStatus.SKIPPED -> HudTextButton(onClick = { set(PinStatus.APPROVED) }) { Text("APPROVE AGAIN") }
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
            HudButton(onClick = { editing = Product(UUID.randomUUID().toString().take(8), "") }) { Text("ADD PRODUCT") }
            HudOutlineButton(onClick = { csvPicker.launch(arrayOf("text/*", "*/*")) }) { Text("IMPORT CSV") }
        }
        Text("CSV columns: title, description, link, board, tags. Photos are added per product from the gallery.",
            style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(list, key = { it.id }) { p ->
                HudCard(onClick = { editing = p }, modifier = Modifier.fillMaxWidth()) {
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
                    HudOutlineButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                        Text(if (photo.isBlank()) "Pick photo" else "Change photo")
                    }
                    if (photo.isNotBlank()) rememberThumb(photo, 200)?.let { Image(it, null, Modifier.size(48.dp), contentScale = ContentScale.Crop) }
                }
            }
        },
        confirmButton = {
            HudTextButton(enabled = title.isNotBlank(), onClick = {
                store.upsert(start.copy(title = title.trim(), description = desc.trim(), link = link.trim(), board = board.trim(), tags = tags.trim(), photo = photo))
                onDone()
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (start.title.isNotEmpty()) HudTextButton(onClick = { store.remove(start.id); onDone() }) { Text("DELETE") }
                HudTextButton(onClick = onDone) { Text("CANCEL") }
            }
        },
    )
}

@Composable
private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) = HudToggleRow(label, null, value, onChange)
