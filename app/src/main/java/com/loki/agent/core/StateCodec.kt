package com.loki.agent.core

import org.json.JSONArray
import org.json.JSONObject

/** Saves the scheduler state as JSON. */
object StateCodec {
    fun encode(s: EngineState): String {
        val o = JSONObject()
        o.put("fired", JSONObject().apply { s.fired.forEach { (k, v) -> put(k, v) } })
        o.put("pending", JSONArray().apply {
            s.pending.forEach {
                put(JSONObject().put("key", it.key).put("title", it.title).put("start", it.start)
                    .put("attempts", it.attempts).put("nextAt", it.nextAt))
            }
        })
        o.put("skipped", JSONArray().apply { s.skipped.forEach { put(it) } })
        s.lastBriefDate?.let { o.put("lastBrief", it) }
        return o.toString()
    }

    fun decode(text: String?): EngineState {
        if (text.isNullOrBlank()) return EngineState()
        return try {
            val o = JSONObject(text)
            val fired = mutableMapOf<String, Long>()
            o.optJSONObject("fired")?.let { f -> f.keys().forEach { k -> fired[k] = f.getLong(k) } }
            val pending = mutableListOf<PendingAlert>()
            o.optJSONArray("pending")?.let { a ->
                for (i in 0 until a.length()) {
                    val p = a.getJSONObject(i)
                    pending += PendingAlert(p.getString("key"), p.getString("title"), p.getLong("start"),
                        p.getInt("attempts"), p.getLong("nextAt"))
                }
            }
            val skipped = mutableSetOf<String>()
            o.optJSONArray("skipped")?.let { a -> for (i in 0 until a.length()) skipped += a.getString(i) }
            EngineState(fired, pending, skipped, if (o.has("lastBrief")) o.getString("lastBrief") else null)
        } catch (e: Exception) {
            EngineState()
        }
    }
}
