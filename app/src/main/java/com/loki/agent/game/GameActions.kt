package com.loki.agent.game

import org.json.JSONArray
import org.json.JSONObject

enum class Game(val label: String, val pkg: String) {
    COC("Clash of Clans", "com.supercell.clashofclans"),
    MINECRAFT("Minecraft", "com.mojang.minecraftpe");

    companion object {
        fun find(s: String?): Game? = when (s?.trim()?.lowercase()?.replace(" ", "")) {
            "coc", "clash", "clashofclans" -> COC
            "mc", "minecraft", "minecraftbedrock", "minecraftpe" -> MINECRAFT
            else -> null
        }
    }
}

/** Screen positions are 0..1 of the screen width/height, so they work on any phone. */
sealed class GameAction {
    data class Tap(val x: Float, val y: Float, val label: String = "") : GameAction()
    data class Swipe(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val ms: Long = 300, val label: String = "") : GameAction()
    data class Hold(val x: Float, val y: Float, val ms: Long, val label: String = "") : GameAction()
    data class Wait(val ms: Long) : GameAction()
    data class Stop(val reason: String) : GameAction()

    /** Short text for captions and the log. */
    fun caption(): String = when (this) {
        is Tap -> label.ifBlank { "tap" }
        is Swipe -> label.ifBlank { "swipe" }
        is Hold -> label.ifBlank { "hold" }
        is Wait -> "wait"
        is Stop -> "stop: $reason"
    }
}

data class GameStep(val actions: List<GameAction>, val note: String, val dropped: Int = 0)

/**
 * Reads the vision model's answer. Expected JSON:
 *   {"note":"collecting gold","actions":[{"type":"tap","x":0.52,"y":0.81,"label":"collect gold"},
 *     {"type":"swipe","x1":0.5,"y1":0.7,"x2":0.5,"y2":0.3,"ms":400},{"type":"hold","x":0.5,"y":0.5,"ms":1500},
 *     {"type":"wait","ms":1000},{"type":"stop","reason":"attack finished"}]}
 * Anything odd is dropped. Taps whose label looks like spending (gems, buy, shop, pay, ₹) are dropped too:
 * the game bot never spends real money or gems.
 */
object GameActionParser {
    const val MAX_ACTIONS = 6
    const val MAX_HOLD = 8_000L
    const val MAX_WAIT = 10_000L
    private val SPEND = Regex("""\b(buy|purchase|gems?|shop|store|pay|payment|offer|deal|special offer|pass|gold pass|minecoins?|marketplace|subscribe|realms?|₹|rs\.?|\$|usd|inr)\b""", RegexOption.IGNORE_CASE)

    fun isSpend(label: String) = SPEND.containsMatchIn(label)

    fun parse(text: String): GameStep? {
        val json = extract(text) ?: return null
        val o = try { JSONObject(json) } catch (e: Exception) { return null }
        val arr = o.optJSONArray("actions") ?: JSONArray()
        val out = mutableListOf<GameAction>()
        var dropped = 0
        for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i)
            if (a == null) { dropped++; continue }
            val act = one(a)
            if (act == null) { dropped++; continue }
            if (out.size >= MAX_ACTIONS) { dropped++; continue }
            out += act
            if (act is GameAction.Stop) break
        }
        return GameStep(out, o.optString("note").take(80), dropped)
    }

    private fun f(o: JSONObject, k: String): Float? {
        if (!o.has(k)) return null
        val v = o.optDouble(k, Double.NaN)
        if (v.isNaN()) return null
        // accept 0..1, or 2..100 as percent (1..2 is a mistake, not a percent)
        val n = if (v >= 2.0 && v <= 100.0) v / 100.0 else v
        return if (n < 0.0 || n > 1.0) null else n.toFloat()
    }

    private fun one(a: JSONObject): GameAction? {
        val label = a.optString("label").take(40)
        if (label.isNotEmpty() && isSpend(label)) return null
        return when (a.optString("type").lowercase()) {
            "tap", "click" -> GameAction.Tap(f(a, "x") ?: return null, f(a, "y") ?: return null, label)
            "swipe", "drag" -> GameAction.Swipe(f(a, "x1") ?: return null, f(a, "y1") ?: return null, f(a, "x2") ?: return null,
                f(a, "y2") ?: return null, a.optLong("ms", 300).coerceIn(50, 3_000), label)
            "hold", "press", "long_press" -> GameAction.Hold(f(a, "x") ?: return null, f(a, "y") ?: return null,
                a.optLong("ms", 800).coerceIn(100, MAX_HOLD), label)
            "wait" -> GameAction.Wait(a.optLong("ms", 1000).coerceIn(100, MAX_WAIT))
            "stop", "done" -> GameAction.Stop(a.optString("reason").take(60).ifEmpty { "model said stop" })
            else -> null
        }
    }

    private fun extract(t: String): String? {
        val s = t.indexOf('{'); val e = t.lastIndexOf('}')
        return if (s < 0 || e <= s) null else t.substring(s, e + 1)
    }

    fun prompt(game: Game, goal: String): String = """
        |You control ${game.label} on an Android phone through screen taps. Look at the screenshot and decide the next 1-$MAX_ACTIONS actions.
        |Goal for this session: $goal
        |Reply with ONLY JSON: {"note":"what you're doing","actions":[...]}
        |Action types: tap{x,y,label}, swipe{x1,y1,x2,y2,ms,label}, hold{x,y,ms,label}, wait{ms}, stop{reason}.
        |x and y are fractions of the screen (0 = left/top, 1 = right/bottom).
        |Never tap anything that spends gems, real money, Minecoins, or opens a shop, offer or pass. Close pop-up offers with their X.
        |If the game shows an error, a login screen or a purchase screen, reply with stop.
    """.trimMargin()
}

