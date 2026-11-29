package com.loki.agent.ui

import android.graphics.Bitmap
import android.net.Uri
import android.view.SurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.CompositionPlayer
import com.loki.agent.editor.AndroidEditorEnv
import com.loki.agent.editor.Aspect
import com.loki.agent.editor.AudioItem
import com.loki.agent.editor.AutoProject
import com.loki.agent.editor.Captions
import com.loki.agent.editor.Clip
import com.loki.agent.editor.CropRect
import com.loki.agent.editor.Editor
import com.loki.agent.editor.Filter
import com.loki.agent.editor.Key
import com.loki.agent.editor.Looks
import com.loki.agent.editor.Ops
import com.loki.agent.editor.Overlay
import com.loki.agent.editor.Project
import com.loki.agent.editor.RampPreset
import com.loki.agent.editor.TextItem
import com.loki.agent.editor.TextStyle
import com.loki.agent.editor.Timeline
import com.loki.agent.editor.Transition
import com.loki.agent.editor.VideoExporter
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
import com.loki.agent.ui.hud.HudWarn
import com.loki.agent.voice.Speech
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun dur(ms: Long) = "%d:%02d.%d".format(ms / 60_000, ms / 1000 % 60, ms / 100 % 10)

/** Looks' 4x4 column-major matrix -> Compose's 4x5 row-major colour matrix (offsets scaled to 0-255). */
private fun composeMatrix(m: FloatArray) = ColorMatrix(floatArrayOf(
    m[0], m[4], m[8], 0f, m[12] * 255,
    m[1], m[5], m[9], 0f, m[13] * 255,
    m[2], m[6], m[10], 0f, m[14] * 255,
    0f, 0f, 0f, 1f, 0f,
))

