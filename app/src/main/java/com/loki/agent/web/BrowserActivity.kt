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
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * Loki Browser. Log in to each site once here (cookies are kept, Loki never sees the
 * passwords), check what got posted, and "Dump page" saves the page's buttons and fields to
 * Download/Loki so a broken flow can be fixed. Background jobs wait while this screen is open.
 */
class BrowserActivity : ComponentActivity() {
    companion object { @Volatile var inUse = false }

    private lateinit var web: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(HudViews.BLACK) }
        root.addView(HudViews.status(android.widget.TextView(this)).apply {
            text = "LOKI // BROWSER"; setTextColor(HudViews.MUTED); setPadding(24, 16, 24, 4)
        })

        val bar = LinearLayout(this)
        for ((name, link) in Web.SITES) {
            bar.addView(HudViews.button(Button(this)).apply { text = name; setOnClickListener { web.loadUrl(link) } })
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

        // live agent strip: every step Loki takes in this browser shows here as it happens
        val agentLine = HudViews.status(android.widget.TextView(this)).apply {
            setTextColor(0xFFFF8A1F.toInt()); setPadding(24, 6, 24, 6); visibility = android.view.View.GONE
        }
        root.addView(agentLine)
        lifecycleScope.launch {
            StepFeed.now.collect { l ->
                agentLine.text = l?.let { "LOKI › $it" } ?: ""
                agentLine.visibility = if (l == null) android.view.View.GONE else android.view.View.VISIBLE
            }
        }

        web = WebView(this)
        Web.setup(web, desktop = true)
        LiveBrowser.attach(web)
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
        root.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom); insets
        }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (web.canGoBack()) web.goBack() else finish() }
        })
        val first = intent.getStringExtra("url") ?: Web.SITES.values.first()
        applyUa(first)
        web.loadUrl(first)
    }

    /** Chat tools bring this screen back with a new url instead of opening a second browser. */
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
    override fun onDestroy() { LiveBrowser.detach(web); CookieManager.getInstance().flush(); web.destroy(); super.onDestroy() }

}
