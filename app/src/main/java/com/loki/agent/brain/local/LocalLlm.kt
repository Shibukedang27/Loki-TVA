package com.loki.agent.brain.local

import com.loki.agent.brain.ChatMsg
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The offline model. Loads the GGUF file the first time it is needed, keeps it in memory while
 * it is being used, and frees it after a few idle minutes so the phone gets its RAM back.
 * One request at a time. Callers are background threads (agent scope / Dispatchers.IO), while
 * the foreground service keeps the process alive.
 */
object LocalLlm {
    data class Opts(val path: String, val nCtx: Int = 2048, val threads: Int = 4, val idleMinutes: Int = 5)

    private val lock = Any()
    private var handle = 0L
    private var loadedKey = ""
    private var family = PromptFamily.PLAIN
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "llm-idle").apply { isDaemon = true } }
    private var idleJob: ScheduledFuture<*>? = null
    @Volatile var busy = false
        private set

    val loaded: Boolean get() = synchronized(lock) { handle != 0L }

    fun clampCtx(n: Int) = if (n >= 4096) 4096 else 2048
    fun clampThreads(n: Int) = n.coerceIn(4, 6)

    /** Why the local model can't be used right now, or null if it can. */
    fun problem(path: String): String? = when {
        !LlamaNative.available -> "on-device runtime missing (${LlamaNative.loadError})"
        path.isBlank() -> "no model downloaded"
        !File(path).isFile -> "model file is gone, download it again"
        else -> null
    }

    fun chat(opts: Opts, msgs: List<ChatMsg>, maxTokens: Int = 400, temp: Float = 0.6f): String {
        if (Thread.currentThread().name == "main") throw IllegalStateException("local model called on the main thread")
        problem(opts.path)?.let { throw IllegalStateException(it) }
        synchronized(lock) {
            busy = true
            idleJob?.cancel(false)
            try {
                val h = ensureLoaded(opts)
                val budget = clampCtx(opts.nCtx) - maxTokens - 8
                val fitted = PromptFormat.fit(msgs, budget) { LlamaNative.nCountTokens(h, prompt(h, it)) }
                val out = LlamaNative.nGenerate(h, prompt(h, fitted), maxTokens, temp, -1)
                if (out.startsWith(LlamaNative.ERR_PREFIX)) throw IllegalStateException(out.removePrefix(LlamaNative.ERR_PREFIX))
                return PromptFormat.cleanReply(out)
            } finally {
                busy = false
                scheduleUnload(opts.idleMinutes)
            }
        }
    }

    /** Uses the template inside the GGUF file, or our own format if there isn't one. */
    private fun prompt(h: Long, msgs: List<ChatMsg>): String {
        val viaFile = LlamaNative.nApplyTemplate(h, msgs.map { it.role }.toTypedArray(), msgs.map { it.content }.toTypedArray())
        return viaFile.ifEmpty { PromptFormat.format(family, msgs) }
    }

    private fun ensureLoaded(o: Opts): Long {
        val key = "${o.path}|${clampCtx(o.nCtx)}|${clampThreads(o.threads)}"
        if (handle != 0L && key == loadedKey) return handle
        freeLocked()
        val h = LlamaNative.nLoad(o.path, clampCtx(o.nCtx), clampThreads(o.threads))
        if (h == 0L) throw IllegalStateException(LlamaNative.nLastError().ifBlank { "could not load the model" })
        handle = h
        loadedKey = key
        family = PromptFormat.detect(LlamaNative.nChatTemplate(h), File(o.path).name)
        return h
    }

    private fun scheduleUnload(minutes: Int) {
        idleJob?.cancel(false)
        idleJob = timer.schedule({ unload() }, minutes.coerceIn(1, 60).toLong(), TimeUnit.MINUTES)
    }

    /** Stops a running answer (the next one still works). */
    fun stop() { if (LlamaNative.available) LlamaNative.nStop() }

    fun unload() = synchronized(lock) { freeLocked() }

    private fun freeLocked() {
        if (handle != 0L) LlamaNative.nFree(handle)
        handle = 0L
        loadedKey = ""
    }
}
