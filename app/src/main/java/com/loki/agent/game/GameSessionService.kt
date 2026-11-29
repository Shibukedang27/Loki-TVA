package com.loki.agent.game

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.Base64
import androidx.core.app.ServiceCompat
import androidx.media3.common.util.UnstableApi
import com.loki.agent.R
import com.loki.agent.agent.Agent
import com.loki.agent.apps.LokiAccess
import com.loki.agent.brain.ProviderId
import com.loki.agent.data.Settings
import com.loki.agent.glyph.Glyph
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Records the screen while the game bot plays, then cuts a short. Started only from GameConsentActivity
 * after Android's own screen-capture prompt, so every session has his OK. A STOP button sits in the notification.
 */
@UnstableApi
class GameSessionService : Service() {
    companion object {
        const val CHANNEL = "loki_game"
        @Volatile var running = false; private set
        @Volatile private var stop = false
        @Volatile var status = ""; private set
        fun requestStop() { stop = true }
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val intent = intent ?: return stopNow()
        if (intent.action == "stop") { requestStop(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY
        val game = Game.find(intent.getStringExtra("game")) ?: return stopNow()
        val code = intent.getIntExtra("code", Activity.RESULT_CANCELED)
        @Suppress("DEPRECATION") val data: Intent = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("data", Intent::class.java) else intent.getParcelableExtra("data")) ?: return stopNow()
        val s = Settings(this)
        val cfg = SessionConfig(game, intent.getIntExtra("minutes", s.gameMinutes), intent.getStringExtra("goal") ?: "",
            s.gameStepSeconds.coerceIn(2, 20) * 1000L, s.gameVision)
        channel()
        ServiceCompat.startForeground(this, 77, note("Recording ${game.label} · ${cfg.minutes} min"),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0)
        running = true; stop = false
        Thread({ session(game, cfg, code, data) }, "loki-game").start()
        return START_NOT_STICKY
    }

    private fun stopNow(): Int { stopSelf(); return START_NOT_STICKY }

    private fun session(game: Game, cfg: SessionConfig, code: Int, data: Intent) {
        val log = Agent.log(this)
        val raw = File(cacheDir, "game-raw.mp4").apply { delete() }
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val proj = mpm.getMediaProjection(code, data) ?: throw IllegalStateException("no projection")
            projection = proj
            proj.registerCallback(object : MediaProjection.Callback() { override fun onStop() { requestStop() } }, null)
            val m = resources.displayMetrics
            // keep the long side at 1920 or less, both sides even
            val scale = minOf(1f, 1920f / maxOf(m.widthPixels, m.heightPixels))
            val w = ((m.widthPixels * scale).toInt() / 2) * 2; val h = ((m.heightPixels * scale).toInt() / 2) * 2
            val rec = (if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()).apply {
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoSize(w, h); setVideoFrameRate(30); setVideoEncodingBitRate(8_000_000)
                setOutputFile(raw.absolutePath)
                prepare()
            }
            recorder = rec
            display = proj.createVirtualDisplay("loki-game", w, h, m.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, rec.surface, null, null)
            rec.start()
            packageManager.getLaunchIntentForPackage(game.pkg)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            Glyph.pulse(this, true)
            log.add("game", "Session started: ${game.label}, ${cfg.minutes} min, vision ${if (cfg.useVision) "on" else "off"}")
            Thread.sleep(8_000) // game loading screen

            val vision = visionTarget()
            val res = GameLoop(cfg, AndroidGameIo(game, cfg, vision)).run()
            try { rec.stop() } catch (e: Exception) {}
            release()
            Glyph.pulse(this, false)
            log.add("game", "Session ended (${res.stopReason}): ${res.steps} steps, ${res.visionSteps} by vision, ${res.actions} actions")
            status = "Editing…"; update("Editing the short…")
            val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
            val plan = AutoEdit.plan(res.activity, res.events, EditConfig(title = "${game.label} · ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("d MMM"))}"))
            // 1.5: the session becomes an editor project (raw kept for re-editing), exported by the editor;
            // if that export fails, the 1.4 exporter is the fallback
            val env = com.loki.agent.editor.AndroidEditorEnv(this)
            var src = raw
            var saved = "!nothing worth keeping (all idle)"
            try {
                var proj = env.store.create("${game.label} ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("d MMM HH:mm"))}")
                File(env.store.folder(proj.id), com.loki.agent.editor.AndroidEditorEnv.GAME_FLAG).writeText(game.name)
                val kept = File(env.store.media(proj.id), "raw.mp4")
                if (raw.renameTo(kept) || runCatching { raw.copyTo(kept, true) }.isSuccess) src = kept
                val len = env.probe(src.absolutePath) ?: (res.activity.size * 1000L)
                proj = env.store.save(com.loki.agent.editor.AutoProject.fromPlan(proj, src.absolutePath, len, plan))
                env.pruneGameRaws()
                if (plan.ok) saved = env.export(proj)
                if (plan.ok && saved.startsWith("!")) log.add("game", "Editor export failed (${saved.drop(1)}), using the simple exporter")
            } catch (e: Exception) { log.add("game", "Editor project failed: ${e.javaClass.simpleName}") }
            if (plan.ok && saved.startsWith("!")) saved = GameEditor.export(this, src, plan, "loki-${game.name.lowercase()}-$stamp.mp4")
            status = if (saved.startsWith("!")) "Edit failed: ${saved.drop(1)}" else "Saved $saved (${plan.outMs / 1000}s) · re-edit in CONFIG → Editor"
            log.add("game", status)
            done(status)
        } catch (e: Exception) {
            status = "Session failed: ${e.javaClass.simpleName}"
            log.add("game", "$status ${e.message ?: ""}")
            done(status)
        } finally {
            release(); raw.delete(); Glyph.pulse(this, false); running = false
            stopSelf()
        }
    }

