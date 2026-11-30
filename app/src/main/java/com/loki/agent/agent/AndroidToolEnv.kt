package com.loki.agent.agent

import android.content.Context
import android.content.Intent
import com.loki.agent.brain.tools.ToolEnv
import com.loki.agent.images.ImageGen
import com.loki.agent.jobs.JobAlerts
import com.loki.agent.jobs.Jobs
import com.loki.agent.pins.PinStatus
import com.loki.agent.pins.Pins
import com.loki.agent.web.BrowserActivity
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The real tool actions. Blocking, call from a background thread. */
class AndroidToolEnv(private val ctx: Context) : ToolEnv {
    companion object {
        /** What he has granted right now; the prompt and the reply checker both use this. */
        fun caps(ctx: Context) = com.loki.agent.brain.tools.Caps(
            screenControl = com.loki.agent.apps.LokiAccess.instance != null || com.loki.agent.voice.HandsFreeAccess.instance != null,
            notifications = try { com.loki.agent.jobs.NotifWatcher.enabled(ctx) } catch (e: Exception) { false },
        )
    }
    override val caps: com.loki.agent.brain.tools.Caps get() = caps(ctx)
    override val browser: com.loki.agent.brain.tools.BrowserEnv by lazy { com.loki.agent.web.AndroidBrowserEnv(ctx) }
    override val mode: com.loki.agent.brain.tools.Mode
        get() = if (Agent.settings(ctx).bypass) com.loki.agent.brain.tools.Mode.BYPASS else com.loki.agent.brain.tools.Mode.ASK
    override val ownerName: String get() = Agent.settings(ctx).ownerName
    override val ownerNumber: String get() = Agent.settings(ctx).ownerNumber

    override fun contacts(): com.loki.agent.brain.tools.ContactLookup {
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            return com.loki.agent.brain.tools.ContactLookup(false, emptyList())
        val out = mutableListOf<com.loki.agent.brain.tools.Contact>()
        ctx.contentResolver.query(android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null)?.use { c ->
            while (c.moveToNext() && out.size < 5000) {
                val n = c.getString(0) ?: continue; val num = c.getString(1) ?: continue
                out += com.loki.agent.brain.tools.Contact(n, num)
            }
        }
        return com.loki.agent.brain.tools.ContactLookup(true, out)
    }

