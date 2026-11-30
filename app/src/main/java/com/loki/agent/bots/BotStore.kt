package com.loki.agent.bots

import com.loki.agent.brain.ChatMsg
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One line in the audit log: every tool call a bot makes (or was refused), and handoffs. */
data class AuditEntry(val at: Long, val bot: String, val tool: String, val ok: Boolean, val status: String, val counted: Boolean = true) {
    fun toJson(): JSONObject = JSONObject().put("at", at).put("bot", bot).put("tool", tool).put("ok", ok).put("status", status).put("counted", counted)
    companion object {
        fun fromJson(o: JSONObject) = AuditEntry(o.getLong("at"), o.getString("bot"), o.getString("tool"), o.optBoolean("ok"),
            o.optString("status"), o.optBoolean("counted", true))
    }
}

/**
 * Bots on disk, under [dir]:
 *   bots.json             the list
 *   bots/<id>/chat.json   that bot's own chat history (last 200 messages)
 *   bots/<id>/memory.json short notes the bot keeps (last 50)
 *   audit.jsonl           every tool call by any bot (last 2000 lines)
 *   runs.json             last scheduled run per bot
 * Plain files: no Android needed, so it's tested with a temp folder.
 */
class BotStore(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val listFile = File(dir, "bots.json")
    private val auditFile = File(dir, "audit.jsonl")
    private val runsFile = File(dir, "runs.json")

    init { dir.mkdirs() }

    @Synchronized
    fun all(): List<Bot> {
        val saved = if (listFile.exists()) try {
            JSONArray(listFile.readText()).let { a -> (0 until a.length()).map { Bot.fromJson(a.getJSONObject(it)) } }
        } catch (e: Exception) { emptyList() } else emptyList()
        // the main bot always exists and always comes first
        val main = saved.firstOrNull { it.id == Bot.MAIN_ID } ?: BotTemplates.FRIDAY.copy(created = clock())
        return listOf(main.copy(main = true)) + saved.filter { it.id != Bot.MAIN_ID }.map { it.copy(main = false) }
    }

    fun get(id: String): Bot? = all().firstOrNull { it.id == id }
    fun main(): Bot = all().first()

    @Synchronized
    fun save(bot: Bot): Bot {
        val list = all().toMutableList()
        val clean = sanitize(bot, list.map { it.id }.toSet() - bot.id)
        val i = list.indexOfFirst { it.id == clean.id }
        if (i >= 0) list[i] = clean else list += clean
        write(list); return clean
    }

    /** New bot from a template or from scratch; gets a fresh id. */
    @Synchronized
    fun create(from: Bot): Bot {
        val taken = all().map { it.id }.toSet()
        return save(from.copy(id = Bot.idFor(from.name, taken + Bot.MAIN_ID), main = false, created = clock()))
    }

    @Synchronized
    fun clone(id: String): Bot? {
        val b = get(id) ?: return null
        if (b.main) return null
        return create(b.copy(name = "${b.name} copy".take(30)))
    }

    /** Deletes the bot with its chat and memory. The main bot can't be deleted. */
    @Synchronized
    fun delete(id: String): Boolean {
        if (id == Bot.MAIN_ID) return false
        val list = all()
        if (list.none { it.id == id }) return false
        write(list.filter { it.id != id })
        File(dir, "bots/$id").deleteRecursively()
        return true
    }

    private fun sanitize(b: Bot, otherIds: Set<String>): Bot {
        val id = if (b.id.isBlank()) Bot.idFor(b.name, otherIds + Bot.MAIN_ID) else b.id
        return b.copy(
            id = id, name = b.name.trim().take(30).ifEmpty { "Bot" }, glyph = b.glyph.trim().take(2).ifEmpty { "◆" },
            persona = b.persona.take(1200), task = b.task.take(600),
            tools = BotScope.clean(b.tools, id == Bot.MAIN_ID), dailyCap = b.dailyCap.coerceIn(0, Bot.MAX_CAP),
            schedule = b.schedule.trim().takeIf { it.isEmpty() || BotSchedule.parse(it) != null } ?: "",
        )
    }

    private fun write(list: List<Bot>) {
        val a = JSONArray(); list.forEach { a.put(it.toJson()) }
        listFile.writeText(a.toString())
    }

    // ---- chat + memory, one folder per bot ----

    private fun botDir(id: String) = File(dir, "bots/$id").apply { mkdirs() }

    @Synchronized
    fun history(id: String): List<ChatMsg> {
        val f = File(botDir(id), "chat.json")
        if (!f.exists()) return emptyList()
        return try {
            JSONArray(f.readText()).let { a -> (0 until a.length()).map { a.getJSONObject(it).let { o -> ChatMsg(o.getString("role"), o.getString("content")) } } }
        } catch (e: Exception) { emptyList() }
    }

    @Synchronized
    fun appendHistory(id: String, vararg msgs: ChatMsg) {
        val all = (history(id) + msgs).takeLast(200)
        val a = JSONArray(); all.forEach { a.put(JSONObject().put("role", it.role).put("content", it.content)) }
        File(botDir(id), "chat.json").writeText(a.toString())
    }

    @Synchronized
    fun clearHistory(id: String) { File(botDir(id), "chat.json").delete() }

    @Synchronized
    fun memory(id: String): List<String> {
        val f = File(botDir(id), "memory.json")
        if (!f.exists()) return emptyList()
        return try { JSONArray(f.readText()).let { a -> (0 until a.length()).map { a.getString(it) } } } catch (e: Exception) { emptyList() }
    }

    @Synchronized
    fun remember(id: String, note: String) {
        val n = note.trim().take(300); if (n.isEmpty()) return
        val all = (memory(id).filter { !it.equals(n, true) } + n).takeLast(com.loki.agent.brain.ChatMemory.MAX_FACTS)
        File(botDir(id), "memory.json").writeText(JSONArray(all).toString())
    }

    // ---- team thread: bots asking each other ----

    @Synchronized
    fun appendTeam(m: TeamMsg) {
        val f = File(dir, "team.json")
        val all = (team() + m).takeLast(300)
        val a = JSONArray(); all.forEach { a.put(JSONObject().put("at", it.at).put("from", it.from).put("to", it.to).put("task", it.task).put("reply", it.reply).put("ok", it.ok)) }
        dir.mkdirs(); f.writeText(a.toString())
    }

    @Synchronized
    fun team(): List<TeamMsg> {
        val f = File(dir, "team.json")
        if (!f.exists()) return emptyList()
        return try {
            JSONArray(f.readText()).let { a -> (0 until a.length()).map { a.getJSONObject(it).let { o ->
                TeamMsg(o.getLong("at"), o.getString("from"), o.getString("to"), o.getString("task"), o.getString("reply"), o.optBoolean("ok")) } } }
        } catch (e: Exception) { emptyList() }
    }

    // ---- audit + caps ----

    @Synchronized
    fun audit(e: AuditEntry) {
        auditFile.appendText(e.toJson().toString() + "\n")
        if (auditFile.length() > 600_000) auditFile.writeText(auditFile.readLines().takeLast(2000).joinToString("\n", postfix = "\n"))
    }

    @Synchronized
    fun auditLog(bot: String? = null, limit: Int = 200): List<AuditEntry> {
        if (!auditFile.exists()) return emptyList()
        return auditFile.readLines().mapNotNull { l -> try { AuditEntry.fromJson(JSONObject(l)) } catch (e: Exception) { null } }
            .filter { bot == null || it.bot == bot }.takeLast(limit)
    }

    /** Tool actions this bot used today (refusals don't count). */
    fun usedToday(bot: String, zone: ZoneId): Int {
        val today: LocalDate = Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate()
        return auditLog(bot, 2000).count { it.counted && it.ok && Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() == today }
    }

    @Synchronized
    fun lastRuns(): Map<String, Long> = if (!runsFile.exists()) emptyMap() else try {
        JSONObject(runsFile.readText()).let { o -> o.keys().asSequence().associateWith { o.getLong(it) } }
    } catch (e: Exception) { emptyMap() }

    @Synchronized
    fun markRun(id: String, at: Long) {
        val m = lastRuns() + (id to at)
        val o = JSONObject(); m.forEach { (k, v) -> o.put(k, v) }
        runsFile.writeText(o.toString())
    }
}
