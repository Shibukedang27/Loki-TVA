package com.loki.agent.web

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Presentation
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.loki.agent.R
import com.loki.agent.agent.Agent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * One hidden browser tab: a WebView that lives in a Presentation on a private VirtualDisplay owned by
 * the Loki app. Nothing of it is ever on his screen, but it is a real window to Android, so the page
 * lays out at a phone size (412 x 915 css px), runs JS and timers, gets frames (requestAnimationFrame,
 * IntersectionObserver) and reports visibilityState "visible", even with Loki in the background.
 * Frames are drawn into an ImageReader and thrown away.
 *
 * Same process, same default WebView profile: cookies and storage are the ones the Loki Browser screen
 * uses, so his logins (WhatsApp Web) carry over. If the virtual display can't be made, the WebView is
 * laid out by hand at the same size, detached (JS still runs; animation-frame-driven pages may be slower).
 */
class HiddenTab(private val app: Context, private val name: String) {
    val ctx = MutableContextWrapper(app)
    lateinit var web: WebView; private set
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var host: FrameLayout? = null
    /** "presentation" or "detached": how this tab is being kept alive (shown in the log). */
    var how = ""; private set
    @Volatile var borrowedBy: Activity? = null; private set

    /** Must run on the main thread. */
    @SuppressLint("WrongConstant")
    fun create() {
        val dm = app.resources.displayMetrics
        val wPx = (HiddenBrowser.W_DP * dm.density).toInt(); val hPx = (HiddenBrowser.H_DP * dm.density).toInt()
        try {
            val r = ImageReader.newInstance(wPx, hPx, PixelFormat.RGBA_8888, 2)
            // drain frames so the page never stalls waiting for a free buffer
            r.setOnImageAvailableListener({ rd -> try { rd.acquireLatestImage()?.close() } catch (e: Exception) { } }, HiddenBrowser.frames)
            val d = app.getSystemService(DisplayManager::class.java)
                .createVirtualDisplay("loki-$name", wPx, hPx, dm.densityDpi, r.surface, 0)
            val p = Presentation(app, d.display)
            ctx.baseContext = p.context
            web = WebView(ctx)
            val h = FrameLayout(p.context)
            h.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            p.setContentView(h)
            p.show()
            reader = r; display = d; presentation = p; host = h; how = "presentation"
        } catch (e: Exception) {
            // no virtual display: a detached WebView laid out at the same size
            presentation?.let { try { it.dismiss() } catch (x: Exception) { } }
            display?.release(); reader?.close(); presentation = null; display = null; reader = null
            ctx.baseContext = app
            if (!::web.isInitialized) web = WebView(ctx) else (web.parent as? ViewGroup)?.removeView(web)
            layoutDetached()
            how = "detached (${e.javaClass.simpleName})"
        }
        Web.setup(web, desktop = true)
        web.onResume(); web.resumeTimers()
    }

    private fun layoutDetached() {
        val dm = app.resources.displayMetrics
        val w = (HiddenBrowser.W_DP * dm.density).toInt(); val h = (HiddenBrowser.H_DP * dm.density).toInt()
        web.measure(android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY))
        web.layout(0, 0, w, h)
    }

    /** Moves the WebView onto [a]'s screen (he opened Loki Browser himself). Main thread. */
    fun borrow(a: Activity, into: ViewGroup, lp: ViewGroup.LayoutParams) {
        (web.parent as? ViewGroup)?.removeView(web)
        ctx.baseContext = a
        into.addView(web, lp)
        borrowedBy = a
        web.onResume(); web.resumeTimers()
    }

    /** Back into hiding when he closes Loki Browser. The page keeps running. Main thread. */
    fun giveBack(a: Activity) {
        if (borrowedBy !== a) return
        (web.parent as? ViewGroup)?.removeView(web)
        borrowedBy = null
        val h = host; val p = presentation
        if (h != null && p != null) {
            ctx.baseContext = p.context
            h.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else { ctx.baseContext = app; layoutDetached() }
        web.onResume(); web.resumeTimers()
        CookieManager.getInstance().flush()
    }

    fun destroy() {
        CookieManager.getInstance().flush()
        try { (web.parent as? ViewGroup)?.removeView(web); web.destroy() } catch (e: Exception) { }
        try { presentation?.dismiss() } catch (e: Exception) { }
        display?.release(); reader?.close()
    }
}

/** Loki's own background browser. Tasks only ever touch this; nothing here starts an activity. */
object HiddenBrowser {
    const val W_DP = 412
    const val H_DP = 915
    private val main = Handler(Looper.getMainLooper())
    /** Frames of the hidden tabs are thrown away on this thread, off the main one. */
    val frames: Handler by lazy { Handler(android.os.HandlerThread("loki-frames").apply { start() }.looper) }
    @Volatile private var tab: HiddenTab? = null
    @Volatile var lastUse = 0L; private set

    fun touch() { lastUse = System.currentTimeMillis() }

    fun <T> onMain(timeoutMs: Long = 10_000, f: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return f()
        var out: T? = null
        val done = CountDownLatch(1)
        main.post { try { out = f() } catch (e: Exception) { } finally { done.countDown() } }
        done.await(timeoutMs, TimeUnit.MILLISECONDS)
        return out
    }

