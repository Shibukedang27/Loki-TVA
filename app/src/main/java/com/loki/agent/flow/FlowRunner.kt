package com.loki.agent.flow

import org.json.JSONObject
import kotlin.random.Random

/** What the runner needs from a browser. The real one wraps a WebView, tests use a fake. */
interface Page {
    /** Runs JS (helpers are already loaded) and returns the decoded result, or null on timeout. */
    fun js(code: String, timeoutMs: Long = 20_000): String?
    fun load(url: String)
    fun url(): String
}

data class FlowResult(val ok: Boolean, val step: Int, val error: String, val url: String)

/**
 * Runs a flow step by step with gaps like a person: 0.8-2.5 s between steps and typing a
 * few letters at a time. Must run on a background thread.
 */
class FlowRunner(
    private val page: Page,
    private val allowedHosts: Collection<String>,
    private val log: (String) -> Unit = {},
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val random: Random = Random.Default,
) {
    private fun pause(minMs: Long, maxMs: Long) = sleep(random.nextLong(minMs, maxMs + 1))
    private fun q(s: String) = JSONObject.quote(s)

    fun run(job: FlowJob): FlowResult {
        val steps = job.steps
        for ((i, st) in steps.withIndex()) {
            log("Step ${i + 1}/${steps.size}: ${st.op}")
            val err = try { exec(st, job.vars) } catch (e: Exception) { e.javaClass.simpleName + " " + (e.message ?: "") }
            if (err != null) {
                if (st.optional) { log("  optional step skipped: $err"); continue }
                return FlowResult(false, i + 1, "${st.op}: $err", page.url())
            }
            if (i < steps.size - 1) pause(800, 2500)
        }
        return FlowResult(true, steps.size, "", page.url())
    }

    /** Returns the selector that matched, "" when matched by text only, or null on timeout. */
    private fun waitFor(st: FlowStep, text: String): String? {
        val deadline = clock() + st.timeoutSec * 1000L
        val sels = st.sels.ifEmpty { listOf("") }
        while (true) {
            for (s in sels) {
                if (page.js("__loki.find(${q(s)},${q(text)})?'y':'n'") == "y") return s
            }
            if (clock() >= deadline) return null
            sleep(700)
        }
    }

    private fun notFound(st: FlowStep) = "not found: " + (st.sels.joinToString(" | ").ifEmpty { st.text })

    private fun exec(st: FlowStep, vars: Map<String, String>): String? {
        when (st.op) {
            "open" -> {
                val url = FlowParser.fill(st.url, vars)
                if (!FlowParser.isAllowedUrl(url, allowedHosts)) return "url not allowed: $url"
                page.load(url)
                sleep(1500)
                val deadline = clock() + 30_000
                while (page.js("document.readyState") != "complete") {
                    if (clock() > deadline) return "page load timeout"
                    sleep(500)
                }
                pause(1500, 3500)
            }
            "wait" -> waitFor(st, FlowParser.fill(st.text, vars)) ?: return notFound(st)
            "click" -> {
                val text = FlowParser.fill(st.text, vars)
                val s = waitFor(st, text) ?: return notFound(st)
                pause(300, 900) // look before clicking
                val r = page.js("(function(){var e=__loki.find(${q(s)},${q(text)});if(!e)return 'nf';__loki.click(e);return 'ok'})()")
                if (r != "ok") return "click failed"
            }
            "type" -> {
                // the text is what we type, not what we look for
                val s = waitFor(st, "") ?: return notFound(st)
                val text = FlowParser.fill(st.text, vars)
                if (page.js("(function(){var e=__loki.find(${q(s)},'');if(!e)return 'nf';__loki.focus(e);return 'ok'})()") != "ok")
                    return "focus failed"
                pause(300, 800)
                var idx = 0
                var sinceBreak = 0
                while (idx < text.length) {
                    val n = random.nextInt(1, 4).coerceAtMost(text.length - idx)
                    page.js("__loki.insert(${q(text.substring(idx, idx + n))})")
                    idx += n
                    sinceBreak += n
                    if (sinceBreak > 12 && random.nextInt(4) == 0) { pause(400, 900); sinceBreak = 0 } else pause(60, 220)
                }
                page.js("__loki.changed()")
            }
            "upload" -> {
                val s = waitFor(st, "") ?: return "file input not found"
                val b64 = vars["image_b64"]?.takeIf { it.isNotEmpty() } ?: return "no image in job"
                if (page.js("window.__lokiFile=${q(b64)};'ok'", 60_000) != "ok") return "could not pass image to page"
                val r = page.js("__loki.upload(${q(s)},${q(vars["image_name"] ?: "pin.jpg")},${q(vars["image_mime"] ?: "image/jpeg")})", 60_000)
                if (r != "ok") return "upload failed: $r"
                pause(3000, 6000)
            }
            "sleep" -> pause((st.minSec * 1000).toLong(), (st.maxSec * 1000).toLong())
            "js" -> {
                val r = page.js("(function(){${FlowParser.fill(st.code, vars)}})()")
                if (r == null) return "js timed out"
                if (r == "false") return "js check failed"
            }
            else -> return "unknown step '${st.op}'"
        }
        return null
    }

    companion object {
        /** Loaded before every call. Finds elements by CSS and/or visible text, clicks and types like a user. */
        const val HELPERS = """
if(!window.__loki){window.__loki={
 vis:function(e){if(!e)return false;if(e.type==='file')return true;var r=e.getBoundingClientRect();
  return (r.width>0&&r.height>0)&&getComputedStyle(e).visibility!=='hidden'},
 label:function(e){return ((e.innerText||'')+' '+(e.getAttribute('aria-label')||'')+' '+(e.value||'')+' '+(e.placeholder||'')).trim().toLowerCase()},
 find:function(sel,text){
  var t=(text||'').toLowerCase(), els;
  if(sel){try{els=[].slice.call(document.querySelectorAll(sel))}catch(x){return null}
   if(t)els=els.filter(function(e){return __loki.label(e).indexOf(t)>=0});
   els=els.filter(__loki.vis);
   if(t)els=els.filter(function(e){return !els.some(function(o){return o!==e&&e.contains(o)})});
   return els[0]||null}
  if(!t)return null;
  var c=[].slice.call(document.querySelectorAll('button,a,[role=button],[role=option],[role=menuitem],label,div,span'))
   .filter(function(e){return __loki.vis(e)&&((e.innerText||'').trim().toLowerCase()===t||(e.getAttribute('aria-label')||'').toLowerCase()===t)});
  c=c.filter(function(e){return !c.some(function(o){return o!==e&&e.contains(o)})});
  return c[0]||null},
 click:function(e){e.scrollIntoView({block:'center'});
  ['pointerdown','mousedown','pointerup','mouseup'].forEach(function(n){e.dispatchEvent(new MouseEvent(n,{bubbles:true,cancelable:true,view:window}))});
  e.click()},
 focus:function(e){__loki.click(e);e.focus();
  if(e.select){e.select()}else if(e.isContentEditable){document.execCommand('selectAll',false,null)}},
 insert:function(s){if(!document.execCommand('insertText',false,s)){var e=document.activeElement;
  if(e&&'value' in e){var d=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e),'value');
  var v=(e.selectionStart!==undefined&&e.selectionEnd>e.selectionStart)?e.value.slice(0,e.selectionStart)+s+e.value.slice(e.selectionEnd):e.value+s;
  d.set.call(e,v);e.dispatchEvent(new Event('input',{bubbles:true}))}}},
 changed:function(){var e=document.activeElement;if(e){e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}))}return 'ok'},
 upload:function(sel,name,mime){var e=document.querySelector(sel);if(!e)return 'nf';
  var b=atob(window.__lokiFile),a=new Uint8Array(b.length);for(var i=0;i<b.length;i++)a[i]=b.charCodeAt(i);
  var dt=new DataTransfer();dt.items.add(new File([a],name,{type:mime}));e.files=dt.files;
  e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));
  window.__lokiFile=null;return 'ok'}
}};
"""
    }
}
