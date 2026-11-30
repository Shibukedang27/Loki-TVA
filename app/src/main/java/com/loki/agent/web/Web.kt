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

    /**
     * The phone's Chrome user agent without the WebView markers ("; wv" and "Version/4.0"), so sites
     * like Google sign-in see plain Chrome Mobile instead of an embedded browser.
     */
    fun mobileUa(ctx: Context): String = cleanUa(try { WebSettings.getDefaultUserAgent(ctx) } catch (e: Exception) { "" })

    fun cleanUa(ua: String): String {
        if (ua.isBlank()) return "Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        return ua.replace(Regex(""";\s*wv\b"""), "").replace(Regex("""\s*Version/[\d.]+"""), "").replace(Regex("""\s{2,}"""), " ").trim()
    }

    /** Google's "This browser or app may not be secure" page. */
    fun googleBlocked(url: String?): Boolean = url != null && url.contains("accounts.google.com") &&
        (url.contains("/signin/rejected") || url.contains("disallowed_useragent") || url.contains("/v3/signin/rejected"))

    /** Drops the X-Requested-With header (it names this app) where the WebView supports it. */
    fun noRequestedWith(w: WebView) {
        try {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST))
                androidx.webkit.WebSettingsCompat.setRequestedWithHeaderOriginAllowList(w.settings, emptySet())
        } catch (e: Throwable) { }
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
            userAgentString = if (desktop) desktopUa(w.context) else mobileUa(w.context)
        }
        noRequestedWith(w)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.webViewClient = object : WebViewClient() {
            // intent://, market:// and app links would just show an error page; stay on the web
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val s = request.url.scheme ?: return true
                return s != "http" && s != "https"
            }

            // Google still refusing the sign-in: do that one step in his normal browser, with a note
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                if (!googleBlocked(url)) return
                val ctx = view.context
                try {
                    ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://accounts.google.com/ServiceLogin?continue=https://mail.google.com/mail/"))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    android.widget.Toast.makeText(ctx, "Google blocked sign-in inside Loki Browser, so I opened it in your normal browser. " +
                        "Sign in there; Loki Browser may still need its own sign-in for Gmail.", android.widget.Toast.LENGTH_LONG).show()
                } catch (e: Exception) { }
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
