package com.loki.agent.pins

import com.loki.agent.brain.ChatMsg
import org.json.JSONArray
import org.json.JSONObject

data class PinCopy(val title: String, val body: String, val hashtags: List<String>)

/** Prompts for the pin picture and the pin text, and turning model output into a pin. */
object PinText {
    val STYLES = linkedMapOf(
        "clean" to "bright clean product photography, soft natural light, white and light wood tones, minimal",
        "cozy" to "warm cozy lifestyle scene, soft golden light, plants and textiles, homely",
        "bold" to "bold saturated colours, strong contrast, modern graphic look",
        "pastel" to "soft pastel colours, airy and light, gentle shadows, aesthetic",
        "luxury" to "dark moody premium look, marble and brass details, dramatic lighting",
        "flatlay" to "top-down flat lay on a neat desk or table, styled props, even light",
    )

    const val TITLE_MAX = 100
    const val DESC_MAX = 500

    /**
     * Prompt for the picture. [background] = only a backdrop because the product photo goes on top.
     * We ask for no text since the title is drawn on the phone (generated text comes out garbled).
     */
    fun imagePrompt(p: Product, style: String, background: Boolean = false): String {
        val look = STYLES[style] ?: STYLES.getValue("clean")
        val about = p.description.replace(Regex("\\s+"), " ").trim().take(220)
        val subject = if (background)
            "An empty styled background scene that would suit \"${p.title}\", with clear space in the middle for a product photo"
        else
            "A Pinterest style photo of ${p.title}" + if (about.isNotEmpty()) ". About it: $about" else ""
        return "$subject. Style: $look. Vertical 2:3 portrait composition. " +
            "No text, no letters, no words, no logos, no watermark."
    }

    fun writerMessages(p: Product, hasLink: Boolean): List<ChatMsg> = listOf(
        ChatMsg(
            "system",
            "You write Pinterest pins for a small Indian home and study gear page. Write plain, friendly English. " +
                "No fake claims, no prices, no emojis. Reply with only a JSON object: " +
                "{\"title\": \"max 90 characters\", \"description\": \"2 or 3 short sentences, max 300 characters\", " +
                "\"hashtags\": [\"4 to 6 tags without #\"]}",
        ),
        ChatMsg(
            "user",
            "Product: ${p.title}\nDetails: ${p.description.ifBlank { "none" }}\nTags: ${p.tags.ifBlank { "none" }}\n" +
                (if (hasLink) "The pin links to the product page." else "The pin has no link, it is an idea pin."),
        ),
    )

    /** Pulls the JSON out of the model reply. Returns null if it isn't usable. */
    fun parseWriter(raw: String): PinCopy? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val o = try { JSONObject(raw.substring(start, end + 1)) } catch (e: Exception) { return null }
        val title = clean(o.optString("title")).take(TITLE_MAX).trim()
        val body = clean(o.optString("description"))
        if (title.length < 3 || body.length < 10) return null
        val tags = when (val h = o.opt("hashtags")) {
            is JSONArray -> (0 until h.length()).map { h.optString(it) }
            is String -> h.split(Regex("[,\\s]+"))
            else -> emptyList()
        }
        return PinCopy(title, body, tags(tags))
    }

    private fun clean(s: String) = s.replace(Regex("[\\p{So}\\p{Cn}]"), "").replace(Regex("\\s+"), " ").trim()

    /** "#DeskSetup" style tags, no duplicates, at most 6. */
    fun tags(raw: List<String>): List<String> = raw
        .map { t -> t.trim().trimStart('#').split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
            .joinToString("") { w -> w.replaceFirstChar { it.uppercase() } } }
        .filter { it.length in 2..30 }
        .distinctBy { it.lowercase() }
        .take(6)
        .map { "#$it" }

    /** Used when no model answers: still a decent pin. */
    fun fallback(p: Product): PinCopy {
        val body = p.description.ifBlank { "A simple pick for your space: ${p.title}." }
        val tags = tags(p.tags.split(',') + p.title.split(' ').filter { it.length > 3 }.take(3))
        return PinCopy(p.title.take(TITLE_MAX), body, tags)
    }

    /**
     * Final description: text + hashtags + disclosure, under 500 characters. The disclosure always
     * stays whole; the text is shortened at a word boundary and hashtags are dropped first.
     */
    fun description(copy: PinCopy, disclosure: String, affiliate: Boolean): String {
        val disc = if (affiliate && disclosure.isNotBlank()) disclosure.trim() else ""
        var tags = copy.hashtags
        fun build(body: String) = listOf(body, tags.joinToString(" "), disc).filter { it.isNotBlank() }.joinToString("\n\n")
        var body = copy.body.trim()
        while (build(body).length > DESC_MAX && tags.isNotEmpty()) tags = tags.dropLast(1)
        if (build(body).length > DESC_MAX) {
            val room = DESC_MAX - build("").length - 4
            body = body.take(maxOf(0, room)).substringBeforeLast(' ').trimEnd(',', '.', ' ') + "..."
        }
        return build(body)
    }
}