    private fun visionTarget(): VisionClient.Target? {
        val s = Settings(this)
        if (!s.gameVision) return null
        return when (s.gameVisionProvider) {
            "NVIDIA" -> s.nvidiaKey.takeIf { it.isNotBlank() }?.let { VisionClient.Target(VisionClient.NVIDIA_URL, it, s.gameVisionModel.ifBlank { VisionClient.NVIDIA_MODEL }) }
            else -> s.geminiKey.takeIf { it.isNotBlank() }?.let { VisionClient.Target(VisionClient.GEMINI_URL, it, s.gameVisionModel.ifBlank { VisionClient.GEMINI_MODEL }) }
        }
    }

    private fun release() {
        try { display?.release() } catch (e: Exception) {}
        try { recorder?.release() } catch (e: Exception) {}
        try { projection?.stop() } catch (e: Exception) {}
        display = null; recorder = null; projection = null
    }

    override fun onDestroy() { requestStop(); super.onDestroy() }

    private inner class AndroidGameIo(val game: Game, val cfg: SessionConfig, val vision: VisionClient.Target?) : GameIo {
        private var shot: Bitmap? = null
        override fun now() = System.currentTimeMillis()
        override fun sleep(ms: Long) { var left = ms; while (left > 0 && !stop) { Thread.sleep(minOf(left, 250)); left -= 250 } }
        override fun stopRequested() = stop
        override fun gameInFront() = LokiAccess.instance?.gameInFront(game.pkg) == true
        override fun thumb(): IntArray? {
            val b = LokiAccess.instance?.screenshot() ?: return null
            shot = b
            val small = Bitmap.createScaledBitmap(b, 32, 18, true)
            val px = IntArray(32 * 18); small.getPixels(px, 0, 32, 0, 0, 32, 18)
            return IntArray(px.size) { i -> val c = px[i]; (((c shr 16) and 255) * 3 + ((c shr 8) and 255) * 6 + (c and 255)) / 10 }
        }
        override fun vision(step: Int): String? {
            val t = vision ?: return null
            val b = shot ?: return null
            val w = 768; val h = (b.height * w / b.width.toFloat()).toInt()
            val out = ByteArrayOutputStream()
            Bitmap.createScaledBitmap(b, w, h, true).compress(Bitmap.CompressFormat.JPEG, 70, out)
            return VisionClient.ask(t, GameActionParser.prompt(game, cfg.defaultGoal()), Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
        }
        override fun perform(a: GameAction): Boolean {
            val acc = LokiAccess.instance ?: return false
            val m = resources.displayMetrics
            fun px(x: Float) = x * m.widthPixels
            fun py(y: Float) = y * m.heightPixels
            return when (a) {
                is GameAction.Tap -> acc.gesture(Path().apply { moveTo(px(a.x), py(a.y)) }, 0, 60)
                is GameAction.Hold -> acc.gesture(Path().apply { moveTo(px(a.x), py(a.y)) }, 0, a.ms)
                is GameAction.Swipe -> acc.gesture(Path().apply { moveTo(px(a.x1), py(a.y1)); lineTo(px(a.x2), py(a.y2)) }, 0, a.ms)
                is GameAction.Wait -> { sleep(a.ms); true }
                is GameAction.Stop -> false
            }
        }
    }

    // ---- notification ----
    private fun channel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Game sessions", NotificationManager.IMPORTANCE_LOW))
    }

