package com.loki.agent.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderChainTest {
    private val hi = listOf(ChatMsg("user", "hi"))

    private fun cfg(id: ProviderId, key: String = "k-123456", url: String = id.baseUrl) = ProviderConfig(id, url, key, id.defaultModel)

    @Test fun defaultOrderIsLocalFirst() {
        assertEquals(listOf(ProviderId.LOCAL, ProviderId.GROQ, ProviderId.GEMINI, ProviderId.NVIDIA, ProviderId.CUSTOM),
            ProviderChain.parseOrder(null))
    }

    @Test fun savedOrderIsKeptAndFilledIn() {
        val o = ProviderChain.parseOrder("gemini, GROQ,bogus,GROQ")
        assertEquals(listOf(ProviderId.GEMINI, ProviderId.GROQ, ProviderId.LOCAL, ProviderId.NVIDIA, ProviderId.CUSTOM), o)
    }

    @Test fun moveUpAndDown() {
        val o = ProviderChain.DEFAULT_ORDER
        assertEquals(ProviderId.GROQ, ProviderChain.moveUp(o, ProviderId.GROQ)[0])
        assertEquals(o, ProviderChain.moveUp(o, ProviderId.LOCAL))
        assertEquals(ProviderId.LOCAL, ProviderChain.moveDown(o, ProviderId.LOCAL)[1])
        assertEquals(o, ProviderChain.moveDown(o, ProviderId.CUSTOM))
    }

    @Test fun firstWorkingAnswerWins() {
        val calls = mutableListOf<ProviderId>()
        val cfgs = listOf(cfg(ProviderId.LOCAL, ""), cfg(ProviderId.GROQ), cfg(ProviderId.GEMINI))
        val r = ProviderChain.run(cfgs, { c ->
            when (c.id) {
                ProviderId.LOCAL -> null // no model downloaded
                ProviderId.GROQ -> ChatBackend { _, _ -> calls += c.id; throw IllegalStateException("HTTP 429") }
                else -> ChatBackend { _, _ -> calls += c.id; "hello" }
            }
        }, hi)
        assertEquals(LlmResult.Ok("hello", "Gemini"), r)
        assertEquals(listOf(ProviderId.GROQ, ProviderId.GEMINI), calls)
    }

    @Test fun providersWithoutKeysAreSkipped() {
        var called = false
        val r = ProviderChain.run(listOf(cfg(ProviderId.GROQ, key = "")), { ChatBackend { _, _ -> called = true; "x" } }, hi)
        assertFalse(called)
        assertTrue((r as LlmResult.Fail).errors.single().startsWith("No model set up"))
    }

    @Test fun customNeedsAUrl() {
        assertFalse(cfg(ProviderId.CUSTOM, "", "").usable)
        assertTrue(cfg(ProviderId.CUSTOM, "", "http://192.168.1.5:11434/v1").usable)
    }

    @Test fun pickerUsesOnlyThatProvider() {
        val cfgs = listOf(cfg(ProviderId.GROQ), cfg(ProviderId.NVIDIA))
        val r = ProviderChain.run(cfgs, { c -> ChatBackend { _, _ -> c.id.name } }, hi, only = ProviderId.NVIDIA)
        assertEquals("NVIDIA", (r as LlmResult.Ok).text)
        val r2 = ProviderChain.run(listOf(cfg(ProviderId.GEMINI, "")), { null }, hi, only = ProviderId.GEMINI)
        assertEquals(listOf("Gemini: not set up"), (r2 as LlmResult.Fail).errors)
    }

    @Test fun emptyRepliesFallThrough() {
        val r = ProviderChain.run(listOf(cfg(ProviderId.GROQ), cfg(ProviderId.NVIDIA)),
            { c -> ChatBackend { _, _ -> if (c.id == ProviderId.GROQ) "  " else "ok" } }, hi)
        assertEquals("NVIDIA NIM", (r as LlmResult.Ok).endpoint)
    }

    @Test fun keysNeverShowInErrors() {
        val key = "gsk_abcdefghijklmnop1234"
        val r = ProviderChain.run(listOf(cfg(ProviderId.GROQ, key)),
            { ChatBackend { _, _ -> throw IllegalStateException("HTTP 401 invalid key $key") } }, hi)
        val e = (r as LlmResult.Fail).errors.single()
        assertFalse(e, e.contains(key))
        assertTrue(e.contains("[key]"))
        assertEquals("Bearer [key] and [key]", Redact.secrets("Bearer nvapi-AAAABBBBCCCCDDDD and AIzaSyD-12345678abcd", emptyList()))
    }

    @Test fun configToStringHidesKey() {
        assertFalse(cfg(ProviderId.GROQ, "gsk_secretsecret").toString().contains("secret"))
    }
}
