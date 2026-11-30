package com.loki.agent.web

import android.content.Context
import com.loki.agent.data.SecureStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Registrable domains ("eTLD+1"): accounts.google.com -> google.com, www.bbc.co.uk -> bbc.co.uk.
 * Used so a saved login is only ever filled on its own site: exact match, so g00gle.com, google.com.evil.io
 * or a page that says "type your Google password here" never get it.
 */
object Domains {
    /** Two-part public suffixes that are common enough to matter. Anything else: last two labels. */
    private val SUFFIX2 = setOf(
        "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "co.in", "net.in", "org.in", "ac.in", "gov.in", "edu.in", "res.in", "firm.in", "gen.in", "ind.in",
        "com.au", "net.au", "org.au", "edu.au", "co.nz", "co.jp", "ne.jp", "or.jp", "com.br", "com.cn", "com.sg", "com.my", "com.mx", "co.za",
        "com.tr", "com.ar", "co.kr", "com.hk", "com.tw", "co.id", "com.pk", "com.bd", "com.np", "com.lk", "co.il", "com.sa", "com.eg", "com.ng",
        "github.io", "vercel.app", "netlify.app", "pages.dev", "web.app", "firebaseapp.com", "herokuapp.com", "blogspot.com", "appspot.com",
    )

    fun host(url: String): String? {
        val u = url.trim().let { if (it.contains("://")) it else "https://$it" }
        return try { java.net.URI(u).host?.lowercase()?.trimEnd('.')?.takeIf { it.isNotEmpty() } } catch (e: Exception) { null }
    }

    fun registrable(host0: String?): String? {
        val host = host0?.lowercase()?.trimEnd('.') ?: return null
        if (host.isEmpty() || host.any { it.code > 127 } || Regex("""^[0-9.]+$|:""").containsMatchIn(host)) return null
        val parts = host.split('.').filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val last2 = parts.takeLast(2).joinToString(".")
        return if (last2 in SUFFIX2) { if (parts.size < 3) null else parts.takeLast(3).joinToString(".") } else last2
    }

    /** True when [pageUrl] is https and on exactly the same registrable domain as the saved login's [savedUrl]. */
    fun sameSite(pageUrl: String, savedUrl: String): Boolean {
        if (!pageUrl.trim().lowercase().startsWith("https://")) return false
        val a = registrable(host(pageUrl)) ?: return false
        val b = registrable(host(savedUrl)) ?: return false
        return a == b
    }
}

/**
 * Logins the owner chose to let Loki fill ("Loki may fill this" in the Vault). Copied out of the locked vault
 * while it was unlocked, kept encrypted with a device Keystore key (no fingerprint needed, so Loki can fill in the
 * background); viewing logins still needs the vault unlock. Passwords never go to the model or the logs.
 */
object LoginVault {
    data class Login(val id: String, val site: String, val username: String, val password: String)
    interface Store { fun load(): String; fun save(json: String) }
    @Volatile var store: Store? = null

    fun init(ctx: Context) {
        val s = SecureStore(ctx.applicationContext)
        store = object : Store { override fun load() = s.get("autofill_logins"); override fun save(json: String) = s.put("autofill_logins", json) }
    }

    fun all(): List<Login> = try {
        val a = JSONArray(store?.load()?.ifBlank { "[]" } ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }.map { Login(it.getString("id"), it.getString("site"), it.optString("username"), it.optString("password")) }
    } catch (e: Exception) { emptyList() }

    private fun write(list: List<Login>) {
        val a = JSONArray(); list.forEach { a.put(JSONObject().put("id", it.id).put("site", it.site).put("username", it.username).put("password", it.password)) }
        store?.save(a.toString())
    }

    fun allowed(id: String) = all().any { it.id == id }

    /** Turn filling on or off for one vault entry. Off removes the copy. */
    fun set(id: String, site: String, username: String, password: String, allow: Boolean): Boolean {
        val rest = all().filter { it.id != id }
        if (!allow) { write(rest); return true }
        if (Domains.registrable(Domains.host(site)) == null) return false
        write(rest + Login(id, site, username, password)); return true
    }

    /** The saved login for exactly this page's site, or null. */
    fun forUrl(pageUrl: String): Login? = all().firstOrNull { Domains.sameSite(pageUrl, it.site) }
}
