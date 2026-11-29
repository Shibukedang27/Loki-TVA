package com.loki.agent.game

/** What the loop needs from the phone. The service gives real ones; tests give fakes. */
interface GameIo {
    fun now(): Long
    fun sleep(ms: Long)
    /** Small grey thumbnail for the activity score (same size every time), or null. */
    fun thumb(): IntArray?
    /** Ask the vision model for the next step; null = no answer (then the script is used). */
    fun vision(step: Int): String?
    fun gameInFront(): Boolean
    fun perform(a: GameAction): Boolean
    fun stopRequested(): Boolean
}

data class SessionResult(val activity: List<Float>, val events: List<Caption>, val stopReason: String, val steps: Int, val visionSteps: Int, val actions: Int)

/**
 * The session: every [SessionConfig.stepEveryMs] look at the screen, pick actions (vision first, the script
 * if that fails), do them, and score how much the screen changed. Stops on the time limit, the stop button,
 * a "stop" from the model, or when the game has been out of front for 30 s (he took over or a call came in).
 */
class GameLoop(private val cfg: SessionConfig, private val io: GameIo) {
    fun run(): SessionResult {
        val start = io.now()
        val activity = mutableListOf<Float>()
        val events = mutableListOf<Caption>()
        var last: IntArray? = null
        var step = 0; var vision = 0; var acts = 0
        var awaySince: Long? = null
        var reason = "time limit"
        while (true) {
            val t = io.now() - start
            if (t >= cfg.limitMs) break
            if (io.stopRequested()) { reason = "stopped"; break }
            if (!io.gameInFront()) {
                if (awaySince == null) awaySince = io.now()
                if (io.now() - awaySince > 30_000) { reason = "game left the screen"; break }
                io.sleep(1_000); fill(activity, io.now() - start, 0f); continue
            }
            awaySince = null
            val thumb = io.thumb()
            val score = if (thumb != null && last != null) AutoEdit.diff(last, thumb) else 0f
            if (thumb != null) last = thumb
            fill(activity, t, score)

            val s = (if (cfg.useVision) io.vision(step)?.let { GameActionParser.parse(it) }?.takeIf { it.actions.isNotEmpty() } else null)
                ?.also { vision++ } ?: GameScripts.step(cfg.game, step)
            if (s.note.isNotBlank()) events += Caption(io.now() - start, s.note)
            var stop: GameAction.Stop? = null
            for (a in s.actions) {
                if (a is GameAction.Stop) { stop = a; break }
                if (io.stopRequested() || !io.gameInFront()) break
                if (io.perform(a)) acts++
            }
            step++
            if (stop != null) { reason = stop.reason; break }
            val spent = io.now() - start - t
            if (spent < cfg.stepEveryMs) io.sleep(cfg.stepEveryMs - spent)
        }
        fill(activity, io.now() - start, activity.lastOrNull() ?: 0f)
        return SessionResult(activity, events, reason, step, vision, acts)
    }

    /** One score per second; seconds between samples get the latest score. */
    private fun fill(a: MutableList<Float>, tMs: Long, score: Float) {
        val sec = (tMs / 1000).toInt()
        while (a.size <= sec) a += score
        a[sec] = maxOf(a[sec], score)
    }
}
