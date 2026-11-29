package com.loki.agent.apps

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.loki.agent.agent.Agent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * Loki's accessibility helper. Only listens in the apps in res/xml/loki_access.xml.
 * It reads screen text, types searches and taps ADD / a ride row. Every tap goes through SafeTap
 * on the real node text and its parent's text, so Pay / Place order / Book / Confirm can't be pressed.
 * It also watches for the app's own "order placed" / "driver assigned" screen after a confirm card,
 * so Loki can say it happened only when he really did it.
 */
class LokiAccess : AccessibilityService() {
    companion object {
        @Volatile var instance: LokiAccess? = null
            private set

        /** package -> card, set when a confirm card is shown; cleared when confirmed or after 30 min */
        private val watching = mutableMapOf<String, Pair<ConfirmCard, Long>>()
        var onConfirmed: ((ConfirmCard, String) -> Unit)? = null

        fun watch(card: ConfirmCard) = synchronized(watching) { watching[card.app.pkg] = card to System.currentTimeMillis() }
    }

    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: android.content.Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onDestroy() { instance = null; super.onDestroy() }
    override fun onInterrupt() {}

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        val pkg = e?.packageName?.toString() ?: return
        val hit = synchronized(watching) {
            watching.entries.removeIf { System.currentTimeMillis() - it.value.second > 30 * 60_000L }
            watching[pkg]
        } ?: return
        val text = rootFor(pkg)?.let { ScreenParse.confirmed(collect(it)) } ?: return
        synchronized(watching) { watching.remove(pkg) }
        Agent.log(this).add("apps", "${hit.first.app.label} showed \"$text\" after you tapped ${hit.first.action}")
        onConfirmed?.invoke(hit.first, text)
    }

    // ---- reading ----

    private fun rootFor(pkg: String): AccessibilityNodeInfo? {
        rootInActiveWindow?.takeIf { it.packageName?.toString() == pkg }?.let { return it }
        return windows.mapNotNull { it.root }.firstOrNull { it.packageName?.toString() == pkg }
    }

    fun inFront(pkg: String) = rootFor(pkg) != null

    /** Visible text top to bottom, sensitive lines already removed. */
    fun screen(pkg: String): List<String>? = rootFor(pkg)?.let { ScreenParse.safeLines(collect(it)) }

    private fun label(n: AccessibilityNodeInfo): String =
        (n.text?.toString()?.takeIf { it.isNotBlank() } ?: n.contentDescription?.toString() ?: "").trim()

    private fun collect(root: AccessibilityNodeInfo): List<String> {
        val out = mutableListOf<Pair<android.graphics.Rect, String>>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40) return
            if (!n.isVisibleToUser) return
            val t = label(n)
            if (t.isNotEmpty() && !n.isPassword) out += android.graphics.Rect().also { n.getBoundsInScreen(it) } to t
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        // reading order: top to bottom, then left to right
        return out.sortedWith(compareBy({ it.first.top / 8 }, { it.first.left })).map { it.second }.distinct().take(400)
    }

    private fun all(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 40 || !n.isVisibleToUser) return
            out += n
            for (i in 0 until n.childCount) walk(n.getChild(i), d + 1)
        }
        walk(root, 0)
        return out
    }

    private fun clickable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var c: AccessibilityNodeInfo? = n
        var hops = 0
        while (c != null && hops < 5) { if (c.isClickable) return c; c = c.parent; hops++ }
        return null
    }

    /** The text of the thing that would really be pressed: node + clickable parent's own label. */
    private fun pressedText(target: AccessibilityNodeInfo, n: AccessibilityNodeInfo) =
        listOf(label(n), label(target)).filter { it.isNotEmpty() }.distinct().joinToString(" ")

    // ---- acting ----

    /** Taps [label] in the row that shows [rowText] (or the row itself when [label] is null). */
    fun tap(pkg: String, purpose: TapPurpose, label: String?, rowText: String?): Boolean {
        val root = rootFor(pkg) ?: return false
        val nodes = all(root)
        val candidates: List<AccessibilityNodeInfo> = if (label != null) {
            val matches = nodes.filter { label(it).equals(label, true) || label(it).replace(" ", "").equals(label.replace(" ", ""), true) }
            if (rowText == null) matches else {
                // nearest one below the row's title
                val row = nodes.firstOrNull { label(it).contains(rowText.take(30), true) } ?: return false
                val r = android.graphics.Rect().also { row.getBoundsInScreen(it) }
                matches.map { it to android.graphics.Rect().also { b -> it.getBoundsInScreen(b) } }
                    .filter { (_, b) -> b.top >= r.top - 40 && b.top - r.top < 700 }
                    .sortedBy { (_, b) -> b.top - r.top }.map { it.first }
            }
        } else nodes.filter { rowText != null && label(it).equals(rowText, true) }
        for (n in candidates) {
            val target = clickable(n) ?: continue
            val pressed = pressedText(target, n)
            // checked on what's really on screen, not on what the model asked for
            if (!SafeTap.allowed(purpose, label(n)) || SafeTap.FORBIDDEN.containsMatchIn(pressed)) {
                Agent.log(this).add("apps", "Refused to tap \"${pressed.take(60)}\" in $pkg")
                continue
            }
            if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        return false
    }

    /** Taps the search box, types and presses enter. */
    fun typeSearch(pkg: String, text: String): Boolean {
        val root = rootFor(pkg) ?: return false
        var field = all(root).firstOrNull { it.isEditable }
        if (field == null) {
            val box = all(root).firstOrNull { SafeTap.allowed(TapPurpose.SEARCH_BOX, label(it)) } ?: return false
            val t = clickable(box) ?: return false
            if (SafeTap.FORBIDDEN.containsMatchIn(pressedText(t, box))) return false
            t.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            Thread.sleep(900)
            field = rootFor(pkg)?.let { r -> all(r).firstOrNull { it.isEditable } } ?: return false
        }
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        if (Build.VERSION.SDK_INT >= 30) field.performAction(android.R.id.accessibilityActionImeEnter)
        return true
    }

    // ---- game sessions: raw gestures in the game only ----

    fun gameInFront(pkg: String) = rootInActiveWindow?.packageName?.toString() == pkg || windows.any { it.root?.packageName?.toString() == pkg && it.isActive }

    fun gesture(path: Path, startMs: Long, durMs: Long): Boolean {
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, startMs, durMs.coerceAtLeast(1))).build()
        val done = CountDownLatch(1)
        var ok = false
        main.post {
            val sent = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { ok = true; done.countDown() }
                override fun onCancelled(d: GestureDescription?) { done.countDown() }
            }, null)
            if (!sent) done.countDown()
        }
        done.await(durMs + 3_000, TimeUnit.MILLISECONDS)
        return ok
    }

    /** Screenshot of the screen (Android 11+). Null if it failed or is rate-limited. */
    fun screenshot(): Bitmap? {
        if (Build.VERSION.SDK_INT < 30) return null
        var bmp: Bitmap? = null
        val done = CountDownLatch(1)
        val exec = Executor { it.run() }
        main.post {
            takeScreenshot(Display.DEFAULT_DISPLAY, exec, object : TakeScreenshotCallback {
                override fun onSuccess(s: ScreenshotResult) {
                    bmp = Bitmap.wrapHardwareBuffer(s.hardwareBuffer, s.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    s.hardwareBuffer.close(); done.countDown()
                }
                override fun onFailure(code: Int) { done.countDown() }
            })
        }
        done.await(4, TimeUnit.SECONDS)
        return bmp
    }
}