    /** The agent's tab, made on first use. Safe from any thread. */
    fun tab(ctx: Context): HiddenTab? {
        tab?.let { return it }
        return onMain {
            tab ?: HiddenTab(ctx.applicationContext, "agent").also { t ->
                t.create(); tab = t
                Agent.log(ctx.applicationContext).add("browser", "Hidden browser ready (${t.how}, ${W_DP}x$H_DP)")
            }
        }
    }

    fun current(): HiddenTab? = tab
    fun view(): WebView? = tab?.web

    /** A separate hidden tab for a background job (pins, Mac jobs), same logins. Destroy it after. */
    fun newTab(ctx: Context, name: String): HiddenTab? = onMain { HiddenTab(ctx.applicationContext, name).also { it.create() } }
}

/**
 * "Loki needs you": a login / QR / OTP / captcha only he can do. Chat shows a card while this is set,
 * and a notification goes up, both with Take over (opens the browser), I'm done and Skip.
 */
object Handoff {
    data class Ask(val reason: String, val url: String, val at: Long = System.currentTimeMillis())
    private val _now = MutableStateFlow<Ask?>(null)
    val now: StateFlow<Ask?> = _now
    @Volatile private var reply: String? = null
    const val CHANNEL = "loki_needs_you"
    private const val NOTE = 7311
    const val ACTION = "com.loki.agent.HANDOFF"

    /** Opening Loki Browser by hand, from Take over or his own button. The only ways it's ever shown. */
    fun openIntent(ctx: Context): Intent = Intent(ctx, BrowserActivity::class.java).putExtra(BrowserActivity.FROM_USER, true)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)

    /** His tap on I'm done ("done") or Skip ("skip"). The waiting task picks it up. */
    fun answer(ctx: Context, what: String) {
        if (_now.value == null) return
        reply = what
        Agent.log(ctx).add("browser", if (what == "skip") "You skipped: ${_now.value?.reason}" else "You said you're done: ${_now.value?.reason}")
    }
    fun takeReply(): String? = reply.also { reply = null }
    fun hasReply() = reply != null

    fun ask(ctx: Context, reason: String, url: String) {
        reply = null
        _now.value = Ask(reason, url)
        Agent.log(ctx).add("browser", reason)
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Loki needs you", NotificationManager.IMPORTANCE_HIGH))
            val take = PendingIntent.getActivity(ctx, 41, openIntent(ctx), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            fun act(code: Int, what: String) = PendingIntent.getBroadcast(ctx, code,
                Intent(ctx, HandoffReceiver::class.java).setAction(ACTION).putExtra("what", what), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(NOTE, NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_stat_loki)
                .setContentTitle(reason).setContentText("Take over to do it in Loki's browser. Loki carries on by itself when you're done.")
                .setContentIntent(take).setOngoing(true).setPriority(NotificationCompat.PRIORITY_HIGH)
                .addAction(0, "Take over", take).addAction(0, "I'm done", act(42, "done")).addAction(0, "Skip", act(43, "skip")).build())
        } catch (e: Exception) { } // no notification permission: the chat card still shows
    }

    fun done(ctx: Context) {
        _now.value = null
        reply = null
        try { ctx.getSystemService(NotificationManager::class.java).cancel(NOTE) } catch (e: Exception) { }
    }
}

/** The I'm done / Skip buttons on the "Loki needs you" notification. */
class HandoffReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        intent.getStringExtra("what")?.takeIf { it == "done" || it == "skip" }?.let { Handoff.answer(ctx, it) }
    }
}

/**
 * Keeps Loki alive while its hidden browser works, with an ongoing notification showing the latest
 * step. Stops itself once the browser has been idle for a while and nobody is waiting on him.
 */
class BrowserService : Service() {
    companion object {
        const val CHANNEL = "loki_browser"
        private const val NOTE = 7310
        private const val IDLE_MS = 45_000L
        @Volatile var running = false

        fun start(ctx: Context) {
            HiddenBrowser.touch()
            if (running) return
            try { ctx.startForegroundService(Intent(ctx, BrowserService::class.java)) } catch (e: Exception) {
                // Android won't start it from the background right now; the task still runs while Loki is alive
                Agent.log(ctx).add("browser", "Background notice not shown (${e.javaClass.simpleName})")
            }
        }
    }

    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            val idle = System.currentTimeMillis() - HiddenBrowser.lastUse > IDLE_MS
            if (idle && Handoff.now.value == null && !FlowJobs.running) {
                ServiceCompat.stopForeground(this@BrowserService, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf(); return
            }
            getSystemService(NotificationManager::class.java).notify(NOTE, note())
            h.postDelayed(this, 2_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Loki working in its browser", NotificationManager.IMPORTANCE_LOW))
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        try { ServiceCompat.startForeground(this, NOTE, note(), type) } catch (e: Exception) { stopSelf(); return START_NOT_STICKY }
        running = true
        h.removeCallbacks(tick); h.postDelayed(tick, 2_000)
        return START_NOT_STICKY
    }

    override fun onDestroy() { running = false; h.removeCallbacks(tick); super.onDestroy() }

    private fun note(): Notification {
        val ask = Handoff.now.value
        val open = PendingIntent.getActivity(this, 40, packageManager.getLaunchIntentForPackage(packageName) ?: Intent(), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat_loki)
            .setContentTitle(if (ask != null) "Waiting for you" else "Loki is working in its browser")
            .setContentText(ask?.reason ?: StepFeed.now.value ?: "working…")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setSilent(true).build()
    }
}
