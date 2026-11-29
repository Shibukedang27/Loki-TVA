package com.loki.agent.bridge

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class BridgeException(msg: String) : Exception(msg)

/**
 * Client for mac/loki_bridge.py. Every request carries the token in X-Loki-Token.
 * Blocking calls, use from a background thread.
 */
class BridgeClient(baseUrl: String, private val token: String, private val connectMs: Int = 5_000) {
    private val base = baseUrl.trim().trimEnd('/')

    init {
        if (!base.startsWith("http://") && !base.startsWith("https://")) throw BridgeException("Mac URL must start with http://")
        if (token.isBlank()) throw BridgeException("Mac token is empty")
    }

    private fun call(method: String, path: String, body: JSONObject?, readMs: Int): JSONObject {
        val conn = try {
            URL(base + path).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw BridgeException("bad Mac URL")
        }
        try {
            conn.requestMethod = method
            conn.connectTimeout = connectMs
            conn.readTimeout = readMs
            conn.setRequestProperty("X-Loki-Token", token)
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = conn.responseCode
            if (code == 401) throw BridgeException("wrong token (HTTP 401)")
            if (code != 200) throw BridgeException("HTTP $code")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            return try { JSONObject(text) } catch (e: Exception) { throw BridgeException("bad reply from Mac") }
        } catch (e: BridgeException) {
            throw e
        } catch (e: java.net.SocketTimeoutException) {
            throw BridgeException("Mac timed out")
        } catch (e: Exception) {
            throw BridgeException("Mac not reachable (${e.javaClass.simpleName})")
        } finally {
            conn.disconnect()
        }
    }

    /** A command for the Mac (ping, status, apps, skip, resume, or a question). Returns its reply. */
    fun command(text: String, readMs: Int = 90_000): String =
        call("POST", "/command", JSONObject().put("text", text), readMs).optString("reply", "")

    fun ping(): String = command("ping", 10_000)

    /** Texts the Mac wants sent to the owner (Gmail alerts, job failures, summaries). */
    fun outbox(): List<String> {
        val arr: JSONArray = call("GET", "/outbox", null, 30_000).optJSONArray("messages") ?: return emptyList()
        return (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
    }

    /** Raw JSON of the next due job, or null if nothing is due. */
    fun nextJob(): String? = call("GET", "/jobs/next", null, 60_000).optJSONObject("job")?.toString()

    fun postResult(id: String, ok: Boolean, step: Int, error: String, url: String) {
        call("POST", "/jobs/result", JSONObject().put("id", id).put("ok", ok).put("step", step)
            .put("error", error).put("url", url), 30_000)
    }

    fun dump(url: String, elements: String): String =
        call("POST", "/dump", JSONObject().put("url", url).put("elements", elements), 30_000).optString("file", "")
}