/** CONFIG → Editor: projects list, or one project open on the timeline. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun EditorScreen(modifier: Modifier) {
    val ctx = LocalContext.current
    val env = remember { AndroidEditorEnv(ctx) }
    var openId by remember { mutableStateOf<String?>(null) }
    val id = openId
    if (id == null) ProjectList(modifier, env) { openId = it }
    else {
        val p = remember(id) { env.store.load(id) }
        if (p == null) { openId = null; return }
        ProjectEditor(modifier, env, p) { openId = null }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun ProjectList(modifier: Modifier, env: AndroidEditorEnv, open: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf("") }
    val projects = remember(tick) { env.store.all() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = "importing ${uris.size}…"
        scope.launch {
            val id = withContext(Dispatchers.IO) { importNew(env, uris, ctx) }
            busy = ""; tick++
            open(id)
        }
    }
    HudPage(modifier) {
        HudHeader("config // editor", "EDITOR", "${projects.size} projects")
        HudLogLine("Cut, speed-ramp, caption and score videos on the phone. Loki and bots can edit too (\"cut my last game to 30 seconds\"). Exports go to Movies/Loki.")
        Gap()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HudBtn("+ new from gallery", kind = HudKind.Red, enabled = busy.isEmpty()) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
            HudBtn("quick cut · last game", kind = HudKind.White, enabled = busy.isEmpty()) {
                busy = "cutting…"
                scope.launch {
                    val r = withContext(Dispatchers.IO) {
                        val src = env.latestVideo("game") ?: return@withContext null
                        val p = env.store.create("Quick cut")
                        env.store.save(AutoProject.quick(p, src.first, src.second, 45_000)).id
                    }
                    busy = if (r == null) "no game recording yet: run a game session first" else ""
                    tick++
                    r?.let(open)
                }
            }
        }
        if (busy.isNotEmpty()) HudLogLine(busy, color = Hud.RedText)
        Gap()
        if (projects.isEmpty()) HudLogLine("No projects yet.")
        for (p in projects) {
            HudFrame(Modifier.fillMaxWidth().padding(vertical = 4.dp), onClick = { open(p.id) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Thumb(p.clips.firstOrNull()?.let { it.src to it.inMs }, Modifier.width(54.dp).height(72.dp))
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Text(p.name, color = Hud.White, fontFamily = Hud.Body, fontSize = 16.sp)
                        HudLabel("${p.aspect.label} · ${p.clips.size} clips · ${dur(Timeline.totalMs(p))} · ${p.height}p${p.fps}")
                        if (File(env.store.folder(p.id), AndroidEditorEnv.GAME_FLAG).exists()) HudLabel("game session", color = Hud.RedText)
                    }
                    HudBtn("dup", kind = HudKind.Ghost) { env.store.duplicate(p.id); tick++ }
                    var confirm by remember { mutableStateOf(false) }
                    HudBtn(if (confirm) "sure?" else "del", kind = if (confirm) HudKind.Red else HudKind.Ghost) { if (confirm) { env.store.delete(p.id); tick++ } else confirm = true }
                }
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun importNew(env: AndroidEditorEnv, uris: List<Uri>, ctx: android.content.Context): String {
    var p = env.store.create("Edit ${java.time.LocalDate.now()}")
    for (u in uris) {
        val image = ctx.contentResolver.getType(u)?.startsWith("image/") == true
        val local = env.importFile(p.id, u.toString())?.let { if (image) File(it).let { f -> File(f.parent, f.nameWithoutExtension + ".jpg").also { j -> f.renameTo(j) }.path } else it } ?: continue
        val len = if (image) 3_000L else env.probe(local) ?: continue
        p = Ops.addClip(p, Clip(Ops.newId("c"), local, len, isImage = image))
    }
    return env.store.save(p).id
}

private val thumbCache = android.util.LruCache<String, Bitmap>(80)

@Composable
private fun Thumb(src: Pair<String, Long>?, modifier: Modifier, filter: ColorMatrix? = null) {
    val ctx = LocalContext.current
    val key = src?.let { "${it.first}@${it.second / 500}" }
    var bmp by remember(key) { mutableStateOf(key?.let { thumbCache.get(it) }) }
    LaunchedEffect(key) {
        if (src != null && bmp == null) bmp = withContext(Dispatchers.IO) { AndroidEditorEnv.thumb(ctx, src.first, src.second, 240)?.also { thumbCache.put(key!!, it) } }
    }
    Box(modifier.background(Hud.Panel2)) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, colorFilter = filter?.let { f -> ColorFilter.colorMatrix(f) }) }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun ProjectEditor(modifier: Modifier, env: AndroidEditorEnv, start: Project, close: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val ed = remember(start.id) { Editor(start) }
    var p by remember { mutableStateOf(start) }
    var playhead by remember { mutableLongStateOf(0L) }
    var sel by remember { mutableStateOf(start.clips.firstOrNull()?.id) }
    var selText by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableStateOf("clip") }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(-1) }
    var pxPerSec by remember { mutableIntStateOf(24) }
    var playing by remember { mutableStateOf(false) }

    fun edit(label: String, op: (Project) -> Project) {
        if (ed.apply(label, op)) { p = env.store.save(ed.project); msg = label } else msg = "no change"
        playhead = playhead.coerceIn(0, Timeline.totalMs(p))
    }

    val total = Timeline.totalMs(p)
    val starts = Timeline.starts(p)
    val at = Timeline.locate(p, playhead.coerceAtMost((total - 1).coerceAtLeast(0)))
    val curClip = at?.let { p.clips[it.first] }
    val selClip = p.clips.firstOrNull { it.id == sel }

    val addMusic = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u == null) return@rememberLauncherForActivityResult
        scope.launch {
            val r = withContext(Dispatchers.IO) { env.importFile(p.id, u.toString())?.let { f -> env.probe(f)?.let { f to it } } }
            if (r == null) msg = "couldn't read that audio file" else edit("add music") { Ops.addAudio(it, AudioItem(Ops.newId("a"), r.first, r.second)) }
        }
    }
    val addClips = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val clips = withContext(Dispatchers.IO) {
                uris.mapNotNull { u ->
                    val image = ctx.contentResolver.getType(u)?.startsWith("image/") == true
                    val f = env.importFile(p.id, u.toString()) ?: return@mapNotNull null
                    val len = if (image) 3_000L else env.probe(f) ?: return@mapNotNull null
                    Clip(Ops.newId("c"), f, len, isImage = image)
                }
            }
            edit("add ${clips.size} clips") { q -> clips.fold(q) { a, c -> Ops.addClip(a, c) } }
        }
    }
    val addSticker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u == null) return@rememberLauncherForActivityResult
        scope.launch {
            val f = withContext(Dispatchers.IO) { env.importFile(p.id, u.toString()) }
            if (f != null) edit("add sticker") { Ops.addOverlay(it, Overlay(Ops.newId("o"), f, false, playhead, (playhead + 3_000).coerceAtMost(total.coerceAtLeast(playhead + 1_000)))) }
        }
    }
    val addLut = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u == null) return@rememberLauncherForActivityResult
        scope.launch {
            val f = withContext(Dispatchers.IO) {
                val path = env.importFile(p.id, u.toString()) ?: return@withContext null
                val cube = File(path).let { val c = File(it.parent, "look-${System.currentTimeMillis()}.cube"); it.renameTo(c); c }
                try { com.loki.agent.editor.CubeLut.parse(cube.readText()); cube.path } catch (e: Exception) { cube.delete(); "!" + (e.message ?: "bad .cube file") }
            }
            when { f == null -> msg = "couldn't read that file"; f.startsWith("!") -> msg = f.drop(1); else -> edit("LUT") { Ops.lut(it, sel, f) } }
        }
    }

    // preview player (CompositionPlayer is experimental in Media3 1.5; a still frame is the fallback)
    var player by remember { mutableStateOf<CompositionPlayer?>(null) }
    DisposableEffect(Unit) { onDispose { player?.release(); player = null } }
    LaunchedEffect(playing) {
        while (playing) { player?.let { playhead = it.currentPosition.coerceAtMost(total); if (it.playbackState == androidx.media3.common.Player.STATE_ENDED) playing = false }; kotlinx.coroutines.delay(100) }
    }

    HudPage(modifier, scroll = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudBtn("< projects", kind = HudKind.Ghost) { player?.release(); player = null; close() }
            Column(Modifier.weight(1f)) {
                HudHeader("editor // ${p.aspect.label}", p.name.uppercase().take(18), dur(total))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            HudBtn("↶ undo", enabled = ed.canUndo) { ed.undo()?.let { msg = "undid $it" }; p = env.store.save(ed.project) }
            HudBtn("↷ redo", enabled = ed.canRedo) { ed.redo()?.let { msg = "redid $it" }; p = env.store.save(ed.project) }
            HudLabel(msg, Modifier.weight(1f), color = Hud.Soft)
        }
        Gap(6.dp)

        // ---- preview ----
        val (ow, oh) = Timeline.outputSize(p.aspect, 1080)
        Box(Modifier.fillMaxWidth().heightIn(max = 340.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(ow / oh.toFloat()).fillMaxHeight().background(Color.Black).border(1.dp, Hud.Line)) {
                if (playing && player != null) {
                    AndroidView({ c -> SurfaceView(c).also { sv -> player?.setVideoSurfaceView(sv) } }, Modifier.fillMaxSize())
                } else if (curClip != null && at != null) {
                    val src = curClip.inMs + Timeline.outToSrc(curClip, at.second)
                    Thumb(curClip.src to src, Modifier.fillMaxSize(), composeMatrix(Looks.mix(Looks.matrix(curClip.filter), curClip.filterAmount)))
                    for (t in p.texts.filter { playhead in it.startMs until it.endMs }) {
                        val density = LocalDensity.current
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(t.text, color = Color(t.color), fontSize = (t.sizePx / 5f).sp, fontWeight = if (t.style == TextStyle.TITLE) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.offset(y = with(density) { (-t.y * 150).dp }).background(Color(t.bg)).padding(horizontal = 4.dp))
                        }
                    }
                } else HudLabel("add clips to start", Modifier.align(Alignment.Center))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            HudBtn(if (playing) "■ stop" else "▶ play", kind = HudKind.White, enabled = p.clips.isNotEmpty()) {
                if (playing) { player?.pause(); playing = false } else try {
                    player?.release()
                    player = CompositionPlayer.Builder(ctx).build().also {
                        it.setComposition(VideoExporter(ctx).composition(p, previewHeight = 720))
                        it.prepare(); it.seekTo(playhead); it.play()
                    }
                    playing = true
                } catch (e: Exception) { msg = "preview not available on this phone (${e.javaClass.simpleName}); export to watch"; playing = false }
            }
            HudLabel("${dur(playhead)} / ${dur(total)}", Modifier.weight(1f))
            for (z in listOf(8, 24, 60)) HudChip(pxPerSec == z, { pxPerSec = z }, { Text("${z}px/s") })
        }
        Gap(6.dp)

        // ---- timeline ----
        val density = LocalDensity.current
        val totalDp = (total / 1000f * pxPerSec).dp + 40.dp
        Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).pointerInput(total, pxPerSec) {
            detectTapGestures { o -> playing = false; player?.pause(); playhead = ((o.x / density.density / pxPerSec) * 1000).toLong().coerceIn(0, total) }
        }) {
            Box(Modifier.width(totalDp).height(16.dp)) {
                var t = 0L
                while (t <= total) { HudLabel("${t / 1000}s", Modifier.offset(x = (t / 1000f * pxPerSec).dp), size = 9.sp); t += if (pxPerSec < 20) 10_000 else 5_000 }
            }
            // video track
            Box(Modifier.width(totalDp).height(58.dp)) {
                p.clips.forEachIndexed { i, c ->
                    val w = (Timeline.clipOutMs(c) / 1000f * pxPerSec).dp
                    Box(Modifier.offset(x = (starts[i] / 1000f * pxPerSec).dp).width(w).fillMaxHeight().padding(end = 2.dp)
                        .border(2.dp, if (c.id == sel) Hud.Red else Hud.Line).clickable { sel = c.id; selText = null; tab = "clip" }) {
                        Thumb(c.src to c.inMs, Modifier.fillMaxSize())
                        val tags = listOfNotNull(if (c.speed != 1f) "${c.speed}x" else null, if (c.ramp.isNotEmpty()) "ramp" else null,
                            if (c.filter != Filter.NONE) c.filter.label else null, if (c.transition != Transition.NONE) "◆" else null, if (c.mute) "muted" else null, if (c.keys.isNotEmpty()) "keys" else null)
                        if (tags.isNotEmpty()) Text(tags.joinToString(" "), color = Hud.White, fontSize = 9.sp, modifier = Modifier.background(Color(0xAA000000)).padding(2.dp))
                    }
                }
            }
            // text track
            Box(Modifier.width(totalDp).height(22.dp)) {
                for (t in p.texts) Box(Modifier.offset(x = (t.startMs / 1000f * pxPerSec).dp).width(((t.endMs - t.startMs) / 1000f * pxPerSec).dp.coerceAtLeast(6.dp))
                    .fillMaxHeight().padding(1.dp).background(if (t.id == selText) Hud.Red else if (t.style == TextStyle.CAPTION) Hud.Panel2 else Color(0xFF3A3A3A))
                    .clickable { selText = t.id; tab = "text" }) { Text(t.text, color = Hud.Fg, fontSize = 9.sp, maxLines = 1) }
            }
            // audio track: ducked parts drawn lower
            Box(Modifier.width(totalDp).height(18.dp)) {
                for (a in p.audio) for ((s0, e0, v) in Timeline.duckSegments(a, Timeline.speech(p), p.duckTo, total))
                    Box(Modifier.offset(x = (s0 / 1000f * pxPerSec).dp).width(((e0 - s0) / 1000f * pxPerSec).dp).height((18 * v.coerceIn(0.2f, 1f)).dp).align(Alignment.BottomStart).background(Hud.Muted).clickable { tab = "audio" })
            }
            // overlays
            if (p.overlays.isNotEmpty()) Box(Modifier.width(totalDp).height(14.dp)) {
                for (o in p.overlays) Box(Modifier.offset(x = (o.startMs / 1000f * pxPerSec).dp).width(((o.endMs - o.startMs) / 1000f * pxPerSec).dp).fillMaxHeight().padding(1.dp).background(Color(0xFF5A1014)))
            }
        }
        // playhead marker line (below timeline, as a position bar)
        Box(Modifier.fillMaxWidth().height(3.dp).background(Hud.Track)) {
            Box(Modifier.fillMaxWidth(if (total > 0) (playhead / total.toFloat()).coerceIn(0f, 1f) else 0f).fillMaxHeight().background(Hud.Red))
        }
        Gap(6.dp)

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (t in listOf("clip", "look", "text", "audio", "project", "export")) HudChip(tab == t, { tab = t }, { Text(t) })
        }
        Gap(6.dp)
        when (tab) {
            "clip" -> HudFrame(Modifier.fillMaxWidth()) {
                if (selClip == null) { HudLogLine("Tap a clip on the timeline."); HudBtn("+ add clips") { addClips.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }; return@HudFrame }
                val idx = p.clips.indexOf(selClip)
                HudLabel("clip ${idx + 1} · source ${dur(selClip.inMs)}–${dur(selClip.outMs)} · out ${dur(Timeline.clipOutMs(selClip))}")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HudBtn("split at ▲", kind = HudKind.White) { edit("split") { Ops.split(it, playhead) } }
                    HudBtn("◀") { edit("move") { Ops.move(it, selClip.id, idx - 1) } }
                    HudBtn("▶") { edit("move") { Ops.move(it, selClip.id, idx + 1) } }
                    HudBtn("+ clips") { addClips.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val inClip = at?.takeIf { p.clips[it.first].id == selClip.id }
                    HudBtn("trim start to ▲", enabled = inClip != null) { inClip?.let { a -> edit("trim start") { Ops.trim(it, selClip.id, selClip.inMs + Timeline.outToSrc(selClip, a.second), selClip.outMs) } } }
                    HudBtn("trim end to ▲", enabled = inClip != null) { inClip?.let { a -> edit("trim end") { Ops.trim(it, selClip.id, selClip.inMs, selClip.inMs + Timeline.outToSrc(selClip, a.second)) } } }
                    var sure by remember(selClip.id) { mutableStateOf(false) }
                    HudBtn(if (sure) "sure?" else "delete", kind = if (sure) HudKind.Red else HudKind.Ghost) { if (sure) { edit("delete clip") { Ops.removeClip(it, selClip.id) }; sel = p.clips.firstOrNull()?.id } else sure = true }
                }
                HudLabel("speed")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (sp in listOf(0.25f, 0.5f, 1f, 1.5f, 2f, 4f)) HudChip(selClip.ramp.isEmpty() && selClip.speed == sp, { edit("speed ${sp}x") { Ops.speed(it, selClip.id, sp) } }, { Text("${sp}x") })
                }
                HudLabel("speed ramp")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (r in RampPreset.entries) HudChip(false, { edit("ramp ${r.label}") { Ops.ramp(it, selClip.id, r) } }, { Text(r.label) })
                }
                HudLabel("transition in")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (t in Transition.entries) HudChip(selClip.transition == t, { edit("transition ${t.label}") { Ops.transition(it, selClip.id, t) } }, { Text(t.label) })
                }
                HudLabel("keyframes (position / zoom at ▲)")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val inClip = at?.takeIf { p.clips[it.first].id == selClip.id }
                    for ((label, k) in listOf("1x" to Key(0), "zoom 1.3" to Key(0, scale = 1.3f), "zoom 1.8" to Key(0, scale = 1.8f), "pan left" to Key(0, x = -0.3f, scale = 1.4f), "pan right" to Key(0, x = 0.3f, scale = 1.4f)))
                        HudChip(false, { if (inClip == null) msg = "move ▲ onto this clip first" else edit("key $label") { Ops.key(it, playhead, k) } }, { Text(label) })
                    if (selClip.keys.isNotEmpty()) HudChip(false, { edit("clear keys") { Ops.clearKeys(it, selClip.id) } }, { Text("clear ${selClip.keys.size}") })
                }
                HudLabel("clip sound")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HudChip(selClip.mute, { edit(if (selClip.mute) "unmute" else "mute") { Ops.volume(it, selClip.id, selClip.volume, !selClip.mute) } }, { Text("mute") })
                    for (v in listOf(0.5f, 1f, 1.5f)) HudChip(!selClip.mute && selClip.volume == v, { edit("volume ${(v * 100).toInt()}%") { Ops.volume(it, selClip.id, v) } }, { Text("${(v * 100).toInt()}%") })
                }
            }
            "look" -> HudFrame(Modifier.fillMaxWidth()) {
                HudLabel(if (selClip == null) "filters apply to every clip" else "filter · clip ${p.clips.indexOf(selClip) + 1}")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (f in Filter.entries) HudChip(selClip?.filter == f, { edit("filter ${f.label}") { Ops.filter(it, sel, f, selClip?.filterAmount ?: 1f) } }, { Text(f.label) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HudBtn("apply to all clips") { selClip?.let { c -> edit("filter all") { Ops.filter(it, null, c.filter, c.filterAmount) } } }
                    for (a in listOf(0.5f, 1f)) HudChip(selClip?.filterAmount == a, { selClip?.let { c -> edit("strength ${(a * 100).toInt()}%") { Ops.filter(it, c.id, c.filter, a) } } }, { Text("${(a * 100).toInt()}%") })
                }
                HudLabel("LUT (.cube 3D)")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HudBtn("import .cube") { addLut.launch(arrayOf("*/*")) }
                    if (selClip?.lut != null) HudBtn("remove LUT", kind = HudKind.Ghost) { edit("remove LUT") { Ops.lut(it, sel, null) } }
                }
                HudLabel("crop")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((label, r) in listOf("full" to CropRect(), "centre 9:16" to CropRect(0.34f, 0f, 0.66f, 1f), "centre square" to CropRect(0.22f, 0f, 0.78f, 1f), "top half" to CropRect(0f, 0f, 1f, 0.5f), "zoom 80%" to CropRect(0.1f, 0.1f, 0.9f, 0.9f)))
                        HudChip(selClip?.crop == r, { selClip?.let { c -> edit("crop $label") { Ops.crop(it, c.id, r) } } }, { Text(label) })
                }
                HudLabel("stickers / logos (PNG, JPG)")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HudBtn("+ image at ▲") { addSticker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    if (p.overlays.isNotEmpty()) HudBtn("remove last", kind = HudKind.Ghost) { edit("remove sticker") { Ops.removeOverlay(it, p.overlays.last().id) } }
                }
            }
            "text" -> HudFrame(Modifier.fillMaxWidth()) {
                var text by remember { mutableStateOf("") }
                var style by remember { mutableStateOf(TextStyle.LABEL) }
                HudField("text at ▲ (3 s)", text, { text = it.take(80) })
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (s in TextStyle.entries) HudChip(style == s, { style = s }, { Text(s.name.lowercase()) })
                    HudBtn("add", kind = HudKind.White, enabled = text.isNotBlank()) {
                        val (y, size) = when (style) { TextStyle.TITLE -> 0.75f to 66; TextStyle.CAPTION -> -0.62f to 52; TextStyle.LABEL -> -0.7f to 48 }
                        edit("add text") { Ops.addText(it, TextItem(Ops.newId("t"), text.trim(), playhead, (playhead + 3_000), y = y, sizePx = size, style = style)) }; text = ""
                    }
                }
                Gap(6.dp)
                HudLabel("auto-captions (offline speech to text)")
                val ready = Speech.files(ctx).ready
                if (!ready) HudWarn("Needs the speech model: CONFIG → Voice → download (38 MB).")
                HudBtn(if (busy) "listening to the clips…" else "make captions", kind = HudKind.Red, enabled = ready && !busy) {
                    busy = true
                    scope.launch {
                        val words = withContext(Dispatchers.IO) { env.transcribe(p) }
                        busy = false
                        if (words == null) msg = "speech model missing"
                        else {
                            val items = Captions.place(p, words)
                            if (items.isEmpty()) msg = "no speech heard" else edit("${items.size} captions") { Ops.captions(it, items) }
                        }
                    }
                }
                val st = p.texts.firstOrNull { it.id == selText }
                if (st != null) {
                    Gap(6.dp)
                    HudLabel("selected: \"${st.text.take(30)}\" ${dur(st.startMs)}–${dur(st.endMs)}")
                    var edited by remember(st.id) { mutableStateOf(st.text) }
                    HudField("edit", edited, { edited = it.take(80) })
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HudBtn("save") { edit("edit text") { Ops.editText(it, st.id, edited) } }
                        HudBtn("start to ▲") { edit("text start") { Ops.moveText(it, st.id, playhead, st.endMs) } }
                        HudBtn("end to ▲") { edit("text end") { Ops.moveText(it, st.id, st.startMs, playhead) } }
                        HudBtn("up") { edit("text up") { q -> q.copy(texts = q.texts.map { if (it.id == st.id) it.copy(y = (it.y + 0.15f).coerceAtMost(0.9f)) else it }) } }
                        HudBtn("down") { edit("text down") { q -> q.copy(texts = q.texts.map { if (it.id == st.id) it.copy(y = (it.y - 0.15f).coerceAtLeast(-0.9f)) else it }) } }
                        HudBtn("delete", kind = HudKind.Ghost) { edit("delete text") { Ops.removeText(it, st.id) }; selText = null }
                    }
                }
                if (p.texts.any { it.style == TextStyle.CAPTION }) HudBtn("remove all captions", kind = HudKind.Ghost) { edit("remove captions") { Ops.captions(it, emptyList()) } }
            }
            "audio" -> HudFrame(Modifier.fillMaxWidth()) {
                HudBtn("+ music / voice-over", kind = HudKind.White) { addMusic.launch(arrayOf("audio/*")) }
                for (a in p.audio) {
                    HudLogLine("♪ ${File(a.src).name.take(30)} · ${dur(a.srcDurMs)} · ${(a.volume * 100).toInt()}%${if (a.loop) " · loops" else ""}")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (v in listOf(0.3f, 0.6f, 1f)) HudChip(a.volume == v, { edit("music ${(v * 100).toInt()}%") { Ops.audioVolume(it, a.id, v) } }, { Text("${(v * 100).toInt()}%") })
                        HudChip(a.loop, { edit("loop") { q -> q.copy(audio = q.audio.map { if (it.id == a.id) it.copy(loop = !a.loop) else it }) } }, { Text("loop") })
                        HudBtn("remove", kind = HudKind.Ghost) { edit("remove music") { Ops.removeAudio(it, a.id) } }
                    }
                }
                HudToggleRow("duck under speech", "Music drops to ${(p.duckTo * 100).toInt()}% while captions are on screen.", p.audio.any { it.duck }) { on -> edit(if (on) "duck on" else "duck off") { Ops.duck(it, on) } }
                if (p.audio.any { it.duck } && p.texts.none { it.style == TextStyle.CAPTION }) HudWarn("Ducking follows captions: make captions first (text tab).", Hud.Soft)
            }
            "project" -> HudFrame(Modifier.fillMaxWidth()) {
                var name by remember { mutableStateOf(p.name) }
                HudField("name", name, { name = it.take(40) })
                HudBtn("rename") { edit("rename") { Ops.rename(it, name) } }
                HudLabel("aspect")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (a in Aspect.entries) HudChip(p.aspect == a, { edit("aspect ${a.label}") { Ops.aspect(it, a) } }, { Text(a.label) })
                }
                HudLogLine("Video is fitted inside the frame; use crop or a zoom keyframe to fill it.", color = Hud.Muted)
            }
            "export" -> HudFrame(Modifier.fillMaxWidth(), red = true) {
                HudLabel("quality")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (h in listOf(720, 1080)) HudChip(p.height == h, { edit("${h}p") { Ops.export(it, h, it.fps) } }, { Text("${h}p") })
                    for (f in listOf(30, 60)) HudChip(p.fps == f, { edit("${f} fps") { Ops.export(it, it.height, f) } }, { Text("$f fps") })
                }
                val (w, h) = Timeline.outputSize(p.aspect, p.height)
                HudLogLine("${w}x$h · ${p.fps} fps · ${dur(total)}. 60 fps only if the source was filmed at 60.", color = Hud.Muted)
                if (progress >= 0) HudLogLine("exporting… $progress%", color = Hud.RedText)
                HudBtn(if (progress >= 0) "exporting…" else "export to Movies/Loki", kind = HudKind.Red, enabled = progress < 0 && p.clips.isNotEmpty()) {
                    progress = 0; player?.release(); player = null; playing = false
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { env.export(p) { v -> progress = v } }
                        progress = -1
                        msg = if (r.startsWith("!")) "export failed: ${r.drop(1)}" else "saved $r"
                        com.loki.agent.agent.Agent.log(ctx).add("editor", "${p.name}: $msg")
                    }
                }
            }
        }
    }
}
