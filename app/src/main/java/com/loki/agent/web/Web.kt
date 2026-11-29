package com.loki.agent.web

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.loki.agent.flow.FlowParser
import com.loki.agent.flow.FlowRunner
import com.loki.agent.flow.Page
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Shared WebView setup. One cookie jar for the whole app, so each site needs one login. */
object Web {
    val SITES = linkedMapOf(
        "Pinterest" to "https://www.pinterest.com/",
        "Instagram" to "https://www.instagram.com/",
        "LinkedIn" to "https://www.linkedin.com/",
        "Internshala" to "https://internshala.com/",
        "Amazon Assoc." to "https://affiliate-program.amazon.in/",
        "Upwork" to "https://www.upwork.com/",
        "WhatsApp" to "https://web.whatsapp.com/",
    )

    /** Hosts a flow from the Mac is allowed to open. */
    val FLOW_HOSTS = listOf(
        "pinterest.com", "pinterest.ca", "pinterest.co.uk", "in.pinterest.com",
        "instagram.com", "linkedin.com", "internshala.com", "amazon.in", "upwork.com", "whatsapp.com",
    )

    /**
     * Desktop Chrome user agent using the same Chrome version as the phone's WebView, so the
     * version number isn't stuck at whatever was current when this was written.
     */
    fun desktopUa(ctx: Context): String {
        val def = try { WebSettings.getDefaultUserAgent(ctx) } catch (e: Exception) { "" }
        val ver = Regex("""Chrome/([\d.]+)""").find(def)?.groupValues?.get(1) ?: "131.0.0.0"
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$ver Safari/537.36"
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun setup(w: WebView, desktop: Boolean = true) {
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            if (desktop) userAgentString = desktopUa(w.context)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.webViewClient = object : WebViewClient() {
            // intent://, market:// and app links would just show an error page; stay on the web
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val s = request.url.scheme ?: return true
                return s != "http" && s != "https"
            }
        }
    }

    fun clearLogins() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        android.webkit.WebStorage.getInstance().deleteAllData()
    }
}

/** Page for the flow runner, backed by a real WebView. Called from a background thread. */
class WebViewPage(private val web: WebView) : Page {
    private val main = Handler(Looper.getMainLooper())

    override fun js(code: String, timeoutMs: Long): String? {
        val latch = CountDownLatch(1)
        val res = AtomicReference<String?>(null)
        main.post {
            try {
                web.evaluateJavascript(FlowRunner.HELPERS + code) { res.set(it); latch.countDown() }
            } catch (e: Exception) {
                latch.countDown()
            }
        }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return null
        return FlowParser.decodeJsResult(res.get())
    }

    override fun load(url: String) { main.post { web.loadUrl(url) } }

    override fun url(): String {
        val latch = CountDownLatch(1)
        val u = AtomicReference("")
        main.post { u.set(web.url ?: ""); latch.countDown() }
        latch.await(3, TimeUnit.SECONDS)
        return u.get()
    }
}
