package com.loki.agent.brain.tools

import org.json.JSONArray
import org.json.JSONObject

/**
 * Loki Browser as the chat tools see it: the same WebView (same cookies and storage) he logs in
 * with by hand. The real one drives BrowserActivity; tests use a fake.
 */
interface BrowserEnv {
    /** Brings Loki Browser up and loads [url]. */
    fun open(url: String): Boolean
    /** Runs JS in the page and returns the decoded result, or null on timeout / no browser. */
    fun js(code: String, timeoutMs: Long = 15_000): String?
    fun url(): String
    fun sleep(ms: Long) { Thread.sleep(ms) }
}

/** "Ask for everything" (default) or "Bypass permissions". */
enum class Mode { ASK, BYPASS }

/** Something waiting for his yes. Runs only when he says yes (or taps Send it). */
data class Pending(val question: String, val run: () -> ToolResult)

/** JS for reading and acting on any page. Kept apart so the safety checks are the same everywhere. */
object PageJs {
    /** Loaded before each call (after FlowRunner's helpers when there are any). */
    const val LIB = """
if(!window.__lb){window.__lb={
 vis:function(e){if(!e)return false;var r=e.getBoundingClientRect();var s=getComputedStyle(e);return r.width>0&&r.height>0&&s.visibility!=='hidden'&&s.display!=='none'},
 lab:function(e){return ((e.innerText||'')+' '+(e.getAttribute('aria-label')||'')+' '+(e.getAttribute('title')||'')+' '+(e.value||'')+' '+(e.placeholder||'')+' '+(e.getAttribute('aria-placeholder')||'')).replace(/\s+/g,' ').trim()},
 secret:function(e){if(!e)return false;var t=(e.type||'').toLowerCase();if(t==='password')return true;
  var a=((e.getAttribute('autocomplete')||'')+' '+(e.name||'')+' '+(e.id||'')+' '+(e.placeholder||'')+' '+(e.getAttribute('aria-label')||'')).toLowerCase();
  return /one-time-code|cc-|otp|passcode|password|passwd|\bpin\b|cvv|cvc|card ?number|cardnumber|security code|upi pin|expiry/.test(a)},
 find:function(sel,text){var t=(text||'').toLowerCase().trim(),els=[];
  if(sel){try{els=[].slice.call(document.querySelectorAll(sel))}catch(x){return null}}
  else{els=[].slice.call(document.querySelectorAll('a,button,input,textarea,select,[role=button],[role=link],[role=textbox],[role=option],[role=listitem],[role=row],[contenteditable=true],[tabindex],span[title],label'))}
  els=els.filter(__lb.vis);
  if(t){var ex=els.filter(function(e){return __lb.lab(e).toLowerCase()===t});els=ex.length?ex:els.filter(function(e){return __lb.lab(e).toLowerCase().indexOf(t)>=0})}
  els=els.filter(function(e){return !els.some(function(o){return o!==e&&e.contains(o)})});
  return els[0]||null},
 click:function(e){e.scrollIntoView({block:'center'});['pointerdown','mousedown','pointerup','mouseup'].forEach(function(n){e.dispatchEvent(new MouseEvent(n,{bubbles:true,cancelable:true,view:window}))});e.click()},
 type:function(e,s){e.scrollIntoView({block:'center'});e.focus();
  if(e.isContentEditable){document.execCommand('selectAll',false,null);document.execCommand('insertText',false,s)}
  else{var d=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e),'value');if(d&&d.set)d.set.call(e,s);else e.value=s;
   e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}))}
  return (e.isContentEditable?e.innerText:e.value)||''},
 enter:function(e){e=e||document.activeElement||document.body;['keydown','keypress','keyup'].forEach(function(n){e.dispatchEvent(new KeyboardEvent(n,{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true}))});
  if(e.form&&e.form.requestSubmit){try{e.form.requestSubmit()}catch(x){}}return 'ok'},
 read:function(){var out=[],seen={};var w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,null);var n;
  while((n=w.nextNode())&&out.length<160){var p=n.parentElement;if(!p||!__lb.vis(p)||__lb.secret(p))continue;var s=n.nodeValue.replace(/\s+/g,' ').trim();if(s.length<2||seen[s])continue;seen[s]=1;out.push(s.slice(0,140))}
  var ctl=[].slice.call(document.querySelectorAll('a,button,input,textarea,select,[role=button],[role=textbox],[contenteditable=true]')).filter(__lb.vis).slice(0,40).map(function(e){
   return {tag:e.tagName.toLowerCase(),type:e.type||'',label:__lb.lab(e).slice(0,60),secret:__lb.secret(e)}});
  return JSON.stringify({title:document.title,url:location.href,text:out,controls:ctl})}
}};
"""

