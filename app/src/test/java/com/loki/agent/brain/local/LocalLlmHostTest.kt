package com.loki.agent.brain.local

import com.loki.agent.brain.ChatMsg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs the real llama.cpp wrapper on the build machine. Skipped unless both are given:
 *   ./gradlew testDebugUnitTest -PlokiLlmLib=/path/libloki_llm.so -PlokiLlmModel=/path/small.gguf
 * (libloki_llm.so built for x86_64 from app/src/main/cpp, any small chat GGUF like Qwen2.5 0.5B)
 */
class LocalLlmHostTest {
    private val model = System.getProperty("loki.llm.model")
    private val lib = System.getProperty("loki.llm.hostlib")

    private fun ready() {
        assumeTrue("no host llama build given", lib != null && model != null)
        // only set here, so the Robolectric tests in the same JVM never try to load it
        System.setProperty("loki.llm.lib", lib!!)
        assertTrue("native lib failed: ${LlamaNative.loadError}", LlamaNative.available)
    }

    private fun onWorker(block: () -> Unit) {
        var err: Throwable? = null
        Thread { try { block() } catch (t: Throwable) { err = t } }.apply { start(); join() }
        err?.let { throw it }
    }

    @Test fun templateFromFileMatchesOurFormat() = onWorker {
        ready()
        val h = LlamaNative.nLoad(model!!, 2048, 4)
        assertTrue(LlamaNative.nLastError(), h != 0L)
        try {
            val tmpl = LlamaNative.nChatTemplate(h)
            val family = PromptFormat.detect(tmpl, model)
            val msgs = listOf(ChatMsg("system", "You are Loki."), ChatMsg("user", "Hi"), ChatMsg("assistant", "Hello"), ChatMsg("user", "Time?"))
            val viaFile = LlamaNative.nApplyTemplate(h, msgs.map { it.role }.toTypedArray(), msgs.map { it.content }.toTypedArray())
            println("family=$family\n--- from file ---\n$viaFile--- ours ---\n${PromptFormat.format(family, msgs)}")
            assertEquals(PromptFormat.format(family, msgs), viaFile)
            assertTrue(LlamaNative.nCountTokens(h, viaFile) in 10..200)
        } finally {
            LlamaNative.nFree(h)
        }
    }

    @Test fun answersOffline() = onWorker {
        ready()
        val opts = LocalLlm.Opts(model!!, 2048, 4, 1)
        val t0 = System.currentTimeMillis()
        val reply = LocalLlm.chat(opts, listOf(
            ChatMsg("system", "You are a helpful assistant. Answer in one short sentence."),
            ChatMsg("user", "What is the capital of France?"),
        ), maxTokens = 40, temp = 0f)
        println("reply in ${System.currentTimeMillis() - t0} ms: $reply")
        assertTrue(reply, reply.contains("Paris"))
        assertTrue(LocalLlm.loaded)
        // second call reuses the loaded model and starts from a clean cache
        val again = LocalLlm.chat(opts, listOf(ChatMsg("user", "Reply with just the word: pong")), maxTokens = 10, temp = 0f)
        assertTrue(again, again.lowercase().contains("pong"))
        LocalLlm.unload()
        assertTrue(!LocalLlm.loaded)
    }

    @Test fun longHistoryIsTrimmedToFit() = onWorker {
        ready()
        val filler = "This is an old message about nothing in particular. ".repeat(60)
        val msgs = listOf(ChatMsg("system", "Answer briefly.")) +
            (1..12).flatMap { listOf(ChatMsg("user", filler), ChatMsg("assistant", "ok")) } +
            ChatMsg("user", "Say hi")
        val reply = LocalLlm.chat(LocalLlm.Opts(model!!, 2048, 4, 1), msgs, maxTokens = 20, temp = 0f)
        assertTrue(reply.isNotBlank())
        LocalLlm.unload()
    }
}
