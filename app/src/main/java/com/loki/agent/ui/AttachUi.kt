package com.loki.agent.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.loki.agent.brain.Attach
import com.loki.agent.ui.hud.Hud
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Copies what he picked into Loki's own folder, so the chat keeps it even if the original goes. */
object AttachStore {
    fun dir(ctx: Context) = File(ctx.filesDir, "attachments").apply { mkdirs() }

    private fun clean(name: String) = name.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(60).ifBlank { "file" }

    fun fromUri(ctx: Context, uri: Uri): Attach.File? = try {
        val cr = ctx.contentResolver
        var name = "file"; var size = 0L
        cr.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) ?: name }
                c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { size = c.getLong(it) }
            }
        }
        val mime = cr.getType(uri) ?: "application/octet-stream"
        val out = File(dir(ctx), "${System.currentTimeMillis()}_${clean(name)}")
        cr.openInputStream(uri)?.use { i -> out.outputStream().use { i.copyTo(it) } } ?: error("can't read")
        Attach.File(name, mime, out.length().takeIf { it > 0 } ?: size, out.path)
    } catch (e: Exception) { null }

    fun fromBitmap(ctx: Context, b: Bitmap): Attach.File? = try {
        val out = File(dir(ctx), "${System.currentTimeMillis()}_camera.jpg")
        out.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        Attach.File(out.name.substringAfter('_'), "image/jpeg", out.length(), out.path)
    } catch (e: Exception) { null }

    fun thumb(path: String, px: Int = 360): ImageBitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        var s = 1; while (maxOf(o.outWidth, o.outHeight) / s > px) s *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
    } catch (e: Throwable) { null }
}

/** The + button: photos, camera, or any file. */
@Composable
fun AttachButton(onPicked: (Attach.File) -> Unit, size: Int = 42) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    fun take(uri: Uri?) { if (uri != null) scope.launch { withContext(Dispatchers.IO) { AttachStore.fromUri(ctx, uri) }?.let(onPicked) } }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { it.forEach { u -> take(u) } }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { it.take(4).forEach { u -> take(u) } }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { b ->
        if (b != null) scope.launch { withContext(Dispatchers.IO) { AttachStore.fromBitmap(ctx, b) }?.let(onPicked) }
    }
    Box {
        Box(Modifier.size(size.dp).clip(CircleShape).background(Hud.Panel2).border(1.dp, Hud.Line, CircleShape).clickable { menu = true }, contentAlignment = Alignment.Center) {
            Text("+", style = Hud.mono.copy(color = Hud.Fg, fontSize = 20.sp))
        }
        DropdownMenu(menu, { menu = false }, Modifier.background(Hud.Panel)) {
            DropdownMenuItem({ Text("Photos", style = Hud.mono.copy(color = Hud.Fg)) }, {
                menu = false; photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) })
            DropdownMenuItem({ Text("Camera", style = Hud.mono.copy(color = Hud.Fg)) }, { menu = false; try { camera.launch(null) } catch (e: Exception) {} })
            DropdownMenuItem({ Text("Files", style = Hud.mono.copy(color = Hud.Fg)) }, { menu = false; files.launch(arrayOf("*/*")) })
        }
    }
}

/** Files waiting to go with the next message, each with an x. */
@Composable
fun PendingFiles(files: List<Attach.File>, remove: (Attach.File) -> Unit) {
    if (files.isEmpty()) return
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        files.forEach { f -> FileChip(f, onClose = { remove(f) }) }
    }
}

@Composable
fun FileChip(f: Attach.File, onClose: (() -> Unit)? = null) {
    Row(Modifier.clip(RoundedCornerShape(10.dp)).background(Hud.Panel2).border(1.dp, Hud.Line, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(when { f.isImage -> "▣"; f.isPdf -> "PDF"; else -> "▤" }, style = Hud.mono.copy(color = Hud.RedText, fontSize = 11.sp))
        Column(Modifier.padding(start = 6.dp).widthIn(max = 170.dp)) {
            Text(f.name, style = Hud.mono.copy(color = Hud.Fg, fontSize = 12.sp), maxLines = 1)
            Text(Attach.human(f.size), style = Hud.mono.copy(color = Hud.Muted, fontSize = 10.sp))
        }
        onClose?.let { Text("  ✕", style = Hud.mono.copy(color = Hud.Muted, fontSize = 12.sp), modifier = Modifier.clickable { it() }) }
    }
}

/** Thumbnails and file chips for the files in a message. */
@Composable
fun MessageFiles(text: String) {
    val files = remember(text) { Attach.parse(text) }
    if (files.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 4.dp)) {
        files.forEach { f ->
            if (f.isImage) {
                var bmp by remember(f.path) { mutableStateOf<ImageBitmap?>(null) }
                LaunchedEffect(f.path) { bmp = withContext(Dispatchers.IO) { AttachStore.thumb(f.path) } }
                bmp?.let { Image(it, f.name, Modifier.size(180.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black), contentScale = ContentScale.Crop) }
                    ?: FileChip(f)
            } else FileChip(f)
        }
    }
}
