package com.loki.agent.brain

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class LlmEndpoint(val name: String, val baseUrl: String, val apiKey: String?, val model: String)
data class ChatMsg(val role: String, val content: String)

sealed class LlmResult {
    data class Ok(val text: String, val endpoint: String) : LlmResult()
    data class Fail(val errors: List<String>) : LlmResult()
}

/** Minimal client for any OpenAI style /chat/completions endpoint (Ollama, Groq, NVIDIA). */
object LlmClient {
    fun chatUrl(base: String): String {
        val b = base.trim().trimEnd('/')
        return if (b.endsWith("/chat/completions")) b else "$b/chat/completions"
    }

    fun requestBody(model: String, msgs: List<ChatMsg>, maxTokens: Int = 400): String {
        val arr = JSONArray()
        msgs.forEach { arr.put(JSONObject().put("role", it.role).put("content", it.content)) }
        return JSONObject().put("model", model).put("messages", arr).put("max_tokens", maxTokens)
            .put("temperature", 0.4).put("stream", false).toString()
    }

    private val thinkRe = Regex("(?s)<think>.*?</think>")

    fun parse(body: String): String {
        val o = JSONObject(body)
        val content = o.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        return content.replace(thinkRe, "").trim()
    }

    fun call(ep: LlmEndpoint, msgs: List<ChatMsg>, connectMs: Int = 6_000, readMs: Int = 90_000): String {
        val conn = URL(chatUrl(ep.baseUrl)).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = connectMs
            conn.readTimeout = readMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            if (!ep.apiKey.isNullOrBlank()) conn.setRequestProperty("Authorization", "Bearer ${ep.apiKey}")
            conn.outputStream.use { it.write(requestBody(ep.model, msgs).toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IllegalStateException("HTTP $code ${text.take(120)}")
            return parse(text)
        } finally {
            conn.disconnect()
        }
    }

    /** Tries each endpoint in order and returns the first answer. */
    fun chat(endpoints: List<LlmEndpoint>, msgs: List<ChatMsg>): LlmResult {
        if (endpoints.isEmpty()) return LlmResult.Fail(listOf("No model set up. Add the Mac URL or a key in Settings."))
        val errors = mutableListOf<String>()
        for (ep in endpoints) {
            try {
                val text = call(ep, msgs)
                if (text.isNotBlank()) return LlmResult.Ok(text, ep.name)
                errors += "${ep.name}: empty reply"
            } catch (e: Exception) {
                errors += "${ep.name}: ${e.javaClass.simpleName} ${e.message ?: ""}".trim()
            }
        }
        return LlmResult.Fail(errors)
    }
}
