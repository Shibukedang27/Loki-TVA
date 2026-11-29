package com.loki.agent.pins

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Base64
import androidx.core.app.NotificationCompat
import com.loki.agent.R
import com.loki.agent.agent.Agent
import com.loki.agent.brain.Brain
import com.loki.agent.brain.LlmResult
import com.loki.agent.flow.FlowParser
import com.loki.agent.images.ImageGen
import com.loki.agent.ui.MainActivity
import com.loki.agent.web.BrowserActivity
import com.loki.agent.web.FlowActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** The phone side pin planner: plan the day, make the pins, post approved ones with the flow. */
object Pins {
    const val FLOW_ASSET = "flows/pinterest_pin.json"
    const val FLOW_OVERRIDE = "pinterest_pin.json"
    private val zone: ZoneId get() = ZoneId.systemDefault()

    fun products(ctx: Context) = ProductStore(ctx)
    fun queue(ctx: Context) = PinStore(ctx)

    // ---- flow file ----

    fun overrideFile(ctx: Context) = File(File(ctx.filesDir, "flows").apply { mkdirs() }, FLOW_OVERRIDE)

    /** The updated flow if one was loaded, else the one inside the APK. */
    fun flowText(ctx: Context): String {
        val o = overrideFile(ctx)
        return if (o.isFile) o.readText() else ctx.assets.open(FLOW_ASSET).bufferedReader().use { it.readText() }
    }

    /** Checks and saves an updated flow file. Returns an error or null. */
    fun loadFlow(ctx: Context, text: String): String? {
        return try {
            val steps = JSONObject(text).optJSONArray("steps") ?: return "no \"steps\" list in the file"
            FlowParser.parseSteps(steps)
            overrideFile(ctx).writeText(text)
            null
        } catch (e: Exception) { e.message ?: "not a flow file" }
    }

    fun resetFlow(ctx: Context) { overrideFile(ctx).delete() }

    // ---- making pins ----

    /** Writes the pin text with the model chain, or falls back to the product's own text. */
    fun writeCopy(ctx: Context, p: Product): Pair<PinCopy, String> {
        val s = Agent.settings(ctx)
        if (s.pinWriteWithModel) {
            when (val r = Brain.chat(ctx, PinText.writerMessages(p, p.link.isNotBlank()), 300)) {
                is LlmResult.Ok -> PinText.parseWriter(r.text)?.let { return it to r.endpoint }
                is LlmResult.Fail -> Agent.log(ctx).add("pins", "Pin text by model failed: ${r.errors.firstOrNull() ?: ""}")
            }
        }
        return PinText.fallback(p) to "product text"
    }

    /** Builds the 1000x1500 image for a product. Returns the file and a note, or null with the reason. */
    fun makeImage(ctx: Context, p: Product, title: String, out: File): Pair<File?, String> {
        val s = Agent.settings(ctx)
        val mode = runCatching { PinImageMode.valueOf(s.pinImageMode) }.getOrDefault(PinImageMode.PHOTO)
        val photo = p.photo.takeIf { it.isNotBlank() && File(it).isFile }?.let { PinImageMaker.load(it) }
        var note = ""
        val generated = if (mode == PinImageMode.PHOTO && photo != null) null else {
            val prompt = PinText.imagePrompt(p, s.pinStyle, background = mode == PinImageMode.GENERATED_BG_PHOTO && photo != null)
            val r = ImageGen.generate(ctx, prompt, PinLayout.W, PinLayout.H, toPictures = false)
            if (r.file == null) note = "image generation failed (${r.errors.firstOrNull() ?: ""})"
            r.file?.let { f -> PinImageMaker.load(f.path).also { f.delete() } }
        }
        val usePhoto = when (mode) {
            PinImageMode.GENERATED -> if (generated == null) photo else null
            else -> photo
        }
        if (generated == null && usePhoto == null) return null to note.ifEmpty { "no photo and no generated image" }
        return try {
            PinImageMaker.make(generated, usePhoto, title, s.pinBrand, out) to
                (if (generated != null) "generated" else "photo") + (if (note.isNotEmpty()) ", $note" else "")
        } finally {
            generated?.recycle(); photo?.recycle()
        }
    }

