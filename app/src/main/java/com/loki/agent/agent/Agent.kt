package com.loki.agent.agent

import com.loki.agent.glyph.Glyph
import android.content.Context
import com.loki.agent.bridge.BridgeClient
import com.loki.agent.bridge.BridgeException
import com.loki.agent.brain.Brain
import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.LlmResult
import com.loki.agent.brain.local.LocalLlm
import com.loki.agent.images.ImageGen
import com.loki.agent.jobs.Jobs
import com.loki.agent.jobs.NotifWatcher
import com.loki.agent.pins.Pins
import com.loki.agent.comms.Caller
import com.loki.agent.comms.Sms
import com.loki.agent.core.AgendaItem
import com.loki.agent.core.AgendaText
import com.loki.agent.core.Command
import com.loki.agent.core.CommandParser
import com.loki.agent.core.EngineAction
import com.loki.agent.core.PhoneNumbers
import com.loki.agent.core.SchedulerEngine
import com.loki.agent.core.SensitiveFilter
import com.loki.agent.data.ActionLog
import com.loki.agent.data.CalendarReader
import com.loki.agent.data.ReminderStore
import com.loki.agent.brain.Persona
import com.loki.agent.brain.tools.FinanceNote
import com.loki.agent.brain.tools.Guard
import com.loki.agent.data.Settings
import com.loki.agent.data.StateStore
import com.loki.agent.web.BrowserActivity
import com.loki.agent.web.FlowActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The glue: reads the agenda, runs the scheduler, handles SMS and calls. */
object Agent {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var lastOwnerCall = 0L
    private val lastCallerSms = mutableMapOf<String, Long>()
    @Volatile var nextAlertText: String = ""
        private set

    fun settings(ctx: Context) = Settings(ctx)
    fun log(ctx: Context) = ActionLog(ctx)
    fun reminders(ctx: Context) = ReminderStore(ctx)
    private val zone: ZoneId get() = ZoneId.systemDefault()

    /** Calendar events + reminders from yesterday to 2 days ahead. */
    fun agenda(ctx: Context, now: Long = System.currentTimeMillis()): List<AgendaItem> {
        val lead = settings(ctx).leadMinutes.coerceIn(0, 240) * 60_000L
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val from = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val to = today.plusDays(3).atStartOfDay(zone).toInstant().toEpochMilli()
        val cal = CalendarReader.events(ctx, from, to).map {
            AgendaItem("cal:${it.id}:${it.begin}", it.title, it.begin, it.allDay, if (it.allDay) null else it.begin - lead)
        }
        val rem = reminders(ctx).all().map { AgendaItem("rem:${it.id}", it.text, it.at, false, it.at) }
        return (cal + rem).sortedBy { it.start }
    }

    fun dayText(ctx: Context, date: LocalDate, label: String): String =
        AgendaText.day(label, date, agenda(ctx), zone)

