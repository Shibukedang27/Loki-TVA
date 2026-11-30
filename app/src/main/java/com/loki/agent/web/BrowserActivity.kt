package com.loki.agent.web

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.loki.agent.agent.Agent

/**
 * Loki Browser, the screen. Only ever opened by him (from Loki, the "Open browser" button, or the
 * "Loki needs you" notification); tasks never start it. It shows Loki's hidden browser itself, the
 * same live page, so he can look, log in or solve a captcha, and Loki carries on in it when he closes
 * this. Log in to each site once here (cookies are kept, Loki never sees the passwords); "Dump page"
 * saves the page's buttons and fields to Download/Loki so a broken flow can be fixed.
 */
class BrowserActivity : ComponentActivity() {
    companion object {
        @Volatile var inUse = false
        /** Set on every intent that opens this screen; it's always him. */
        const val FROM_USER = "from_user"
    }

    private lateinit var web: WebView
    private var tab: HiddenTab? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(HudViews.BLACK) }
        root.addView(HudViews.status(android.widget.TextView(this)).apply {
            text = "LOKI // BROWSER"; setTextColor(HudViews.MUTED); setPadding(24, 16, 24, 4)
        })

        val bar = LinearLayout(this)
        for ((name, link) in Web.SITES) {
            bar.addView(HudViews.button(Button(this)).apply { text = name; setOnClickListener { LiveBrowser.load(this@BrowserActivity, web, link) } })
        }
        bar.addView(HudViews.button(Button(this)).apply { text = "Dump page"; setOnClickListener { dumpPage() } })
        // desktop / mobile site; WhatsApp Web always stays desktop so his login keeps working
        bar.addView(HudViews.button(Button(this)).apply {
            fun label() { text = if (LiveBrowser.desktop(this@BrowserActivity)) "UA: desktop" else "UA: mobile" }
            label()
            setOnClickListener {
                LiveBrowser.setDesktop(this@BrowserActivity, !LiveBrowser.desktop(this@BrowserActivity)); label()
                applyUa(web.url ?: ""); web.reload()
            }
        })
        bar.addView(HudViews.button(Button(this)).apply {
            text = "Log out all"
            setOnClickListener {
                Web.clearLogins()
                Agent.log(applicationContext).add("browser", "Cleared all browser logins")
                Toast.makeText(this@BrowserActivity, "All sites logged out", Toast.LENGTH_SHORT).show()
            }
        })
        root.addView(HorizontalScrollView(this).apply { addView(bar) })

        // he took over for a "Loki needs you" step: say what, and hand back with I'm done / Skip
        Handoff.now.value?.let { ask ->
            val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(16, 6, 16, 6) }
            strip.addView(HudViews.status(android.widget.TextView(this)).apply { text = "LOKI NEEDS YOU › ${ask.reason}"; setTextColor(HudViews.MUTED) },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            strip.addView(HudViews.button(Button(this)).apply { text = "I'm done"; setOnClickListener { Handoff.answer(applicationContext, "done"); finish() } })
            strip.addView(HudViews.button(Button(this)).apply { text = "Skip"; setOnClickListener { Handoff.answer(applicationContext, "skip"); finish() } })
            root.addView(strip)
        }

        val url = HudViews.input(EditText(this)).apply {
            hint = "> type a url and press go"
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ ->
                val u = text.toString().trim()
                web.loadUrl(if (u.startsWith("http")) u else "https://$u"); true
            }
        }
        root.addView(url)

        val tab = HiddenBrowser.tab(this) ?: run { finish(); return }
        this.tab = tab
        web = tab.web
        web.webChromeClient = object : WebChromeClient() {
            // lets file inputs work when you use the browser by hand
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(params.createIntent(), 42); true
                } catch (e: Exception) {
                    fileCallback = null; false
                }
            }
        }
        tab.borrow(this, root, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom); insets
        }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (web.canGoBack()) web.goBack() else finish() }
        })
        // the page Loki is on stays as it is; a blank tab starts on WhatsApp Web
        intent.getStringExtra("url")?.let { applyUa(it); web.loadUrl(it) }
            ?: run { if (web.url.isNullOrBlank() || web.url == "about:blank") { val first = Web.SITES.getValue("WhatsApp"); applyUa(first); web.loadUrl(first) } }
    }

    /** Opened again (e.g. from the notification) while already open. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra("url")?.let { u -> if (u != web.url) { applyUa(u); web.loadUrl(u) } }
    }

    private fun applyUa(url: String) {
        val desktop = LiveBrowser.needsDesktop(url) || LiveBrowser.desktop(this)
        val ua = if (desktop) Web.desktopUa(this) else android.webkit.WebSettings.getDefaultUserAgent(this)
        if (web.settings.userAgentString != ua) web.settings.userAgentString = ua
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42) {
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCallback = null
        }
    }

    private fun dumpPage() {
        val page = WebViewPage(web)
        val app = applicationContext
        Thread {
            val dump = page.js(
                """(function(){
              return JSON.stringify([].slice.call(document.querySelectorAll('input,textarea,button,select,[contenteditable=true],[role=button],[data-test-id]'))
               .filter(function(e){return __loki.vis(e)}).slice(0,300).map(function(e){
                return {tag:e.tagName.toLowerCase(),id:e.id,name:e.name||'',type:e.type||'',testid:e.getAttribute('data-test-id')||'',
                 aria:e.getAttribute('aria-label')||'',ph:e.placeholder||'',text:(e.innerText||'').trim().slice(0,60)}}))})()"""
            )
            val msg = try {
                val name = "loki-dump-${System.currentTimeMillis()}.json"
                val body = org.json.JSONObject().put("url", page.url()).put("elements", org.json.JSONArray(dump ?: "[]")).toString(2)
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/json")
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/Loki")
                }
                val uri = app.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("couldn't create the file")
                app.contentResolver.openOutputStream(uri)?.use { it.write(body.toByteArray()) }
                Agent.bridge(app)?.let { b -> try { b.dump(page.url(), dump ?: "[]") } catch (e: Exception) { } }
                "Saved Download/Loki/$name"
            } catch (e: Exception) {
                "Dump failed: ${e.message}"
            }
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
        }.start()
    }

    override fun onResume() { super.onResume(); inUse = true }
    override fun onPause() { super.onPause(); inUse = false; CookieManager.getInstance().flush() }
    override fun onDestroy() {
        // back into hiding, still running: Loki carries on where he left the page
        tab?.let { t -> if (::web.isInitialized) { web.webChromeClient = null; t.giveBack(this) } }
        CookieManager.getInstance().flush()
        super.onDestroy()
    }

}
