package com.loki.agent.voice

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Hands-free helper: reads any app's screen and taps / scrolls / types when you ask by voice.
 * Separate from LokiAccess (which only works inside the shopping and ride apps).
 * It does nothing on its own; it only acts while a voice command is running, and every tap is
 * checked against PhoneSafety again here, so pay / order / book can't be pressed even if a model asks.
 */
class HandsFreeAccess : AccessibilityService() {
    companion object {
        @Volatile var instance: HandsFreeAccess? = null
            private set
    }

    /** Nodes from the last snapshot, by id. */
    private var nodes: Map<Int, AccessibilityNodeInfo> = emptyMap()

    override fun onServiceConnected() {
        instance = this
        // this service survives swipe-away and comes back after boot: use it to bring hands-free back
        Thread { com.loki.agent.agent.VoiceKeepalive.resume(applicationContext, "boot") }.start()
    }
    override fun onUnbind(intent: Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onDestroy() { instance = null; super.onDestroy() }
    override fun onInterrupt() {}
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}

    private fun label(n: AccessibilityNodeInfo): String {
        val t = n.text?.toString()?.takeIf { it.isNotBlank() } ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
        if (t != null) return t.trim().replace(Regex("\\s+"), " ")
        // a clickable row without its own text: use its children's text
        if (n.isClickable) {
            val sb = StringBuilder()
            for (i in 0 until minOf(n.childCount, 6)) n.getChild(i)?.let { c -> (c.text ?: c.contentDescription)?.let { if (sb.length < 80) sb.append(it).append(' ') } }
            return sb.toString().trim()
        }
        return ""
    }