    override fun openSms(number: String, text: String): Boolean =
        start(Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("smsto:" + android.net.Uri.encode(number))).putExtra("sms_body", text))

    private val zone = ZoneId.systemDefault()
    override val now: LocalDateTime get() = LocalDateTime.now(zone)
    override val apps: com.loki.agent.apps.AppEnv by lazy { com.loki.agent.apps.AndroidAppEnv(ctx) }
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override val editor: com.loki.agent.editor.EditorEnv by lazy { com.loki.agent.editor.AndroidEditorEnv(ctx) }

    override fun addReminder(at: LocalDateTime, text: String): Long {
        val r = Agent.reminders(ctx).add(at.atZone(zone).toInstant().toEpochMilli(), text)
        Agent.log(ctx).add("tool", "Chat set a reminder: $at $text")
        runBlocking { Agent.tick(ctx) } // re-arm the alarm for the new reminder
        return r.id
    }

    override fun removeReminder(id: Long): Boolean {
        val had = Agent.reminders(ctx).all().any { it.id == id }
        Agent.reminders(ctx).remove(id)
        if (had) { Agent.log(ctx).add("tool", "Chat removed reminder $id"); runBlocking { Agent.tick(ctx) } }
        return had
    }

    override fun reminders() = Agent.reminders(ctx).all().map {
        Triple(it.id, LocalDateTime.ofInstant(Instant.ofEpochMilli(it.at), zone), it.text)
    }

    override fun agenda(date: LocalDate): String {
        val today = LocalDate.now(zone)
        val label = when (date) { today -> "Today"; today.plusDays(1) -> "Tomorrow"; else -> date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)) }
        return Agent.dayText(ctx, date, label)
    }

    override fun jobs(days: Int): String {
        val since = System.currentTimeMillis() - days * 86_400_000L
        val list = Jobs.store(ctx).all().filter { it.time >= since }
        if (list.isEmpty()) return "No job updates in the last $days days. Either it's quiet or notification access is off."
        return JobAlerts.appsReply(list, System.currentTimeMillis())
    }

    override fun planPins(): Pair<List<String>, String> {
        val before = Pins.queue(ctx).all().map { it.id }.toSet()
        val msg = Pins.planToday(ctx, force = true)
        val ids = Pins.queue(ctx).all().filter { it.id !in before }.map { it.id }
        return ids to msg
    }

    override fun skipPins(ids: List<String>) = ids.forEach { id -> Pins.queue(ctx).update(id) { it.copy(status = PinStatus.SKIPPED) } }

    override fun pinQueue(): String {
        val all = Pins.queue(ctx).all()
        val review = all.filter { it.status == PinStatus.REVIEW }
        val approved = all.filter { it.status == PinStatus.APPROVED }
        val hm = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)
        fun line(p: com.loki.agent.pins.PinItem) = "${Instant.ofEpochMilli(p.at).atZone(zone).format(hm)} ${p.title}"
        if (review.isEmpty() && approved.isEmpty()) return "The queue's empty, boss. Say \"plan pins\" and I'll make today's."
        return buildString {
            append("Waiting for review: ${review.size}")
            review.take(3).forEach { append("\n- ").append(line(it)) }
            append("\nApproved: ${approved.size}")
            approved.take(3).forEach { append("\n- ").append(line(it)) }
            append("\nPosted today: ${Pins.postedToday(ctx)}/${Agent.settings(ctx).pinsPerDay}")
        }
    }

    override fun postApprovedPin(): Pair<String?, String> {
        val all = Pins.queue(ctx).all()
        val pin = all.filter { it.status == PinStatus.APPROVED }.minByOrNull { it.at }
            ?: return (if (all.any { it.status == PinStatus.REVIEW }) "it's still waiting for your approval, and I don't skip that step"
            else "there's no approved pin") to ""
        val r = Pins.postNext(ctx, pinId = pin.id)
        return if (r.startsWith("Posting")) null to pin.title else r.replaceFirstChar { it.lowercase() } to pin.title
    }

    override fun makeImage(prompt: String): Pair<File?, String> {
        val r = ImageGen.generate(ctx, prompt, 1024, 1024)
        if (r.file != null) Agent.log(ctx).add("tool", "Chat made an image via ${r.provider}: ${r.file.name}")
        return r.file to r.errors.joinToString("; ").ifBlank { "no image provider set up" }
    }

    override fun deleteImage(path: String): Boolean {
        val f = File(path)
        return f.parentFile?.canonicalPath == ImageGen.dir(ctx).canonicalPath && f.delete()
    }

    override fun openUrl(url: String): Boolean {
        val u = com.loki.agent.brain.tools.Targets.normalize(url) ?: return false
        Agent.log(ctx).add("tool", "Chat opened $u in Loki Browser")
        return openSite(u)
    }

    override fun openApp(packages: List<String>, links: List<String>): Boolean {
        val pm = ctx.packageManager
        for (p in packages) {
            val i = try { pm.getLaunchIntentForPackage(p) } catch (e: Exception) { null } ?: continue
            if (links.isNotEmpty() && links.first().contains("phone=")) break // a chat link opens the right screen
            if (start(i)) { Agent.log(ctx).add("tool", "Chat opened app $p"); return true }
        }
        for (l in links) {
            val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(l))
            packages.firstOrNull { p -> try { pm.getLaunchIntentForPackage(p) != null } catch (e: Exception) { false } }?.let { i.setPackage(it) }
            if (start(i)) { Agent.log(ctx).add("tool", "Chat opened link $l"); return true }
        }
        return false
    }

    override fun dial(number: String): Boolean =
        start(Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:" + android.net.Uri.encode(number))))

    private fun start(i: Intent): Boolean = try {
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    override fun openSite(url: String): Boolean = try {
        ctx.startActivity(Intent(ctx, BrowserActivity::class.java).putExtra("url", url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }
}
