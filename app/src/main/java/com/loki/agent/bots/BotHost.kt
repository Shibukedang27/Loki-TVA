package com.loki.agent.bots

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.loki.agent.R
import com.loki.agent.agent.Agent
import com.loki.agent.agent.AndroidToolEnv
import com.loki.agent.brain.Brain
import com.loki.agent.brain.ProviderId
import com.loki.agent.brain.tools.ToolResult
import com.loki.agent.data.Settings
import com.loki.agent.game.Game
import com.loki.agent.game.GameSessions
import com.loki.agent.ui.MainActivity
import java.io.File
import java.time.ZoneId

/** Wires the bot runner to the phone: files, models, tools and game sessions. Blocking. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class BotHost(private val ctx: Context, includeSchedule: Boolean = true, only: ProviderId? = null) {
    val store = BotStore(File(ctx.filesDir, "bots"))
    val runner = BotRunner(
        store, AndroidToolEnv(ctx), ZoneId.systemDefault(),
        llmFor = { bot -> { msgs -> Brain.chatPreferring(ctx, msgs, 700, ProviderId.entries.firstOrNull { it.name == bot.provider }, bot.model, only) } },
        systemFor = { bot -> Agent.botPrompt(ctx, bot, store.all(), includeSchedule) },
        game = { bot, args -> game(args) },
    )

    private fun game(args: Map<String, String>): ToolResult {
        val g = Game.find(args["game"]) ?: return ToolResult(false, "BAD ARGS · game", "Which game: Clash of Clans or Minecraft?")
        val min = args["minutes"]?.filter { it.isDigit() }?.toIntOrNull()
        GameSessions.problem(ctx, g)?.let { return ToolResult(false, "CAN'T START", it) }
        GameSessions.start(ctx, g, min, args["goal"] ?: "")
        // if Android blocks the prompt from the background, the notification gets him there
        notifyTap("Game session ready", "Tap to allow screen recording for ${g.label}", Intent(ctx, MainActivity::class.java).putExtra("tab", "game"))
        return ToolResult(true, "WAITING · screen-record prompt",
            "I've asked Android to record the screen for a ${g.label} session. Tap Start now on the prompt; nothing records until you do. The short lands in Movies/Loki when it's done.")
    }

    private fun notifyTap(title: String, text: String, i: Intent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("bots", "Bots", NotificationManager.IMPORTANCE_DEFAULT))
        val pi = PendingIntent.getActivity(ctx, 9, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(title.hashCode(),
            NotificationCompat.Builder(ctx, "bots").setSmallIcon(R.drawable.ic_stat_loki).setContentTitle(title).setContentText(text)
                .setContentIntent(pi).setAutoCancel(true).build())
    }

    /** From the alarm tick: run scheduled bots, tell him what they did. */
    fun tick(now: Long = System.currentTimeMillis()): Long? {
        val s = Settings(ctx)
        if (!s.botsEnabled) return null
        for ((bot, turn) in runner.runScheduled(now)) {
            Agent.log(ctx).add("bot", "${bot.name} ran on schedule: ${turn.tool?.status ?: "reply"}")
            if (s.botNotify) notifyTap("${bot.glyph} ${bot.name}", turn.reply.take(200), Intent(ctx, MainActivity::class.java).putExtra("tab", "bots").putExtra("bot", bot.id))
        }
        return BotScheduler.nextWake(store.all(), now, ZoneId.systemDefault())
    }
}