    /** Run the scheduler: send due alerts, morning brief, set the next alarm. */
    suspend fun tick(ctx: Context) = lock.withLock {
        val s = settings(ctx)
        val now = System.currentTimeMillis()
        reminders(ctx).prune(now)
        val items = agenda(ctx, now)
        val store = StateStore(ctx)
        val result = SchedulerEngine.step(now, items, store.load(), s.engineConfig(), zone)
        store.save(result.state)
        for (a in result.actions) when (a) {
            is EngineAction.Alert -> {
                val text = AgendaText.alert(a.title, a.start, now, zone, a.attempt)
                toOwner(ctx, text, "alert")
                if (s.callOnAlert && s.ownerNumber.isNotBlank()) {
                    val ok = Caller.ring(ctx, s.ownerNumber, s.ringSeconds)
                    log(ctx).add("call", if (ok) "Rang owner for ${a.title} (try ${a.attempt})" else "Could not ring owner (phone permission?)")
                }
            }
            is EngineAction.Brief -> {
                val today = a.date
                toOwner(ctx, "Good morning. " + AgendaText.day("Today", today, items, zone), "brief")
            }
        }
        val upcoming = items.filter { it.notifyAt != null && it.notifyAt > now }.minByOrNull { it.notifyAt!! }
        nextAlertText = upcoming?.let {
            Instant.ofEpochMilli(it.start).atZone(zone).format(DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)) + " " + it.title
        } ?: ""
        // Glyph countdown in the last minutes before the next alert (Nothing phones, if switched on)
        Glyph.countdown(ctx, upcoming?.notifyAt, now)
        val countdownWake = upcoming?.notifyAt?.let { it - s.glyphCountdownMinutes.coerceIn(1, 30) * 60_000L }
            ?.takeIf { s.glyphEnabled && s.glyphCountdown && it > now }
        // wake at least every 15 min so calendar edits get picked up
        // scheduled bots: their next run is a wake-up too (the run itself happens in background())
        val botWake = try { com.loki.agent.bots.BotScheduler.nextWake(com.loki.agent.bots.BotStore(java.io.File(ctx.filesDir, "bots")).all(), now, zone) } catch (e: Exception) { null }
            ?.takeIf { s.botsEnabled }
        val next = minOf(result.nextWake ?: Long.MAX_VALUE, now + 15 * 60_000L, countdownWake ?: Long.MAX_VALUE, botWake ?: Long.MAX_VALUE)
        AlarmScheduler.scheduleAt(ctx, next)
        // bots / pins / summaries as WorkManager work, so they finish even if Android kills the process
        if (!Background.afterTick(ctx)) scope.launch { background(ctx) }
    }

    /** Slow work after each tick, off the scheduler lock: summary, pins, the optional Mac bridge. */
    private val bgLock = Mutex()
    suspend fun backgroundNow(ctx: Context) = background(ctx)
    private suspend fun background(ctx: Context) {
        if (!bgLock.tryLock()) return // previous round still busy (planning pins can take a while)
        try {
            try { Jobs.maybeSummary(ctx) } catch (e: Exception) { log(ctx).add("error", "Summary: ${e.javaClass.simpleName}") }
            try { Pins.tick(ctx) } catch (e: Exception) { log(ctx).add("error", "Pins: ${e.javaClass.simpleName} ${e.message ?: ""}") }
            try { com.loki.agent.bots.BotHost(ctx).tick() } catch (e: Exception) { log(ctx).add("error", "Bots: ${e.javaClass.simpleName} ${e.message ?: ""}") }
            if (settings(ctx).bridgeEnabled) {
                try { pollMac(ctx) } catch (e: Exception) { log(ctx).add("error", "Mac poll: ${e.javaClass.simpleName}") }
            }
        } finally {
            bgLock.unlock()
        }
    }

    fun sendToOwner(ctx: Context, text: String, tag: String): Boolean = toOwner(ctx, text, tag)

    private fun toOwner(ctx: Context, text: String, tag: String): Boolean {
        val owner = settings(ctx).ownerNumber
        if (owner.isBlank()) {
            log(ctx).add(tag, "Owner number not set, not sent: $text"); return false
        }
        val ok = Sms.send(ctx, owner, text)
        log(ctx).add(tag, (if (ok) "SMS to owner: " else "SMS FAILED (${Sms.lastError}): ") + text)
        return ok
    }

    suspend fun onSms(ctx: Context, from: String, body: String) {
        val s = settings(ctx)
        if (s.ownerNumber.isNotBlank() && PhoneNumbers.same(from, s.ownerNumber)) {
            handleOwner(ctx, body.trim()); return
        }
        // someone else. never reply with schedule data, just pass it on to the owner
        log(ctx).add("sms-in", "From $from: ${if (SensitiveFilter.isSensitive(body)) "[OTP/bank text]" else body.take(200)}")
        if (!s.forwardOtherSms) return
        val text = if (SensitiveFilter.isSensitive(body) && !s.forwardSensitive)
            "Loki: OTP/bank text from $from kept on the phone (not forwarded)."
        else "Fwd from $from: $body"
        toOwner(ctx, AgendaText.clip(text, 900), "forward")
    }

    private suspend fun handleOwner(ctx: Context, body: String) {
        log(ctx).add("cmd", "Owner: ${body.take(160)}")
        val now = LocalDateTime.now(zone)
        val today = now.toLocalDate()
        val reply: String? = when (val cmd = CommandParser.parse(body, now)) {
            Command.Today -> dayText(ctx, today, "Today")
            Command.Tomorrow -> dayText(ctx, today.plusDays(1), "Tomorrow")
            Command.Help -> CommandParser.HELP_TEXT
            Command.Ok -> lock.withLock {
                val store = StateStore(ctx)
                val (st, n) = SchedulerEngine.ack(store.load())
                store.save(st)
                if (n > 0) Persona.line("ack", settings(ctx).smsSarcastic) else null
            }
            Command.Skip -> lock.withLock {
                val store = StateStore(ctx)
                val (st, item) = SchedulerEngine.skipNext(System.currentTimeMillis(), agenda(ctx), store.load())
                store.save(st)
                if (item == null) Persona.line("nothing_to_skip", settings(ctx).smsSarcastic)
                else "Skipped: " + Instant.ofEpochMilli(item.start).atZone(zone)
                    .format(DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)) + " " + item.title
            }
            is Command.Remind -> {
                val at = cmd.at.atZone(zone).toInstant().toEpochMilli()
                reminders(ctx).add(at, cmd.text)
                tick(ctx)
                "Reminder set: " + cmd.at.format(DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH)) + " " + cmd.text
            }
            Command.Sync -> {
                tick(ctx)
                val now2 = System.currentTimeMillis()
                val items = agenda(ctx, now2).filter { it.start >= now2 && it.start < now2 + 48 * 3600_000L }
                val cal = items.count { it.key.startsWith("cal:") }
                "Synced. Next 2 days: $cal calendar events, ${items.size - cal} reminders."
            }
            Command.Status -> statusText(ctx)
            Command.Apps -> Jobs.appsReply(ctx)
            Command.PausePosts -> {
                settings(ctx).pinsPaused = true
                if (bridge(ctx) != null) macCommand(ctx, "skip")
                Persona.line("paused", settings(ctx).smsSarcastic)
            }
            Command.ResumePosts -> {
                settings(ctx).pinsPaused = false
                if (bridge(ctx) != null) macCommand(ctx, "resume")
                Persona.line("resumed", settings(ctx).smsSarcastic)
            }
            is Command.Image -> imageReply(ctx, cmd.prompt)
            is Command.Bad -> cmd.reason
            is Command.Other -> if (settings(ctx).brainForOwnerSms) brainReply(ctx, cmd.text)
            else Persona.line("unknown", settings(ctx).smsSarcastic) + CommandParser.HELP_TEXT
        }
        if (reply != null) toOwner(ctx, AgendaText.clip(reply), "reply")
    }

    /** IMAGE <prompt> by SMS: make it, save it to Pictures/Loki, text back where it went. */
    private fun imageReply(ctx: Context, prompt: String): String {
        val r = ImageGen.generate(ctx, prompt, 1024, 1024)
        return if (r.file != null) {
            log(ctx).add("image", "Made image by SMS via ${r.provider}: ${r.file.name}")
            "Image done (${r.provider}), saved to Pictures/Loki as ${r.file.name}. Open Loki > CONFIG > Images to share it."
        } else {
            log(ctx).add("image", "Image by SMS failed: ${r.errors.joinToString("; ")}")
            "Couldn't make the image: ${r.errors.firstOrNull() ?: "no provider"}".take(300)
        }
    }

    /** Bridge client if the Advanced Mac bridge switch is on and URL + token are set, else null. */
    fun bridge(ctx: Context): BridgeClient? {
        val s = settings(ctx)
        if (!s.bridgeEnabled || s.bridgeUrl.isBlank() || s.bridgeToken.isBlank()) return null
        return try { BridgeClient(s.bridgeUrl, s.bridgeToken) } catch (e: BridgeException) { null }
    }

    private fun macCommand(ctx: Context, text: String): String {
        val b = bridge(ctx) ?: return "Mac bridge is off."
        return try {
            b.command(text).ifBlank { "Mac sent an empty reply." }
        } catch (e: BridgeException) {
            log(ctx).add("mac", "Command '$text' failed: ${e.message}")
            "Mac: ${e.message}."
        }
    }

    fun statusText(ctx: Context): String {
        val st = settings(ctx)
        val phone = "Phone: " + (if (AgentService.running) "running" else "service stopped") +
            (if (nextAlertText.isNotBlank()) ", next $nextAlertText." else ", nothing coming up.")
        val model = if (LocalLlm.problem(st.localModelPath) == null) " Offline model ready." else " Offline model: not downloaded."
        val pins = if (!st.pinsEnabled) " Pins off." else
            " Pins: ${Pins.postedToday(ctx)}/${st.pinsPerDay} posted today" + (if (st.pinsPaused) ", paused." else ".") +
                (Pins.waiting(ctx).let { if (it > 0) " $it to review." else "" })
        val watch = if (NotifWatcher.enabled(ctx)) " Job alerts on." else " Job alerts need notification access."
        val mac = if (bridge(ctx) == null) "" else " Mac: " + macCommand(ctx, "status").removePrefix("Mac: ")
        return phone + model + pins + watch + mac
    }

    @Volatile private var lastMacPoll = 0L
    @Volatile private var overlayWarned = false

    /**
     * Every 15 min: fetch texts the Mac wants sent (Gmail alerts, failures, 8 pm summary) and
     * start the next due browser job. Returns a short summary for the UI.
     */
    fun pollMac(ctx: Context, force: Boolean = false): String {
        val now = System.currentTimeMillis()
        if (!force && now - lastMacPoll < 15 * 60_000L) return "skipped"
        val b = bridge(ctx) ?: return "Mac bridge is off"
        lastMacPoll = now
        val msgs = try { b.outbox() } catch (e: BridgeException) {
            log(ctx).add("mac", "Poll failed: ${e.message}")
            return "Mac: ${e.message}"
        }
        msgs.forEach { toOwner(ctx, AgendaText.clip(it, 600), "mac") }
        if (!settings(ctx).bridgeJobs) return "${msgs.size} alerts, jobs are off"
        if (BrowserActivity.inUse || FlowActivity.running) return "${msgs.size} alerts, browser busy so no job"
        if (!android.provider.Settings.canDrawOverlays(ctx)) {
            if (!overlayWarned) log(ctx).add("mac", "Not fetching jobs: 'Display over other apps' is off for Loki")
            overlayWarned = true
            return "${msgs.size} alerts, jobs need 'Display over other apps'"
        }
        val job = try { b.nextJob() } catch (e: BridgeException) {
            log(ctx).add("mac", "Job fetch failed: ${e.message}")
            return "${msgs.size} alerts, job fetch failed"
        } ?: return "${msgs.size} alerts, no job due"
        java.io.File(ctx.filesDir, FlowActivity.JOB_FILE).writeText(job)
        try {
            ctx.startActivity(android.content.Intent(ctx, FlowActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            log(ctx).add("mac", "Got a job from the Mac, starting it")
        } catch (e: Exception) {
            log(ctx).add("mac", "Could not open the job screen: ${e.javaClass.simpleName}")
        }
        return "${msgs.size} alerts, job started"
    }

    private fun brainReply(ctx: Context, text: String): String {
        if (Guard.outOfScope(text)) return Guard.NO_ORDERS
        val msgs = listOf(systemPrompt(ctx, includeSchedule = true), ChatMsg("user", text))
        return when (val r = Brain.chat(ctx, msgs)) {
            is LlmResult.Ok -> {
                log(ctx).add("brain", "Answered via ${r.endpoint}")
                val clean = Guard.clean(r.text.trim(), toolRan = false, userText = text)
                if (FinanceNote.applies(text, clean)) "$clean\n(${FinanceNote.NOTE})" else clean
            }
            is LlmResult.Fail -> {
                log(ctx).add("brain", "All models failed: ${r.errors.joinToString("; ")}")
                "Loki: no model answered (offline model not ready and no network). Commands still work, send HELP."
            }
        }
    }

    private fun scheduleText(ctx: Context): String {
        val today = LocalDate.now(zone)
        return "\n" + dayText(ctx, today, "Today") + "\n" + dayText(ctx, today.plusDays(1), "Tomorrow")
    }

    /** System prompt for SMS replies. Only the schedule goes in, never vault data. */
    fun systemPrompt(ctx: Context, includeSchedule: Boolean): ChatMsg {
        val s = settings(ctx)
        return ChatMsg("system", Persona.sms(s.ownerName, LocalDateTime.now(zone).withNano(0).toString(),
            if (includeSchedule) scheduleText(ctx) else "", s.smsSarcastic))
    }

    /** System prompt for the chat screen: full personality plus the tool list. */
    fun chatPrompt(ctx: Context, includeSchedule: Boolean): String {
        val s = settings(ctx)
        return Persona.chat(s.ownerName, LocalDateTime.now(zone).withNano(0).toString(), if (includeSchedule) scheduleText(ctx) else "",
            apps = com.loki.agent.apps.AppId.entries.filter { s.appOn(it) }.toSet(), caps = AndroidToolEnv.caps(ctx), mode = if (s.bypass) com.loki.agent.brain.tools.Mode.BYPASS else com.loki.agent.brain.tools.Mode.ASK)
    }

    /** Prompt for a bot: its own voice and only its tools. */
    fun botPrompt(ctx: Context, bot: com.loki.agent.bots.Bot, others: List<com.loki.agent.bots.Bot>, includeSchedule: Boolean): String {
        val s = settings(ctx)
        val tools = com.loki.agent.bots.BotScope.effective(bot)
        return Persona.chat(s.ownerName, LocalDateTime.now(zone).withNano(0).toString(), if (includeSchedule) scheduleText(ctx) else "",
            apps = com.loki.agent.apps.AppId.entries.filter { s.appOn(it) }.toSet(), tools = tools, caps = AndroidToolEnv.caps(ctx), mode = if (s.bypass) com.loki.agent.brain.tools.Mode.BYPASS else com.loki.agent.brain.tools.Mode.ASK,
            voice = bot.persona.takeIf { !bot.main && it.isNotBlank() }?.let { "${bot.name}, one of Loki's bots. $it" },
            extra = com.loki.agent.bots.BotPrompt.handoffSpec(bot, others) +
                (if (com.loki.agent.bots.BotScope.GAME in tools) "\ngame_session(game: coc/minecraft, minutes)  - asks him to allow screen recording, then plays and records" else ""))
    }

    suspend fun onOwnerCall(ctx: Context, source: String) {
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (now - lastOwnerCall < 60_000) return
            lastOwnerCall = now
        }
        log(ctx).add("call-in", "Owner called ($source), sending today's schedule")
        toOwner(ctx, dayText(ctx, LocalDate.now(zone), "Today"), "reply")
    }

    fun onOtherCall(ctx: Context, number: String, rejected: Boolean) {
        val s = settings(ctx)
        log(ctx).add("call-in", "Call from $number" + if (rejected) " (rejected)" else "")
        if (!s.smsOtherCallers || !PhoneNumbers.looksLikeMobile(number)) return
        val now = System.currentTimeMillis()
        val key = PhoneNumbers.digits(number).takeLast(10)
        synchronized(lastCallerSms) {
            if (now - (lastCallerSms[key] ?: 0L) < 6 * 3600_000L) return
            lastCallerSms[key] = now
        }
        val text = "This is ${s.ownerName}'s assistant, please text your message"
        val ok = Sms.send(ctx, number, text)
        log(ctx).add("sms-out", if (ok) "Auto-reply sent to $number" else "Auto-reply FAILED to $number (${Sms.lastError})")
        if (s.forwardOtherSms) toOwner(ctx, "Loki: missed call from $number", "forward")
    }

    /** For the "test in 1 minute" button. */
    suspend fun addTestReminder(ctx: Context) {
        reminders(ctx).add(System.currentTimeMillis() + 60_000L, "Loki test reminder")
        log(ctx).add("test", "Test reminder set for 1 minute from now")
        tick(ctx)
    }
}
