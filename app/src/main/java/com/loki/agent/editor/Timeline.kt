package com.loki.agent.editor

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** A constant-speed piece of a clip: source ms [srcStart, srcEnd) (relative to inMs) at [speed]. */
data class SpeedSeg(val srcStart: Long, val srcEnd: Long, val speed: Float) { val outMs get() = ((srcEnd - srcStart) / speed).roundToLong() }

/** Timeline maths. Clips play one after another; transitions dip through a colour, so clips never overlap. */
object Timeline {
    const val RAMP_STEP_MS = 200L
    const val MIN_CLIP_MS = 100L
    const val MIN_SPEED = 0.1f
    const val MAX_SPEED = 8f

    /** Speed pieces for a clip. A ramp is blended linearly between its points and cut into ~200 ms steps. */
    fun segments(c: Clip): List<SpeedSeg> {
        val len = c.srcLenMs
        if (len <= 0) return emptyList()
        if (c.ramp.size < 2) return listOf(SpeedSeg(0, len, c.speed.coerceIn(MIN_SPEED, MAX_SPEED)))
        val pts = c.ramp.sortedBy { it.t }.map { it.copy(t = it.t.coerceIn(0, len), speed = it.speed.coerceIn(MIN_SPEED, MAX_SPEED)) }
        fun at(t: Long): Float {
            if (t <= pts.first().t) return pts.first().speed
            if (t >= pts.last().t) return pts.last().speed
            val i = pts.indexOfLast { it.t <= t }
            val a = pts[i]; val b = pts[i + 1]
            if (b.t == a.t) return b.speed
            return a.speed + (b.speed - a.speed) * (t - a.t) / (b.t - a.t).toFloat()
        }
        val out = mutableListOf<SpeedSeg>()
        var s = 0L
        while (s < len) {
            val e = min(len, s + RAMP_STEP_MS)
            val sp = at((s + e) / 2)
            val last = out.lastOrNull()
            if (last != null && abs(last.speed - sp) < 0.01f) out[out.size - 1] = last.copy(srcEnd = e) else out += SpeedSeg(s, e, sp)
            s = e
        }
        return out
    }

    fun clipOutMs(c: Clip): Long = segments(c).sumOf { it.outMs }

    fun starts(p: Project): List<Long> {
        var t = 0L
        return p.clips.map { c -> t.also { t += clipOutMs(c) } }
    }

    fun totalMs(p: Project): Long = p.clips.sumOf { clipOutMs(it) }

    /** Which clip is at timeline [t], and how far into its output. */
    fun locate(p: Project, t: Long): Pair<Int, Long>? {
        var start = 0L
        for ((i, c) in p.clips.withIndex()) {
            val d = clipOutMs(c)
            if (t < start + d) return i to max(0, t - start)
            start += d
        }
        return null
    }

    /** Output ms inside a clip -> source ms relative to inMs. */
    fun outToSrc(c: Clip, outMs: Long): Long {
        var o = 0L
        for (s in segments(c)) {
            if (outMs < o + s.outMs) return s.srcStart + ((outMs - o) * s.speed).roundToLong()
            o += s.outMs
        }
        return c.srcLenMs
    }

    /** Source ms (relative to inMs) -> output ms inside a clip. */
    fun srcToOut(c: Clip, srcMs: Long): Long {
        var o = 0L
        for (s in segments(c)) {
            if (srcMs < s.srcEnd) return o + ((max(srcMs, s.srcStart) - s.srcStart) / s.speed).roundToLong()
            o += s.outMs
        }
        return o
    }

    /** Linear blend between keyframes (by time). Empty = identity. */
    fun keyAt(keys: List<Key>, t: Long): Key {
        if (keys.isEmpty()) return Key(t)
        val k = keys.sortedBy { it.t }
        if (t <= k.first().t) return k.first().copy(t = t)
        if (t >= k.last().t) return k.last().copy(t = t)
        val i = k.indexOfLast { it.t <= t }
        val a = k[i]; val b = k[i + 1]
        val f = if (b.t == a.t) 1f else (t - a.t) / (b.t - a.t).toFloat()
        // ease in-out so moves don't start and stop with a jerk
        val e = f * f * (3 - 2 * f)
        fun l(x: Float, y: Float) = x + (y - x) * e
        return Key(t, l(a.x, b.x), l(a.y, b.y), l(a.scale, b.scale), l(a.rot, b.rot))
    }

    /** Brightness factor (0..1) for a fade at the start of a clip: 0 at its first frame, 1 after [ms]. */
    fun fadeIn(tInClip: Long, ms: Long): Float = if (ms <= 0) 1f else (tInClip / ms.toFloat()).coerceIn(0f, 1f)

    /** Even output size for an aspect with the short side = [height] (720/1080), long side capped at 1920. */
    fun outputSize(a: Aspect, height: Int): Pair<Int, Int> {
        val short = height.coerceIn(360, 1080)
        var w: Double; var h: Double
        if (a.w <= a.h) { w = short.toDouble(); h = short * a.h / a.w.toDouble() } else { h = short.toDouble(); w = short * a.w / a.h.toDouble() }
        val longCap = 1920.0
        val big = max(w, h)
        if (big > longCap) { w = w * longCap / big; h = h * longCap / big }
        fun even(x: Double) = (x.toInt() / 2) * 2
        return even(w) to even(h)
    }

    /**
     * Music volume over time: [AudioItem.volume], dropped to volume * duckTo while someone is talking
     * ([speech] = timeline ranges, from captions), with 150 ms of slack each side so words aren't clipped.
     * Returns (startMs, endMs, volume) covering the item's span on the timeline.
     */
    fun duckSegments(a: AudioItem, speech: List<LongRange>, duckTo: Float, timelineEnd: Long): List<Triple<Long, Long, Float>> {
        val start = a.startMs
        val end = if (a.loop) timelineEnd else min(timelineEnd, a.startMs + (a.outMs - a.inMs))
        if (end <= start) return emptyList()
        if (!a.duck || speech.isEmpty()) return listOf(Triple(start, end, a.volume))
        val pad = 150L
        val merged = mutableListOf<LongRange>()
        for (r in speech.map { (it.first - pad).coerceAtLeast(start)..(it.last + pad).coerceAtMost(end) }.filter { it.last > it.first }.sortedBy { it.first }) {
            val l = merged.lastOrNull()
            if (l != null && r.first <= l.last) merged[merged.size - 1] = l.first..max(l.last, r.last) else merged += r
        }
        val out = mutableListOf<Triple<Long, Long, Float>>()
        var t = start
        for (r in merged) {
            if (r.first > t) out += Triple(t, r.first, a.volume)
            out += Triple(max(t, r.first), r.last, a.volume * duckTo)
            t = r.last
        }
        if (t < end) out += Triple(t, end, a.volume)
        return out.filter { it.second - it.first >= 20 }
    }

    /** Speech ranges for ducking: caption texts on the timeline. */
    fun speech(p: Project): List<LongRange> = p.texts.filter { it.style == TextStyle.CAPTION }.map { it.startMs..it.endMs }
}
