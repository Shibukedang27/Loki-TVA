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

    @Test fun noEndpointsFailsCleanly() {
        assertTrue(LlmClient.chat(emptyList(), listOf(ChatMsg("user", "hi"))) is LlmResult.Fail)
    }

    @Test fun unreachableFallsThrough() {
        val eps = listOf(LlmEndpoint("Dead", "http://127.0.0.1:9/v1", null, "m"), LlmEndpoint("Dead2", "http://127.0.0.1:9/v1", null, "m"))
        val r = LlmClient.chat(eps, listOf(ChatMsg("user", "hi")))
        assertTrue(r is LlmResult.Fail)
        assertEquals(2, (r as LlmResult.Fail).errors.size)
    }
}