/** Simple routines used when no vision model is set up (or it fails). Positions are rough, for a 20:9 phone in landscape. */
object GameScripts {
    fun step(game: Game, i: Int): GameStep = when (game) {
        Game.COC -> coc(i)
        Game.MINECRAFT -> minecraft(i)
    }

    private fun coc(i: Int): GameStep = when (i % 6) {
        // collect: resource bubbles usually sit over the collectors; pan the village and tap around
        0 -> GameStep(listOf(GameAction.Tap(0.35f, 0.40f, "collect"), GameAction.Tap(0.55f, 0.35f, "collect"),
            GameAction.Tap(0.65f, 0.55f, "collect"), GameAction.Wait(800)), "collecting resources")
        1 -> GameStep(listOf(GameAction.Swipe(0.6f, 0.5f, 0.35f, 0.5f, 500, "pan village"), GameAction.Wait(600),
            GameAction.Tap(0.45f, 0.45f, "collect"), GameAction.Tap(0.30f, 0.60f, "collect")), "panning and collecting")
        2 -> GameStep(listOf(GameAction.Tap(0.06f, 0.88f, "army"), GameAction.Wait(1200), GameAction.Tap(0.30f, 0.80f, "train troop"),
            GameAction.Tap(0.30f, 0.80f, "train troop"), GameAction.Tap(0.30f, 0.80f, "train troop"), GameAction.Tap(0.95f, 0.08f, "close")), "training troops")
        3 -> GameStep(listOf(GameAction.Tap(0.07f, 0.90f, "attack button"), GameAction.Wait(1200),
            GameAction.Tap(0.75f, 0.70f, "find a match"), GameAction.Wait(6000)), "finding a match")
        4 -> GameStep(listOf(GameAction.Tap(0.10f, 0.92f, "troop slot"), GameAction.Tap(0.15f, 0.50f, "deploy"), GameAction.Tap(0.20f, 0.30f, "deploy"),
            GameAction.Tap(0.15f, 0.70f, "deploy"), GameAction.Tap(0.25f, 0.20f, "deploy"), GameAction.Wait(5000)), "deploying troops")
        else -> GameStep(listOf(GameAction.Wait(8000), GameAction.Tap(0.50f, 0.85f, "return home"), GameAction.Wait(3000)), "waiting for the battle to end")
    }

    private fun minecraft(i: Int): GameStep = when (i % 5) {
        // left side = move stick, right side = look; hold on a block = mine; tap = place
        0 -> GameStep(listOf(GameAction.Hold(0.14f, 0.70f, 2500, "walk forward"), GameAction.Swipe(0.70f, 0.50f, 0.80f, 0.50f, 400, "look right")), "walking")
        1 -> GameStep(listOf(GameAction.Swipe(0.70f, 0.45f, 0.70f, 0.60f, 300, "look down"), GameAction.Hold(0.62f, 0.55f, 3000, "mine block")), "mining")
        2 -> GameStep(listOf(GameAction.Hold(0.62f, 0.55f, 3000, "mine block"), GameAction.Hold(0.14f, 0.70f, 800, "step forward")), "mining ahead")
        3 -> GameStep(listOf(GameAction.Swipe(0.70f, 0.60f, 0.70f, 0.50f, 300, "look up"), GameAction.Tap(0.62f, 0.62f, "place block"),
            GameAction.Tap(0.62f, 0.55f, "place block"), GameAction.Tap(0.66f, 0.55f, "place block")), "building")
        else -> GameStep(listOf(GameAction.Swipe(0.70f, 0.50f, 0.55f, 0.50f, 500, "turn around"), GameAction.Hold(0.14f, 0.70f, 2000, "walk forward")), "exploring")
    }
}
