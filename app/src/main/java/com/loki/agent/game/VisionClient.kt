package com.loki.agent.game

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * One screenshot + prompt to a vision model over the OpenAI-style chat API.
 * Gemini (its OpenAI endpoint) and NVIDIA NIM both take images as data: URLs.
 */
object VisionClient {
    data class Target(val baseUrl: String, val key: String, val model: String)

    const val GEMINI_URL = "https://generativelanguage.googleapis.com/v1beta/openai"
    const val GEMINI_MODEL = "gemini-2.5-flash"
    const val NVIDIA_URL = "https://integrate.api.nvidia.com/v1"
    const val NVIDIA_MODEL = "meta/llama-3.2-11b-vision-instruct"

    fun body(model: String, prompt: String, jpegBase64: String, maxTokens: Int = 300): String {
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$jpegBase64")))
        return JSONObject().put("model", model).put("max_tokens", maxTokens).put("temperature", 0.2)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content))).toString()
    }

    fun parse(body: String): String =
        JSONObject(body).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")

    /** Blocking. Null on any failure (the session falls back to the scripted routine). */
    fun ask(t: Target, prompt: String, jpegBase64: String, timeoutMs: Int = 20_000): String? = try {
        val c = URL(t.baseUrl.trimEnd('/') + "/chat/completions").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Authorization", "Bearer ${t.key}")
        c.outputStream.use { it.write(body(t.model, prompt, jpegBase64).toByteArray()) }
        if (c.responseCode !in 200..299) null else parse(c.inputStream.bufferedReader().readText())
    } catch (e: Exception) { null }
}
