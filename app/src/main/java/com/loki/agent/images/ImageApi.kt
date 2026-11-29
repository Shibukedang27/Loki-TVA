package com.loki.agent.images

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

enum class ImageProviderId(val label: String, val baseUrl: String, val defaultModel: String) {
    GEMINI("Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-flash-image"),
    NVIDIA("NVIDIA NIM", "https://ai.api.nvidia.com/v1/genai", "black-forest-labs/flux.1-schnell"),
    CUSTOM("Custom /images/generations", "", "dall-e-3"),
}

data class ImageProviderConfig(val id: ImageProviderId, val baseUrl: String, val apiKey: String, val model: String) {
    val usable: Boolean
        get() = if (id == ImageProviderId.CUSTOM) baseUrl.startsWith("http") else apiKey.isNotBlank()

    override fun toString() = "ImageProviderConfig(${id.name}, $baseUrl, key=${if (apiKey.isBlank()) "none" else "set"}, $model)"
}

/** One HTTP request, built without sending it, so tests can check it. */
data class ImageRequest(val url: String, val headers: Map<String, String>, val body: String)

class ImageApiException(msg: String) : Exception(msg)

/**
 * Request building and response parsing for the image providers. The HTTP part is at the
 * bottom (send), everything else is plain functions.
 */
object ImageApi {
    val DEFAULT_ORDER = listOf(ImageProviderId.GEMINI, ImageProviderId.NVIDIA, ImageProviderId.CUSTOM)

    fun parseOrder(saved: String?): List<ImageProviderId> {
        if (saved.isNullOrBlank()) return DEFAULT_ORDER
        val ids = saved.split(',').mapNotNull { n -> ImageProviderId.entries.firstOrNull { it.name == n.trim().uppercase() } }.distinct()
        return ids + DEFAULT_ORDER.filter { it !in ids }
    }

    /** Aspect ratio string closest to width x height, from the ones Gemini/Imagen accept. */
    fun aspect(w: Int, h: Int): String {
        val options = listOf("1:1" to 1.0, "2:3" to 2.0 / 3, "3:2" to 1.5, "3:4" to 0.75, "4:3" to 4.0 / 3, "9:16" to 9.0 / 16, "16:9" to 16.0 / 9)
        val r = w.toDouble() / h
        return options.minBy { kotlin.math.abs(it.second - r) }.first
    }

    /** NVIDIA's FLUX/SDXL only take some sizes; pick the closest allowed pair with the same shape. */
    fun nvidiaSize(w: Int, h: Int): Pair<Int, Int> {
        val allowed = listOf(1024 to 1024, 768 to 1344, 1344 to 768, 896 to 1152, 1152 to 896, 832 to 1216, 1216 to 832)
        val r = w.toDouble() / h
        return allowed.minBy { kotlin.math.abs(it.first.toDouble() / it.second - r) }
    }

    /** OpenAI style size string: only the sizes most servers accept. */
    fun openAiSize(w: Int, h: Int): String = when {
        w == h -> "1024x1024"
        w < h -> "1024x1536"
        else -> "1536x1024"
    }

