package com.loki.agent.game

/**
 * How a recorded session becomes a short. Pure maths here; Media3 Transformer applies it on the phone.
 * [activity] = one score per second of footage (0 = nothing changed on screen, 1 = lots), measured while recording.
 */
data class EditConfig(
    val minMs: Long = 30_000,
    val maxMs: Long = 60_000,
    val width: Int = 1080,
    val height: Int = 1920,
    val idleBelow: Float = 0.06f,
    val fastBelow: Float = 0.20f,
    val rampSpeed: Float = 2.0f,
    val minIdleRunSec: Int = 2,
    val title: String = "",
    val titleMs: Long = 2_000,
)

data class Clip(val startMs: Long, val endMs: Long, val speed: Float) {
    val outMs: Long get() = ((endMs - startMs) / speed).toLong()
}

data class Caption(val atMs: Long, val text: String)

data class EditPlan(val clips: List<Clip>, val captions: List<Caption>, val title: String, val width: Int, val height: Int) {
    val outMs: Long get() = clips.sumOf { it.outMs }
    val ok: Boolean get() = clips.isNotEmpty()
}

object AutoEdit {
    /**
     * 1. drop idle stretches (score under idleBelow for at least minIdleRunSec seconds),
     * 2. speed up calm parts (under fastBelow) by rampSpeed,
     * 3. if it's still longer than maxMs, keep the busiest windows,
     * 4. captions from what the bot did ([events] = ms in the recording -> text), moved onto the output timeline.
     */
    fun plan(activity: List<Float>, events: List<Caption>, cfg: EditConfig = EditConfig()): EditPlan {
        val n = activity.size
        if (n == 0) return EditPlan(emptyList(), emptyList(), cfg.title, cfg.width, cfg.height)
        // mark idle seconds (only runs long enough count, so short pauses stay)
        val idle = BooleanArray(n)
        var i = 0
        while (i < n) {
            if (activity[i] < cfg.idleBelow) {
                var j = i
                while (j < n && activity[j] < cfg.idleBelow) j++
                if (j - i >= cfg.minIdleRunSec) for (k in i until j) idle[k] = true
                i = j
            } else i++
        }
        // runs of seconds with the same speed
        val runs = mutableListOf<Clip>()
        var s = 0
        while (s < n) {
            if (idle[s]) { s++; continue }
            val sp = if (activity[s] < cfg.fastBelow) cfg.rampSpeed else 1f
            var e = s
            while (e < n && !idle[e] && (if (activity[e] < cfg.fastBelow) cfg.rampSpeed else 1f) == sp) e++
            runs += Clip(s * 1000L, e * 1000L, sp)
            s = e
        }
        var clips = merge(runs)
        if (clips.sumOf { it.outMs } > cfg.maxMs) clips = busiest(clips, activity, cfg.maxMs - cfg.titleMs.coerceAtMost(cfg.maxMs / 4))
        return EditPlan(clips, mapCaptions(events, clips), cfg.title, cfg.width, cfg.height)
    }

    /** Joins neighbouring clips with the same speed. */
    private fun merge(c: List<Clip>): List<Clip> {
        val out = mutableListOf<Clip>()
        for (x in c) {
            val last = out.lastOrNull()
            if (last != null && last.endMs == x.startMs && last.speed == x.speed) out[out.size - 1] = last.copy(endMs = x.endMs) else out += x
        }
        return out
    }

    /** Keeps the most active pieces (cut into ≤5s chunks) in time order until the budget is full. */
    private fun busiest(clips: List<Clip>, activity: List<Float>, budget: Long): List<Clip> {
        val chunks = clips.flatMap { c ->
            val step = 5_000L
            generateSequence(c.startMs) { it + step }.takeWhile { it < c.endMs }.map { st -> Clip(st, minOf(st + step, c.endMs), c.speed) }.toList()
        }
        fun score(c: Clip): Float {
            val a = (c.startMs / 1000).toInt(); val b = ((c.endMs + 999) / 1000).toInt().coerceAtMost(activity.size)
            return if (b <= a) 0f else activity.subList(a, b).average().toFloat()
        }
        val picked = mutableListOf<Clip>()
        var total = 0L
        for (c in chunks.sortedByDescending { score(it) }) {
            if (total + c.outMs > budget) continue
            picked += c; total += c.outMs
        }
        return merge(picked.sortedBy { it.startMs })
    }

    /** Moves recording-time captions onto the edited timeline; captions inside cut parts are dropped. */
    fun mapCaptions(events: List<Caption>, clips: List<Clip>): List<Caption> {
        val out = mutableListOf<Caption>()
        var offset = 0L
        for (c in clips) {
            for (e in events) if (e.atMs >= c.startMs && e.atMs < c.endMs) out += Caption(offset + ((e.atMs - c.startMs) / c.speed).toLong(), e.text.take(40))
            offset += c.outMs
        }
        // no more than one caption every 1.5s so they stay readable
        val spaced = mutableListOf<Caption>()
        for (c in out.sortedBy { it.atMs }) if (spaced.isEmpty() || c.atMs - spaced.last().atMs >= 1_500) spaced += c
        return spaced
    }

    /** Activity score between two small grey frames (0..1): share of pixels that changed noticeably. */
    fun diff(a: IntArray, b: IntArray, threshold: Int = 24): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var changed = 0
        for (k in a.indices) if (kotlin.math.abs(a[k] - b[k]) > threshold) changed++
        return changed.toFloat() / a.size
    }
}

/** Session limits. */
data class SessionConfig(
    val game: Game,
    val minutes: Int = 10,
    val goal: String = "",
    val stepEveryMs: Long = 4_000,
    val useVision: Boolean = true,
) {
    val limitMs: Long get() = minutes.coerceIn(1, 60) * 60_000L
    fun defaultGoal() = goal.ifBlank {
        when (game) {
            Game.COC -> "collect resources, train troops, then do one multiplayer attack"
            Game.MINECRAFT -> "walk around, mine a few blocks and build a small structure"
        }
    }
}
