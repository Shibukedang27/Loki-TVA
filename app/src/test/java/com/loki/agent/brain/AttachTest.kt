package com.loki.agent.brain

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachTest {
    private val photo = Attach.File("cat.jpg", "image/jpeg", 120_000, "/data/x/files/attachments/1_cat.jpg")
    private val notes = Attach.File("notes.txt", "text/plain", 20, "/data/x/files/attachments/2_notes.txt")
    private val cv = Attach.File("cv.pdf", "application/pdf", 2_500_000, "/data/x/files/attachments/3_cv.pdf")
    private val zip = Attach.File("a|b].zip", "application/zip", 10, "/data/x/files/attachments/4_ab.zip")

    private val loader = object : Attach.Loader {
        override fun imageDataUrl(path: String) = "data:image/jpeg;base64,AAA"
        override fun pdfPages(path: String, max: Int) = List(minOf(max, 2)) { "data:image/jpeg;base64,P$it" }
        override fun text(path: String, max: Int) = "buy milk"
    }

    @Test fun markersRoundTrip() {
        val t = Attach.compose("what is this?", listOf(photo, zip))
        val back = Attach.parse(t)
        assertEquals(listOf("cat.jpg", "a/b).zip"), back.map { it.name })
        assertEquals(120_000L, back[0].size)
        assertEquals("what is this?", Attach.strip(t))
        assertEquals("[cat.jpg attached]", Attach.brief(photo.marker()))
    }

    @Test fun newestMessageIsExpandedForTheModel() {
        val old = ChatMsg("user", Attach.compose("earlier", listOf(photo)))
        val now = ChatMsg("user", Attach.compose("check these", listOf(photo, notes, cv, zip)))
        val out = Attach.expand(listOf(ChatMsg("system", "sys"), old, ChatMsg("assistant", "ok"), now), loader)
        assertEquals("earlier\n[cat.jpg attached]", out[1].content)
        assertTrue(out[1].images.isEmpty())
        val m = out.last()
        assertEquals(3, m.images.size)             // photo + 2 pdf pages
        assertTrue(m.content.contains("buy milk"))
        assertTrue(m.content.contains("a/b).zip (application/zip, 10 B) (only the name and type are known)"))
        assertFalse(m.content.contains("/data/x"))
    }

    @Test fun visionRequestsAndFallbacks() {
        val body = JSONObject(LlmClient.requestBody("m", listOf(ChatMsg("user", "hi", listOf("data:image/jpeg;base64,AAA")))))
        val c = body.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals("image_url", c.getJSONObject(1).getString("type"))
        assertEquals("hi", JSONObject(LlmClient.requestBody("m", listOf(ChatMsg("user", "hi")))).getJSONArray("messages").getJSONObject(0).getString("content"))
        assertTrue(Attach.withoutImages(listOf(ChatMsg("user", "x", listOf("d")))).single().let { it.images.isEmpty() && it.content.contains("can't see images") })
        assertEquals("meta-llama/llama-4-scout-17b-16e-instruct", Attach.visionModel("https://api.groq.com/openai/v1", "llama-3.1-8b-instant"))
        assertEquals("gemini-2.5-flash", Attach.visionModel("https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash"))
    }
}
