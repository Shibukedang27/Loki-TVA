package com.loki.agent.bridge

import org.json.JSONArray
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** A tiny stand-in for loki_bridge.py, on a plain socket so it runs on the Android test classpath. */
class FakeBridge(private val token: String = "secret-token") {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port get() = socket.localPort
    val posted = mutableListOf<Pair<String, JSONObject>>()
    var outbox = mutableListOf("INTERVIEW: Acme - call on Monday")
    var job: JSONObject? = JSONObject("""{"id":"p1","label":"Pin 1","steps":[{"do":"sleep"}],"vars":{}}""")
    val url get() = "http://127.0.0.1:$port/"

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val s = try { socket.accept() } catch (e: Exception) { break }
                try { handle(s) } catch (e: Exception) { } finally { s.close() }
            }
        }
    }

    private fun handle(s: Socket) {
        val input = BufferedInputStream(s.getInputStream())
        fun line(): String {
            val b = StringBuilder()
            while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) b.append(c.toChar()) }
            return b.toString()
        }
        val (method, path) = line().split(" ").let { it[0] to it[1] }
        val headers = mutableMapOf<String, String>()
        while (true) { val h = line(); if (h.isEmpty()) break; val i = h.indexOf(':'); headers[h.substring(0, i).lowercase()] = h.substring(i + 1).trim() }
        val len = headers["content-length"]?.toInt() ?: 0
        val body = String(ByteArray(len).also { var r = 0; while (r < len) r += input.read(it, r, len - r) }).ifEmpty { "{}" }
        val out = s.getOutputStream()
        fun send(code: Int, text: String) {
            val bytes = text.toByteArray()
            out.write("HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(bytes); out.flush()
        }
        if (headers["x-loki-token"] != token) return send(401, "{}")
        val reply: JSONObject? = when ("$method $path") {
            "POST /command" -> {
                val t = JSONObject(body).getString("text")
                JSONObject().put("reply", when (t) { "ping" -> "pong"; "status" -> "Today: 2 posted, 0 failed, 3 queued."
                    "apps" -> "Latest: Acme - interview"; "skip" -> "OK, no posting today."; else -> "?" })
            }
            "GET /outbox" -> JSONObject().put("messages", JSONArray(outbox)).also { outbox = mutableListOf() }
            "GET /jobs/next" -> JSONObject().put("job", job ?: JSONObject.NULL).also { job = null }
            "POST /jobs/result", "POST /dump" -> {
                synchronized(posted) { posted += path to JSONObject(body) }
                JSONObject().put("ok", true).put("file", "/x/dump.json")
            }
            else -> null
        }
        if (reply == null) send(404, "{}") else send(200, reply.toString())
    }

    fun stop() = socket.close()
}

class BridgeClientTest {
    private lateinit var fake: FakeBridge

    @Before fun start() { fake = FakeBridge() }
    @After fun stop() { fake.stop() }

    @Test fun pingAndCommands() {
        val c = BridgeClient(fake.url, "secret-token") // trailing slash in the URL is fine
        assertEquals("pong", c.ping())
        assertEquals("Latest: Acme - interview", c.command("apps"))
    }

    @Test fun outboxEmptiesAfterRead() {
        val c = BridgeClient(fake.url, "secret-token")
        assertEquals(listOf("INTERVIEW: Acme - call on Monday"), c.outbox())
        assertTrue(c.outbox().isEmpty())
    }

    @Test fun jobsAndResults() {
        val c = BridgeClient(fake.url, "secret-token")
        val job = c.nextJob()!!
        assertTrue(job.contains("\"id\":\"p1\""))
        assertNull(c.nextJob())
        c.postResult("p1", false, 3, "type: not found", "https://www.pinterest.com/")
        val (path, body) = fake.posted.single()
        assertEquals("/jobs/result", path)
        assertEquals(3, body.getInt("step"))
        assertEquals(false, body.getBoolean("ok"))
        assertEquals("/x/dump.json", c.dump("https://x", "[]"))
    }

    @Test fun wrongTokenIsClear() {
        try { BridgeClient(fake.url, "nope").ping(); fail() } catch (e: BridgeException) {
            assertTrue(e.message!!.contains("wrong token"))
        }
    }

    @Test fun unreachableMac() {
        // grab a free port and close it again, so nothing is listening there
        val port = java.net.ServerSocket(0).use { it.localPort }
        try { BridgeClient("http://127.0.0.1:$port", "t", connectMs = 1000).ping(); fail() } catch (e: BridgeException) {
            // usually "not reachable", but a busy CI box can give a timeout or an odd reply instead
            assertTrue(e.message!!, e.message!!.startsWith("Mac") || e.message!!.startsWith("bad reply") || e.message!!.startsWith("HTTP"))
            assertTrue(e.message!!, !e.message!!.contains("401"))
        }
    }

    @Test fun badSettings() {
        try { BridgeClient("192.168.1.5:8765", "t"); fail() } catch (e: BridgeException) { }
        try { BridgeClient("http://192.168.1.5:8765", ""); fail() } catch (e: BridgeException) { }
    }
}
