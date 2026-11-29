package com.loki.agent.images

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

class ImageApiTest {
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10, 0, 0, 0, 13, 1, 2)
    private val b64 = Base64.getEncoder().encodeToString(png)

    @Test fun geminiRequest() {
        val r = ImageApi.build(ImageProviderConfig(ImageProviderId.GEMINI, ImageProviderId.GEMINI.baseUrl, "AIzaKEY", "gemini-2.5-flash-image"), "a desk", 1000, 1500)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-image:generateContent", r.url)
        assertEquals("AIzaKEY", r.headers["x-goog-api-key"])
        assertFalse("key must not be in the URL", r.url.contains("AIza"))
        val o = JSONObject(r.body)
        assertEquals("a desk", o.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text"))
        val gc = o.getJSONObject("generationConfig")
        assertEquals("IMAGE", gc.getJSONArray("responseModalities").getString(1))
        assertEquals("2:3", gc.getJSONObject("imageConfig").getString("aspectRatio"))
    }

    @Test fun imagenRequest() {
        val r = ImageApi.build(ImageProviderConfig(ImageProviderId.GEMINI, ImageProviderId.GEMINI.baseUrl, "k", "imagen-4.0-generate-001"), "a desk", 1000, 1500)
        assertTrue(r.url.endsWith("/models/imagen-4.0-generate-001:predict"))
        val o = JSONObject(r.body)
        assertEquals("a desk", o.getJSONArray("instances").getJSONObject(0).getString("prompt"))
        assertEquals("3:4", o.getJSONObject("parameters").getString("aspectRatio"))
    }

    @Test fun nvidiaFluxRequest() {
        val r = ImageApi.build(ImageProviderConfig(ImageProviderId.NVIDIA, ImageProviderId.NVIDIA.baseUrl, "nvapi-x", "black-forest-labs/flux.1-schnell"), "a lamp", 1000, 1500)
        assertEquals("https://ai.api.nvidia.com/v1/genai/black-forest-labs/flux.1-schnell", r.url)
        assertEquals("Bearer nvapi-x", r.headers["Authorization"])
        val o = JSONObject(r.body)
        assertEquals("a lamp", o.getString("prompt"))
        assertEquals(832, o.getInt("width")); assertEquals(1216, o.getInt("height"))
        assertFalse(o.has("text_prompts"))
    }

    @Test fun nvidiaSdxlRequest() {
        val r = ImageApi.build(ImageProviderConfig(ImageProviderId.NVIDIA, ImageProviderId.NVIDIA.baseUrl, "k", "stabilityai/stable-diffusion-xl"), "a lamp", 1024, 1024)
        val o = JSONObject(r.body)
        assertEquals("a lamp", o.getJSONArray("text_prompts").getJSONObject(0).getString("text"))
        assertEquals(1024, o.getInt("width"))
    }

    @Test fun openAiRequest() {
        val r = ImageApi.build(ImageProviderConfig(ImageProviderId.CUSTOM, "http://10.0.0.2:8080/v1/", "", "sd"), "a cat", 1000, 1500)
        assertEquals("http://10.0.0.2:8080/v1/images/generations", r.url)
        assertTrue(r.headers.isEmpty())
        val o = JSONObject(r.body)
        assertEquals("1024x1536", o.getString("size")); assertEquals("b64_json", o.getString("response_format")); assertEquals(1, o.getInt("n"))
        assertEquals("http://x/v1/images/generations",
            ImageApi.build(ImageProviderConfig(ImageProviderId.CUSTOM, "http://x/v1/images/generations", "k", "m"), "p", 10, 10).url)
    }

    @Test fun sizes() {
        assertEquals("1:1", ImageApi.aspect(1024, 1024)); assertEquals("16:9", ImageApi.aspect(1920, 1080))
        assertEquals(1024 to 1024, ImageApi.nvidiaSize(500, 500)); assertEquals(1216 to 832, ImageApi.nvidiaSize(1500, 1000))
        assertEquals("1536x1024", ImageApi.openAiSize(1500, 1000))
    }

    @Test fun parseGemini() {
        val body = """{"candidates":[{"content":{"parts":[{"text":"Here you go"},{"inlineData":{"mimeType":"image/png","data":"$b64"}}]}}]}"""
        assertArrayEquals(png, (ImageApi.parse(ImageProviderId.GEMINI, body) as ImageApi.Parsed.Bytes).data)
        val imagen = """{"predictions":[{"bytesBase64Encoded":"$b64","mimeType":"image/png"}]}"""
        assertArrayEquals(png, (ImageApi.parse(ImageProviderId.GEMINI, imagen) as ImageApi.Parsed.Bytes).data)
    }

    @Test fun parseGeminiRefusal() {
        expectError("SAFETY") { ImageApi.parse(ImageProviderId.GEMINI, """{"candidates":[{"content":{"parts":[{"text":"no"}]},"finishReason":"SAFETY"}]}""") }
        expectError("blocked") { ImageApi.parse(ImageProviderId.GEMINI, """{"promptFeedback":{"blockReason":"OTHER"}}""") }
        expectError("API key not valid") { ImageApi.parse(ImageProviderId.GEMINI, """{"error":{"code":400,"message":"API key not valid"}}""") }
    }

    @Test fun parseNvidia() {
        assertArrayEquals(png, (ImageApi.parse(ImageProviderId.NVIDIA, """{"artifacts":[{"base64":"$b64","finishReason":"SUCCESS"}]}""") as ImageApi.Parsed.Bytes).data)
        expectError("content filter") { ImageApi.parse(ImageProviderId.NVIDIA, """{"artifacts":[{"base64":"","finishReason":"CONTENT_FILTERED"}]}""") }
        expectError("Extra inputs") { ImageApi.parse(ImageProviderId.NVIDIA, """{"detail":"Extra inputs are not permitted"}""") }
    }

    @Test fun parseOpenAi() {
        assertArrayEquals(png, (ImageApi.parse(ImageProviderId.CUSTOM, """{"data":[{"b64_json":"$b64"}]}""") as ImageApi.Parsed.Bytes).data)
        assertEquals(ImageApi.Parsed.Link("https://x/y.png"), ImageApi.parse(ImageProviderId.CUSTOM, """{"data":[{"url":"https://x/y.png"}]}"""))
        expectError("not JSON") { ImageApi.parse(ImageProviderId.CUSTOM, "<html>") }
    }

    @Test fun imageCheck() {
        assertTrue(ImageApi.looksLikeImage(png))
        assertTrue(ImageApi.looksLikeImage(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(20)))
        assertFalse(ImageApi.looksLikeImage("{\"error\":1}xxxxxxxx".toByteArray()))
    }

    @Test fun order() {
        assertEquals(ImageApi.DEFAULT_ORDER, ImageApi.parseOrder(""))
        assertEquals(listOf(ImageProviderId.NVIDIA, ImageProviderId.GEMINI, ImageProviderId.CUSTOM), ImageApi.parseOrder("NVIDIA"))
    }

    @Test fun configToStringHidesKey() {
        assertFalse(ImageProviderConfig(ImageProviderId.NVIDIA, "", "nvapi-secret", "m").toString().contains("secret"))
    }

    private fun expectError(part: String, block: () -> Unit) {
        try { block(); fail("expected an error with '$part'") } catch (e: ImageApiException) {
            assertTrue(e.message, e.message!!.contains(part))
        }
    }
}