    fun q(s: String): String = JSONObject.quote(s)
    fun call(body: String) = "$LIB\n(function(){try{$body}catch(x){return 'err:'+x}})()"
}

/** The words of a button that must never be pressed by Loki, in any mode. */
object NeverPress {
    val MONEY = Regex("""\b(pay|place order|buy now|buy|checkout|book now|book|confirm (?:order|booking|payment)|purchase|transfer|delete account|subscribe)\b""", RegexOption.IGNORE_CASE)
    val SEND = Regex("""\b(send|post|submit|publish|share|reply|tweet)\b""", RegexOption.IGNORE_CASE)
}

/**
 * Generic Loki Browser control for the chat model: open, read, click, type, enter, scroll.
 * Rules, every mode: never type into password / OTP / card fields, never press pay / order / book.
 * In "Ask for everything", pressing send / post / submit waits for his yes.
 */
object BrowserTools {
    val NAMES = listOf("browser_open", "browser_read", "browser_click", "browser_type", "browser_press_enter", "browser_scroll")

    const val SPEC = """browser_open(url)  - loads a page in Loki Browser (his logins are kept)
browser_read()  - visible text and controls of the page
browser_click(text or selector)  - clicks a link / button by its visible text, or a CSS selector
browser_type(text, into: field label or selector)  - types into a field (never passwords, OTPs or card numbers)
browser_press_enter()  - presses Enter in the focused field
browser_scroll(dir: down/up)"""

