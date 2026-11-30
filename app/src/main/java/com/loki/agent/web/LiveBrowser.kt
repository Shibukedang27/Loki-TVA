package com.loki.agent.web

import android.content.Context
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

/** Loki Browser settings shared by the hidden browser and the screen he opens by hand. */
object LiveBrowser {
    fun page(): WebViewPage? = HiddenBrowser.view()?.let { WebViewPage(it) }
    fun view(): WebView? = HiddenBrowser.view()

    /** Desktop user agent: on by default (what 1.6.1 always used). WhatsApp Web always gets desktop. */
    fun desktop(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("browser_desktop", true)
    fun setDesktop(ctx: Context, on: Boolean) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("browser_desktop", on).apply()
    fun needsDesktop(url: String) = url.contains("whatsapp.com")

    /** Picks the user agent for [url] and loads it. Main thread. */
    fun load(ctx: Context, w: WebView, url: String) {
        val ua = if (needsDesktop(url) || desktop(ctx)) Web.desktopUa(ctx) else android.webkit.WebSettings.getDefaultUserAgent(ctx)
        if (w.settings.userAgentString != ua) w.settings.userAgentString = ua
        w.loadUrl(url)
    }
}

/**
 * BrowserEnv backed by Loki's hidden browser ([HiddenBrowser]). Never starts an activity: the browser
 * only comes on screen when he opens it himself. Blocking; call from a background thread.
 */
class AndroidBrowserEnv(private val ctx: Context) : BrowserEnv, com.loki.agent.brain.tools.PeekReply {
    private fun page(): WebViewPage? { HiddenBrowser.touch(); return LiveBrowser.page() }

    override fun open(url: String): Boolean {
        BrowserService.start(ctx)
        val tab = HiddenBrowser.tab(ctx) ?: return false
        val p = WebViewPage(tab.web)
        val before = p.url()
        if (before == url) return true
        HiddenBrowser.onMain { LiveBrowser.load(ctx, tab.web, url) }
        // wait for the new page to start and finish loading
        var waited = 0
        while (waited < 20_000) {
            Thread.sleep(400); waited += 400; HiddenBrowser.touch()
            val state = p.js("document.readyState", 3_000)
            if (state == "complete" && p.url().isNotEmpty() && (p.url() != before || waited > 3_000)) break
        }
        com.loki.agent.agent.Agent.log(ctx).add("browser", "Loaded $url in the hidden browser")
        return true
    }

    override fun js(code: String, timeoutMs: Long): String? = page()?.js(code, timeoutMs)
    override fun url(): String = page()?.url() ?: ""

    /** Runs [f] on the WebView's thread and waits for it. */
    private fun <T> onUi(timeoutMs: Long = 3_000, f: (WebView) -> T): T? {
        val w = LiveBrowser.view() ?: return null
        HiddenBrowser.touch()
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

    /** Real text input the way the keyboard commits it: the WebView's own InputConnection. */
    override fun typeNative(text: String): Boolean {
        val ok = onUi { w ->
            w.requestFocus()
            val ic = w.onCreateInputConnection(EditorInfo()) ?: return@onUi false
            ic.commitText(text, 1)
        } ?: false
        Thread.sleep(250)
        return ok
    }

    /** Real key events, one character at a time, with the WebView focused (works hidden too). */
    override fun keysNative(text: String): Boolean {
        val km = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
        val ok = onUi { w ->
            w.requestFocus()
            for (ch in text) {
                val evs = km.getEvents(charArrayOf(ch))
                if (evs != null) evs.forEach { w.dispatchKeyEvent(it) }
                else {
                    @Suppress("DEPRECATION")
                    w.dispatchKeyEvent(KeyEvent(SystemClock.uptimeMillis(), ch.toString(), KeyCharacterMap.VIRTUAL_KEYBOARD, 0))
                }
            }
            true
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

    override fun step(line: String) { HiddenBrowser.touch(); StepFeed.push(line) }

    override fun needUser(reason: String, url: String) { BrowserService.start(ctx); Handoff.ask(ctx, reason, url) }
    override fun userDone() = Handoff.done(ctx)
    override fun userReply(): String? = Handoff.takeReply()
    override fun peekReply(): Boolean = Handoff.hasReply()
}

/** Live browser-agent progress: the chat tool log and the ongoing notification watch this. */
object StepFeed {
    private val _now = MutableStateFlow<String?>(null)
    val now: StateFlow<String?> = _now
    private val recent = ArrayDeque<String>()
    fun push(line: String) { synchronized(recent) { recent.addLast(line); while (recent.size > 30) recent.removeFirst() }; _now.value = line }
    fun clear() { _now.value = null }
    fun recent(): List<String> = synchronized(recent) { recent.toList() }
}
