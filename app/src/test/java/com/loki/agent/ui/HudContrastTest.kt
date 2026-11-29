package com.loki.agent.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.loki.agent.ui.hud.Hud
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** WCAG AA needs 4.5:1 for normal text. Checks every text/background pair the HUD uses. */
class HudContrastTest {
    private fun ratio(a: Color, b: Color): Double {
        val l1 = a.luminance().toDouble(); val l2 = b.luminance().toDouble()
        return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
    }

    @Test fun textPairsPassAA() {
        val pairs = listOf(
            "user bubble" to (Hud.Black to Hud.Fg),
            "loki bubble" to (Hud.White to Hud.Panel),
            "body on black" to (Hud.Fg to Hud.Black),
            "muted on black" to (Hud.Muted to Hud.Black),
            "muted on panel" to (Hud.Muted to Hud.Panel),
            "soft on panel2" to (Hud.Soft to Hud.Panel2),
            "red text on black" to (Hud.RedText to Hud.Black),
            "red text on panel" to (Hud.RedText to Hud.Panel),
            "white on red button" to (Hud.White to Hud.Red),
            "nav selected" to (Hud.Black to Hud.Fg),
        )
        pairs.forEach { (name, p) -> val r = ratio(p.first, p.second); assertTrue("$name is ${"%.2f".format(r)}", r >= 4.5) }
    }

    @Test fun mainPairIsVeryHigh() {
        assertTrue(ratio(Hud.Black, Hud.Fg) > 15)
    }
}

class HomeTextTest {
    private fun d(jobs: Int, waiting: Int, next: String?) =
        HomeData(next, next?.let { 0L }, 1, 2, waiting, jobs, if (jobs > 0) "Pixelbyte Labs at 18:42" else null, 78, true, emptyList())

    @Test fun greetingUsesRealNumbers() {
        assertEquals("Standing by, boss. One job update came in: Pixelbyte Labs at 18:42.", homeGreeting(d(1, 0, "DBMS")))
        assertTrue(homeGreeting(d(3, 2, "x")).contains("3 job updates"))
        assertTrue(homeGreeting(d(0, 1, null)).contains("One pin is waiting"))
        assertTrue(homeGreeting(d(0, 0, null)).contains("Nothing else on the calendar"))
    }

    @Test fun tMinusFormat() {
        assertEquals("T-00:45", tMinus(45 * 60_000L))
        assertEquals("T-02:05", tMinus(125 * 60_000L))
        assertEquals("T-1D 2H", tMinus((26 * 60) * 60_000L))
        assertEquals("T-00:00", tMinus(-5))
    }

    @Test fun oldNotificationExtrasStillWork() {
        assertEquals(Tab.Pins to "", startTab("Pins"))
        assertEquals(Tab.Config to "Agenda", startTab("Agenda"))
        assertEquals(Tab.Home to "", startTab(null))
        assertEquals(Tab.Home to "", startTab("Nope"))
    }
}
