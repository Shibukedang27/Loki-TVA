package com.loki.agent.profile

import android.content.Context
import org.json.JSONObject

/**
 * Everything the owner tells Loki about themselves. Stored on this phone only (app-private prefs, never
 * sent anywhere except inside the prompt to the model they picked). A fresh install has none of it.
 */
data class BossProfile(
    val name: String = "",
    /** What Loki calls them in replies. */
    val callMe: String = "boss",
    val emails: List<String> = emptyList(),
    val phone: String = "",
    val username: String = "",
    /** Their own chat's name in WhatsApp ("message me" goes there). Blank = their name. */
    val selfChat: String = "",
    val city: String = "",
    val timezone: String = "",
    val language: String = "",
    val work: String = "",
    val role: String = "",
    val goals: String = "",
    val interests: String = "",
    /** One per line: "mom = Amma", "bro = Rahul College". */
    val nicknames: String = "",
    val tone: String = "",
    val preferences: String = "",
    /** Things Loki must never do, one per line. */
    val never: String = "",
) {
    val email: String get() = emails.firstOrNull { it.isNotBlank() }.orEmpty()
    val firstName: String get() = name.trim().substringBefore(' ')
    val lastName: String get() = name.trim().substringAfter(' ', "")
    val address: String get() = callMe.trim().ifBlank { "boss" }
    val isEmpty: Boolean get() = name.isBlank() && emails.isEmpty() && phone.isBlank()

    /** "mom" -> "Amma" from the nickname lines; null when there's no such nickname. */
    fun nickname(who: String): String? {
        val w = who.trim().lowercase()
        return nicknames.lines().mapNotNull { l ->
            val p = l.split('=', ':', '→').map { it.trim() }
            if (p.size >= 2 && p[0].isNotEmpty() && p[1].isNotEmpty()) p[0].lowercase() to p[1] else null
        }.firstOrNull { it.first == w }?.second
    }

    /** The chat to use for "message me". */
    fun selfChatName(): String = selfChat.trim().ifBlank { name.trim() }

    /** Lines for the system prompt. Only what's filled in. */
    fun promptBlock(): String {
        val l = buildList {
            if (name.isNotBlank()) add("Name: $name")
            if (city.isNotBlank()) add("City: $city")
            if (timezone.isNotBlank()) add("Time zone: $timezone")
            if (language.isNotBlank()) add("Language: $language")
            if (work.isNotBlank() || role.isNotBlank()) add("Work/study: " + listOf(role, work).filter { it.isNotBlank() }.joinToString(", "))
            if (goals.isNotBlank()) add("Goals: ${goals.oneLine()}")
            if (interests.isNotBlank()) add("Interests: ${interests.oneLine()}")
            if (tone.isNotBlank()) add("Writing tone they like: ${tone.oneLine()}")
            if (preferences.isNotBlank()) add("Preferences: ${preferences.oneLine()}")
            if (nicknames.isNotBlank()) add("Nicknames for contacts: ${nicknames.oneLine()}")
        }
        val nev = never.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (l.isEmpty() && nev.isEmpty()) return "ABOUT THE OWNER: they haven't filled in their profile yet."
        return "ABOUT THE OWNER (they typed this themselves):\n" + l.joinToString("\n") +
            if (nev.isEmpty()) "" else "\nTHEY SAID NEVER DO THESE: " + nev.joinToString("; ")
    }

    /** Puts their preferred form of address in place of "boss" in Loki's own fixed lines. */
    fun address(text: String): String {
        val a = address
        if (a.equals("boss", true)) return text
        return Regex("""\b[Bb]oss\b""").replace(text) { m -> if (m.value[0] == 'B') a.replaceFirstChar { it.uppercase() } else a }
    }

    fun toJson(): String = JSONObject().put("name", name).put("callMe", callMe).put("emails", emails.joinToString("\n")).put("phone", phone)
        .put("username", username).put("selfChat", selfChat).put("city", city).put("timezone", timezone).put("language", language)
        .put("work", work).put("role", role).put("goals", goals).put("interests", interests).put("nicknames", nicknames)
        .put("tone", tone).put("preferences", preferences).put("never", never).toString()

    companion object {
        private fun String.oneLine() = lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("; ")
        fun fromJson(s: String?): BossProfile {
            if (s.isNullOrBlank()) return BossProfile()
            return try {
                val o = JSONObject(s)
                fun g(k: String) = o.optString(k).trim()
                BossProfile(g("name"), g("callMe").ifBlank { "boss" }, g("emails").split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() },
                    g("phone"), g("username"), g("selfChat"), g("city"), g("timezone"), g("language"), g("work"), g("role"),
                    o.optString("goals"), o.optString("interests"), o.optString("nicknames"), o.optString("tone"), o.optString("preferences"), o.optString("never"))
            } catch (e: Exception) { BossProfile() }
        }
    }
}

/** The current profile, readable from plain Kotlin (tools, prompts, tests). [Profiles.load] fills it at app start. */
object Boss {
    @Volatile var p: BossProfile = BossProfile()
}

/** On-device storage for the profile (its own prefs file, so it survives settings resets and upgrades). */
object Profiles {
    private const val PREFS = "boss_profile"
    fun load(ctx: Context): BossProfile {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var p = BossProfile.fromJson(sp.getString("json", null))
        // upgrade from 1.7.2 and older: the name lived in settings as owner_name
        if (p.name.isBlank()) {
            val old = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("owner_name", null)?.trim().orEmpty()
            if (old.isNotEmpty()) { p = p.copy(name = old); sp.edit().putString("json", p.toJson()).apply() }
        }
        Boss.p = p
        return p
    }
    fun save(ctx: Context, p: BossProfile, seen: Boolean = true) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("json", p.toJson()).also { if (seen) it.putBoolean("seen", true) }.apply()
        Boss.p = p
    }
    /** Shown once: on first run, and once after upgrading to 1.7.3. */
    fun seen(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("seen", false)
    fun markSeen(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("seen", true).apply()
}
