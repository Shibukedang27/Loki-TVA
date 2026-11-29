package com.loki.agent.pins

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/** Something to pin. A product without a link works as a plain topic pin. */
data class Product(
    val id: String,
    val title: String,
    val description: String = "",
    val link: String = "",
    val photo: String = "",      // path inside the app's files, copied from the gallery
    val board: String = "",
    val tags: String = "",       // "desk setup, study table" -> hashtags hints
    val lastPinned: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("description", description)
        .put("link", link).put("photo", photo).put("board", board).put("tags", tags).put("lastPinned", lastPinned)

    companion object {
        fun fromJson(o: JSONObject) = Product(
            o.getString("id"), o.optString("title"), o.optString("description"), o.optString("link"),
            o.optString("photo"), o.optString("board"), o.optString("tags"), o.optLong("lastPinned"),
        )

        fun listToJson(list: List<Product>) = JSONArray().also { a -> list.forEach { a.put(it.toJson()) } }.toString()
        fun listFromJson(s: String): List<Product> = try {
            val a = JSONArray(s); (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
        } catch (e: Exception) { emptyList() }
    }
}

object Csv {
    /** Splits CSV text into rows. Handles quotes, "" inside quotes, commas and newlines in quotes. */
    fun rows(text: String): List<List<String>> {
        val out = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        val t = text.removePrefix("\uFEFF")
        while (i < t.length) {
            val c = t[i]
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < t.length && t[i + 1] == '"') { cell.append('"'); i++ } else quoted = false
                } else cell.append(c)
            } else when (c) {
                '"' -> quoted = true
                ',' -> { row.add(cell.toString()); cell.clear() }
                '\r' -> {}
                '\n' -> { row.add(cell.toString()); cell.clear(); out.add(row); row = mutableListOf() }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString()); out.add(row) }
        return out.filter { r -> r.any { it.isNotBlank() } }
    }

    /**
     * Products from a CSV with a header row. Known columns (any order, case ignored):
     * title/name, description/desc, link/url/amazon_url, board, tags. Rows without a title are skipped.
     * Returns the products and a list of problems to show.
     */
    fun products(text: String, newId: () -> String): Pair<List<Product>, List<String>> {
        val rows = rows(text)
        if (rows.isEmpty()) return emptyList<Product>() to listOf("file is empty")
        val head = rows.first().map { it.trim().lowercase() }
        fun col(vararg names: String) = head.indexOfFirst { it in names }
        val ti = col("title", "name", "product")
        if (ti < 0) return emptyList<Product>() to listOf("no 'title' column in the first row")
        val di = col("description", "desc", "details")
        val li = col("link", "url", "amazon_url", "amazon link", "affiliate_link")
        val bi = col("board")
        val gi = col("tags", "keywords", "hashtags")
        val problems = mutableListOf<String>()
        val list = rows.drop(1).mapIndexedNotNull { n, r ->
            fun get(i: Int) = if (i in r.indices) r[i].trim() else ""
            val title = get(ti)
            if (title.isEmpty()) { problems += "row ${n + 2}: no title, skipped"; return@mapIndexedNotNull null }
            val link = get(li)
            if (link.isNotEmpty() && !link.startsWith("http")) problems += "row ${n + 2}: link doesn't start with http"
            Product(newId(), title.take(200), get(di).take(1000), link, "", get(bi), get(gi))
        }
        return list to problems
    }
}

object AmazonLink {
    private fun isAmazon(host: String) = Regex("""(^|\.)amazon\.[a-z.]+$""").containsMatchIn(host)

    /**
     * Puts the Associates tag on amazon.* links (replacing any old tag). Short amzn.to links and
     * other shops are left alone.
     */
    fun withTag(link: String, tag: String): String {
        if (tag.isBlank() || link.isBlank()) return link
        val u = try { URI(link.trim()) } catch (e: Exception) { return link }
        val host = u.host?.lowercase() ?: return link
        if (!isAmazon(host)) return link
        val params = (u.rawQuery ?: "").split('&').filter { it.isNotEmpty() && !it.startsWith("tag=") }
        val q = (params + "tag=$tag").joinToString("&")
        return URI(u.scheme, u.rawAuthority, u.rawPath, null, null).toString() + "?" + q
    }
}
