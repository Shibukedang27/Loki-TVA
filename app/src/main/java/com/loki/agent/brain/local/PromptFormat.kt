package com.loki.agent.brain.local

import com.loki.agent.brain.ChatMsg

/**
 * Chat formats for the models we offer. llama.cpp normally formats the prompt with the template
 * stored in the GGUF file; this is the fallback when a file has no template, and what the tests
 * check against.
 */
enum class PromptFamily { CHATML, GEMMA, LLAMA3, PLAIN }

object PromptFormat {
    fun detect(template: String, fileName: String = ""): PromptFamily {
        val t = template
        val f = fileName.lowercase()
        return when {
            "<|im_start|>" in t -> PromptFamily.CHATML
            "<start_of_turn>" in t -> PromptFamily.GEMMA
            "<|start_header_id|>" in t -> PromptFamily.LLAMA3
            "qwen" in f -> PromptFamily.CHATML
            "gemma" in f -> PromptFamily.GEMMA
            "llama-3" in f || "llama3" in f -> PromptFamily.LLAMA3
            else -> PromptFamily.PLAIN
        }
    }

    fun format(family: PromptFamily, msgs: List<ChatMsg>): String {
        val sb = StringBuilder()
        when (family) {
            PromptFamily.CHATML -> {
                msgs.forEach { sb.append("<|im_start|>").append(it.role).append('\n').append(it.content).append("<|im_end|>\n") }
                sb.append("<|im_start|>assistant\n")
            }
            PromptFamily.GEMMA -> {
                // Gemma has no system role: the system text goes at the top of the first user turn
                var pending = ""
                msgs.forEach { m ->
                    when (m.role) {
                        "system" -> pending += m.content + "\n\n"
                        "assistant" -> sb.append("<start_of_turn>model\n").append(m.content).append("<end_of_turn>\n")
                        else -> {
                            sb.append("<start_of_turn>user\n").append(pending).append(m.content).append("<end_of_turn>\n")
                            pending = ""
                        }
                    }
                }
                sb.append("<start_of_turn>model\n")
            }
            PromptFamily.LLAMA3 -> {
                msgs.forEach {
                    sb.append("<|start_header_id|>").append(it.role).append("<|end_header_id|>\n\n").append(it.content).append("<|eot_id|>")
                }
                sb.append("<|start_header_id|>assistant<|end_header_id|>\n\n")
            }
            PromptFamily.PLAIN -> {
                msgs.forEach { sb.append(it.role.replaceFirstChar { c -> c.uppercase() }).append(": ").append(it.content).append('\n') }
                sb.append("Assistant: ")
            }
        }
        return sb.toString()
    }

    /** Small models sometimes keep going and write the next turn themselves; cut that off. */
    fun cleanReply(raw: String): String {
        var t = raw
        for (stop in listOf("<|im_end|>", "<|im_start|>", "<end_of_turn>", "<start_of_turn>", "<|eot_id|>", "<|start_header_id|>", "\nUser:", "\nuser:"))
            t = t.substringBefore(stop)
        return t.replace(Regex("(?s)<think>.*?</think>"), "").trim()
    }

    /**
     * Drops the oldest messages (never the system one, never the last user message) until the
     * prompt fits. [count] gives the token count for a list of messages.
     */
    fun fit(msgs: List<ChatMsg>, budget: Int, count: (List<ChatMsg>) -> Int): List<ChatMsg> {
        val sys = msgs.filter { it.role == "system" }
        val rest = msgs.filter { it.role != "system" }.toMutableList()
        while (rest.size > 1 && count(sys + rest) > budget) rest.removeAt(0)
        var out = sys + rest
        if (count(out) > budget && sys.isNotEmpty()) {
            // still too big: shorten the system text (the schedule part is at the end)
            var s = sys.first().content
            while (s.length > 200 && count(listOf(ChatMsg("system", s)) + rest) > budget) s = s.take(s.length * 3 / 4)
            out = listOf(ChatMsg("system", s)) + rest
        }
        return out
    }
}
