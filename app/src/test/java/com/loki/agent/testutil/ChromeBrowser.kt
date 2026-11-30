package com.loki.agent.testutil

import com.loki.agent.brain.tools.BrowserEnv
import org.json.JSONObject
import java.io.File
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A real headless Chrome as a BrowserEnv, over the DevTools protocol, set up like Loki Browser on a
 * phone (412 css px wide, DPR 2.625, touch, mobile). The injected scripts and the Kotlin recipe run
 * unchanged; the "native" fallbacks become trusted input events, like Android's MotionEvent / IME:
 * tap() = Input.dispatchMouseEvent at x/dpr, typeNative() = Input.insertText, keyNative() = Input.dispatchKeyEvent.
 */
class ChromeBrowser private constructor(private val proc: Process, private val dir: File, private val ws: WebSocket,
                                        private val inbox: ConcurrentHashMap<Int, CompletableFuture<JSONObject>>,
                                        private val routes: Routes) : BrowserEnv, AutoCloseable {

    /** Serves fake pages for real URLs (https://web.whatsapp.com/...), so no network is touched. */
    class Routes {
        val pages = ConcurrentHashMap<String, (String) -> String>()
        private val ids = AtomicInteger(1_000_000)
        fun handle(ws: WebSocket, p: JSONObject) {
            val url = p.getJSONObject("request").getString("url")
            val body = pages.entries.firstOrNull { url.startsWith(it.key) }?.value?.invoke(url)
            val msg = if (body != null) JSONObject().put("id", ids.getAndIncrement()).put("method", "Fetch.fulfillRequest").put("params", JSONObject()
                .put("requestId", p.getString("requestId")).put("responseCode", 200)
                .put("responseHeaders", org.json.JSONArray().put(JSONObject().put("name", "Content-Type").put("value", "text/html; charset=utf-8")))
                .put("body", java.util.Base64.getEncoder().encodeToString(body.toByteArray())))
            else JSONObject().put("id", ids.getAndIncrement()).put("method", "Fetch.failRequest").put("params", JSONObject().put("requestId", p.getString("requestId")).put("errorReason", "BlockedByClient"))
            ws.send(msg.toString())
        }
    }

    /** Every request is intercepted: [prefix] gets [page], anything else is blocked (tests never touch the network). */
    fun route(prefix: String, page: (String) -> String) {
        routes.pages[prefix] = page
        send("Fetch.enable", JSONObject().put("patterns", org.json.JSONArray().put(JSONObject().put("urlPattern", "*"))))
    }
    private val ids = AtomicInteger(1)
    val dpr = 2.625
    val stepsSeen = mutableListOf<String>()
    var taps = 0; var nativeTyped = 0; var nativeKeys = 0; var nativeKeyChars = 0
    /** needUser() pings, and whether each was cleared again. */
    val asked = mutableListOf<String>(); var cleared = 0
    /** Runs when Loki asks for him (a test "logs in" here). */
    var onAsk: ((String) -> Unit)? = null

    companion object {
        fun chromePath(): String? = listOf(System.getenv("CHROME_BIN"), "/usr/bin/google-chrome", "/usr/bin/google-chrome-stable", "/usr/bin/chromium", "/usr/bin/chromium-browser")
            .firstOrNull { it != null && File(it).canExecute() }

        fun start(width: Int = 412, height: Int = 860): ChromeBrowser {
            val chrome = chromePath() ?: error("no chrome")
            val dir = Files.createTempDirectory("lokichrome").toFile()
            val proc = ProcessBuilder(chrome, "--headless=new", "--no-sandbox", "--disable-gpu", "--no-first-run", "--disable-extensions",
                "--allow-file-access-from-files", "--remote-debugging-port=0", "--user-data-dir=${dir.absolutePath}", "about:blank")
                .redirectErrorStream(true).redirectOutput(File(dir, "chrome.log")).start()
            val portFile = File(dir, "DevToolsActivePort")
            var waited = 0
            while (!(portFile.exists() && portFile.readLines().size >= 2) && waited < 20_000) { Thread.sleep(100); waited += 100 }
            val port = portFile.readLines().first().trim()
            val http = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()
            var wsUrl: String? = null
            waited = 0
            while (wsUrl == null && waited < 10_000) {
                val body = http.newCall(Request.Builder().url("http://127.0.0.1:$port/json/list").build()).execute().use { it.body!!.string() }
                val list = org.json.JSONArray(body)
                wsUrl = (0 until list.length()).map { list.getJSONObject(it) }.firstOrNull { it.optString("type") == "page" }?.optString("webSocketDebuggerUrl")
                if (wsUrl == null) { Thread.sleep(100); waited += 100 }
            }
            val inbox = ConcurrentHashMap<Int, CompletableFuture<JSONObject>>()
            val routes = Routes()
            val opened = CompletableFuture<Boolean>()
            val ws = http.newWebSocket(Request.Builder().url(wsUrl!!).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) { opened.complete(true) }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val o = JSONObject(text)
                    if (o.has("id")) inbox.remove(o.getInt("id"))?.complete(o)
                    else if (o.optString("method") == "Fetch.requestPaused") routes.handle(webSocket, o.getJSONObject("params"))
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) { opened.completeExceptionally(t) }
            })
            opened.get(10, TimeUnit.SECONDS)
            val c = ChromeBrowser(proc, dir, ws, inbox, routes)
            c.send("Emulation.setDeviceMetricsOverride", JSONObject().put("width", width).put("height", height).put("deviceScaleFactor", c.dpr).put("mobile", true))
            c.send("Page.enable", JSONObject())
            return c
        }
    }

    fun send(method: String, params: JSONObject, timeoutMs: Long = 15_000): JSONObject {
        val id = ids.getAndIncrement()
        val f = CompletableFuture<JSONObject>()
        inbox[id] = f
        val text = JSONObject().put("id", id).put("method", method).put("params", params).toString()
        ws.send(text)
        return f.get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    fun eval(expr: String, timeoutMs: Long = 15_000): Any? {
        val r = send("Runtime.evaluate", JSONObject().put("expression", expr).put("returnByValue", true), timeoutMs)
        val res = r.optJSONObject("result") ?: return null
        if (res.has("exceptionDetails")) return null
        return res.optJSONObject("result")?.opt("value")
    }

    override fun open(url: String): Boolean {
        send("Page.navigate", JSONObject().put("url", url))
        var waited = 0
        Thread.sleep(150)
        while (waited < 15_000) { if (eval("document.readyState") == "complete") break; Thread.sleep(100); waited += 100 }
        return true
    }

    override fun js(code: String, timeoutMs: Long): String? = try {
        when (val v = eval(code, timeoutMs)) { null, JSONObject.NULL -> null; is String -> v; else -> v.toString() }
    } catch (e: Exception) { null }

    override fun url(): String = (eval("location.href") as? String) ?: ""
    override fun sleep(ms: Long) = Thread.sleep(ms)

    override fun tap(x: Int, y: Int): Boolean {
        if (x <= 0 && y <= 0) return false
        val cx = x / dpr; val cy = y / dpr
        for (t in listOf("mousePressed", "mouseReleased"))
            send("Input.dispatchMouseEvent", JSONObject().put("type", t).put("x", cx).put("y", cy).put("button", "left").put("clickCount", 1))
        taps++; Thread.sleep(150); return true
    }

    override fun typeNative(text: String): Boolean { if (!imeWorks) return true; send("Input.insertText", JSONObject().put("text", text)); nativeTyped++; Thread.sleep(150); return true }

    /** Like Android key events per character: a trusted keyDown carrying the character, then keyUp. */
    override fun keysNative(text: String): Boolean {
        for (ch in text) {
            val k = ch.toString()
            send("Input.dispatchKeyEvent", JSONObject().put("type", "keyDown").put("key", k).put("text", k).put("unmodifiedText", k))
            send("Input.dispatchKeyEvent", JSONObject().put("type", "keyUp").put("key", k))
        }
        nativeKeyChars += text.length; Thread.sleep(150); return true
    }
    /** Turn off one native input path, to prove the others (and to model a WebView where it does nothing). */
    var imeWorks = true

    override fun keyNative(key: String): Boolean {
        val code = mapOf("Enter" to 13, "Escape" to 27, "Tab" to 9, "Backspace" to 8, "ArrowDown" to 40, "ArrowUp" to 38)[key] ?: return false
        val down = JSONObject().put("type", "keyDown").put("key", key).put("code", key).put("windowsVirtualKeyCode", code)
        if (key == "Enter") down.put("text", "\r")
        send("Input.dispatchKeyEvent", down)
        send("Input.dispatchKeyEvent", JSONObject().put("type", "keyUp").put("key", key).put("code", key).put("windowsVirtualKeyCode", code))
        nativeKeys++; Thread.sleep(150); return true
    }

    override fun back(): Boolean { eval("history.back()"); Thread.sleep(300); return true }
    override fun step(line: String) { synchronized(stepsSeen) { stepsSeen += line } }
    override fun needUser(reason: String, url: String) { synchronized(asked) { asked += reason }; onAsk?.invoke(reason) }
    override fun userDone() { cleared++ }
    /** His taps on the handoff card: "done" / "skip". */
    val replies = java.util.concurrent.ConcurrentLinkedQueue<String>()
    override fun userReply(): String? = replies.poll()

    override fun close() {
        try { ws.close(1000, null) } catch (e: Exception) { }
        proc.destroy(); proc.waitFor(5, TimeUnit.SECONDS); proc.destroyForcibly()
        dir.deleteRecursively()
    }
}
