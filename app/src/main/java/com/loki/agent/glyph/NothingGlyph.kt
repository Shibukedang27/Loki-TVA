package com.loki.agent.glyph

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.nothing.ketchum.Common
import com.nothing.ketchum.Glyph as NGlyph
import com.nothing.ketchum.GlyphFrame
import com.nothing.ketchum.GlyphManager

/**
 * Talks to Nothing's Glyph service through their SDK. Connects on first use, runs queued
 * commands once connected, and closes the session after a quiet minute so the lights are free
 * for the system (notifications, charging) the rest of the time.
 */
class NothingGlyph(private val ctx: Context) : GlyphDriver {
    private val main = Handler(Looper.getMainLooper())
    private var gm: GlyphManager? = null
    @Volatile private var connected = false
    @Volatile private var open = false
    private val pending = ArrayDeque<(GlyphManager) -> Unit>()
    @Volatile private var busy = false // pulse or progress showing, don't close
    private val closer = Runnable { if (!busy) close() }

    private val callback = object : GlyphManager.Callback {
        override fun onServiceConnected(name: ComponentName?) {
            val m = gm ?: return
            try {
                when {
                    Common.is22111() -> m.register(NGlyph.DEVICE_22111)
                    Common.is20111() -> m.register(NGlyph.DEVICE_20111)
                    Common.is23111() -> m.register(NGlyph.DEVICE_23111)
                    Common.is23113() -> m.register(NGlyph.DEVICE_23113)
                    Common.is24111() -> m.register(NGlyph.DEVICE_24111)
                    Common.is25111() -> m.register(NGlyph.DEVICE_25111)
                    Common.is25131() -> m.register(NGlyph.DEVICE_25131)
                    else -> m.register()
                }
                m.openSession(); open = true
            } catch (e: Throwable) { open = false }
            connected = true
            drain()
        }
        override fun onServiceDisconnected(name: ComponentName?) { connected = false; open = false }
    }

    private fun run(cmd: (GlyphManager) -> Unit) { main.post {
        main.removeCallbacks(closer)
        val m = gm ?: GlyphManager.getInstance(ctx).also { gm = it; it.init(callback) }
        if (connected && open) try { cmd(m) } catch (e: Throwable) { } else pending.addLast(cmd)
        main.postDelayed(closer, 60_000)
    } }

    private fun drain() = main.post {
        val m = gm ?: return@post
        while (pending.isNotEmpty()) { val c = pending.removeFirst(); if (open) try { c(m) } catch (e: Throwable) { } }
    }

    private fun close() {
        try { gm?.turnOff() } catch (e: Throwable) { }
        try { if (open) gm?.closeSession() } catch (e: Throwable) { }
        try { gm?.unInit() } catch (e: Throwable) { }
        gm = null; connected = false; open = false
    }

    /** Progress on the camera ring (C1) on Phone (2), or the progress zone the SDK picks on others. */
    override fun progress(percent: Int) = run { m ->
        busy = percent in 1..99
        val b = m.glyphFrameBuilder
        val frame = if (Common.is22111()) GlyphPlan.PHONE2_C1.fold(b) { x, ch -> x.buildChannel(ch) }.build()
        else b.buildChannelC().build()
        m.displayProgress(frame, percent.coerceIn(0, 100))
    }

    override fun flash() = run { m ->
        val frame = m.glyphFrameBuilder.buildChannelA().buildChannelB().buildChannelC().buildChannelD().buildChannelE()
            .buildPeriod(400).buildCycles(3).buildInterval(150).build()
        m.animate(frame)
    }

    /** Slow breathing on the small B1 dot and E1, kept dim and quiet on purpose. */
    override fun pulse(on: Boolean) = run { m ->
        busy = on
        if (!on) { m.turnOff(); return@run }
        val b = m.glyphFrameBuilder
        val frame = (if (Common.is22111()) b.buildChannel(GlyphPlan.PHONE2_B1).buildChannel(GlyphPlan.PHONE2_E1) else b.buildChannelB())
            .buildPeriod(2400).buildCycles(60).buildInterval(400).build()
        m.animate(frame)
    }

    override fun off() = run { m -> busy = false; m.turnOff() }
}
