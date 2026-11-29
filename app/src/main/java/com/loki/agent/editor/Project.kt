package com.loki.agent.editor

import org.json.JSONArray
import org.json.JSONObject

enum class Aspect(val w: Int, val h: Int, val label: String) {
    R9_16(9, 16, "9:16"), R1_1(1, 1, "1:1"), R16_9(16, 9, "16:9"), R4_5(4, 5, "4:5");
    companion object { fun find(s: String?) = entries.firstOrNull { it.label == s?.trim() || it.name.equals(s?.trim(), true) } }
}

enum class Transition(val label: String) { NONE("cut"), FADE("fade"), WHITE("white flash"), ZOOM("zoom punch") }

enum class Filter(val label: String) { NONE("none"), MONO("mono"), SEPIA("sepia"), WARM("warm"), COOL("cool"), VIVID("vivid"), FADED("faded"), NOIR("noir") }

enum class TextStyle { TITLE, CAPTION, LABEL }

/** Keyframe on a clip or text, [t] in ms from the item's start on the timeline. x/y are -1..1 (centre 0), scale 1 = fit. */
data class Key(val t: Long, val x: Float = 0f, val y: Float = 0f, val scale: Float = 1f, val rot: Float = 0f)

/** Speed ramp point: at [t] ms into the source part (from inMs), play at [speed]. Speeds in between are blended. */
data class SpeedPoint(val t: Long, val speed: Float)

/** Crop in fractions of the frame (0..1), kept before scaling to the output aspect. */
data class CropRect(val l: Float = 0f, val t: Float = 0f, val r: Float = 1f, val b: Float = 1f) {
    val isFull get() = l <= 0f && t <= 0f && r >= 1f && b >= 1f
    fun valid() = r - l >= 0.05f && b - t >= 0.05f && l >= 0f && t >= 0f && r <= 1f && b <= 1f
}

data class Clip(
    val id: String,
    val src: String,
    val srcDurMs: Long,
    val inMs: Long = 0,
    val outMs: Long = srcDurMs,
    val speed: Float = 1f,
    val ramp: List<SpeedPoint> = emptyList(),
    val volume: Float = 1f,
    val mute: Boolean = false,
    val transition: Transition = Transition.NONE,   // into this clip from the one before
    val transitionMs: Long = 400,
    val filter: Filter = Filter.NONE,
    val filterAmount: Float = 1f,
    val lut: String? = null,
    val crop: CropRect = CropRect(),
    val keys: List<Key> = emptyList(),
    val isImage: Boolean = false,
) { val srcLenMs get() = outMs - inMs }

data class TextItem(
    val id: String, val text: String, val startMs: Long, val endMs: Long,
    val x: Float = 0f, val y: Float = -0.7f, val sizePx: Int = 56,
    val color: Int = 0xFFFFFFFF.toInt(), val bg: Int = 0xB0000000.toInt(),
    val style: TextStyle = TextStyle.LABEL, val keys: List<Key> = emptyList(),
)

/** Picture or video on top of the main track. */
data class Overlay(
    val id: String, val src: String, val isVideo: Boolean, val startMs: Long, val endMs: Long,
    val x: Float = 0.55f, val y: Float = 0.55f, val scale: Float = 0.35f, val opacity: Float = 1f,
    val inMs: Long = 0, val keys: List<Key> = emptyList(),
)

/** Music or voice-over. [startMs] on the timeline, [inMs]/[outMs] in the file. [duck] = lower it under speech. */
data class AudioItem(
    val id: String, val src: String, val srcDurMs: Long, val startMs: Long = 0, val inMs: Long = 0,
    val outMs: Long = srcDurMs, val volume: Float = 0.8f, val duck: Boolean = true, val loop: Boolean = true,
    val fadeMs: Long = 800,
)

data class Project(
    val id: String,
    val name: String,
    val aspect: Aspect = Aspect.R9_16,
    val height: Int = 1080,                // long side is capped at 1920
    val fps: Int = 30,
    val clips: List<Clip> = emptyList(),
    val texts: List<TextItem> = emptyList(),
    val overlays: List<Overlay> = emptyList(),
    val audio: List<AudioItem> = emptyList(),
    val duckTo: Float = 0.25f,
    val created: Long = 0,
    val updated: Long = 0,
) {
    companion object { const val VERSION = 1 }
}

