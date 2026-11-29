package com.loki.agent.brain.local

/**
 * Thin JNI layer over llama.cpp (app/src/main/cpp/loki_llm.cpp). Only built for arm64-v8a.
 * All calls block, never call them on the main thread.
 */
object LlamaNative {
    /** null = loaded fine, otherwise why the native library could not be loaded. */
    val loadError: String? = try {
        val custom = System.getProperty("loki.llm.lib") // set by LocalLlmHostTest to an x86 build
        if (custom != null) System.load(custom) else System.loadLibrary("loki_llm")
        null
    } catch (e: Throwable) {
        e.javaClass.simpleName + ": " + (e.message ?: "")
    }

    val available: Boolean get() = loadError == null

    external fun nLoad(path: String, nCtx: Int, nThreads: Int): Long
    external fun nLastError(): String
    external fun nChatTemplate(handle: Long): String
    external fun nApplyTemplate(handle: Long, roles: Array<String>, contents: Array<String>): String
    external fun nCountTokens(handle: Long, text: String): Int
    external fun nGenerate(handle: Long, prompt: String, maxTokens: Int, temp: Float, seed: Int): String
    external fun nStop()
    external fun nFree(handle: Long)

    const val ERR_PREFIX = "\u0000ERR:"
}
