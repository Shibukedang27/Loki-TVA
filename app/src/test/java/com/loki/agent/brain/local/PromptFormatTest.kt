package com.loki.agent.brain.local

import com.loki.agent.brain.ChatMsg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptFormatTest {
    private val msgs = listOf(ChatMsg("system", "Be brief."), ChatMsg("user", "Hi"))

    @Test fun detectsFamilies() {
        assertEquals(PromptFamily.CHATML, PromptFormat.detect("{% for m in messages %}<|im_start|>{{m.role}}"))
        assertEquals(PromptFamily.GEMMA, PromptFormat.detect("<start_of_turn>user"))
        assertEquals(PromptFamily.LLAMA3, PromptFormat.detect("<|start_header_id|>"))
        assertEquals(PromptFamily.GEMMA, PromptFormat.detect("", "gemma-3-4b-it-Q4_K_M.gguf"))
        assertEquals(PromptFamily.PLAIN, PromptFormat.detect("", "mystery.gguf"))
    }

    @Test fun chatml() {
        assertEquals("<|im_start|>system\nBe brief.<|im_end|>\n<|im_start|>user\nHi<|im_end|>\n<|im_start|>assistant\n",
            PromptFormat.format(PromptFamily.CHATML, msgs))
    }

    @Test fun gemmaPutsSystemIntoFirstUserTurn() {
        assertEquals("<start_of_turn>user\nBe brief.\n\nHi<end_of_turn>\n<start_of_turn>model\n",
            PromptFormat.format(PromptFamily.GEMMA, msgs))
    }

    @Test fun llama3() {
        val p = PromptFormat.format(PromptFamily.LLAMA3, msgs)
        assertEquals("<|start_header_id|>system<|end_header_id|>\n\nBe brief.<|eot_id|><|start_header_id|>user<|end_header_id|>\n\nHi<|eot_id|>" +
            "<|start_header_id|>assistant<|end_header_id|>\n\n", p)
    }

    @Test fun cleanReplyCutsRunOnTurns() {
        assertEquals("Hello!", PromptFormat.cleanReply("Hello!<|im_end|>\n<|im_start|>user\nmore"))
        assertEquals("Fine", PromptFormat.cleanReply("<think>x</think> Fine\nUser: next"))
    }

    @Test fun fitDropsOldestButKeepsSystemAndLast() {
        val long = listOf(ChatMsg("system", "S")) + (1..10).map { ChatMsg(if (it % 2 == 1) "user" else "assistant", "m$it ".repeat(20)) }
        val count = { l: List<ChatMsg> -> l.sumOf { it.content.length } }
        val out = PromptFormat.fit(long, 300, count)
        assertEquals("system", out.first().role)
        assertEquals(long.last(), out.last())
        assertTrue(count(out) <= 300)
        assertTrue(out.size < long.size)
    }

    @Test fun fitShortensAHugeSystemPrompt() {
        val msgs = listOf(ChatMsg("system", "x".repeat(5000)), ChatMsg("user", "hi"))
        val out = PromptFormat.fit(msgs, 1000) { l -> l.sumOf { it.content.length } }
        assertTrue(out.sumOf { it.content.length } <= 1000)
        assertEquals("hi", out.last().content)
    }

    @Test fun limits() {
        assertEquals(2048, LocalLlm.clampCtx(1000)); assertEquals(4096, LocalLlm.clampCtx(8192))
        assertEquals(4, LocalLlm.clampThreads(1)); assertEquals(6, LocalLlm.clampThreads(12))
        assertTrue(LocalLlm.problem("")!!.isNotEmpty())
    }
}
