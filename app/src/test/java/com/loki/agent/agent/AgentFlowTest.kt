package com.loki.agent.agent

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.loki.agent.data.SecureStore
import com.loki.agent.images.ImageGen
import com.loki.agent.images.ImageProviderId
import com.loki.agent.jobs.JobAlerts
import com.loki.agent.jobs.JobKind
import com.loki.agent.jobs.JobNotif
import com.loki.agent.jobs.Jobs
import com.loki.agent.pins.PinStatus
import com.loki.agent.pins.Pins
import com.loki.agent.pins.Product
import com.loki.agent.testutil.FakeHttp
import com.loki.agent.testutil.Resp
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Runs the SMS / call handling end to end on Robolectric's fake Android. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AgentFlowTest {
    private lateinit var app: Application
    private val owner = "+919000000001"
    private val stranger = "+919000000002"

    private fun lastSms(): Pair<String, String>? {
        val sm = app.getSystemService(SmsManager::class.java)
        val p = shadowOf(sm).lastSentTextMessageParams
            ?: @Suppress("DEPRECATION") shadowOf(SmsManager.getDefault()).lastSentTextMessageParams
            ?: run { println("LOG>> " + logText()); return null }
        return p.destinationAddress to p.text
    }

    /** Newest text Loki tried to send the owner, read from the log (long texts can't go through Robolectric's SmsManager). */
    private fun ownerText(): String? = Agent.log(app).recent().firstNotNullOfOrNull {
        Regex("""^(SMS to owner: |SMS FAILED \(.*?\): )(.*)$""").find(it.text)?.groupValues?.get(2)
    }

    private fun logText() = Agent.log(app).recent().joinToString("\n") { "${it.tag}: ${it.text}" }

    @Before fun setUp() {
        SecureStore.memoryOverride = mutableMapOf()
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY, true)
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY_MESSAGING, true)
        shadowOf(app.getSystemService(TelephonyManager::class.java)).setIsSmsCapable(true)
        shadowOf(app).grantPermissions(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS)
        Agent.settings(app).ownerNumber = owner
        Agent.log(app).clear()
        app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        Agent.settings(app).ownerNumber = owner
        Jobs.store(app).clear()
    }

    @After fun tearDown() { SecureStore.memoryOverride = null }

    @Test fun ownerGetsTodayAndSkip() = runBlocking {
        Agent.onSms(app, "09000000001", "today")
        val (to, text) = lastSms()!!
        assertEquals(owner, to)
        assertTrue(text, text.startsWith("Today "))
        Agent.onSms(app, owner, "skip")
        assertEquals("Nothing coming up to skip.", lastSms()!!.second)
    }

    @Test fun ownerRemindAddsReminder() = runBlocking {
        Agent.onSms(app, owner, "REMIND TOMORROW 08:15 bring lab record")
        // the reply is longer than 70 chars, which Robolectric can't split, so check the log instead
        assertTrue(logText(), logText().contains("Reminder set: Mon") || logText().contains("Reminder set:"))
        val r = Agent.reminders(app).all().single()
        assertEquals("bring lab record", r.text)
    }

    @Test fun reminderFiresThenOkStopsIt() = runBlocking {
        // the morning brief would fire too when this runs after 07:00 (CI runs in UTC)
        Agent.settings(app).briefEnabled = false
        Agent.reminders(app).add(System.currentTimeMillis() - 1_000, "Call Ravi")
        Agent.tick(app)
        val (to, text) = lastSms()!!
        assertEquals(owner, to)
        assertTrue(text, text.contains("Call Ravi") && text.contains("Reply OK"))
        // no phone permission in this test, so the ring is logged as failed instead of crashing
        assertTrue(logText().contains("Could not ring owner"))
        Agent.onSms(app, owner, "OK")
        assertEquals("Noted, stopped.", lastSms()!!.second)
    }

    @Test fun strangerNeverGetsSchedule() = runBlocking {
        Agent.onSms(app, stranger, "TODAY")
        val (to, text) = lastSms()!!
        assertEquals(owner, to)
        assertEquals("Fwd from $stranger: TODAY", text)
    }

    @Test fun otpIsNotForwarded() = runBlocking {
        Agent.onSms(app, "VM-AMAZON", "482913 is your OTP. Do not share.")
        val (to, text) = lastSms()!!
        assertEquals(owner, to)
        assertFalse(text.contains("482913"))
        assertFalse(logText().contains("482913"))
    }

    @Test fun callerGetsOneAutoReply() {
        Agent.onOtherCall(app, stranger, rejected = true)
        Agent.onOtherCall(app, stranger, rejected = true)
        val log = logText()
        assertEquals(1, Regex("Auto-reply sent to").findAll(log).count())
        assertEquals("Loki: missed call from $stranger", lastSms()!!.second)
    }

    @Test fun ownerCallSendsSchedule() = runBlocking {
        Agent.onOwnerCall(app, "test")
        assertTrue(lastSms()!!.second.startsWith("Today "))
    }

    @Test fun syncReloads() = runBlocking {
        Agent.reminders(app).add(System.currentTimeMillis() + 3600_000L, "Lab")
        Agent.onSms(app, owner, "SYNC")
        assertEquals("Synced. Next 2 days: 0 calendar events, 1 reminders.", lastSms()!!.second)
    }

    @Test fun appsReadsTheLocalList() = runBlocking {
        Agent.onSms(app, owner, "APPS")
        assertEquals("No job updates in the last 7 days.", ownerText()!!)
        Jobs.onNotification(app, JobNotif(JobAlerts.GMAIL, "", "Acme HR", "Interview invite for Monday"))
        Agent.onSms(app, owner, "apps")
        assertTrue(ownerText()!!, ownerText()!!.startsWith("Last 7 days: 1 interview. Latest: Interview: Acme HR (Gmail)"))
    }

    @Test fun jobNotificationTextsOwnerOnce() {
        val n = JobNotif(JobAlerts.GMAIL, "", "Acme HR", "Your offer letter is attached")
        val a = Jobs.onNotification(app, n)
        assertEquals(JobKind.OFFER, a!!.kind)
        val (to, text) = lastSms()!!
        assertEquals(owner, to)
        assertEquals("Loki: Offer - Gmail: Acme HR: Your offer letter is attached", text)
        // Gmail posts the same notification again when it updates: no second text, no second entry
        assertNull(Jobs.onNotification(app, n))
        assertEquals(1, Jobs.store(app).all().size)
        // a plain job app update is logged but not texted
        Jobs.onNotification(app, JobNotif("com.linkedin.android", "", "LinkedIn", "3 new jobs for you"))
        assertEquals(2, Jobs.store(app).all().size)
        assertEquals("Loki: Offer - Gmail: Acme HR: Your offer letter is attached", ownerText()!!)
    }

    @Test fun eveningSummaryOncePerDay() {
        Jobs.onNotification(app, JobNotif(JobAlerts.GMAIL, "", "Acme", "Shortlisted for round 2"))
        val today = java.time.LocalDate.now()
        assertFalse(Jobs.maybeSummary(app, java.time.LocalTime.of(19, 59), today))
        assertTrue(Jobs.maybeSummary(app, java.time.LocalTime.of(20, 1), today))
        assertTrue(ownerText()!!, ownerText()!!.startsWith("Loki 8pm: 1 job update today. Shortlist: Acme (Gmail)."))
        assertFalse(Jobs.maybeSummary(app, java.time.LocalTime.of(21, 0), today))
    }

    @Test fun pauseAndResumeArePhoneSettings() = runBlocking {
        Agent.onSms(app, owner, "PAUSE")
        assertEquals("Pin posting paused. Send RESUME to start again.", ownerText()!!)
        assertTrue(Agent.settings(app).pinsPaused)
        Agent.onSms(app, owner, "resume")
        assertEquals("Pin posting back on.", ownerText()!!)
        assertFalse(Agent.settings(app).pinsPaused)
    }

    @Test fun imageCommandWithoutProvider() = runBlocking {
        Agent.onSms(app, owner, "IMAGE a red bicycle")
        assertTrue(ownerText()!!, ownerText()!!.startsWith("Couldn't make the image: No image provider set up"))
    }

    @Test fun imageCommandSavesAndConfirms() = runBlocking {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10, 0, 0, 0, 13, 1, 2, 3)
        val b64 = java.util.Base64.getEncoder().encodeToString(png)
        val server = FakeHttp { Resp(200, """{"data":[{"b64_json":"$b64"}]}""".toByteArray()) }
        try {
            val s = Agent.settings(app)
            s.customImageUrl = server.url + "/v1"
            s.imageOrder = listOf(ImageProviderId.CUSTOM, ImageProviderId.GEMINI, ImageProviderId.NVIDIA)
            Agent.onSms(app, owner, "image a red bicycle")
            val text = ownerText()!!
            assertTrue(text, text.startsWith("Image done (Custom /images/generations), saved to Pictures/Loki as loki_"))
            assertEquals("a red bicycle", JSONObject(server.requests.single().body).getString("prompt"))
            assertEquals("/v1/images/generations", server.requests.single().path)
            assertTrue(ImageGen.gallery(app).single().readBytes().contentEquals(png))
        } finally {
            server.stop()
        }
    }

    @Test fun macBridgeOnlyWhenSwitchedOn() = runBlocking {
        val fake = com.loki.agent.bridge.FakeBridge("tok-123")
        try {
            val s = Agent.settings(app)
            s.bridgeUrl = fake.url
            s.bridgeToken = "tok-123"
            assertNull(Agent.bridge(app))          // off by default
            Agent.onSms(app, owner, "status")
            assertFalse(ownerText()!!.contains("Mac"))
            s.bridgeEnabled = true
            Agent.onSms(app, owner, "status")
            assertTrue(ownerText()!!, ownerText()!!.contains("Mac: Today: 2 posted, 0 failed, 3 queued."))
            val summary = Agent.pollMac(app, force = true)
            assertTrue(summary, summary.startsWith("1 alerts"))
            assertTrue(logText().contains("SMS to owner: INTERVIEW: Acme - call on Monday"))
        } finally {
            fake.stop()
            Agent.settings(app).bridgeEnabled = false
        }
    }

    @Test fun keysAndTokensAreStoredEncrypted() {
        val s = Agent.settings(app)
        s.bridgeToken = "tok-xyz"
        s.groqKey = "gsk_groq123"; s.geminiKey = "AIzaGem123"; s.nvidiaKey = "nvapi-nv123"; s.customKey = "ck-123"; s.customImageKey = "img-123"
        val secrets = listOf("tok-xyz", "gsk_groq123", "AIzaGem123", "nvapi-nv123", "ck-123", "img-123")
        assertTrue(SecureStore.memoryOverride!!.values.containsAll(secrets))
        val plain = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).all
        assertFalse(plain.values.any { it in secrets })
        assertEquals("gsk_groq123", s.key(com.loki.agent.brain.ProviderId.GROQ))
        assertTrue(s.providerConfigs().none { it.toString().contains("123") })
    }

    @Test fun providerOrderAndModelsPersist() {
        val s = Agent.settings(app)
        assertEquals(com.loki.agent.brain.ProviderChain.DEFAULT_ORDER, s.providerOrder)
        s.providerOrder = com.loki.agent.brain.ProviderChain.moveUp(s.providerOrder, com.loki.agent.brain.ProviderId.GEMINI)
        assertEquals(com.loki.agent.brain.ProviderId.GEMINI, s.providerOrder[1])
        assertEquals("gemini-2.5-flash", s.model(com.loki.agent.brain.ProviderId.GEMINI))
        s.setModel(com.loki.agent.brain.ProviderId.GEMINI, "gemini-2.5-pro")
        assertEquals("gemini-2.5-pro", s.model(com.loki.agent.brain.ProviderId.GEMINI))
    }

    @Test fun pinPlannerOnThePhone() {
        val s = Agent.settings(app)
        s.pinWriteWithModel = false   // no network in tests: product text is used
        s.amazonTag = "mytag-21"
        val photo = java.io.File(app.filesDir, "p.jpg")
        android.graphics.Bitmap.createBitmap(600, 600, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
            photo.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
        }
        Pins.products(app).save(listOf(
            Product("a", "Desk lamp", "Warm light for late study", "https://www.amazon.in/dp/B0LAMP", photo.path, tags = "desk"),
            Product("b", "No photo idea", "Needs a generated image"),
        ))
        val morning = java.time.LocalDate.now().atTime(8, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val r = Pins.planToday(app, force = true, now = morning)
        val q = Pins.queue(app).all()
        assertEquals(r, 1, q.size)            // the product without a photo is skipped (no image provider)
        val pin = q.single()
        assertEquals(PinStatus.REVIEW, pin.status)
        assertEquals("https://www.amazon.in/dp/B0LAMP?tag=mytag-21", pin.link)
        assertTrue(pin.description.endsWith(s.disclosure))
        assertTrue(java.io.File(pin.image).length() > 0)
        val job = JSONObject(Pins.jobJson(app, pin))
        assertTrue(job.getString("id").startsWith("pin:"))
        assertEquals("Desk lamp", job.getJSONObject("vars").getString("title"))
        assertTrue(job.getJSONObject("vars").getString("image_b64").length > 100)
        // a finished job marks the pin and the product
        Pins.onJobResult(app, job.getString("id"), true, "")
        assertEquals(PinStatus.POSTED, Pins.queue(app).get(pin.id)!!.status)
        assertTrue(Pins.products(app).all().first { it.id == "a" }.lastPinned > 0)
        assertEquals(1, Pins.postedToday(app))
    }

    @Test fun noOwnerNumberMeansNothingSent() = runBlocking {
        Agent.settings(app).ownerNumber = ""
        Agent.onSms(app, stranger, "hello")
        assertTrue(lastSms() == null)
        assertTrue(logText().contains("Owner number not set"))
        // keep org.json on the classpath happy for the scheduler state file
        JSONObject("{}")
        Unit
    }
}