/** Project <-> JSON. Unknown fields are ignored and missing ones get defaults, so old files still open. */
object ProjectCodec {
    private fun keys(a: List<Key>) = JSONArray().apply { a.forEach { put(JSONObject().put("t", it.t).put("x", it.x.toDouble()).put("y", it.y.toDouble()).put("s", it.scale.toDouble()).put("r", it.rot.toDouble())) } }
    private fun keys(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it).let { o -> Key(o.getLong("t"), o.optDouble("x", 0.0).toFloat(), o.optDouble("y", 0.0).toFloat(), o.optDouble("s", 1.0).toFloat(), o.optDouble("r", 0.0).toFloat()) } }
    private inline fun <T> list(a: JSONArray?, f: (JSONObject) -> T) = (0 until (a?.length() ?: 0)).map { f(a!!.getJSONObject(it)) }
    private fun f(o: JSONObject, k: String, d: Float) = o.optDouble(k, d.toDouble()).toFloat()

    fun encode(p: Project): String = JSONObject()
        .put("v", Project.VERSION).put("id", p.id).put("name", p.name).put("aspect", p.aspect.name).put("height", p.height).put("fps", p.fps)
        .put("duckTo", p.duckTo.toDouble()).put("created", p.created).put("updated", p.updated)
        .put("clips", JSONArray().apply { p.clips.forEach { c -> put(JSONObject()
            .put("id", c.id).put("src", c.src).put("srcDur", c.srcDurMs).put("in", c.inMs).put("out", c.outMs).put("speed", c.speed.toDouble())
            .put("ramp", JSONArray().apply { c.ramp.forEach { put(JSONObject().put("t", it.t).put("s", it.speed.toDouble())) } })
            .put("vol", c.volume.toDouble()).put("mute", c.mute).put("tr", c.transition.name).put("trMs", c.transitionMs)
            .put("filter", c.filter.name).put("fAmt", c.filterAmount.toDouble()).put("lut", c.lut ?: "")
            .put("crop", JSONArray(listOf(c.crop.l, c.crop.t, c.crop.r, c.crop.b).map { it.toDouble() })).put("keys", keys(c.keys)).put("img", c.isImage)) } })
        .put("texts", JSONArray().apply { p.texts.forEach { t -> put(JSONObject().put("id", t.id).put("text", t.text).put("s", t.startMs).put("e", t.endMs)
            .put("x", t.x.toDouble()).put("y", t.y.toDouble()).put("size", t.sizePx).put("color", t.color).put("bg", t.bg).put("style", t.style.name).put("keys", keys(t.keys))) } })
        .put("overlays", JSONArray().apply { p.overlays.forEach { o -> put(JSONObject().put("id", o.id).put("src", o.src).put("video", o.isVideo).put("s", o.startMs).put("e", o.endMs)
            .put("x", o.x.toDouble()).put("y", o.y.toDouble()).put("scale", o.scale.toDouble()).put("op", o.opacity.toDouble()).put("in", o.inMs).put("keys", keys(o.keys))) } })
        .put("audio", JSONArray().apply { p.audio.forEach { a -> put(JSONObject().put("id", a.id).put("src", a.src).put("srcDur", a.srcDurMs).put("s", a.startMs).put("in", a.inMs)
            .put("out", a.outMs).put("vol", a.volume.toDouble()).put("duck", a.duck).put("loop", a.loop).put("fade", a.fadeMs)) } })
        .toString(1)

    fun decode(s: String): Project {
        val o = JSONObject(s)
        return Project(
            id = o.getString("id"), name = o.optString("name", "Untitled"), aspect = Aspect.find(o.optString("aspect")) ?: Aspect.R9_16,
            height = o.optInt("height", 1080), fps = o.optInt("fps", 30), duckTo = f(o, "duckTo", 0.25f),
            created = o.optLong("created"), updated = o.optLong("updated"),
            clips = list(o.optJSONArray("clips")) { c ->
                val cr = c.optJSONArray("crop")
                Clip(c.getString("id"), c.getString("src"), c.getLong("srcDur"), c.optLong("in"), c.optLong("out", c.getLong("srcDur")), f(c, "speed", 1f),
                    list(c.optJSONArray("ramp")) { SpeedPoint(it.getLong("t"), it.getDouble("s").toFloat()) }, f(c, "vol", 1f), c.optBoolean("mute"),
                    runCatching { Transition.valueOf(c.optString("tr")) }.getOrDefault(Transition.NONE), c.optLong("trMs", 400),
                    runCatching { Filter.valueOf(c.optString("filter")) }.getOrDefault(Filter.NONE), f(c, "fAmt", 1f), c.optString("lut").ifBlank { null },
                    if (cr != null && cr.length() == 4) CropRect(cr.getDouble(0).toFloat(), cr.getDouble(1).toFloat(), cr.getDouble(2).toFloat(), cr.getDouble(3).toFloat()) else CropRect(),
                    keys(c.optJSONArray("keys")), c.optBoolean("img"))
            },
            texts = list(o.optJSONArray("texts")) { t ->
                TextItem(t.getString("id"), t.getString("text"), t.getLong("s"), t.getLong("e"), f(t, "x", 0f), f(t, "y", -0.7f), t.optInt("size", 56),
                    t.optInt("color", 0xFFFFFFFF.toInt()), t.optInt("bg", 0xB0000000.toInt()), runCatching { TextStyle.valueOf(t.optString("style")) }.getOrDefault(TextStyle.LABEL), keys(t.optJSONArray("keys")))
            },
            overlays = list(o.optJSONArray("overlays")) { v ->
                Overlay(v.getString("id"), v.getString("src"), v.optBoolean("video"), v.getLong("s"), v.getLong("e"), f(v, "x", 0.55f), f(v, "y", 0.55f), f(v, "scale", 0.35f), f(v, "op", 1f), v.optLong("in"), keys(v.optJSONArray("keys")))
            },
            audio = list(o.optJSONArray("audio")) { a ->
                AudioItem(a.getString("id"), a.getString("src"), a.getLong("srcDur"), a.optLong("s"), a.optLong("in"), a.optLong("out", a.getLong("srcDur")), f(a, "vol", 0.8f),
                    a.optBoolean("duck", true), a.optBoolean("loop", true), a.optLong("fade", 800))
            },
        )
    }
}
