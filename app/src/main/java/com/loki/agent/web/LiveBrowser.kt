package com.loki.agent.web

import android.content.Context
import android.content.Intent
import android.webkit.WebView
import com.loki.agent.brain.tools.BrowserEnv

/**
 * The one Loki Browser WebView that's open right now. Chat tools drive this same WebView, so they
 * use his existing logins (same cookies and storage as 1.6.1: default WebView profile, no suffix).
 */
object LiveBrowser {
    @Volatile private var page: WebViewPage? = null
    @Volatile private var web: WebView? = null

    fun attach(w: WebView) { web = w; page = WebViewPage(w) }
    fun detach(w: WebView) { if (web === w) { web = null; page = null } }
    fun page(): WebViewPage? = page

    /** Desktop user agent: on by default (what 1.6.1 always used). WhatsApp Web always gets desktop. */
    fun desktop(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("browser_desktop", true)
    fun setDesktop(ctx: Context, on: Boolean) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("browser_desktop", on).apply()
    fun needsDesktop(url: String) = url.contains("whatsapp.com")
}

/** BrowserEnv backed by the live BrowserActivity. Blocking; call from a background thread. */
class AndroidBrowserEnv(private val ctx: Context) : BrowserEnv {
    override fun open(url: String): Boolean {
        val had = LiveBrowser.page()
        val before = had?.url() ?: ""
        try {
            ctx.startActivity(Intent(ctx, BrowserActivity::class.java).putExtra("url", url)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        } catch (e: Exception) { return false }
        var waited = 0
        while (LiveBrowser.page() == null && waited < 10_000) { Thread.sleep(200); waited += 200 }
        val p = LiveBrowser.page() ?: return false
        if (had != null && before == url) return true
        // wait for the new page to start and finish loading
        waited = 0
        while (waited < 20_000) {
            Thread.sleep(400); waited += 400
            val state = p.js("document.readyState", 3_000)
            if (state == "complete" && p.url().isNotEmpty() && (p.url() != before || waited > 3_000)) break
        }
        com.loki.agent.agent.Agent.log(ctx).add("browser", "Chat opened $url")
        return true
    }

    override fun js(code: String, timeoutMs: Long): String? = LiveBrowser.page()?.js(code, timeoutMs)
    override fun url(): String = LiveBrowser.page()?.url() ?: ""
}
