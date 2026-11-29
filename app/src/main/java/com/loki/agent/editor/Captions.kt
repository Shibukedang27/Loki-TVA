package com.loki.agent.editor

/** A recognised word, times in ms of the source file. */
data class Word(val text: String, val startMs: Long, val endMs: Long)

/** Turns recognised words into short caption lines and places them on the timeline. */
object Captions {
    const val MAX_CHARS = 32
    const val MAX_MS = 2_600L
    const val GAP_MS = 600L

    /** Groups words into lines: new line on a pause, when too long, or after a full stop. */
    fun lines(words: List<Word>): List<Word> {
        val out = mutableListOf<Word>()
        var cur = mutableListOf<Word>()
        fun flush() { if (cur.isNotEmpty()) out += Word(cur.joinToString(" ") { it.text }, cur.first().startMs, cur.last().endMs); cur = mutableListOf() }
        for (w in words.filter { it.text.isNotBlank() && it.text != "[unk]" }) {
            val last = cur.lastOrNull()
            val len = cur.sumOf { it.text.length + 1 } + w.text.length
            if (last != null && (w.startMs - last.endMs > GAP_MS || len > MAX_CHARS || w.endMs - cur.first().startMs > MAX_MS)) flush()
            cur += w
            if (w.text.endsWith(".") || w.text.endsWith("?") || w.text.endsWith("!")) flush()
        }
        flush()
        return out
    }

    /**
     * Words found in each clip's own audio (source times) -> caption texts on the timeline.
     * Words outside the clip's in/out are dropped; speed and ramps are taken into account.
     */
    fun place(p: Project, wordsByClip: Map<String, List<Word>>): List<TextItem> {
        val starts = Timeline.starts(p)
        val out = mutableListOf<TextItem>()
        p.clips.forEachIndexed { i, c ->
            val ws = wordsByClip[c.id] ?: return@forEachIndexed
            val inside = ws.filter { it.startMs >= c.inMs && it.endMs <= c.outMs }
                .map { Word(it.text, starts[i] + Timeline.srcToOut(c, it.startMs - c.inMs), starts[i] + Timeline.srcToOut(c, it.endMs - c.inMs)) }
            for (l in lines(inside)) out += TextItem(Ops.newId("t"), l.text, l.startMs, maxOf(l.endMs, l.startMs + 600), y = -0.62f, sizePx = 52, style = TextStyle.CAPTION)
        }
        return out
    }

    /** Vosk's JSON result ({"result":[{"word":..,"start":s,"end":s}...]}) -> words, offset by [baseMs]. */
    fun fromVosk(json: String, baseMs: Long = 0): List<Word> = try {
        val a = org.json.JSONObject(json).optJSONArray("result") ?: org.json.JSONArray()
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Word(o.getString("word"), baseMs + (o.getDouble("start") * 1000).toLong(), baseMs + (o.getDouble("end") * 1000).toLong())
        }
    } catch (e: Exception) { emptyList() }
}
