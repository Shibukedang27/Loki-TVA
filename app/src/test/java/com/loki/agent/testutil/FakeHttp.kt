package com.loki.agent.testutil

import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** One request as the fake server saw it. */
data class Req(val method: String, val path: String, val headers: Map<String, String>, val body: String)

/** Reply: status, headers, body bytes. [cutAfter] closes the socket after that many body bytes (to fake a drop). */
data class Resp(val code: Int, val body: ByteArray, val headers: Map<String, String> = emptyMap(), val cutAfter: Int = -1)

/** Tiny HTTP server on a plain socket (com.sun.net.httpserver isn't on the Android test classpath). */
class FakeHttp(private val handler: (Req) -> Resp) {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url get() = "http://127.0.0.1:${socket.localPort}"
    val requests = mutableListOf<Req>()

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
        val first = line().split(" ")
        val headers = mutableMapOf<String, String>()
        while (true) { val h = line(); if (h.isEmpty()) break; val i = h.indexOf(':'); headers[h.substring(0, i).lowercase()] = h.substring(i + 1).trim() }
        val len = headers["content-length"]?.toInt() ?: 0
        val body = String(ByteArray(len).also { var r = 0; while (r < len) { val n = input.read(it, r, len - r); if (n < 0) break; r += n } })
        val req = Req(first[0], first[1], headers, body)
        synchronized(requests) { requests += req }
        val resp = handler(req)
        val out = s.getOutputStream()
        val head = StringBuilder("HTTP/1.1 ${resp.code} X\r\nContent-Length: ${resp.body.size}\r\nConnection: close\r\n")
        resp.headers.forEach { (k, v) -> head.append("$k: $v\r\n") }
        out.write(head.append("\r\n").toString().toByteArray())
        if (resp.cutAfter >= 0) { out.write(resp.body, 0, minOf(resp.cutAfter, resp.body.size)); out.flush(); return }
        out.write(resp.body); out.flush()
    }

    fun stop() = socket.close()
}
