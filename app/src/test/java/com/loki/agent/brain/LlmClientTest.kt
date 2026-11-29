package com.loki.agent.brain

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmClientTest {
    @Test fun urls() {
        assertEquals("http://100.1.2.3:11434/v1/chat/completions", LlmClient.chatUrl("http://100.1.2.3:11434/v1/"))
        assertEquals("https://api.groq.com/openai/v1/chat/completions", LlmClient.chatUrl("https://api.groq.com/openai/v1/chat/completions"))
    }

    @Test fun body() {
        val o = JSONObject(LlmClient.requestBody("qwen2.5:7b", listOf(ChatMsg("user", "hi"))))
        assertEquals("qwen2.5:7b", o.getString("model"))
        assertEquals("hi", o.getJSONArray("messages").getJSONObject(0).getString("content"))
    }

    @Test fun parseStripsThinking() {
        val body = """{"choices":[{"message":{"role":"assistant","content":"<think>hmm</think>\nHello there"}}]}"""
        assertEquals("Hello there", LlmClient.parse(body))
    }

    @Test fun unreachableFallsThrough() {
        val cfgs = listOf(
            ProviderConfig(ProviderId.CUSTOM, "http://127.0.0.1:9/v1", "", "m"),
            ProviderConfig(ProviderId.GROQ, "http://127.0.0.1:9/v1", "gsk_testtesttesttest", "m"),
        )
        val r = ProviderChain.run(cfgs, { LlmClient.backend(it) }, listOf(ChatMsg("user", "hi")))
        assertTrue(r is LlmResult.Fail)
        val errs = (r as LlmResult.Fail).errors
        assertEquals(2, errs.size)
        assertTrue(errs.none { it.contains("gsk_test") })
    }
}