    /**
     * Plans today's pins (up to the daily cap), makes their images and text, and puts them in the
     * review queue (or straight to approved if auto-approve is on). Slow: network + model calls.
     */
    fun planToday(ctx: Context, force: Boolean = false, now: Long = System.currentTimeMillis()): String {
        val s = Agent.settings(ctx)
        if (!s.pinsEnabled && !force) return "Pin planner is off"
        val today = PinPlanner.dayOf(now, zone)
        val q = queue(ctx)
        val want = PinPlanner.toPlan(q.all(), today, zone, s.pinsPerDay)
        if (want == 0) return "Today's pins are already planned"
        val times = PinPlanner.times(today, want, zone, now)
        if (times.isEmpty()) return "Too late today, pins go out between 10:00 and 20:00"
        val picks = PinPlanner.pick(products(ctx).all(), times.size, now)
        if (picks.isEmpty()) return "No products yet. Add some in Pins."
        val made = mutableListOf<PinItem>()
        for ((i, p) in picks.withIndex()) {
            val (copy, by) = writeCopy(ctx, p)
            val id = "${today}-${now % 100000}-$i"
            val (img, note) = makeImage(ctx, p, copy.title, File(q.imageDir, "$id.jpg"))
            if (img == null) { Agent.log(ctx).add("pins", "Skipped ${p.title}: $note"); continue }
            val link = AmazonLink.withTag(p.link, s.amazonTag)
            val affiliate = link.contains("amazon.") || link.contains("amzn.")
            made += PinItem(
                id, p.id, copy.title, PinText.description(copy, s.disclosure, affiliate), link,
                p.board.ifBlank { s.pinBoard }, img.path, times[i],
                if (s.pinAutoApprove) PinStatus.APPROVED else PinStatus.REVIEW, created = now,
            )
            Agent.log(ctx).add("pins", "Made pin '${copy.title}' (text: $by, image: $note)")
        }
        if (made.isEmpty()) return "Couldn't make any pins, see Log"
        q.save(PinPlanner.prune(q.all(), now) + made)
        if (!s.pinAutoApprove) notifyReview(ctx, made.size)
        return "Planned ${made.size} pin(s)" + if (s.pinAutoApprove) ", auto-approved" else ", waiting for your review"
    }

