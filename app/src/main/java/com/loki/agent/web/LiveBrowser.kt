package com.loki.agent.web

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import com.loki.agent.brain.tools.BrowserEnv
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
    fun view(): WebView? = web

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

    /** Runs [f] on the WebView's thread and waits for it. */
    private fun <T> onUi(timeoutMs: Long = 3_000, f: (WebView) -> T): T? {
        val w = LiveBrowser.view() ?: return null
        if (Looper.myLooper() == Looper.getMainLooper()) return try { f(w) } catch (e: Exception) { null }
        var out: T? = null
        val done = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post { try { out = f(w) } catch (e: Exception) { } finally { done.countDown() } }
        done.await(timeoutMs, TimeUnit.MILLISECONDS)
        return out
    }

    /** A real touch: DOWN then UP at WebView pixel x,y (what agent.js's point() returns). */
    override fun tap(x: Int, y: Int): Boolean {
        if (x <= 0 && y <= 0) return false
        val ok = onUi { w ->
            if (x > w.width || y > w.height) return@onUi false
            val t = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), 0)
            val up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x.toFloat(), y.toFloat(), 0)
            down.source = android.view.InputDevice.SOURCE_TOUCHSCREEN; up.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            w.dispatchTouchEvent(down); w.dispatchTouchEvent(up)
            down.recycle(); up.recycle(); true
        } ?: false
        Thread.sleep(250)
        return ok
    }

    /**
     * Real typing into the focused field: first through an InputConnection (what the keyboard uses, so
     * editors like WhatsApp's Lexical see genuine insertText), else key events from the virtual keymap.
     */
    override fun typeNative(text: String): Boolean {
        val ok = onUi { w ->
            w.requestFocus()
            val ic = w.onCreateInputConnection(EditorInfo())
            if (ic != null && ic.commitText(text, 1)) return@onUi true
            val evs = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray()) ?: return@onUi false
            evs.forEach { w.dispatchKeyEvent(it) }; true
        } ?: false
        Thread.sleep(250)
        return ok
    }

    override fun keyNative(key: String): Boolean {
        val code = when (key) {
            "Enter" -> KeyEvent.KEYCODE_ENTER; "Escape" -> KeyEvent.KEYCODE_ESCAPE; "Tab" -> KeyEvent.KEYCODE_TAB
            "Backspace" -> KeyEvent.KEYCODE_DEL; "ArrowDown" -> KeyEvent.KEYCODE_DPAD_DOWN; "ArrowUp" -> KeyEvent.KEYCODE_DPAD_UP
            "Space" -> KeyEvent.KEYCODE_SPACE; "PageDown" -> KeyEvent.KEYCODE_PAGE_DOWN; "PageUp" -> KeyEvent.KEYCODE_PAGE_UP
            else -> return false
        }
        val ok = onUi { w ->
            val t = SystemClock.uptimeMillis()
            w.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
            w.dispatchKeyEvent(KeyEvent(t, t + 40, KeyEvent.ACTION_UP, code, 0)); true
        } ?: false
        Thread.sleep(250)
        return ok
    }

    override fun back(): Boolean = onUi { w -> if (w.canGoBack()) { w.goBack(); true } else false } ?: false

    override fun step(line: String) = StepFeed.push(line)
}

/** Live browser-agent progress: the chat status line and the Loki Browser overlay both watch this. */
object StepFeed {
    private val _now = MutableStateFlow<String?>(null)
    val now: StateFlow<String?> = _now
    private val recent = ArrayDeque<String>()
    fun push(line: String) { synchronized(recent) { recent.addLast(line); while (recent.size > 30) recent.removeFirst() }; _now.value = line }
    fun clear() { _now.value = null }
    fun recent(): List<String> = synchronized(recent) { recent.toList() }
}
