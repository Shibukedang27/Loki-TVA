package com.loki.agent.vault

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class VaultEntry(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val username: String = "",
    val password: String = "",
    val url: String = "",
    val notes: String = "",
    val updated: Long = System.currentTimeMillis(),
)

object VaultCodec {
    fun encode(list: List<VaultEntry>): ByteArray {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("id", it.id).put("title", it.title).put("username", it.username)
                .put("password", it.password).put("url", it.url).put("notes", it.notes).put("updated", it.updated))
        }
        return JSONObject().put("v", 1).put("entries", a).toString().toByteArray(Charsets.UTF_8)
    }

    fun decode(bytes: ByteArray): List<VaultEntry> {
        val o = JSONObject(String(bytes, Charsets.UTF_8))
        val a = o.getJSONArray("entries")
        return (0 until a.length()).map { i ->
            val e = a.getJSONObject(i)
            VaultEntry(e.getString("id"), e.getString("title"), e.optString("username"), e.optString("password"),
                e.optString("url"), e.optString("notes"), e.optLong("updated"))
        }
    }

    /** Import merge: newer copy of the same id wins, new ids get added. */
    fun merge(current: List<VaultEntry>, incoming: List<VaultEntry>): List<VaultEntry> {
        val map = current.associateBy { it.id }.toMutableMap()
        incoming.forEach { e -> val old = map[e.id]; if (old == null || e.updated > old.updated) map[e.id] = e }
        return map.values.sortedBy { it.title.lowercase() }
    }
}
