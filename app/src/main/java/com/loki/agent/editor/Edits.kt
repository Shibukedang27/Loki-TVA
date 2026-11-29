package com.loki.agent.editor

import kotlin.math.max

/** Every change to a project. Pure: each takes a project and returns a new one (or the same one if it doesn't apply). */
object Ops {
    private var seq = 0L
    fun newId(prefix: String) = "$prefix${System.nanoTime().toString(36)}${(seq++).toString(36)}"

    private fun Project.mapClip(id: String, f: (Clip) -> Clip) = copy(clips = clips.map { if (it.id == id) f(it) else it })
    private fun Project.mapText(id: String, f: (TextItem) -> TextItem) = copy(texts = texts.map { if (it.id == id) f(it) else it })

    fun addClip(p: Project, c: Clip, at: Int = p.clips.size) = p.copy(clips = p.clips.toMutableList().apply { add(at.coerceIn(0, size), c) })
    fun removeClip(p: Project, id: String) = p.copy(clips = p.clips.filter { it.id != id })

    /** Splits the clip under timeline [t] into two. Nothing happens within 100 ms of either end. */
    fun split(p: Project, t: Long): Project {
        val (i, off) = Timeline.locate(p, t) ?: return p
        val c = p.clips[i]
        val src = Timeline.outToSrc(c, off)
        if (src < Timeline.MIN_CLIP_MS || c.srcLenMs - src < Timeline.MIN_CLIP_MS) return p
        val cut = c.inMs + src
        // ramp points and keyframes go to the half they belong to
        val a = c.copy(outMs = cut, ramp = c.ramp.filter { it.t <= src }, keys = c.keys.filter { it.t <= off })
        val b = c.copy(id = newId("c"), inMs = cut, transition = Transition.NONE,
            ramp = c.ramp.filter { it.t >= src }.map { it.copy(t = it.t - src) },
            keys = c.keys.filter { it.t >= off }.map { it.copy(t = it.t - off) })
        return p.copy(clips = p.clips.toMutableList().apply { set(i, a); add(i + 1, b) })
    }

    /** Sets in/out points (source ms), kept inside the file and at least 100 ms long. */
    fun trim(p: Project, id: String, inMs: Long, outMs: Long) = p.mapClip(id) { c ->
        val i = inMs.coerceIn(0, max(0, c.srcDurMs - Timeline.MIN_CLIP_MS))
        val o = outMs.coerceIn(i + Timeline.MIN_CLIP_MS, c.srcDurMs)
        c.copy(inMs = i, outMs = o)
    }

    fun move(p: Project, id: String, to: Int): Project {
        val from = p.clips.indexOfFirst { it.id == id }
        if (from < 0) return p
        val l = p.clips.toMutableList(); val c = l.removeAt(from); l.add(to.coerceIn(0, l.size), c)
        return p.copy(clips = l)
    }

    fun speed(p: Project, id: String, s: Float) = p.mapClip(id) { it.copy(speed = s.coerceIn(Timeline.MIN_SPEED, Timeline.MAX_SPEED), ramp = emptyList()) }
    fun ramp(p: Project, id: String, preset: RampPreset) = p.mapClip(id) { it.copy(ramp = preset.points(it.srcLenMs)) }
    fun transition(p: Project, id: String, t: Transition, ms: Long = 400) = p.mapClip(id) { it.copy(transition = t, transitionMs = ms.coerceIn(100, 2000)) }
    fun filter(p: Project, id: String?, f: Filter, amount: Float = 1f) = p.copy(clips = p.clips.map { if (id == null || it.id == id) it.copy(filter = f, filterAmount = amount.coerceIn(0f, 1f)) else it })
    fun lut(p: Project, id: String?, path: String?) = p.copy(clips = p.clips.map { if (id == null || it.id == id) it.copy(lut = path) else it })
    fun crop(p: Project, id: String, r: CropRect) = if (!r.valid()) p else p.mapClip(id) { it.copy(crop = r) }
    fun volume(p: Project, id: String, v: Float, mute: Boolean = false) = p.mapClip(id) { it.copy(volume = v.coerceIn(0f, 2f), mute = mute) }
    fun aspect(p: Project, a: Aspect) = p.copy(aspect = a)
    fun export(p: Project, height: Int, fps: Int) = p.copy(height = if (height >= 1080) 1080 else 720, fps = if (fps >= 60) 60 else 30)
    fun rename(p: Project, n: String) = p.copy(name = n.trim().take(40).ifEmpty { p.name })

