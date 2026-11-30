package com.loki.agent.bots

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One bot asking another: "manager → Job Watcher". Shown in both chats and in the Team thread. */
data class TeamMsg(val at: Long, val from: String, val to: String, val task: String, val reply: String, val ok: Boolean)

/** "@job watcher find me android internships" -> (Job Watcher, "find me android internships"). */
object BotMention {
    fun parse(text: String, bots: List<Bot>): Pair<Bot, String>? {
        val t = text.trim()
        if (!t.startsWith("@")) return null
        val low = t.substring(1).lowercase()
        // longest name first so "job watcher" wins over "job"
        val hit = bots.filter { it.enabled }.flatMap { b -> listOf(b.name.lowercase(), b.id.lowercase()).map { b to it } }
            .filter { (_, n) -> n.isNotEmpty() && low.startsWith(n) && (low.length == n.length || !low[n.length].isLetterOrDigit()) }
            .maxByOrNull { it.second.length } ?: return null
        val rest = t.substring(1 + hit.second.length).trimStart(' ', ',', ':', '-').trim()
        return hit.first to rest
    }
}

/**
 * Progress of the task running now, for the orange tank in agent chats. Steps don't have a known
 * total, so it rises fast at first and slows near the top; done = full; idle = empty.
 */
object TaskProgress {
    private val _p = MutableStateFlow(0f)
    val value: StateFlow<Float> = _p
    @Volatile var running = false; private set

    fun estimate(steps: Int): Float = if (steps <= 0) 0.05f else (1f - Math.exp(-steps / 5.0).toFloat()).coerceIn(0.05f, 0.95f)
    fun start() { running = true; _p.value = 0.05f }
    fun step(steps: Int) { if (running) _p.value = maxOf(_p.value, estimate(steps)) }
    fun bump() { if (running) _p.value = minOf(0.95f, _p.value + (0.95f - _p.value) * 0.25f) }
    fun done() { running = false; _p.value = 1f }
    fun idle() { running = false; _p.value = 0f }
}
