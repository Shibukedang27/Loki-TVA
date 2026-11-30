package com.loki.agent.agent

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.loki.agent.R
import com.loki.agent.ui.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

object AlarmScheduler {
    fun canExact(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java)
        return Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    fun scheduleAt(ctx: Context, at: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 1, Intent(ctx, AlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val t = maxOf(at, System.currentTimeMillis() + 5_000L)
        try {
            if (canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        AgentService.start(app)
        val pending = goAsync()
        Agent.scope.launch {
            try { Agent.tick(app) } finally { pending.finish() }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        Agent.log(app).add("boot", "Started after ${intent.action?.substringAfterLast('.')}")
        AgentService.start(app)
        Background.schedule(app)
        // the mic can't start from boot on Android 14+: hands-free comes back via accessibility or a tap-to-resume notice
        VoiceKeepalive.resume(app, if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) "update" else "boot")
        val pending = goAsync()
        Agent.scope.launch {
            try { Agent.tick(app) } finally { pending.finish() }
        }
    }
}

/**
 * Foreground service with a permanent notification. Nothing OS kills background
 * apps hard, this plus battery "Unrestricted" keeps Loki alive.
 */
class AgentService : Service() {
    private var loop: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        // when he taps Pay / Book himself after a confirm card, the app's own confirmation shows up here
        com.loki.agent.apps.LokiAccess.onConfirmed = { card, text -> ConfirmNotice.show(applicationContext, card, text) }
        super.onCreate()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIF_ID, notification("Starting"), type)
        running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (loop?.isActive != true) {
            loop = Agent.scope.launch {
                while (isActive) {
                    try { Agent.tick(applicationContext) } catch (e: Exception) {
                        Agent.log(applicationContext).add("error", "tick failed: ${e.message}")
                    }
                    val next = Agent.nextAlertText
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIF_ID, notification(if (next.isBlank()) "Watching your schedule" else "Next: $next"))
                    delay(5 * 60_000L)
                }
            }
        }
        return START_STICKY
    }

    /** Swiped from recents: Nothing OS may kill the process, so the alarm brings Loki straight back. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        AlarmScheduler.scheduleAt(applicationContext, System.currentTimeMillis() + 5_000L)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        loop?.cancel()
        running = false
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_loki)
            .setContentTitle("Loki is running")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val CHANNEL = "agent"
        private const val NOTIF_ID = 7
        @Volatile var running = false
            private set

        fun createChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Loki running", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Keeps Loki alive in the background"
                }
            )
        }

        fun start(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, AgentService::class.java))
            } catch (e: Exception) {
                Agent.log(ctx).add("error", "Could not start service: ${e.javaClass.simpleName}")
            }
        }
    }
}


/** "Swiggy shows: Order placed". Only ever said because the app showed it after his own tap. */
object ConfirmNotice {
    fun show(ctx: Context, card: com.loki.agent.apps.ConfirmCard, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("apps", "App results", NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(card.app.ordinal + 500, androidx.core.app.NotificationCompat.Builder(ctx, "apps").setSmallIcon(com.loki.agent.R.drawable.ic_stat_loki)
            .setContentTitle("${card.app.label} shows: ${text.take(60)}")
            .setContentText("That was your ${card.action} tap in ${card.app.label}. Loki only got it ready.").setAutoCancel(true).build())
    }
}
