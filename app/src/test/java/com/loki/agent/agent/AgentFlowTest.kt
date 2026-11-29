package com.loki.agent.agent

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.loki.agent.data.SecureStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
