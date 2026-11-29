package com.loki.agent.flow

import org.json.JSONArray
import org.json.JSONObject

/**
 * A flow is a list of browser steps in JSON, kept on the Mac (the mac/flows folder) so a broken
 * one can be fixed without a new APK.
 *
 *  {"do":"open","url":"https://..."}
 *  {"do":"wait","sel":"css" | ["css1","css2"], "text":"visible text", "timeout":20}
 *  {"do":"click","sel":..., "text":...}          sel optional: click by visible text
 *  {"do":"type","sel":..., "text":"{{title}}"}    types slowly, replaces what was in the field
 *  {"do":"upload","sel":"input[type=file]"}       uses vars image_b64 / image_mime / image_name
 *  {"do":"sleep","min":1,"max":3}
 *  {"do":"js","code":"return document.title"}    fails the step if it returns false
 *  "optional": true on any step = carry on if it fails
 */
data class FlowStep(
    val op: String,
    val sels: List<String> = emptyList(),
    val text: String = "",
    val url: String = "",
    val code: String = "",
    val timeoutSec: Int = 20,
    val optional: Boolean = false,
    val minSec: Double = 1.0,
    val maxSec: Double = 3.0,
)

data class FlowJob(val id: String, val label: String, val steps: List<FlowStep>, val vars: Map<String, String>)

class FlowFormatException(msg: String) : Exception(msg)

object FlowParser {
    val OPS = setOf("open", "wait", "click", "type", "upload", "sleep", "js")
    const val MAX_STEPS = 100

    fun parseSteps(arr: JSONArray): List<FlowStep> {
        if (arr.length() == 0) throw FlowFormatException("flow has no steps")
        if (arr.length() > MAX_STEPS) throw FlowFormatException("flow has more than $MAX_STEPS steps")
        return (0 until arr.length()).map { i ->
            val o = arr.optJSONObject(i) ?: throw FlowFormatException("step ${i + 1} is not an object")
            parseStep(o, i + 1)
        }
    }

    private fun parseStep(o: JSONObject, n: Int): FlowStep {
        val op = o.optString("do", "")
        if (op !in OPS) throw FlowFormatException("step $n: unknown step '$op'")
        val sels = when (val v = o.opt("sel")) {
            null -> emptyList()
            is JSONArray -> (0 until v.length()).map { v.getString(it) }.filter { it.isNotBlank() }
            else -> listOf(v.toString()).filter { it.isNotBlank() }
        }
        val step = FlowStep(
            op = op,
            sels = sels,
            text = o.optString("text", ""),
            url = o.optString("url", ""),
            code = o.optString("code", ""),
            timeoutSec = o.optInt("timeout", 20).coerceIn(1, 300),
            optional = o.optBoolean("optional", false),
            minSec = o.optDouble("min", 1.0),
            maxSec = o.optDouble("max", 3.0),
        )
        val bad = when (op) {
            "open" -> if (step.url.isBlank()) "needs url" else null
            "type" -> if (sels.isEmpty()) "needs sel" else if (!o.has("text")) "needs text" else null
            "upload" -> if (sels.isEmpty()) "needs sel" else null
            "wait", "click" -> if (sels.isEmpty() && step.text.isBlank()) "needs sel or text" else null
            "js" -> if (step.code.isBlank()) "needs code" else null
            "sleep" -> if (step.minSec < 0 || step.maxSec < step.minSec || step.maxSec > 120) "bad min/max" else null
            else -> null
        }
        if (bad != null) throw FlowFormatException("step $n ($op): $bad")
        return step
    }

    /** Job JSON as sent by the Mac bridge: {"id","label","steps":[...],"vars":{...}} */
    fun parseJob(json: String): FlowJob {
        val o = try { JSONObject(json) } catch (e: Exception) { throw FlowFormatException("job is not JSON") }
        val id = o.optString("id", "")
        if (id.isBlank()) throw FlowFormatException("job has no id")
        val steps = parseSteps(o.optJSONArray("steps") ?: throw FlowFormatException("job has no steps"))
        val vars = mutableMapOf<String, String>()
        o.optJSONObject("vars")?.let { v -> v.keys().forEach { k -> vars[k] = v.optString(k) } }
        return FlowJob(id, o.optString("label", id), steps, vars)
    }

    private val varRe = Regex("""\{\{(\w+)\}\}""")
    fun fill(s: String, vars: Map<String, String>): String = varRe.replace(s) { vars[it.groupValues[1]] ?: "" }

    /** Flows may only open https pages on the sites Loki knows about. */
    fun isAllowedUrl(url: String, allowedHosts: Collection<String>): Boolean {
        val u = try { java.net.URI(url) } catch (e: Exception) { return false }
        if (u.scheme != "https") return false
        val host = u.host?.lowercase() ?: return false
        return allowedHosts.any { h -> host == h || host.endsWith(".$h") }
    }

    /** evaluateJavascript hands back JSON: strings come quoted. */
    fun decodeJsResult(raw: String?): String? {
        if (raw == null) return null
        return if (raw.length >= 2 && raw.startsWith("\"")) JSONArray("[$raw]").getString(0) else raw
    }
}
