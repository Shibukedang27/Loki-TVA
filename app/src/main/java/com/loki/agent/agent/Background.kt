package com.loki.agent.agent

import android.app.Activity
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.loki.agent.R
import com.loki.agent.voice.HandsFreeAccess
import com.loki.agent.voice.VoiceService
import java.util.concurrent.TimeUnit

/**
 * Everything that keeps Loki working when the app is closed, the screen is off or it was swiped
 * away. The exact-alarm tick in [Agent] is still the main clock; WorkManager is the safety net
 * that restarts it (and runs bots, pins and job summaries) even after Nothing OS kills the process.
 */
object Background {
    private const val PERIODIC = "loki-tick"
    private const val AFTER_TICK = "loki-after-tick"

    /** Called on app start, boot and update. KEEP, so calling it often is free. */
    fun schedule(ctx: Context) {
        try {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<TickWorker>(15, TimeUnit.MINUTES).setConstraints(Constraints.NONE).build())
        } catch (e: Exception) { /* JVM tests: no WorkManager */ }
    }

    /** The slow part after a tick (bots, pins, summaries) as expedited work, so it finishes even if the process is killed. */
    fun afterTick(ctx: Context): Boolean = try {
        WorkManager.getInstance(ctx).enqueueUniqueWork(AFTER_TICK, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<AfterTickWorker>().setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build())
        true
    } catch (e: Exception) { false }

    fun foregroundInfo(ctx: Context, text: String): ForegroundInfo {
        val n = NotificationCompat.Builder(ctx, AgentService.CHANNEL).setSmallIcon(R.drawable.ic_stat_loki)
            .setContentTitle("Loki").setContentText(text).setSilent(true).setPriority(NotificationCompat.PRIORITY_LOW).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(71, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(71, n)
    }

    // ---- battery ----

    fun batteryUnrestricted(ctx: Context) = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    fun backgroundRestricted(ctx: Context) = ctx.getSystemService(ActivityManager::class.java).isBackgroundRestricted

    /** App battery page (Nothing OS: Battery → Unrestricted), or an OEM autostart page where one exists. */
    fun batteryPage(ctx: Context): Intent {
        val pkg = ctx.packageName
        val list = listOf(
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
            "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
            "com.oplus.safecenter" to "com.oplus.safecenter.permission.startup.StartupAppListActivity",
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
            "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        ).map { (p, c) -> Intent().setComponent(ComponentName(p, c)) } +
            Intent("android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL").setData(Uri.parse("package:$pkg")) +
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
        return list.firstOrNull { it.resolveActivity(ctx.packageManager) != null } ?: Intent(Settings.ACTION_SETTINGS)
    }
}

/** Every 15 minutes: run the scheduler tick (which re-arms the exact alarm), restart services if Android stopped them. */
class TickWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        AgentService.start(app) // allowed from here when battery optimisation is off; harmless if not
        try { Agent.tick(app) } catch (e: Exception) { Agent.log(app).add("error", "worker tick: ${e.javaClass.simpleName}") }
        try { Agent.backgroundNow(app) } catch (e: Exception) {}
        VoiceKeepalive.resume(app, "killed")
        return Result.success()
    }
}

class AfterTickWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun getForegroundInfo() = Background.foregroundInfo(applicationContext, "Running scheduled bots")
    override suspend fun doWork(): Result { Agent.backgroundNow(applicationContext); return Result.success() }
}

/**
 * Hands-free "Hey Loki" after boot, update or swipe-away. Android 14+ won't start a microphone
 * service from the background, except from an app that may open activities from the background
 * (the hands-free accessibility service gives that) or from a notification tap.
 */
object VoiceKeepalive {
    private const val CHANNEL = "loki_resume"
    private const val NOTE = 79

    fun wanted(ctx: Context) = com.loki.agent.data.Settings(ctx).voiceOn

    fun resume(ctx: Context, why: String) {
        if (VoiceService.running || !wanted(ctx)) return
        val access = HandsFreeAccess.instance
        if (access != null || accessOn(ctx)) {
            try {
                (access ?: ctx).startActivity(Intent(ctx, VoiceResumeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                return
            } catch (e: Exception) {}
        }
        tapToResume(ctx, why)
    }

    fun tapToResume(ctx: Context, why: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Resume hands-free", NotificationManager.IMPORTANCE_DEFAULT))
        val pi = PendingIntent.getForegroundService(ctx, 30, Intent(ctx, VoiceService::class.java).setAction(VoiceService.ACTION_RESUME),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = when (why) { "boot" -> "Phone restarted."; "update" -> "Loki was updated."; else -> "Android paused hands-free." } + " Tap to listen for \"Hey Loki\" again."
        try {
            nm.notify(NOTE, NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_stat_loki).setContentTitle("Tap to resume hands-free")
                .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(pi).setAutoCancel(true).setSilent(true).build())
        } catch (e: SecurityException) {}
    }

    fun clear(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(NOTE)

    fun scheduleRestart(ctx: Context, delayMs: Long = 3_000) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(ctx, 31, Intent(ctx, VoiceRestartReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val at = System.currentTimeMillis() + delayMs
        try {
            if (AlarmScheduler.canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (e: SecurityException) { am.set(AlarmManager.RTC_WAKEUP, at, pi) }
    }

    private fun accessOn(ctx: Context): Boolean {
        val s = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return s.split(':').any { ComponentName.unflattenFromString(it)?.className == HandsFreeAccess::class.java.name }
    }
}

class VoiceRestartReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        AgentService.start(ctx.applicationContext) // exact alarm: allowed
        VoiceKeepalive.resume(ctx.applicationContext, "killed")
    }
}

/** Invisible and gone at once; being "visible" for a moment lets Android 14+ start the mic service. */
class VoiceResumeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); overridePendingTransition(0, 0) }
    override fun onResume() {
        super.onResume()
        if (!VoiceService.running) VoiceService.start(this)
        finish(); overridePendingTransition(0, 0)
    }
}
