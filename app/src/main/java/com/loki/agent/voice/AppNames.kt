package com.loki.agent.voice

/** Spoken app name -> installed app. Exact label first, then starts-with, then all words contained, then a small alias table. */
object AppNames {
    private val ALIAS = mapOf(
        "yt" to "youtube", "insta" to "instagram", "maps" to "google maps", "gmail" to "gmail", "camera" to "camera",
        "play store" to "google play store", "settings" to "settings", "whatsapp" to "whatsapp", "phone" to "phone",
        "messages" to "messages", "chrome" to "chrome", "photos" to "photos", "calculator" to "calculator",
    )

    fun best(spoken: String, apps: List<Pair<String, String>>): Pair<String, String>? {
        val q = VoiceCommands.norm(spoken).removeSuffix(" app").trim()
        if (q.isEmpty()) return null
        fun n(s: String) = VoiceCommands.norm(s)
        apps.firstOrNull { n(it.first) == q }?.let { return it }
        ALIAS[q]?.let { a -> apps.firstOrNull { n(it.first) == a }?.let { return it } }
        apps.filter { n(it.first).startsWith(q) }.minByOrNull { it.first.length }?.let { return it }
        val words = q.split(' ')
        apps.filter { a -> words.all { n(a.first).contains(it) } }.minByOrNull { it.first.length }?.let { return it }
        // "open you tube" -> spaces dropped
        val squashed = q.replace(" ", "")
        return apps.firstOrNull { n(it.first).replace(" ", "") == squashed }
    }
}
