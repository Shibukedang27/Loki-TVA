package com.loki.agent.pins

import org.json.JSONArray
import org.json.JSONObject

enum class PinStatus { REVIEW, APPROVED, POSTING, POSTED, SKIPPED, FAILED }

data class PinItem(
    val id: String,
    val productId: String,
    val title: String,
    val description: String,
    val link: String,
    val board: String,
    val image: String,          // path of the finished 1000x1500 JPEG
    val at: Long,               // planned posting time
    val status: PinStatus,
    val error: String = "",
    val created: Long = 0L,
    val postedAt: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("productId", productId).put("title", title)
        .put("description", description).put("link", link).put("board", board).put("image", image)
        .put("at", at).put("status", status.name).put("error", error).put("created", created).put("postedAt", postedAt)

    companion object {
        fun fromJson(o: JSONObject) = PinItem(
            o.getString("id"), o.optString("productId"), o.optString("title"), o.optString("description"),
            o.optString("link"), o.optString("board"), o.optString("image"), o.optLong("at"),
            runCatching { PinStatus.valueOf(o.optString("status")) }.getOrDefault(PinStatus.REVIEW),
            o.optString("error"), o.optLong("created"), o.optLong("postedAt"),
        )

        fun listToJson(list: List<PinItem>) = JSONArray().also { a -> list.forEach { a.put(it.toJson()) } }.toString()
        fun listFromJson(s: String): List<PinItem> = try {
            val a = JSONArray(s); (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
        } catch (e: Exception) { emptyList() }
    }
}