    @Synchronized fun snapshot(): Snapshot? {
        val root = rootInActiveWindow ?: return null
        val map = HashMap<Int, AccessibilityNodeInfo>()
        val out = mutableListOf<UiNode>()
        var id = 0
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40 || out.size > 200) return
            if (!n.isVisibleToUser) return
            val l = if (n.isPassword) "" else label(n)
            if (l.isNotEmpty() || n.isEditable || n.isScrollable || n.isClickable) {
                val i = ++id
                map[i] = n
                out += UiNode(i, l.take(80), n.isClickable || n.isCheckable, n.isEditable, n.isScrollable, n.isPassword, n.hintText?.toString().orEmpty())
            }
            for (k in 0 until n.childCount) walk(n.getChild(k), depth + 1)
        }
        walk(root, 0)
        nodes = map
        return Snapshot(root.packageName?.toString().orEmpty(), out)
    }

    /** Text of the screen for "read the screen", sensitive fields left out. */
    fun readable(): List<String> = snapshot()?.nodes?.filter { it.label.isNotBlank() && !it.password }?.map { it.label }?.distinct()?.take(40) ?: emptyList()

    private fun clickTarget(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var c: AccessibilityNodeInfo? = n; var d = 0
        while (c != null && d < 5) { if (c.isClickable) return c; c = c.parent; d++ }
        return null
    }

    @Synchronized fun tap(id: Int): Boolean {
        val n = nodes[id] ?: return false
        val target = clickTarget(n)
        // second check on the real node text and the row it's in, whatever the agent thought it was
        val text = listOfNotNull(label(n), target?.let { label(it) }, n.parent?.let { label(it) }).joinToString(" ")
        if (PhoneSafety.tap(text) == PhoneSafety.Level.NEVER) return false
        if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        val r = Rect().also { n.getBoundsInScreen(it) }
        return gesture(r.exactCenterX(), r.exactCenterY(), r.exactCenterX(), r.exactCenterY(), 60)
    }

    fun tapXY(fx: Float, fy: Float): Boolean {
        val m = resources.displayMetrics
        val x = fx * m.widthPixels; val y = fy * m.heightPixels
        // look at what's actually under the point before tapping it
        val under = nodeAt(x.toInt(), y.toInt())?.let { label(it) + " " + (clickTarget(it)?.let { c -> label(c) } ?: "") }.orEmpty()
        if (PhoneSafety.tap(under) == PhoneSafety.Level.NEVER) return false
        return gesture(x, y, x, y, 60)
    }

    private fun nodeAt(x: Int, y: Int): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null; var bestArea = Long.MAX_VALUE
        val r = Rect()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 40) return
            n.getBoundsInScreen(r)
            if (!r.contains(x, y)) return
            val a = r.width().toLong() * r.height()
            if (a < bestArea && label(n).isNotEmpty()) { best = n; bestArea = a }
            for (i in 0 until n.childCount) walk(n.getChild(i), d + 1)
        }
        walk(rootInActiveWindow, 0)
        return best
    }

    @Synchronized fun type(id: Int, text: String): Boolean {
        val n = nodes[id] ?: return false
        if (n.isPassword) return false
        if (!n.isFocused) n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** Types into the focused field (or the first editable one) – for "type ..." without the agent. */
    fun typeFocused(text: String): Boolean {
        val s = snapshot() ?: return false
        val f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val id = nodes.entries.firstOrNull { it.value == f }?.key ?: s.nodes.firstOrNull { it.editable }?.id ?: return false
        if (PhoneSafety.type(s.nodes.firstOrNull { it.id == id }, text) == PhoneSafety.Level.NEVER) return false
        return type(id, text)
    }

    fun tapLabel(spoken: String): String {
        val s = snapshot() ?: return "no screen"
        val q = VoiceCommands.norm(spoken)
        val hit = s.nodes.filter { it.clickable && it.label.isNotBlank() }.let { list ->
            list.firstOrNull { VoiceCommands.norm(it.label) == q } ?: list.filter { VoiceCommands.norm(it.label).contains(q) }.minByOrNull { it.label.length }
        } ?: return "not found"
        return when (PhoneSafety.tap(hit.label)) {
            PhoneSafety.Level.NEVER -> "never"
            PhoneSafety.Level.ASK -> "ask:${hit.id}:${hit.label}"
            PhoneSafety.Level.OK -> if (tap(hit.id)) "ok" else "failed"
        }
    }

    fun scroll(down: Boolean): Boolean {
        snapshot()
        val target = nodes.values.filter { it.isScrollable }.maxByOrNull { Rect().also { r -> it.getBoundsInScreen(r) }.let { r -> r.width() * r.height() } }
        if (target?.performAction(if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == true) return true
        val m = resources.displayMetrics
        val x = m.widthPixels / 2f
        return if (down) gesture(x, m.heightPixels * 0.75f, x, m.heightPixels * 0.3f, 350) else gesture(x, m.heightPixels * 0.3f, x, m.heightPixels * 0.75f, 350)
    }

    fun global(action: Int) = performGlobalAction(action)

    private fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val done = CountDownLatch(1); var ok = false
        val sent = dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build(), object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { ok = true; done.countDown() }
            override fun onCancelled(g: GestureDescription?) { done.countDown() }
        }, null)
        if (!sent) return false
        done.await(3, TimeUnit.SECONDS)
        return ok
    }

    /** Screenshot as a small JPEG in base64, for the vision fallback. Android 11+. */
    fun screenshot(): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val done = CountDownLatch(1); var out: String? = null
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(s: ScreenshotResult) {
                try {
                    val hw = Bitmap.wrapHardwareBuffer(s.hardwareBuffer, s.colorSpace)
                    val bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    s.hardwareBuffer.close()
                    if (bmp != null) {
                        val w = 720; val h = (bmp.height * w.toFloat() / bmp.width).toInt()
                        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
                        out = Base64.encodeToString(ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray(), Base64.NO_WRAP)
                    }
                } catch (e: Exception) {}
                done.countDown()
            }
            override fun onFailure(code: Int) { done.countDown() }
        })
        done.await(4, TimeUnit.SECONDS)
        return out
    }
}