    private fun notifyReview(ctx: Context, n: Int) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("pins", "Pins to review", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 3, Intent(ctx, MainActivity::class.java).putExtra("tab", "Pins"), PendingIntent.FLAG_IMMUTABLE)
        try {
            nm.notify(31, NotificationCompat.Builder(ctx, "pins").setSmallIcon(R.drawable.ic_stat_loki)
                .setContentTitle("$n pin(s) waiting for review").setContentText("Approve or skip them in Loki")
                .setContentIntent(open).setAutoCancel(true).build())
        } catch (e: SecurityException) { /* notifications off */ }
    }

    // ---- posting ----

    @Volatile private var overlayWarned = false

    /** Called from tick: plans the day once after 07:00 and starts the next due approved pin. */
    fun tick(ctx: Context) {
        val s = Agent.settings(ctx)
        if (!s.pinsEnabled) return
        val now = System.currentTimeMillis()
        val p = ctx.getSharedPreferences("pins", Context.MODE_PRIVATE)
        val today = LocalDate.now(zone).toString()
        if (p.getString("planned_day", "") != today && java.time.LocalTime.now(zone).hour >= 7) {
            p.edit().putString("planned_day", today).apply()
            Agent.log(ctx).add("pins", planToday(ctx))
        }
        // a pin stuck in POSTING for 15 min means the job screen died: mark it failed
        queue(ctx).all().filter { it.status == PinStatus.POSTING && now - it.postedAt > 15 * 60_000L }.forEach {
            queue(ctx).update(it.id) { x -> x.copy(status = PinStatus.FAILED, error = "job screen closed without a result") }
        }
        if (s.pinsPaused) return
        postNext(ctx, now)
    }

    /** Starts posting the due pin (or [pinId] right away). Returns a short status. */
    fun postNext(ctx: Context, now: Long = System.currentTimeMillis(), pinId: String? = null): String {
        val s = Agent.settings(ctx)
        val q = queue(ctx)
        val all = q.all()
        val pin = if (pinId != null) {
            val x = all.firstOrNull { it.id == pinId } ?: return "Pin not found"
            if (PinPlanner.postedOn(all, PinPlanner.dayOf(now, zone), zone) >= s.pinsPerDay) return "Daily cap of ${s.pinsPerDay} reached"
            x
        } else PinPlanner.due(all, now, zone, s.pinsPerDay) ?: return "Nothing due"
        if (BrowserActivity.inUse || FlowActivity.running) return "Browser busy, will try later"
        if (!android.provider.Settings.canDrawOverlays(ctx)) {
            if (!overlayWarned) Agent.log(ctx).add("pins", "Can't post: turn on 'Display over other apps' for Loki")
            overlayWarned = true
            return "Needs 'Display over other apps'"
        }
        val job = try { jobJson(ctx, pin) } catch (e: Exception) {
            q.update(pin.id) { it.copy(status = PinStatus.FAILED, error = "bad flow: ${e.message}") }
            return "Flow file problem: ${e.message}"
        }
        File(ctx.filesDir, FlowActivity.JOB_FILE).writeText(job)
        q.update(pin.id) { it.copy(status = PinStatus.POSTING, postedAt = now) }
        return try {
            ctx.startActivity(Intent(ctx, FlowActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Agent.log(ctx).add("pins", "Posting '${pin.title}'")
            "Posting '${pin.title}'"
        } catch (e: Exception) {
            q.update(pin.id) { it.copy(status = PinStatus.FAILED, error = "couldn't open the job screen") }
            "Couldn't open the job screen"
        }
    }

    fun jobJson(ctx: Context, pin: PinItem): String {
        val flow = JSONObject(flowText(ctx))
        val steps: JSONArray = flow.getJSONArray("steps")
        FlowParser.parseSteps(steps)
        val img = File(pin.image)
        val vars = JSONObject()
            .put("title", pin.title).put("description", pin.description).put("link", pin.link).put("board", pin.board)
            .put("image_b64", Base64.encodeToString(img.readBytes(), Base64.NO_WRAP))
            .put("image_mime", "image/jpeg").put("image_name", img.name)
        return JSONObject().put("id", "pin:${pin.id}").put("label", "Pin: ${pin.title.take(40)}").put("steps", steps).put("vars", vars).toString()
    }

    /** FlowActivity calls this when a pin job ends. */
    fun onJobResult(ctx: Context, jobId: String, ok: Boolean, error: String) {
        val id = jobId.removePrefix("pin:")
        val q = queue(ctx)
        val pin = q.get(id) ?: return
        val now = System.currentTimeMillis()
        q.update(id) { it.copy(status = if (ok) PinStatus.POSTED else PinStatus.FAILED, error = if (ok) "" else error, postedAt = now) }
        if (ok) products(ctx).markPinned(pin.productId, now)
    }

    /** Writes new text and a new image for a pin still waiting for review. Returns a short status line. */
    fun redo(ctx: Context, pinId: String): String {
        val pin = queue(ctx).all().firstOrNull { it.id == pinId } ?: return "That pin is gone."
        if (pin.status != PinStatus.REVIEW) return "Only pins waiting for review can be redone."
        val product = products(ctx).all().firstOrNull { it.id == pin.productId } ?: return "Its product was deleted, skip it instead."
        val (copy, via) = writeCopy(ctx, product)
        val out = File(queue(ctx).imageDir, "${pin.id}_${System.currentTimeMillis()}.jpg")
        val (img, note) = makeImage(ctx, product, copy.title, out)
        if (img == null) return "Couldn't make a new image: $note"
        val old = pin.image
        val s = Agent.settings(ctx)
        val affiliate = pin.link.contains("amazon.") || pin.link.contains("amzn.")
        queue(ctx).update(pin.id) { it.copy(title = copy.title, description = PinText.description(copy, s.disclosure, affiliate), image = img.path, error = "") }
        if (old != img.path) File(old).delete()
        Agent.log(ctx).add("pins", "Redid pin ${pin.id}: text by $via, image $note")
        return "New version ready (text by $via, $note)."
    }

    fun postedToday(ctx: Context) = PinPlanner.postedOn(queue(ctx).all(), LocalDate.now(zone), zone)
    fun waiting(ctx: Context) = queue(ctx).all().count { it.status == PinStatus.REVIEW }
}