    fun build(c: ImageProviderConfig, prompt: String, w: Int, h: Int): ImageRequest = when (c.id) {
        ImageProviderId.GEMINI -> if (c.model.startsWith("imagen")) {
            ImageRequest(
                "${c.baseUrl.trimEnd('/')}/models/${c.model}:predict",
                mapOf("x-goog-api-key" to c.apiKey),
                JSONObject()
                    .put("instances", JSONArray().put(JSONObject().put("prompt", prompt)))
                    .put("parameters", JSONObject().put("sampleCount", 1).put("aspectRatio", imagenAspect(w, h)))
                    .toString(),
            )
        } else {
            ImageRequest(
                "${c.baseUrl.trimEnd('/')}/models/${c.model}:generateContent",
                mapOf("x-goog-api-key" to c.apiKey),
                JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                    .put("generationConfig", JSONObject()
                        .put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
                        .put("imageConfig", JSONObject().put("aspectRatio", aspect(w, h))))
                    .toString(),
            )
        }
        ImageProviderId.NVIDIA -> {
            val (nw, nh) = nvidiaSize(w, h)
            val body = if (c.model.contains("stable-diffusion")) {
                JSONObject()
                    .put("text_prompts", JSONArray().put(JSONObject().put("text", prompt).put("weight", 1)))
                    .put("width", nw).put("height", nh).put("cfg_scale", 5).put("steps", 30).put("seed", 0).put("samples", 1)
            } else {
                JSONObject().put("prompt", prompt).put("width", nw).put("height", nh).put("seed", 0).put("steps", 4)
            }
            ImageRequest(
                "${c.baseUrl.trimEnd('/')}/${c.model.trim('/')}",
                mapOf("Authorization" to "Bearer ${c.apiKey}", "Accept" to "application/json"),
                body.toString(),
            )
        }
        ImageProviderId.CUSTOM -> {
            val base = c.baseUrl.trim().trimEnd('/')
            ImageRequest(
                if (base.endsWith("/images/generations")) base else "$base/images/generations",
                if (c.apiKey.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer ${c.apiKey}"),
                JSONObject().put("model", c.model).put("prompt", prompt).put("n", 1)
                    .put("size", openAiSize(w, h)).put("response_format", "b64_json").toString(),
            )
        }
    }

    private fun imagenAspect(w: Int, h: Int): String = when (aspect(w, h)) {
        "2:3" -> "3:4" // Imagen has no 2:3, 3:4 is the nearest tall one
        "3:2" -> "4:3"
        else -> aspect(w, h)
    }

    /** What came back: image bytes, or a URL to fetch them from (some OpenAI style servers). */
    sealed class Parsed {
        class Bytes(val data: ByteArray) : Parsed()
        data class Link(val url: String) : Parsed()
    }

    fun parse(id: ImageProviderId, body: String): Parsed {
        val o = try { JSONObject(body) } catch (e: Exception) { throw ImageApiException("reply is not JSON") }
        o.optJSONObject("error")?.let { throw ImageApiException(it.optString("message", "error").take(200)) }
        when (id) {
            ImageProviderId.GEMINI -> {
                o.optJSONArray("predictions")?.optJSONObject(0)?.optString("bytesBase64Encoded")?.takeIf { it.isNotEmpty() }
                    ?.let { return Parsed.Bytes(b64(it)) }
                val cands = o.optJSONArray("candidates") ?: throw ImageApiException(blockReason(o) ?: "no image in reply")
                for (i in 0 until cands.length()) {
                    val parts = cands.optJSONObject(i)?.optJSONObject("content")?.optJSONArray("parts") ?: continue
                    for (j in 0 until parts.length()) {
                        val p = parts.optJSONObject(j) ?: continue
                        val inline = p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data") ?: continue
                        val data = inline.optString("data")
                        if (data.isNotEmpty()) return Parsed.Bytes(b64(data))
                    }
                }
                val finish = cands.optJSONObject(0)?.optString("finishReason").orEmpty()
                throw ImageApiException("no image in reply" + if (finish.isNotEmpty()) " ($finish)" else "")
            }
            ImageProviderId.NVIDIA -> {
                val arts = o.optJSONArray("artifacts")
                val a = arts?.optJSONObject(0)
                if (a != null) {
                    val reason = a.optString("finishReason", "SUCCESS")
                    if (reason == "CONTENT_FILTERED") throw ImageApiException("blocked by the content filter")
                    val data = a.optString("base64")
                    if (data.isNotEmpty()) return Parsed.Bytes(b64(data))
                }
                o.optString("image").takeIf { it.isNotEmpty() }?.let { return Parsed.Bytes(b64(it.substringAfter("base64,"))) }
                throw ImageApiException(o.optString("detail").ifEmpty { "no image in reply" }.take(200))
            }
            ImageProviderId.CUSTOM -> {
                val d = o.optJSONArray("data")?.optJSONObject(0) ?: throw ImageApiException("no image in reply")
                d.optString("b64_json").takeIf { it.isNotEmpty() }?.let { return Parsed.Bytes(b64(it)) }
                d.optString("url").takeIf { it.startsWith("http") }?.let { return Parsed.Link(it) }
                throw ImageApiException("no image in reply")
            }
        }
    }

    private fun blockReason(o: JSONObject): String? =
        o.optJSONObject("promptFeedback")?.optString("blockReason")?.takeIf { it.isNotEmpty() }?.let { "blocked: $it" }

    private fun b64(s: String): ByteArray = try { Base64.getMimeDecoder().decode(s) } catch (e: Exception) {
        throw ImageApiException("image data is not valid base64")
    }

    /** Checks the bytes start like a PNG, JPEG or WebP. */
    fun looksLikeImage(b: ByteArray): Boolean = b.size > 12 && (
        (b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte()) ||
            (b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()) ||
            (b[0] == 'R'.code.toByte() && b[8] == 'W'.code.toByte()))

    // ---- HTTP ----

    fun send(req: ImageRequest, connectMs: Int = 15_000, readMs: Int = 120_000): String {
        val conn = URL(req.url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = connectMs
            conn.readTimeout = readMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            req.headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.outputStream.use { it.write(req.body.toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = try { JSONObject(text).optJSONObject("error")?.optString("message") } catch (e: Exception) { null }
                throw ImageApiException("HTTP $code ${(msg ?: text).take(150)}")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    fun fetch(url: String): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000; conn.readTimeout = 60_000
            if (conn.responseCode != 200) throw ImageApiException("image download HTTP ${conn.responseCode}")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    /** Generate with one provider, returns the image bytes. */
    fun generate(c: ImageProviderConfig, prompt: String, w: Int, h: Int): ByteArray {
        val bytes = when (val p = parse(c.id, send(build(c, prompt, w, h)))) {
            is Parsed.Bytes -> p.data
            is Parsed.Link -> fetch(p.url)
        }
        if (!looksLikeImage(bytes)) throw ImageApiException("reply was not an image")
        return bytes
    }
}
