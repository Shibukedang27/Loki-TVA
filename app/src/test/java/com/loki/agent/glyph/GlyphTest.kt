package com.loki.agent.glyph

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.loki.agent.data.SecureStore
import com.loki.agent.data.Settings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class GlyphPlanTest {
    @Test fun countdownShrinks() {
        val w = 5 * 60_000L
        assertNull(GlyphPlan.countdown(w + 1, w))
        assertEquals(100, GlyphPlan.countdown(w, w))
        assertEquals(50, GlyphPlan.countdown(w / 2, w))
        assertEquals(1, GlyphPlan.countdown(1_000, w))
        assertEquals(0, GlyphPlan.countdown(0, w))
        assertNull(GlyphPlan.countdown(-1, w))
    }

    @Test fun imageEstimateNeverClaimsDone() {
        assertEquals(0, GlyphPlan.estimate(0, 15_000))
        var last = 0
        for (t in 1..120) {
            val p = GlyphPlan.estimate(t * 1_000L, 15_000)
            assertTrue(p >= last); assertTrue(p <= 95); last = p
        }
        assertEquals(95, GlyphPlan.estimate(10 * 60_000L, 15_000))
    }

    @Test fun percent() {
        assertEquals(0, GlyphPlan.percent(0, 0))
        assertEquals(99, GlyphPlan.percent(999, 1000))
        assertEquals(100, GlyphPlan.percent(1000, 1000))
        assertEquals(33, GlyphPlan.percent(1, 3))
    }

    @Test fun throttle() {
        val t = GlyphPlan.Throttle(700)
        assertTrue(t.allow(10, 0))
        assertFalse(t.allow(10, 5_000))   // same value
        assertFalse(t.allow(11, 100))     // too soon
        assertTrue(t.allow(12, 800))
        assertTrue(t.allow(100, 801))     // the end always goes through
    }

    @Test fun phone2Channels() {
        assertEquals(16, GlyphPlan.PHONE2_C1.size)
        assertEquals(3, GlyphPlan.PHONE2_C1.first()); assertEquals(18, GlyphPlan.PHONE2_C1.last())
        assertEquals(8, GlyphPlan.PHONE2_D1.size)
        assertEquals(33, GlyphPlan.PHONE2_ALL.size)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GlyphFacadeTest {
    private lateinit var app: Application
    private val calls = mutableListOf<String>()
    private val fake = object : GlyphDriver {
        override fun progress(percent: Int) { calls += "progress $percent" }
        override fun flash() { calls += "flash" }
        override fun pulse(on: Boolean) { calls += "pulse $on" }
        override fun off() { calls += "off" }
    }

    @Before fun setUp() {
        SecureStore.memoryOverride = mutableMapOf()
        app = ApplicationProvider.getApplicationContext()
        Glyph.reset()
        Glyph.driverFactory = { fake }
    }

    @After fun tearDown() {
        Glyph.reset()
        Glyph.driverFactory = null
        Glyph.deviceCheck = { Glyph.isNothingPhone() }
    }

    @Test fun robolectricIsNotANothingPhone() {
        assertFalse(Glyph.isNothingPhone())
    }

    @Test fun offByDefaultDoesNothing() {
        Glyph.deviceCheck = { true }
        assertFalse(Settings(app).glyphEnabled)
        Glyph.progress(app, 40); Glyph.jobFlash(app); Glyph.pulse(app, true); Glyph.pulse(app, false)
        assertTrue(calls.isEmpty())
    }

    @Test fun otherPhonesDoNothingEvenWhenOn() {
        Settings(app).glyphEnabled = true
        Glyph.deviceCheck = { false }
        Glyph.progress(app, 40); Glyph.jobFlash(app); Glyph.pulse(app, true)
        assertTrue(calls.isEmpty())
    }

    @Test fun onANothingPhoneTheLightsRun() {
        Settings(app).glyphEnabled = true
        Glyph.deviceCheck = { true }
        Glyph.progress(app, 40, now = 1_000_000)
        Glyph.jobFlash(app)
        Glyph.pulse(app, true); Glyph.pulse(app, true); Glyph.pulse(app, false); Glyph.pulse(app, false)
        assertEquals(listOf("progress 40", "flash", "pulse true", "pulse false"), calls)
    }

    @Test fun eachUseHasItsOwnSwitch() {
        val s = Settings(app)
        s.glyphEnabled = true; s.glyphJobFlash = false; s.glyphPulse = false
        Glyph.deviceCheck = { true }
        Glyph.jobFlash(app); Glyph.pulse(app, true)
        assertTrue(calls.isEmpty())
    }

    @Test fun countdownOnlyInTheWindow() {
        val s = Settings(app)
        s.glyphEnabled = true; s.glyphCountdownMinutes = 5
        Glyph.deviceCheck = { true }
        val now = System.currentTimeMillis()
        Glyph.countdown(app, now + 20 * 60_000L, now)
        Glyph.countdown(app, null, now)
        Thread.sleep(200)
        assertTrue(calls.isEmpty())
        Glyph.countdown(app, System.currentTimeMillis() + 2 * 60_000L)
        Thread.sleep(500)
        assertTrue(calls.toString(), calls.firstOrNull()?.startsWith("progress") == true)
    }
}
