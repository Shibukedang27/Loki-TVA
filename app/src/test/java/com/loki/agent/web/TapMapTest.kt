package com.loki.agent.web

import org.junit.Assert.assertEquals
import org.junit.Test

class TapMapTest {
    /** Nothing Phone 2: 412 css px at DPR 2.625 = 1081 px; the page's numbers already fit, so they're kept. */
    @Test fun matchingDensityKeepsThePoint() = assertEquals(500f to 900f, TapMap.map(500, 900, 1081, 412.0, 1.0, 2.625))

    /** The page thinks DPR 2.625 but the hidden view is laid out at density 2.0 (824 px wide): scale down. */
    @Test fun mismatchedDensityRescales() {
        val (x, y) = TapMap.map(1050, 2100, 824, 412.0, 1.0, 2.625)
        assertEquals(800f, x, 1f); assertEquals(1600f, y, 1f)
    }

    /** Pinch-zoomed page (scale 1.5): the zoom is part of the expected width, so nothing changes when it fits. */
    @Test fun zoomIsAccountedFor() = assertEquals(300f to 300f, TapMap.map(300, 300, 1081, 274.67, 1.5, 2.625))

    /** Unknown numbers (no JS answer, or a view with no size yet): pass through. */
    @Test fun unknownPassesThrough() = assertEquals(10f to 20f, TapMap.map(10, 20, 0, 0.0, 1.0, 0.0))
}
