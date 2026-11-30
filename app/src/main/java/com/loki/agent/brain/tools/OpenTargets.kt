package com.loki.agent.brain.tools

import java.net.URLEncoder

/**
 * What Loki is actually able to do. Since 1.7 Loki has no phone control at all: no accessibility,
 * no app launching, no dialer or SMS intents. Everything it does happens inside Loki Browser.
 * The prompt, the honest refusals and the reply checker all read from this one place.
 */
data class Caps(
    /** Notification access is on (job alerts). */
    val notifications: Boolean = false,
) {
    fun can(): List<String> = listOf(
        "open any website in Loki Browser and work inside it like a person: click, type, scroll, read (his logins there are kept)",
        "send WhatsApp messages and read chats through WhatsApp Web in Loki Browser",
    )

    fun cannot(): List<String> = listOf(
        "tap, read or open other apps on the phone (Loki has no phone control)",
        "place calls or send SMS",
        "type passwords, OTPs or card numbers, or press pay / order / book buttons",
    )

    /** One plain line for refusals. */
    fun line(): String = "I can " + can().joinToString(", ") + ". I can't " + cannot().joinToString(", ") + "."
}

/** An app or site he can name in chat. */
data class Target(
    val key: String,
    val label: String,
    val aliases: List<String>,
    val packages: List<String> = emptyList(),
    val deep: List<String> = emptyList(),
    val web: String? = null,
    /** Holds private chats: Loki opens it but can never read it. */
    val private: Boolean = false,
) {
    val host: String? get() = web?.substringAfter("://")?.substringBefore('/')
}

object Targets {
    val ALL = listOf(
        Target("whatsapp", "WhatsApp", listOf("whatsapp", "whats app", "watsapp", "whatsap", "whatapp", "wp web", "whatsapp web"),
            listOf("com.whatsapp", "com.whatsapp.w4b"), listOf("whatsapp://send"), "https://web.whatsapp.com/", private = true),
        Target("youtube", "YouTube", listOf("youtube", "yt"), listOf("com.google.android.youtube"), listOf("vnd.youtube://"), "https://www.youtube.com/"),
        Target("instagram", "Instagram", listOf("instagram", "insta", "ig"), listOf("com.instagram.android"), emptyList(), "https://www.instagram.com/", private = true),
        Target("linkedin", "LinkedIn", listOf("linkedin", "linked in"), listOf("com.linkedin.android"), emptyList(), "https://www.linkedin.com/"),
        Target("pinterest", "Pinterest", listOf("pinterest"), listOf("com.pinterest"), emptyList(), "https://www.pinterest.com/"),
        Target("gmail", "Gmail", listOf("gmail", "email", "emails", "e-mail", "e-mails", "mail", "mails", "inbox", "g mail"), listOf("com.google.android.gm"), emptyList(), "https://mail.google.com/", private = true),
        Target("telegram", "Telegram", listOf("telegram"), listOf("org.telegram.messenger"), emptyList(), "https://web.telegram.org/", private = true),
        Target("messages", "Messages", listOf("sms", "text messages", "messages app"), listOf("com.google.android.apps.messaging", "com.nothing.messaging"), emptyList(), null, private = true),
        Target("spotify", "Spotify", listOf("spotify"), listOf("com.spotify.music"), emptyList(), "https://open.spotify.com/"),
        Target("maps", "Google Maps", listOf("google maps", "maps"), listOf("com.google.android.apps.maps"), emptyList(), "https://maps.google.com/"),
        Target("internshala", "Internshala", listOf("internshala"), listOf("com.internshala.app"), emptyList(), "https://internshala.com/"),
        Target("upwork", "Upwork", listOf("upwork"), listOf("com.upwork.android.apps.main"), emptyList(), "https://www.upwork.com/"),
        Target("naukri", "Naukri", listOf("naukri"), listOf("naukriApp.appModules.login"), emptyList(), "https://www.naukri.com/"),
        Target("amazon", "Amazon", listOf("amazon"), listOf("in.amazon.mShop.android.shopping"), emptyList(), "https://www.amazon.in/"),
        Target("twitter", "X", listOf("twitter", "x.com"), listOf("com.twitter.android"), emptyList(), "https://x.com/"),
        Target("facebook", "Facebook", listOf("facebook", "fb"), listOf("com.facebook.katana"), emptyList(), "https://www.facebook.com/", private = true),
        Target("github", "GitHub", listOf("github"), listOf("com.github.android"), emptyList(), "https://github.com/"),
        Target("chatgpt", "ChatGPT", listOf("chatgpt", "chat gpt"), listOf("com.openai.chatgpt"), emptyList(), "https://chatgpt.com/"),
        Target("google", "Google", listOf("google"), emptyList(), emptyList(), "https://www.google.com/"),
    )

