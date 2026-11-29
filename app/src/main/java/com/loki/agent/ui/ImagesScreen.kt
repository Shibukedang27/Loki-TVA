package com.loki.agent.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.loki.agent.agent.Agent
import com.loki.agent.images.ImageGen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val SIZES = listOf("Square" to (1024 to 1024), "Pin 2:3" to (1000 to 1500), "Wide 3:2" to (1500 to 1000))

@Composable
fun ImagesScreen(modifier: Modifier) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext
    val scope = rememberCoroutineScope()
    var prompt by remember { mutableStateOf("") }
    var size by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    val files = remember(refresh) { ImageGen.gallery(app) }

    Column(modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Images", style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), label = { Text("Describe the picture") }, maxLines = 4)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SIZES.forEachIndexed { i, (name, _) -> FilterChip(size == i, { size = i }, label = { Text(name) }) }
        }
        Button(
            enabled = !busy && prompt.isNotBlank(),
            onClick = {
                busy = true; status = "Generating… (10–40 s)"
                val (w, h) = SIZES[size].second
                scope.launch {
                    val r = withContext(Dispatchers.IO) { ImageGen.generate(app, prompt.trim(), w, h) }
                    status = if (r.file != null) {
                        Agent.log(app).add("image", "Made ${r.file.name} via ${r.provider}")
                        "Done with ${r.provider}, saved to Pictures/Loki"
                    } else "Failed: " + r.errors.joinToString(" | ")
                    busy = false; refresh++
                }
            },
        ) { Text("Generate") }
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
        LazyVerticalGrid(GridCells.Fixed(2), Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(files, key = { it.path }) { f -> GalleryItem(f, onShare = { ctx.startActivity(ImageGen.shareIntent(ctx, f)) },
                onDelete = { f.delete(); refresh++ }) }
        }
    }
}

@Composable
private fun GalleryItem(f: File, onShare: () -> Unit, onDelete: () -> Unit) {
    Column {
        val img = rememberThumb(f.path)
        if (img != null) Image(img, f.name, Modifier.fillMaxWidth().aspectRatio(img.width.toFloat() / img.height), contentScale = ContentScale.Crop)
        else Text("loading…", Modifier.padding(20.dp))
        Row {
            TextButton(onClick = onShare) { Text("Share") }
            TextButton(onClick = onDelete) { Text("Delete") }
        }
    }
}
