package com.loki.agent.jobs

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings as AndroidSettings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.loki.agent.agent.Agent
import kotlinx.coroutines.launch

/**
 * Reads notifications from Gmail and the job apps (needs "Notification access" for Loki).
 * Only the text the notification shows is used; nothing is opened, marked read or replied to.
 */
class NotifWatcher : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val app = applicationContext
        if (!Agent.settings(app).watchNotifications) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return // the "3 new emails" summary, the single ones come too
        if (sbn.packageName == packageName) return
        val watched = sbn.packageName == JobAlerts.GMAIL || sbn.packageName in JobAlerts.JOB_APPS
        val label = if (watched) "" else appLabel(sbn.packageName)
        if (!watched && JobAlerts.BOARD_NAMES.none { label.contains(it, ignoreCase = true) }) return
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
        val notif = JobNotif(sbn.packageName, label, title, text)
        Agent.scope.launch { // file and SMS work off the main thread
            try { Jobs.onNotification(app, notif) } catch (e: Exception) { Agent.log(app).add("error", "Job alert: ${e.javaClass.simpleName}") }
        }
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { "" }

    companion object {
        fun enabled(ctx: Context): Boolean {
            val flat = AndroidSettings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            val me = ComponentName(ctx, NotifWatcher::class.java).flattenToString()
            return flat.split(':').any { it == me }
        }
    }
}