    /** Keyframe on a clip at timeline [t] (replaces one within 50 ms). */
    fun key(p: Project, t: Long, k: Key): Project {
        val (i, off) = Timeline.locate(p, t) ?: return p
        val c = p.clips[i]
        return p.mapClip(c.id) { it.copy(keys = (it.keys.filter { x -> kotlin.math.abs(x.t - off) > 50 } + k.copy(t = off)).sortedBy { x -> x.t }) }
    }
    fun clearKeys(p: Project, id: String) = p.mapClip(id) { it.copy(keys = emptyList()) }

    fun addText(p: Project, t: TextItem) = p.copy(texts = p.texts + t)
    fun editText(p: Project, id: String, text: String) = p.mapText(id) { it.copy(text = text) }
    fun moveText(p: Project, id: String, start: Long, end: Long) = p.mapText(id) { it.copy(startMs = max(0, start), endMs = max(start + 200, end)) }
    fun removeText(p: Project, id: String) = p.copy(texts = p.texts.filter { it.id != id })
    /** Replaces old captions with new ones (other texts stay). */
    fun captions(p: Project, items: List<TextItem>) = p.copy(texts = p.texts.filter { it.style != TextStyle.CAPTION } + items)

    fun addAudio(p: Project, a: AudioItem) = p.copy(audio = p.audio + a)
    fun removeAudio(p: Project, id: String) = p.copy(audio = p.audio.filter { it.id != id })
    fun duck(p: Project, on: Boolean, to: Float = p.duckTo) = p.copy(audio = p.audio.map { it.copy(duck = on) }, duckTo = to.coerceIn(0f, 1f))
    fun audioVolume(p: Project, id: String, v: Float) = p.copy(audio = p.audio.map { if (it.id == id) it.copy(volume = v.coerceIn(0f, 1.5f)) else it })

    fun addOverlay(p: Project, o: Overlay) = p.copy(overlays = p.overlays + o)
    fun removeOverlay(p: Project, id: String) = p.copy(overlays = p.overlays.filter { it.id != id })
}

enum class RampPreset(val label: String) {
    MONTAGE("montage 1→3→1"), HERO("slow-mo hit 1→0.4→1"), BUILD("build up 0.5→2"), SLOW_END("ease out 1→0.5");

    fun points(len: Long): List<SpeedPoint> = when (this) {
        MONTAGE -> listOf(SpeedPoint(0, 1f), SpeedPoint(len * 3 / 10, 3f), SpeedPoint(len * 7 / 10, 3f), SpeedPoint(len, 1f))
        HERO -> listOf(SpeedPoint(0, 1f), SpeedPoint(len * 4 / 10, 0.4f), SpeedPoint(len * 6 / 10, 0.4f), SpeedPoint(len, 1f))
        BUILD -> listOf(SpeedPoint(0, 0.5f), SpeedPoint(len, 2f))
        SLOW_END -> listOf(SpeedPoint(0, 1f), SpeedPoint(len * 6 / 10, 1f), SpeedPoint(len, 0.5f))
    }
}

/** Undo / redo by keeping whole project snapshots (they're small). */
class Editor(start: Project, private val limit: Int = 100) {
    var project: Project = start; private set
    private val undo = ArrayDeque<Pair<String, Project>>()
    private val redo = ArrayDeque<Pair<String, Project>>()
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()
    val undoLabel get() = undo.lastOrNull()?.first
    val redoLabel get() = redo.lastOrNull()?.first

    /** Applies [op]; returns false (and records nothing) when it changed nothing. */
    fun apply(label: String, op: (Project) -> Project): Boolean {
        val next = op(project)
        if (next == project) return false
        undo.addLast(label to project)
        if (undo.size > limit) undo.removeFirst()
        redo.clear()
        project = next
        return true
    }

    fun undo(): String? {
        val (label, prev) = undo.removeLastOrNull() ?: return null
        redo.addLast(label to project); project = prev; return label
    }

    fun redo(): String? {
        val (label, next) = redo.removeLastOrNull() ?: return null
        undo.addLast(label to project); project = next; return label
    }
}
