package com.loki.agent.editor

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One item in the exported main sequence: a piece of one clip played at one constant speed.
 * Ramps become several pieces, so the exporter never depends on how Media3 numbers timestamps
 * inside a clipped item. [clipOutAt] = where the piece starts inside the clip's output, [timelineAt] = on the timeline.
 */
data class Piece(val clip: Int, val srcFrom: Long, val srcTo: Long, val speed: Float, val clipOutAt: Long, val timelineAt: Long) {
    val outMs get() = ((srcTo - srcFrom) / speed).toLong()
}

/** A piece of a music file at one volume. Played back to back they cover the timeline from 0. */
data class MusicPiece(val fileFrom: Long, val fileTo: Long, val volume: Float)

object ExportPlan {
    /** Ramp speeds closer than this are merged at export, to keep the item count sane. */
    const val SPEED_TOLERANCE = 0.12f
    const val MIN_PIECE_MS = 120L

    fun pieces(p: Project): List<Piece> {
        val out = mutableListOf<Piece>()
        val starts = Timeline.starts(p)
        p.clips.forEachIndexed { i, c ->
            // merge the 200 ms ramp steps into coarser pieces
            val merged = mutableListOf<SpeedSeg>()
            for (s in Timeline.segments(c)) {
                val last = merged.lastOrNull()
                if (last != null && (abs(last.speed - s.speed) < SPEED_TOLERANCE || s.srcEnd - s.srcStart < MIN_PIECE_MS || last.srcEnd - last.srcStart < MIN_PIECE_MS)) {
                    val len1 = last.srcEnd - last.srcStart; val len2 = s.srcEnd - s.srcStart
                    merged[merged.size - 1] = SpeedSeg(last.srcStart, s.srcEnd, (last.speed * len1 + s.speed * len2) / (len1 + len2))
                } else merged += s
            }
            var clipOut = 0L
            for (s in merged) {
                val piece = Piece(i, c.inMs + s.srcStart, c.inMs + s.srcEnd, s.speed, clipOut, starts[i] + clipOut)
                out += piece
                clipOut += piece.outMs
            }
        }
        return out
    }

    /** Length of the exported video (pieces round down a little vs. the editor's timeline). */
    fun outMs(p: Project) = pieces(p).sumOf { it.outMs }

    /**
     * Volume over the timeline for one music item: silent before [AudioItem.startMs], ducked under speech,
     * stepped fades in and out. Returned as (start, end, volume) from 0 to the end of the music on the timeline.
     */
    fun envelope(a: AudioItem, speech: List<LongRange>, duckTo: Float, end: Long): List<Triple<Long, Long, Float>> {
        val body = Timeline.duckSegments(a, speech, duckTo, end)
        if (body.isEmpty()) return emptyList()
        val out = mutableListOf<Triple<Long, Long, Float>>()
        if (a.startMs > 0) out += Triple(0L, a.startMs, 0f)
        val bodyStart = body.first().first; val bodyEnd = body.last().second
        val fade = min(a.fadeMs, (bodyEnd - bodyStart) / 3)
        val steps = 4
        // cut body pieces at the fade step boundaries and scale them
        val cuts = sortedSetOf<Long>()
        body.forEach { cuts += it.first; cuts += it.second }
        if (fade >= 100) for (k in 1 until steps) { cuts += bodyStart + fade * k / steps; cuts += bodyEnd - fade * k / steps }
        cuts += bodyStart + fade; cuts += bodyEnd - fade
        val list = cuts.filter { it in bodyStart..bodyEnd }.toList()
        for (k in 0 until list.size - 1) {
            val s = list[k]; val e = list[k + 1]
            if (e - s < 1) continue
            val base = body.first { it.first <= s && s < it.second }.third
            val mid = (s + e) / 2
            val f = if (fade < 100) 1f else min(1f, min(((mid - bodyStart) * steps / fade + 1).toFloat() / steps, ((bodyEnd - mid) * steps / fade + 1).toFloat() / steps))
            val v = base * f
            val last = out.lastOrNull()
            if (last != null && last.second == s && abs(last.third - v) < 1e-4f) out[out.size - 1] = last.copy(second = e) else out += Triple(s, e, v)
        }
        return out
    }

    /** Envelope -> pieces of the file, wrapping round when [AudioItem.loop]. The silent lead-in reuses the file at volume 0. */
    fun music(a: AudioItem, speech: List<LongRange>, duckTo: Float, end: Long): List<MusicPiece> {
        val len = a.outMs - a.inMs
        if (len < 200) return emptyList()
        val out = mutableListOf<MusicPiece>()
        for ((s, e, v) in envelope(a, speech, duckTo, end)) {
            var t = s
            while (t < e) {
                // file position for timeline t (lead-in plays from the file start, muted)
                val rel = if (t < a.startMs) t else t - a.startMs
                val pos = rel % len
                val take = min(e - t, len - pos)
                if (take >= 20) out += MusicPiece(a.inMs + pos, a.inMs + pos + take, v)
                t += max(take, 1)
            }
        }
        return out
    }
}