    private fun aliasRe(a: String) = Regex("(?<![a-z0-9])" + Regex.escape(a) + "(?![a-z0-9])")
    private val RES = ALL.flatMap { t -> t.aliases.map { t to aliasRe(it) } }

    /** "not linkedin", "instead of linkedin", "rather than linkedin": he's ruling those out. */
    private val NEGATED = Regex("""\b(?:not|instead of|rather than|no|don'?t open|dont open)\s+(?:the\s+|on\s+|in\s+|my\s+)?([a-z0-9.]+(?:\s[a-z]+)?)""")

    fun byKey(k: String?): Target? = k?.trim()?.lowercase()?.let { s -> ALL.firstOrNull { it.key == s } ?: find(s) }

    /** The app or site named in [text], first one he mentions and didn't rule out. */
    fun find(text: String): Target? {
        val t = NEGATED.replace(text.lowercase(), " ")
        return RES.mapNotNull { (tg, re) -> re.find(t)?.let { tg to it.range.first } }.minByOrNull { it.second }?.first
    }

    /** Targets he ruled out ("not linkedin"). */
    fun ruledOut(text: String): Set<String> =
        NEGATED.findAll(text.lowercase()).mapNotNull { m -> find(m.groupValues[1])?.key }.toSet()

    private val URL = Regex("""(?<![@\w])((?:https?://)?(?:[a-z0-9-]+\.)+(?:com|in|org|net|io|co|ai|dev|app|edu|gov|me|tv|info|xyz|co\.in|org\.in|ac\.in)(?:/[^\s]*)?)""", RegexOption.IGNORE_CASE)

    /** A link or bare domain in [text] ("irctc.co.in", "https://x.y/z"), as an https URL. */
    fun url(text: String): String? = URL.find(text)?.value?.trimEnd('.', ',', '!', '?', ')')?.let { normalize(it) }

    /** Only http(s); bare domains get https://. Anything else is refused. */
    fun normalize(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return null
        val lower = s.lowercase()
        val u = when {
            lower.startsWith("https://") || lower.startsWith("http://") -> s
            "://" in lower || lower.startsWith("javascript:") || lower.startsWith("file:") || lower.startsWith("intent:") -> return null
            else -> "https://$s"
        }
        val host = u.substringAfter("://").substringBefore('/').substringBefore('?')
        return if (host.contains('.') && host.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == ':' }) u else null
    }

    fun search(query: String) = "https://www.google.com/search?q=" + URLEncoder.encode(query.trim(), "UTF-8")

    /** What to say when he asks whether Loki can see / read [t]. Plain, matches [caps]. */
    fun cantRead(t: Target, caps: Caps = Caps()): String {
        if (t.key == "whatsapp") return "Yes boss, through WhatsApp Web in Loki Browser (your login there), not the phone app. " +
            "I can open a chat, read it, or send a message: say \"send hi to <name> on WhatsApp\"."
        if (t.web != null) return "Not the ${t.label} app, boss: Loki has no phone control. But I can open ${t.host} in Loki Browser, " +
            "where your login is kept, and read or work on it there. Say \"open ${t.key} in your browser\" or tell me what to do on it."
        return "No, boss. ${t.label} has no website I can use, and Loki doesn't control apps on the phone."
    }
}
