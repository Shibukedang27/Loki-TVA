package com.loki.agent.data

import android.content.Context
import com.loki.agent.core.EngineState
import com.loki.agent.core.StateCodec
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Reminder(val id: Long, val at: Long, val text: String)

/** In-app reminders, saved as a small JSON file. */
class ReminderStore(context: Context) {
    private val file = File(context.filesDir, "reminders.json")

    @Synchronized
    fun all(): List<Reminder> {
        if (!file.exists()) return emptyList()
        return try {
            val a = JSONArray(file.readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i); Reminder(o.getLong("id"), o.getLong("at"), o.getString("text"))
            }.sortedBy { it.at }
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun add(at: Long, text: String): Reminder {
        val r = Reminder(System.currentTimeMillis(), at, text.trim())
        save(all() + r); return r
    }

    @Synchronized
    fun remove(id: Long) = save(all().filterNot { it.id == id })

    /** drop reminders that are more than 2 days old */
    @Synchronized
    fun prune(now: Long) {
        val keep = all().filter { now - it.at < 2 * 24 * 3600_000L }
        if (keep.size != all().size) save(keep)
    }

    private fun save(list: List<Reminder>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("at", it.at).put("text", it.text)) }
        file.writeText(a.toString())
    }
}

class StateStore(context: Context) {
    private val file = File(context.filesDir, "engine_state.json")
    @Synchronized fun load(): EngineState = StateCodec.decode(if (file.exists()) file.readText() else null)
    @Synchronized fun save(s: EngineState) = file.writeText(StateCodec.encode(s))
}

data class LogLine(val time: Long, val tag: String, val text: String)

/** Everything Loki does gets a line here so you can check it later. Local file only. */
class ActionLog(context: Context) {
    private val file = File(context.filesDir, "actions.log")

    @Synchronized
    fun add(tag: String, text: String) {
        val clean = text.replace('\n', ' ').replace('\t', ' ')
        file.appendText("${System.currentTimeMillis()}\t$tag\t$clean\n")
        if (file.length() > 200_000) {
            val lines = file.readLines().takeLast(800)
            file.writeText(lines.joinToString("\n", postfix = "\n"))
        }
    }

    @Synchronized
    fun recent(max: Int = 300): List<LogLine> {
        if (!file.exists()) return emptyList()
        return file.readLines().takeLast(max).mapNotNull {
            val parts = it.split('\t', limit = 3)
            if (parts.size == 3) parts[0].toLongOrNull()?.let { t -> LogLine(t, parts[1], parts[2]) } else null
        }.reversed()
    }

    @Synchronized fun clear() { file.delete() }
}
