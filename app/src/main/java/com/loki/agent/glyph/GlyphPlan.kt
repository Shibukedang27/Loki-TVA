package com.loki.agent.glyph

/**
 * Plain maths for the Glyph lights, kept apart from the SDK so it can be unit tested.
 * Phone (2) channel numbers come from Nothing's Glyph Developer Kit README.
 */
object GlyphPlan {
    // Phone (2): A1=0 A2=1 B1=2, C1_1..C1_16 = 3..18 (ring around the camera), C2..C6 = 19..23,
    // E1 = 24, D1_1..D1_8 = 25..32 (long strip, D1_1 at the bottom)
    val PHONE2_C1 = (3..18).toList()
    val PHONE2_D1 = (25..32).toList()
    const val PHONE2_B1 = 2
    const val PHONE2_E1 = 24
    val PHONE2_ALL = (0..32).toList()

    /** Countdown: full bar when [windowMs] is left, empty at the reminder. Null outside the window. */
    fun countdown(remainingMs: Long, windowMs: Long): Int? {
        if (windowMs <= 0 || remainingMs < 0 || remainingMs > windowMs) return null
        return ((remainingMs * 100 + windowMs - 1) / windowMs).toInt().coerceIn(0, 100)
    }

    /**
     * Image APIs don't report progress, so the bar moves towards 95% on a curve that slows down,
     * based on how long images usually take, and jumps to 100 when the picture arrives.
     */
    fun estimate(elapsedMs: Long, typicalMs: Long): Int {
        if (elapsedMs <= 0 || typicalMs <= 0) return 0
        val x = elapsedMs.toDouble() / typicalMs
        return (95 * (1 - Math.exp(-2.2 * x))).toInt().coerceIn(0, 95)
    }

    /** Download percent from bytes, rounded down, never 100 until it's really done. */
    fun percent(done: Long, total: Long): Int =
        if (total <= 0) 0 else ((done * 100) / total).toInt().coerceIn(0, if (done >= total) 100 else 99)

    /** Lets an update through only when the value changed and enough time passed (the SDK is a binder call). */
    class Throttle(private val minGapMs: Long) {
        private var lastAt = Long.MIN_VALUE / 2
        private var lastValue = -1
        @Synchronized fun allow(value: Int, now: Long): Boolean {
            if (value == lastValue) return false
            if (value != 100 && value != 0 && now - lastAt < minGapMs) return false
            lastAt = now; lastValue = value; return true
        }
        @Synchronized fun reset() { lastValue = -1; lastAt = Long.MIN_VALUE / 2 }
    }
}
