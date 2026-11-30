package com.loki.agent.brain

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** [images] = data: URLs for vision models (only the newest message he sent ever has them). */
data class ChatMsg(val role: String, val content: String, val images: List<String> = emptyList())

sealed class LlmResult {
    data class Ok(val text: String, val endpoint: String) : LlmResult()
    data class Fail(val errors: List<String>) : LlmResult()
}

/** Minimal client for any OpenAI style /chat/completions endpoint (Groq, Gemini, NVIDIA, Ollama...). */
object LlmClient {
    fun chatUrl(base: String): String {
        val b = base.trim().trimEnd('/')
        return if (b.endsWith("/chat/completions")) b else "$b/chat/completions"
    }

    fun requestBody(model: String, msgs: List<ChatMsg>, maxTokens: Int = 400): String {
        val arr = JSONArray()
        msgs.forEach { m ->
            if (m.images.isEmpty()) arr.put(JSONObject().put("role", m.role).put("content", m.content))
            else {
                val parts = JSONArray().put(JSONObject().put("type", "text").put("text", m.content))
                m.images.forEach { parts.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", it))) }
                arr.put(JSONObject().put("role", m.role).put("content", parts))
            }
        }
        return JSONObject().put("model", model).put("messages", arr).put("max_tokens", maxTokens)
            .put("temperature", 0.4).put("stream", false).toString()
    }

    private val thinkRe = Regex("(?s)<think>.*?</think>")

    fun parse(body: String): String {
        val o = JSONObject(body)
        val content = o.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        return content.replace(thinkRe, "").trim()
    }

    fun call(
        baseUrl: String, apiKey: String?, model: String, msgs: List<ChatMsg>,
        maxTokens: Int = 400, connectMs: Int = 8_000, readMs: Int = 90_000,
    ): String {
        val conn = URL(chatUrl(baseUrl)).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = connectMs
            conn.readTimeout = readMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            if (!apiKey.isNullOrBlank()) conn.setRequestProperty("Authorization", "Bearer $apiKey")
            conn.outputStream.use { it.write(requestBody(model, msgs, maxTokens).toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IllegalStateException("HTTP $code ${text.take(120)}")
            return parse(text)
        } finally {
            conn.disconnect()
        }
    }

    /** Backend for one OpenAI style provider. */
    fun backend(c: ProviderConfig) = ChatBackend { msgs, max ->
        val vision = msgs.any { it.images.isNotEmpty() }
        call(c.baseUrl, c.apiKey, if (vision) Attach.visionModel(c.baseUrl, c.model) else c.model, msgs, max)
    }
}
