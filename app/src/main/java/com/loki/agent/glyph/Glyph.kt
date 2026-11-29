package com.loki.agent.glyph

import android.content.Context
import android.os.Build
import com.loki.agent.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What the app needs from the lights. NothingGlyph is the real one; tests use a fake. */
interface GlyphDriver {
    fun progress(percent: Int)
    fun flash()
    fun pulse(on: Boolean)
    fun off()
}

enum class GlyphUse { PROGRESS, JOB_FLASH, COUNTDOWN, PULSE }

/**
 * Front door for the Glyph lights. Every call checks the Settings switch and that this is a
 * Nothing phone on Android 14+ with the Glyph service, so on any other phone it does nothing.
 */
object Glyph {
    /** Swapped in tests. */
    @Volatile var driverFactory: ((Context) -> GlyphDriver?)? = null
    @Volatile var deviceCheck: () -> Boolean = { isNothingPhone() }

    @Volatile private var driver: GlyphDriver? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val throttle = GlyphPlan.Throttle(700)
    @Volatile private var countdownJob: Job? = null
    @Volatile private var countdownTarget = 0L
    @Volatile private var pulses = 0

    fun isNothingPhone(): Boolean =
        Build.MANUFACTURER.equals("Nothing", ignoreCase = true) && Build.VERSION.SDK_INT >= 34 &&
            try { Class.forName("com.nothing.ketchum.GlyphManager"); true } catch (e: Throwable) { false }

    fun available(): Boolean = deviceCheck()

    private fun allowed(ctx: Context, use: GlyphUse): Boolean {
        val s = Settings(ctx)
        if (!s.glyphEnabled || !available()) return false
        return when (use) {
            GlyphUse.PROGRESS -> s.glyphProgress
            GlyphUse.JOB_FLASH -> s.glyphJobFlash
            GlyphUse.COUNTDOWN -> s.glyphCountdown
            GlyphUse.PULSE -> s.glyphPulse
        }
    }

    private fun d(ctx: Context): GlyphDriver? {
        driver?.let { return it }
        synchronized(this) {
            if (driver == null) driver = (driverFactory ?: { c -> NothingGlyph(c.applicationContext) })(ctx)
            return driver
        }
    }

    private inline fun safe(block: () -> Unit) = try { block() } catch (e: Throwable) { /* lights are a bonus, never crash for them */ }

    fun progress(ctx: Context, percent: Int, now: Long = System.currentTimeMillis()) {
        if (!allowed(ctx, GlyphUse.PROGRESS)) return
        val p = percent.coerceIn(0, 100)
        if (throttle.allow(p, now)) safe { d(ctx)?.progress(p) }
    }

    fun progressDone(ctx: Context) {
        throttle.reset()
        if (!allowed(ctx, GlyphUse.PROGRESS)) return
        safe { d(ctx)?.progress(100) }
        scope.launch { delay(1500); safe { driver?.off() } }
    }

    fun progressStop(ctx: Context) { throttle.reset(); if (allowed(ctx, GlyphUse.PROGRESS)) safe { driver?.off() } }

    /** Interview / offer / shortlist: a short flash of all the lights. */
    fun jobFlash(ctx: Context) { if (allowed(ctx, GlyphUse.JOB_FLASH)) safe { d(ctx)?.flash() } }

    /** Slow breathing light while a pin posts or the model thinks. Counted, so overlapping users are fine. */
    fun pulse(ctx: Context, on: Boolean) {
        if (!allowed(ctx, GlyphUse.PULSE)) return
        val start: Boolean; val stop: Boolean
        synchronized(this) {
            if (on) pulses++ else pulses = (pulses - 1).coerceAtLeast(0)
            start = on && pulses == 1; stop = !on && pulses == 0
        }
        if (start) safe { d(ctx)?.pulse(true) }
        if (stop) safe { driver?.pulse(false) }
    }

    /**
     * Shows a shrinking bar in the last minutes before [alertAt] (millis), then a flash.
     * Called from every scheduler tick; does nothing when the reminder is further away.
     */
    fun countdown(ctx: Context, alertAt: Long?, now: Long = System.currentTimeMillis()) {
        if (!allowed(ctx, GlyphUse.COUNTDOWN)) return
        val window = Settings(ctx).glyphCountdownMinutes.coerceIn(1, 30) * 60_000L
        if (alertAt == null || alertAt - now > window || alertAt <= now) return
        if (countdownJob?.isActive == true && countdownTarget == alertAt) return
        countdownJob?.cancel()
        countdownTarget = alertAt
        countdownJob = scope.launch {
            while (isActive) {
                val left = alertAt - System.currentTimeMillis()
                val pct = GlyphPlan.countdown(left, window) ?: break
                safe { d(ctx)?.progress(pct) }
                if (left <= 0) break
                delay(5_000)
            }
            safe { d(ctx)?.flash() }
            delay(2_500)
            safe { driver?.off() }
        }
    }

    /** Called when an image starts. Returns a stopper; the bar creeps up until then. */
    fun imageProgress(ctx: Context, typicalMs: Long = 15_000): () -> Unit {
        if (!allowed(ctx, GlyphUse.PROGRESS)) return {}
        val start = System.currentTimeMillis()
        val job = scope.launch {
            while (isActive) { progress(ctx, GlyphPlan.estimate(System.currentTimeMillis() - start, typicalMs)); delay(500) }
        }
        return { job.cancel(); progressDone(ctx) }
    }

    fun off() { safe { driver?.off() } }

    /** Forget the driver and any running countdown (tests, and after the switch is turned off). */
    fun reset() {
        countdownJob?.cancel(); countdownJob = null; countdownTarget = 0L
        synchronized(this) { pulses = 0; driver = null }
        throttle.reset()
    }
}
