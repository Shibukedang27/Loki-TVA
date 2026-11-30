package com.loki.agent.voice

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.loki.agent.R
import com.loki.agent.agent.Agent
import com.loki.agent.brain.ChatAgent
import com.loki.agent.brain.ChatMsg
import com.loki.agent.brain.LlmResult
import com.loki.agent.data.Settings
import com.loki.agent.game.VisionClient
import com.loki.agent.glyph.Glyph
import com.loki.agent.ui.ChatHistory
import com.loki.agent.ui.ChatItem
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Hands-free Loki: listens offline for "Hey Loki", then for a command, and answers out loud.
 * Everything you say is recognised on the phone (Vosk); only the command text goes to the chat model,
 * same as typing it. Taps and typing go through HandsFreeAccess and PhoneSafety.
 */
class VoiceService : Service() {
    companion object {
        const val CHANNEL = "loki_voice"
        const val NOTE_ID = 78
        const val ACTION_STOP = "com.loki.agent.voice.STOP"
        const val ACTION_MUTE = "com.loki.agent.voice.MUTE"
        const val ACTION_RESUME = "com.loki.agent.voice.RESUME"
        @Volatile var muted = false; private set
        @Volatile var running = false; private set
        @Volatile var state = "off"; private set
        @Volatile var lastHeard = ""; private set
        @Volatile var lastSaid = ""; private set

        fun problem(ctx: Context): String? = when {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> "microphone permission"
            !Speech.files(ctx).ready -> "offline speech model not downloaded"
            else -> null
        }

        fun start(ctx: Context): String? {
            problem(ctx)?.let { return it }
            return try { ContextCompat.startForegroundService(ctx, Intent(ctx, VoiceService::class.java)); null }
            catch (e: Exception) { com.loki.agent.agent.VoiceKeepalive.tapToResume(ctx, "killed"); "Android blocked it; tap the Loki notification" }
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, VoiceService::class.java)) }
    }

    enum class Mode { WAKE, COMMAND, BUSY, CONFIRM }

    @Volatile private var mode = Mode.WAKE
    @Volatile private var alive = false
    @Volatile private var speaking = false
    @Volatile private var stopTask = false
    @Volatile private var paused: String? = null
    private val results = LinkedBlockingQueue<String>()
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var mic: Thread? = null
    private var model: Model? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private val s by lazy { Settings(this) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { s.voiceOn = false; stopSelf(); return START_NOT_STICKY }
        channel()
        if (intent?.action == ACTION_MUTE && (alive || loading)) { muted = !muted; update(if (muted) "Muted" else "Say \"Hey Loki\""); return START_STICKY }
        if (intent?.action == ACTION_RESUME) s.voiceOn = true
        if (!startFg(note("Starting…"))) {
            // Android 14+ refused the mic from the background: ask for one tap instead of failing silently
            com.loki.agent.agent.VoiceKeepalive.resume(this, "killed"); stopSelf(); return START_NOT_STICKY
        }
        com.loki.agent.agent.VoiceKeepalive.clear(this)
        if (alive || loading) return START_STICKY
        // loading the speech model takes seconds: off the main thread, with a 30 s limit
        loading = true; running = true
        Thread({
            val ex = java.util.concurrent.Executors.newSingleThreadExecutor()
            val m = try { ex.submit<Model?> { Speech.acquire(this) }.get(30, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Exception) { null } finally { ex.shutdown() }
            main.post { loading = false; begin(m) }
        }, "loki-voice-start").start()
        return START_STICKY
    }

    @Volatile private var loading = false
    private val cpu by lazy { (getSystemService(POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "loki:voice").apply { setReferenceCounted(false) } }
    /** CPU held only while a command runs (max 3 min); listening for the wake word needs none. */
    private fun holdCpu(on: Boolean) { try { if (on) cpu.acquire(180_000) else if (cpu.isHeld) cpu.release() } catch (e: Exception) {} }

    private fun startFg(n: Notification): Boolean = try {
        ServiceCompat.startForeground(this, NOTE_ID, n, if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0); true
    } catch (e: Exception) {
        try { ServiceCompat.startForeground(this, NOTE_ID, n, if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0) } catch (e2: Exception) {}
        false
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (s.voiceOn) com.loki.agent.agent.VoiceKeepalive.scheduleRestart(this)
        super.onTaskRemoved(rootIntent)
    }

    private fun begin(m: Model?) {
        if (!running) return
        model = m
        if (model == null) { state = "speech model missing"; stopSelf(); return }
        alive = true; running = true
        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) {
                val t = tts ?: return@TextToSpeech
                // FRIDAY: an Indian or British English voice if the phone has one, a touch quicker than default
                listOf(Locale("en", "IN"), Locale.UK, Locale.US).firstOrNull { t.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE }?.let { t.language = it }
                t.voices?.filter { it.locale.language == "en" && !it.isNetworkConnectionRequired && it.quality >= 300 }
                    ?.sortedWith(compareBy({ if (it.locale.country == "IN") 0 else if (it.locale.country == "GB") 1 else 2 }, { -it.quality }))
                    ?.firstOrNull()?.let { t.voice = it }
                t.setSpeechRate(1.05f)
                ttsReady = true
            }
        }
        mic = Thread({ micLoop() }, "loki-mic").apply { start() }
        Agent.log(this).add("voice", "Hands-free on")
    }

    override fun onDestroy() {
        alive = false; running = false; stopTask = true; state = "off"; holdCpu(false)
        mic?.interrupt()
        worker.shutdownNow()
        try { tts?.shutdown() } catch (e: Exception) {}
        Speech.release(); model = null
        Glyph.pulse(this, false)
        super.onDestroy()
    }

    // ---------- mic + recognisers ----------

    private fun batteryPause(): String? {
        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.let { val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val sc = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100); if (l < 0) -1 else l * 100 / sc } ?: -1
        val charging = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val saver = getSystemService(PowerManager::class.java).isPowerSaveMode
        return VoicePolicy.pause(VoicePolicy.Cfg(s.voiceOn, s.voiceOnlyCharging, s.voiceMinBattery), level, charging, saver)
    }

    private fun micLoop() {
        val m = model ?: return
        val rate = Speech.RATE
        val wake = Recognizer(m, rate.toFloat(), VoiceCommands.grammarJson(VoiceCommands.WAKE_GRAMMAR)).apply { setWords(true) }
        val busy = Recognizer(m, rate.toFloat(), VoiceCommands.grammarJson(VoiceCommands.BUSY_GRAMMAR))
        val confirm = Recognizer(m, rate.toFloat(), VoiceCommands.grammarJson(VoiceCommands.CONFIRM_GRAMMAR))
        val free = Recognizer(m, rate.toFloat())
        var rec: AudioRecord? = null
        var current = Mode.WAKE
        var lastPolicy = 0L
        val buf = ShortArray(rate / 10)
        // audio of the current utterance in wake mode, so "hey loki open maps" works in one go
        val utter = ShortArrayBuilder(rate * 12)
        var wakeFed = 0L; var utterStart = 0L
        var cmdStart = 0L; var cmdHeard = false
        try {
            while (alive && !Thread.currentThread().isInterrupted) {
                val now = System.currentTimeMillis()
                if (now - lastPolicy > 30_000) {
                    lastPolicy = now
                    paused = batteryPause()
                    if (paused != null && mode == Mode.WAKE) {
                        rec?.let { try { it.stop() } catch (e: Exception) {}; it.release() }; rec = null
                        state = "paused: $paused"; update("Paused: $paused")
                    }
                }
                if (paused != null && mode == Mode.WAKE) { Thread.sleep(2_000); continue }
                if (muted && mode == Mode.WAKE) { Thread.sleep(300); continue }
                if (rec == null) {
                    rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), rate))
                    if (rec.state != AudioRecord.STATE_INITIALIZED) { state = "mic busy"; rec.release(); rec = null; Thread.sleep(5_000); continue }
                    rec.startRecording()
                    state = "listening for \"Hey Loki\""; update("Say \"Hey Loki\"")
                }
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                if (speaking) continue   // don't hear ourselves
                if (mode != current) {
                    current = mode
                    when (current) { Mode.WAKE -> { wake.reset(); wakeFed = 0; utter.clear(); utterStart = 0 }; Mode.BUSY -> busy.reset(); Mode.CONFIRM -> confirm.reset(); Mode.COMMAND -> { free.reset(); cmdStart = now; cmdHeard = false } }
                }
                when (current) {
                    Mode.WAKE -> {
                        utter.add(buf, n)
                        val done = wake.acceptWaveForm(buf, n)
                        wakeFed += n
                        if (done) {
                            val json = JSONObject(wake.result)
                            if (VoiceCommands.wakeHit(json.optString("text"))) {
                                val after = afterWake(json, utterStart, utter)
                                val inline = after?.let { recogniseOnce(free, it) }?.takeIf { VoiceCommands.inlineOk(it) }
                                free.reset()
                                worker.execute { holdCpu(true); try { onWake(inline) } finally { holdCpu(false) } }
                                mode = Mode.COMMAND.takeIf { inline == null } ?: Mode.BUSY
                            }
                            utter.clear(); utterStart = wakeFed
                        } else if (utter.size >= utter.capacity) { utter.clear(); utterStart = wakeFed }
                    }
                    Mode.COMMAND -> {
                        if (free.acceptWaveForm(buf, n)) {
                            val t = JSONObject(free.result).optString("text")
                            if (t.isNotBlank()) { results.offer(t); mode = Mode.BUSY }
                        } else {
                            val p = JSONObject(free.partialResult).optString("partial")
                            if (p.isNotBlank()) { cmdHeard = true; state = "hearing: $p" }
                        }
                        // nothing said, or a sentence that never ended
                        if (now - cmdStart > (if (cmdHeard) 12_000 else 6_000)) {
                            results.offer(JSONObject(free.finalResult).optString("text")); mode = Mode.BUSY
                        }
                    }
                    Mode.BUSY -> if (busy.acceptWaveForm(buf, n) && VoiceCommands.busyStop(JSONObject(busy.result).optString("text"))) {
                        stopTask = true; tts?.stop(); state = "stopping"
                    }
                    Mode.CONFIRM -> if (confirm.acceptWaveForm(buf, n)) {
                        val t = JSONObject(confirm.result).optString("text").replace("[unk]", "").trim()
                        if (t.isNotBlank()) results.offer(t)
                    }
                }
            }
        } catch (e: InterruptedException) {
        } catch (e: Exception) {
            Agent.log(this).add("voice", "Mic stopped: ${e.javaClass.simpleName}")
        } finally {
            rec?.let { try { it.stop() } catch (e: Exception) {}; it.release() }
            listOf(wake, busy, confirm, free).forEach { try { it.close() } catch (e: Exception) {} }
        }
    }

    /** Audio after the last "key" of the wake phrase in this utterance, if there's more than half a second of it. */
    private fun afterWake(json: JSONObject, utterStart: Long, utter: ShortArrayBuilder): ShortArray? {
        val words = json.optJSONArray("result") ?: return null
        var end = -1.0
        for (i in 0 until words.length()) words.getJSONObject(i).let { if (it.optString("word") == "key") end = it.optDouble("end") }
        if (end < 0) return null
        val from = (end * Speech.RATE).toLong() - utterStart
        if (from < 0 || utter.size - from < Speech.RATE / 2) return null
        return utter.slice(from.toInt())
    }

    private fun recogniseOnce(r: Recognizer, pcm: ShortArray): String? {
        r.reset()
        r.acceptWaveForm(pcm, pcm.size)
        return JSONObject(r.finalResult).optString("text").trim().takeIf { it.isNotBlank() }
    }

    // ---------- turns ----------

    private fun onWake(inline: String?) {
        stopTask = false
        Glyph.pulse(this, true)
        try {
            val text = inline ?: run {
                beep()
                state = "listening…"; update("Listening…")
                results.clear(); mode = Mode.COMMAND
                results.poll(14, TimeUnit.SECONDS)
            }
            mode = Mode.BUSY
            if (text.isNullOrBlank()) { state = "didn't catch that"; return }
            lastHeard = text
            handle(text)
        } catch (e: Exception) {
            Agent.log(this).add("voice", "Command failed: ${e.javaClass.simpleName}")
            say("Something broke there, boss.")
        } finally {
            Glyph.pulse(this, false)
            mode = Mode.WAKE
            state = "listening for \"Hey Loki\""; update("Say \"Hey Loki\"")
        }
    }

    private fun access(): HandsFreeAccess? = HandsFreeAccess.instance?.takeIf { s.voiceControl }

    private fun needAccess() = say("I need the hands-free helper for that. Turn it on in CONFIG, Voice.")

    private fun handle(text: String) {
        Agent.log(this).add("voice", "Heard: \"${text.take(80)}\"")
        val cmd = VoiceCommands.parse(text) ?: return
        val a = access()
        when (cmd) {
            VoiceCmd.Stop -> say(Speakable.STOPPED)
            is VoiceCmd.Open -> openApp(cmd.app)
            is VoiceCmd.Scroll -> if (a == null) needAccess() else a.scroll(cmd.down)
            VoiceCmd.Back -> if (a == null) needAccess() else a.global(AccessibilityService.GLOBAL_ACTION_BACK)
            VoiceCmd.Home -> if (a == null) needAccess() else a.global(AccessibilityService.GLOBAL_ACTION_HOME)
            VoiceCmd.Recents -> if (a == null) needAccess() else a.global(AccessibilityService.GLOBAL_ACTION_RECENTS)
            VoiceCmd.Notifications -> if (a == null) needAccess() else a.global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            VoiceCmd.ReadScreen -> if (a == null) needAccess() else a.readable().let { lines ->
                say(if (lines.isEmpty()) "I can't read anything on this screen." else Speakable.of(lines.take(8).joinToString(". ")))
            }
            is VoiceCmd.Tap -> if (a == null) needAccess() else tapByVoice(a, cmd.label)
            is VoiceCmd.Type -> if (a == null) needAccess() else if (!a.typeFocused(cmd.text)) say("I couldn't type there. It may be a password or OTP box, or there's no text box.")
            is VoiceCmd.Task -> if (a == null) needAccess() else {
                say("On it.")
                val r = PhoneAgent(AndroidPhoneIo(a)).run(cmd.goal)
                Agent.log(this).add("voice", "Phone task \"${cmd.goal.take(60)}\": ${if (r.ok) "done" else "stopped"} in ${r.steps} steps · ${r.log.takeLast(4).joinToString("; ")}")
                say(r.say)
            }
            is VoiceCmd.Chat -> chat(cmd.text)
        }
    }

    private fun tapByVoice(a: HandsFreeAccess, label: String) {
        val r = a.tapLabel(label)
        when {
            r == "ok" -> {}
            r == "never" -> say(Speakable.CANT_PAY)
            r.startsWith("ask:") -> {
                val id = r.split(':')[1].toInt(); val l = r.substringAfter(':').substringAfter(':')
                if (AndroidPhoneIo(a).confirm("Tap \"${l.take(40)}\"?")) a.tap(id) else say("Okay, leaving it.")
            }
            else -> say("I don't see \"$label\" on the screen.")
        }
    }

    private fun launcherApps(): List<Pair<String, String>> {
        val pm = packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }.distinctBy { it.second }
    }

    private fun openApp(name: String): Boolean {
        val hit = AppNames.best(name, launcherApps())
        if (hit == null) { say("I can't find an app called $name."); return false }
        val i = packageManager.getLaunchIntentForPackage(hit.second)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
        // starting an activity from the background is only allowed through the accessibility service
        val ctx: Context = HandsFreeAccess.instance ?: com.loki.agent.apps.LokiAccess.instance ?: this
        return try { ctx.startActivity(i); say("Opening ${hit.first}."); true } catch (e: Exception) { say("Android blocked opening ${hit.first}. Turn on the hands-free helper."); false }
    }

    private fun chat(text: String) {
        val history = ChatHistory.asMessages() + ChatMsg("user", text)
        main.post { ChatHistory.items += ChatItem("user", "🎙 $text") }
        state = "thinking…"; update("Thinking…")
        val turn = ChatAgent.respond(this, history, null, true)
        main.post { ChatHistory.items += ChatItem("assistant", turn.reply, turn.tool, turn.note, fresh = true) }
        say(Speakable.of(turn.reply))
    }

    // ---------- speech out ----------

    private fun beep() = try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70).startTone(ToneGenerator.TONE_PROP_ACK, 140) } catch (e: Exception) { false }

    fun say(text: String) {
        lastSaid = text
        update(text.take(90))
        if (!s.voiceSpeak || !ttsReady || stopTask && text != Speakable.STOPPED) return
        val t = tts ?: return
        val done = CountDownLatch(1)
        val id = "u${System.nanoTime()}"
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(u: String?) {}
            override fun onDone(u: String?) { if (u == id) done.countDown() }
            @Deprecated("old api") override fun onError(u: String?) { done.countDown() }
            override fun onStop(u: String?, interrupted: Boolean) { done.countDown() }
        })
        speaking = true
        try {
            t.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
            done.await(3_000L + text.length * 90L, TimeUnit.MILLISECONDS)
        } finally { Thread.sleep(250); speaking = false }
    }

    /** The phone as the agent sees it. */
    private inner class AndroidPhoneIo(private val a: HandsFreeAccess) : PhoneIo {
        override fun snapshot() = a.snapshot()
        override fun tap(id: Int) = a.tap(id)
        override fun tapXY(x: Float, y: Float) = a.tapXY(x, y)
        override fun type(id: Int, text: String) = a.type(id, text)
        override fun scroll(down: Boolean) = a.scroll(down)
        override fun back() = a.global(AccessibilityService.GLOBAL_ACTION_BACK)
        override fun home() = a.global(AccessibilityService.GLOBAL_ACTION_HOME)
        override fun open(app: String) = openApp(app)
        override fun pause(ms: Long) { var left = ms; while (left > 0 && !stopTask) { Thread.sleep(minOf(left, 100)); left -= 100 } }
        override fun think(prompt: String): String? {
            val r = com.loki.agent.brain.Brain.chat(this@VoiceService, listOf(ChatMsg("system", "You drive an Android phone one step at a time. Reply with one JSON object only."), ChatMsg("user", prompt)), 120)
            return (r as? LlmResult.Ok)?.text
        }
        override fun look(prompt: String): String? {
            if (!s.voiceVision) return null
            val target = visionTarget() ?: return null
            val shot = a.screenshot() ?: return null
            return VisionClient.ask(target, prompt, shot)
        }
        override fun confirm(question: String): Boolean {
            say(question)
            results.clear(); mode = Mode.CONFIRM
            val t = results.poll(7, TimeUnit.SECONDS)
            mode = Mode.BUSY
            val yes = t != null && VoiceCommands.isYes(t)
            Agent.log(this@VoiceService).add("voice", "Asked \"${question.take(50)}\" → ${t ?: "no answer"} (${if (yes) "yes" else "no"})")
            return yes
        }
        override fun say(text: String) = this@VoiceService.say(text)
        override fun stopRequested() = stopTask
    }

    private fun visionTarget(): VisionClient.Target? = when (s.gameVisionProvider) {
        "NVIDIA" -> s.nvidiaKey.takeIf { it.isNotBlank() }?.let { VisionClient.Target(VisionClient.NVIDIA_URL, it, s.gameVisionModel.ifBlank { VisionClient.NVIDIA_MODEL }) }
        else -> s.geminiKey.takeIf { it.isNotBlank() }?.let { VisionClient.Target(VisionClient.GEMINI_URL, it, s.gameVisionModel.ifBlank { VisionClient.GEMINI_MODEL }) }
    }

    // ---------- notification ----------

    private fun channel() = getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(CHANNEL, "Hands-free voice", NotificationManager.IMPORTANCE_LOW).apply { description = "Shown while Loki listens for \"Hey Loki\"" })

    private fun note(text: String): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, VoiceService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_IMMUTABLE) }
        val mute = PendingIntent.getService(this, 3, Intent(this, VoiceService::class.java).setAction(ACTION_MUTE), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat_loki).setContentTitle("Loki hands-free")
            .setContentText(text).setOngoing(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, if (muted) "Unmute" else "Mute", mute).build())
            .addAction(Notification.Action.Builder(null, "Stop listening", stop).build()).build()
    }

    private fun update(text: String) { if (alive) getSystemService(NotificationManager::class.java).notify(NOTE_ID, note(text)) }
}

/** Growable buffer for one utterance of 16-bit audio. */
class ShortArrayBuilder(val capacity: Int) {
    private val data = ShortArray(capacity)
    var size = 0; private set
    fun add(b: ShortArray, n: Int) { val k = minOf(n, capacity - size); if (k > 0) { System.arraycopy(b, 0, data, size, k); size += k } }
    fun clear() { size = 0 }
    fun slice(from: Int): ShortArray = data.copyOfRange(from.coerceIn(0, size), size)
}
