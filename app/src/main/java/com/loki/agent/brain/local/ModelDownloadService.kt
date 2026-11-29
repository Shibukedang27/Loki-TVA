package com.loki.agent.brain.local

import com.loki.agent.glyph.Glyph
import com.loki.agent.glyph.GlyphPlan
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.loki.agent.R
import com.loki.agent.agent.Agent
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** What the download screen shows. */
data class DownloadUi(val presetId: String = "", val done: Long = 0, val total: Long = 0, val running: Boolean = false, val message: String = "")

/**
 * Downloads a model in a foreground service so it keeps going with the screen off.
 * The partial file is kept, so Start again resumes.
 */
class ModelDownloadService : Service() {
    companion object {
        val state = MutableStateFlow(DownloadUi())
        @Volatile private var stopFlag = false
        private const val CHANNEL = "model_download"
        private const val NOTIF = 21

        fun modelDir(ctx: Context) = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "models").apply { mkdirs() }

        fun onWifi(ctx: Context): Boolean {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }

        /** Returns an error to show, or null if the download started. */
        fun start(ctx: Context, preset: ModelPreset, wifiOnly: Boolean): String? {
            if (state.value.running) return "A download is already running"
            if (wifiOnly && !onWifi(ctx)) return "Not on Wi-Fi. Connect to Wi-Fi or turn off 'Wi-Fi only' in Settings."
            val free = modelDir(ctx).usableSpace
            val have = File(modelDir(ctx), preset.fileName + ".part").length()
            if (free < preset.sizeBytes - have + 200_000_000L) return "Not enough free space (need ${preset.sizeText})"
            stopFlag = false
            state.value = DownloadUi(preset.id, have, preset.sizeBytes, true, "Starting")
            ContextCompat.startForegroundService(ctx, Intent(ctx, ModelDownloadService::class.java).putExtra("preset", preset.id).putExtra("wifi", wifiOnly))
            return null
        }

        fun stop() { stopFlag = true }

        fun partialBytes(ctx: Context, p: ModelPreset) = File(modelDir(ctx), p.fileName + ".part").length()
        fun finishedFile(ctx: Context, p: ModelPreset) = File(modelDir(ctx), p.fileName).takeIf { it.isFile && it.length() == p.sizeBytes }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Model download", NotificationManager.IMPORTANCE_LOW))
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIF, notif("Starting", 0, 0), type)
        val preset = ModelPresets.byId(intent?.getStringExtra("preset") ?: "") ?: run { stopSelf(); return START_NOT_STICKY }
        val wifiOnly = intent?.getBooleanExtra("wifi", true) ?: true
        val app = applicationContext
        Thread {
            val dest = File(modelDir(app), preset.fileName)
            var lastNotif = 0L
            var wifiLost = false
            val r = ModelDownloader(preset.url, dest, preset.sizeBytes, preset.sha256).run(
                progress = { done, total ->
                    val msg = if (done >= preset.sizeBytes) "Checking the file (SHA-256)..." else "Downloading"
                    state.value = DownloadUi(preset.id, done, total, true, msg)
                    Glyph.progress(app, GlyphPlan.percent(done, total))
                    val now = System.currentTimeMillis()
                    if (now - lastNotif > 2000) { lastNotif = now; nm.notify(NOTIF, notif(msg, done, total)) }
                },
                stop = {
                    if (wifiOnly && !onWifi(app)) wifiLost = true
                    stopFlag || wifiLost
                },
            )
            val msg = when (r) {
                is DownloadResult.Done -> {
                    Agent.settings(app).localModelPath = r.file.path
                    LocalLlm.unload()
                    "Done. ${preset.label} is ready and selected."
                }
                is DownloadResult.Failed -> "Failed: ${r.reason}" + if (r.canResume) ". Tap Download again to resume." else ""
                DownloadResult.Stopped -> if (wifiLost) "Paused: Wi-Fi dropped. Tap Download to resume." else "Paused. Tap Download to resume."
            }
            Agent.log(app).add("model", "${preset.label}: $msg")
            if (r is DownloadResult.Done) Glyph.progressDone(app) else Glyph.progressStop(app)
            state.value = DownloadUi(preset.id, partialBytes(app, preset).takeIf { it > 0 } ?: dest.length(), preset.sizeBytes, false, msg)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }.start()
        return START_NOT_STICKY
    }

    private fun notif(text: String, done: Long, total: Long): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_loki)
            .setContentTitle("Downloading on-device model")
            .setContentText(if (total > 0) "$text ${done / 1_000_000} / ${total / 1_000_000} MB" else text)
            .setProgress(if (total > 0) 1000 else 0, if (total > 0) (done * 1000 / total).toInt() else 0, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
}