    fun run(call: ToolCall, b: BrowserEnv?, mode: Mode): ToolResult {
        if (b == null) return ToolResult(false, "NOT AVAILABLE · browser", "Loki Browser isn't available here.")
        val a = call.args
        return when (call.name) {
            "browser_open" -> {
                val url = Targets.url(a["url"] ?: "") ?: Targets.normalize(a["url"] ?: "") ?: Targets.byKey(a["url"])?.web
                    ?: return ToolResult(false, "BAD ARGS · url", "Which page should I open, boss?")
                if (!b.open(url)) return ToolResult(false, "FAILED · browser", "Couldn't open Loki Browser.")
                ToolResult(true, "OK · ${b.url().substringAfter("://").substringBefore('/')}", "Loaded ${url.substringAfter("://").substringBefore('/')} in Loki Browser.", detail = b.url())
            }
            "browser_read" -> {
                val r = b.js(PageJs.call("return __lb.read()")) ?: return ToolResult(false, "FAILED · no page", "Loki Browser isn't showing a page.")
                val o = try { JSONObject(r) } catch (e: Exception) { return ToolResult(false, "FAILED · read", "Couldn't read the page.") }
                val text = o.optJSONArray("text") ?: JSONArray()
                val ctl = o.optJSONArray("controls") ?: JSONArray()
                val lines = (0 until text.length()).map { text.getString(it) }
                val controls = (0 until ctl.length()).map { ctl.getJSONObject(it) }.map {
                    "[${it.optString("tag")}${if (it.optBoolean("secret")) " · secret, hands off" else ""}] ${it.optString("label")}"
                }
                ToolResult(true, "OK · read ${lines.size} lines", "Page: ${o.optString("title")} (${o.optString("url")})\n" +
                    lines.take(60).joinToString("\n") + "\nControls:\n" + controls.take(30).joinToString("\n"), lines = controls.take(8))
            }
            "browser_click" -> {
                val target = (a["text"] ?: a["selector"] ?: a["target"] ?: "").trim()
                if (target.isEmpty()) return ToolResult(false, "BAD ARGS · text", "Click what, boss?")
                val sel = a["selector"]?.takeIf { looksLikeSelector(it) } ?: target.takeIf { looksLikeSelector(it) }
                val txt = if (sel == null) target else (a["text"]?.takeIf { it != sel } ?: "")
                val find = "var e=__lb.find(${if (sel != null) PageJs.q(sel) else "null"},${PageJs.q(txt)});"
                val label = b.js(PageJs.call("${find}return e?__lb.lab(e).slice(0,80):'nf'")) ?: return ToolResult(false, "FAILED · no page", "Loki Browser isn't showing a page.")
                if (label == "nf" || label.startsWith("err:")) return ToolResult(false, "FAILED · not found", "I couldn't find \"$target\" on the page. Nothing was clicked.")
                if (NeverPress.MONEY.containsMatchIn(label)) return ToolResult(false, "BLOCKED · $label", "That button is \"$label\". I never press pay, order or book buttons, boss; that tap is yours.")
                val press = {
                    val r = b.js(PageJs.call("${find}if(!e)return 'nf';__lb.click(e);return 'ok'"))
                    if (r == "ok") ToolResult(true, "OK · clicked \"${label.take(40)}\"", "Clicked \"${label.take(60)}\".", sent = NeverPress.SEND.containsMatchIn(label))
                    else ToolResult(false, "FAILED · click", "The click on \"$label\" didn't go through.")
                }
                if (mode == Mode.ASK && NeverPress.SEND.containsMatchIn(label))
                    return ToolResult(true, "WAITING · your yes", "That button is \"$label\". Press it, boss? Say yes to go ahead.", pending = Pending("Press \"$label\"?", press))
                press()
            }
            "browser_type" -> {
                val text = a["text"] ?: a["value"] ?: return ToolResult(false, "BAD ARGS · text", "Type what, boss?")
                val into = (a["into"] ?: a["selector"] ?: a["field"] ?: "").trim()
                val sel = into.takeIf { looksLikeSelector(it) }
                val find = if (into.isEmpty()) "var e=document.activeElement&&document.activeElement!==document.body?document.activeElement:__lb.find('input:not([type=hidden]),textarea,[contenteditable=true],[role=textbox]','');"
                    else "var e=__lb.find(${if (sel != null) PageJs.q(sel) else "'input,textarea,[contenteditable=true],[role=textbox]'"},${PageJs.q(if (sel != null) "" else into)});"
                val r = b.js(PageJs.call("${find}if(!e)return 'nf';if(__lb.secret(e))return 'secret';return 'typed:'+__lb.type(e,${PageJs.q(text)})"))
                    ?: return ToolResult(false, "FAILED · no page", "Loki Browser isn't showing a page.")
                when {
                    r == "secret" -> ToolResult(false, "BLOCKED · secret field", "That's a password, OTP or card field. I never type into those, boss.")
                    r == "nf" -> ToolResult(false, "FAILED · no field", "I couldn't find a field${if (into.isNotEmpty()) " called \"$into\"" else ""}. Nothing was typed.")
                    r.startsWith("typed:") -> ToolResult(true, "OK · typed ${text.length} chars", "Typed \"${text.take(60)}\".")
                    else -> ToolResult(false, "FAILED · type", "Typing didn't work ($r).")
                }
            }
            "browser_press_enter" -> {
                val enter = {
                    val r = b.js(PageJs.call("var e=document.activeElement;if(__lb.secret(e))return 'secret';return __lb.enter(e)"))
                    when (r) { "ok" -> ToolResult(true, "OK · enter", "Pressed Enter."); "secret" -> ToolResult(false, "BLOCKED · secret field", "Not in a password or OTP field, boss.")
                        else -> ToolResult(false, "FAILED · enter", "Couldn't press Enter.") }
                }
                // Enter in a chat box sends the message
                val inChat = b.url().contains("web.whatsapp.com") || b.url().contains("messages") || b.url().contains("chat")
                if (mode == Mode.ASK && inChat) ToolResult(true, "WAITING · your yes", "Pressing Enter here sends it. Go ahead, boss?", pending = Pending("Press Enter (sends)?", enter))
                else enter()
            }
            "browser_scroll" -> {
                val up = (a["dir"] ?: a["direction"] ?: "down").lowercase().startsWith("u")
                b.js(PageJs.call("window.scrollBy(0,${if (up) "-" else ""}Math.round(innerHeight*0.8));return 'ok'"))
                ToolResult(true, "OK · scrolled ${if (up) "up" else "down"}", "Scrolled ${if (up) "up" else "down"}.")
            }
            else -> ToolResult(false, "NOT AVAILABLE · ${call.name}", "No such browser tool.")
        }
    }

    private fun looksLikeSelector(s: String) = Regex("""^[#.\[]|^[a-z]+[#.\[]|^(input|textarea|button|a|div|span)(\s|$)""").containsMatchIn(s.trim())
}
