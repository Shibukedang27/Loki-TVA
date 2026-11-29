package com.loki.agent.bots

import org.json.JSONArray
import org.json.JSONObject

/**
 * A bot inside Loki: its own name, look, voice, model, tools, schedule and chat.
 * [tools] is a subset of ToolRunner.ALL (plus "handoff" for the main bot).
 * [provider] = provider id to try first ("" = the normal chain), [model] = model override for that provider ("" = its default).
 */
data class Bot(
    val id: String,
    val name: String,
    val glyph: String,
    val persona: String,
    val provider: String = "",
    val model: String = "",
    val tools: Set<String> = emptySet(),
    val schedule: String = "",
    val task: String = "",
    val dailyCap: Int = 20,
    val enabled: Boolean = true,
    val template: String = "",
    val main: Boolean = false,
    val created: Long = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("glyph", glyph).put("persona", persona)
        .put("provider", provider).put("model", model).put("tools", JSONArray(tools.sorted()))
        .put("schedule", schedule).put("task", task).put("dailyCap", dailyCap).put("enabled", enabled)
        .put("template", template).put("main", main).put("created", created)

    companion object {
        const val MAIN_ID = "friday"
        const val HANDOFF = "handoff"
        const val MAX_CAP = 200

        fun fromJson(o: JSONObject): Bot {
            val t = o.optJSONArray("tools") ?: JSONArray()
            return Bot(
                id = o.getString("id"), name = o.optString("name", "Bot"), glyph = o.optString("glyph", "◆"),
                persona = o.optString("persona"), provider = o.optString("provider"), model = o.optString("model"),
                tools = (0 until t.length()).map { t.getString(it) }.toSet(), schedule = o.optString("schedule"),
                task = o.optString("task"), dailyCap = o.optInt("dailyCap", 20).coerceIn(0, MAX_CAP),
                enabled = o.optBoolean("enabled", true), template = o.optString("template"),
                main = o.optBoolean("main", false), created = o.optLong("created", 0),
            )
        }

        /** Makes a safe id from a name: "Pin Maker" -> "pin-maker", "pin-maker-2" if taken. */
        fun idFor(name: String, taken: Set<String>): String {
            val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(24).ifEmpty { "bot" }
            if (base !in taken) return base
            var i = 2
            while ("$base-$i" in taken) i++
            return "$base-$i"
        }
    }
}

/** Starting points on the Bots screen. */
object BotTemplates {
    private val PINS = setOf("plan_pins", "pin_queue", "post_next_pin", "make_image")
    private val SHOP = setOf("search_products", "compare_prices", "food_search", "add_to_cart", "open_cart")

    val FRIDAY = Bot(
        Bot.MAIN_ID, "FRIDAY", "◉",
        "", tools = emptySet(), template = "friday", main = true, dailyCap = 60,
    )

    val ALL: List<Bot> = listOf(
        Bot("", "Pin Maker", "▲", "Loki's Pinterest bot: plans pins, makes the images and keeps the queue tidy. Short, practical answers.",
            tools = PINS + "open_site", schedule = "daily 09:00", task = "Plan today's pins and tell me what's waiting for review.", template = "pins", dailyCap = 15),
        Bot("", "Job Watcher", "◇", "Loki's job bot: watches internship and job updates and sums them up with what to do next. Direct and honest.",
            tools = setOf("list_jobs", "add_reminder", "read_agenda", "open_site"), schedule = "weekdays 18:30",
            task = "List job updates from the last 2 days and remind me of anything with a deadline.", template = "jobs", dailyCap = 10),
        Bot("", "Shopper", "◈", "Loki's shopping bot: finds things, compares prices across apps and fills carts. Never pays, never orders: he taps Pay himself.",
            tools = SHOP + setOf("add_reminder"), template = "shop", dailyCap = 20),
        Bot("", "Study Buddy", "◎", "Loki's study bot: explains topics simply, quizzes him, and makes revision reminders. Patient, no fluff.",
            tools = setOf("add_reminder", "cancel_reminder", "read_agenda"), schedule = "daily 20:00",
            task = "Ask me one quick revision question from what I'm studying and set a reminder for tomorrow's revision if I want.", template = "study", dailyCap = 15),
        Bot("", "Game Session", "▣", "Loki's game bot: runs a short recorded game session and makes a 30-60s vertical clip, then can re-edit it in Loki's editor (speed, text, music, captions). Never buys anything in a game.",
            tools = setOf("game_session") + com.loki.agent.editor.EditorTools.NAMES, schedule = "daily 21:00", task = "Run today's game session.", template = "game", dailyCap = 6),
        Bot("", "Editor", "▶", "Loki's video bot: cuts long videos into shorts, adds titles, speed ramps, captions and music, and exports to Movies/Loki. Never posts anything.",
            tools = com.loki.agent.editor.EditorTools.NAMES.toSet(), template = "editor", dailyCap = 15),
    )

    fun byKey(key: String) = ALL.firstOrNull { it.template == key }
}