    private fun note(text: String): Notification {
        val stopPi = PendingIntent.getService(this, 3, Intent(this, GameSessionService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat_loki).setContentTitle("Loki game session")
            .setContentText(text).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "STOP", stopPi).build()).build()
    }

    private fun update(text: String) = getSystemService(NotificationManager::class.java).notify(77, note(text))

    private fun done(text: String) {
        getSystemService(NotificationManager::class.java).notify(78,
            Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat_loki).setContentTitle("Game session done").setContentText(text).build())
    }
}

/**
 * Starts a session after the checks and Android's screen-capture prompt. The bot tool and the Bots screen
 * both come through here, so nothing records without him seeing that prompt.
 */
@UnstableApi
class GameConsentActivity : android.app.Activity() {
    override fun onCreate(b: android.os.Bundle?) {
        super.onCreate(b)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION") startActivityForResult(mpm.createScreenCaptureIntent(), 1)
    }

    @Deprecated("old API, fine here")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (res == RESULT_OK && data != null) {
            startForegroundService(Intent(this, GameSessionService::class.java).putExtras(intent).putExtra("code", res).putExtra("data", data))
        } else Agent.log(this).add("game", "Screen recording not allowed, session cancelled")
        finish()
    }
}

/** Checks before a session, shared by the bot tool and the screen. */
@UnstableApi
object GameSessions {
    /** Null when it can start, else the reason it can't. */
    fun problem(ctx: Context, game: Game): String? {
        val s = Settings(ctx)
        return when {
            !s.gameEnabled -> "Game sessions are off. Turn them on in CONFIG → Game."
            game == Game.COC && !s.gameCocRiskOk -> "Clash of Clans needs the ban-risk warning accepted first (CONFIG → Game). Supercell bans automation."
            LokiAccess.instance == null -> "The Loki app helper (accessibility) is off, so I can't tap in the game."
            Build.VERSION.SDK_INT < 30 -> "Game sessions need Android 11 or newer."
            ctx.packageManager.getLaunchIntentForPackage(game.pkg) == null -> "${game.label} isn't installed."
            GameSessionService.running -> "A session is already running."
            else -> null
        }
    }

    fun start(ctx: Context, game: Game, minutes: Int? = null, goal: String = ""): String? {
        problem(ctx, game)?.let { return it }
        ctx.startActivity(Intent(ctx, GameConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("game", game.name).putExtra("minutes", minutes ?: Settings(ctx).gameMinutes).putExtra("goal", goal))
        return null
    }
}
