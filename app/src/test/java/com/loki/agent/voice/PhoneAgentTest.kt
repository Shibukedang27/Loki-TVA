package com.loki.agent.voice

import com.loki.agent.voice.PhoneSafety.Level
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneAgentTest {
    @Test fun safetyLevels() {
        for (l in listOf("Pay ₹459", "Place order", "PROCEED TO PAY", "Book ride", "Confirm booking", "Buy now", "Request Uber Go", "Slide to pay",
            "Add money to wallet", "Pay via UPI", "Checkout", "₹ 214", "Rs. 89", "Subscribe to Premium", "Buy 300 Minecoins", "Confirm order"))
            assertEquals(l, Level.NEVER, PhoneSafety.tap(l))
        for (l in listOf("Send", "Post", "Delete chat", "Call", "Install", "Add to cart", "Share", "Allow", "Log out"))
            assertEquals(l, Level.ASK, PhoneSafety.tap(l))
        for (l in listOf("Search", "Home", "Shorts", "Bookmarks", "Library", "Next", "Facebook", "Settings", "Playlist"))
            assertEquals(l, Level.OK, PhoneSafety.tap(l))
    }

    @Test fun typingSafety() {
        assertEquals(Level.NEVER, PhoneSafety.type(UiNode(1, "", false, editable = true, password = true), "hunter2"))
        assertEquals(Level.NEVER, PhoneSafety.type(UiNode(1, "Enter OTP", false, editable = true), "hello"))
        assertEquals(Level.NEVER, PhoneSafety.type(UiNode(1, "Search", false, editable = true), "482913"))
        assertEquals(Level.NEVER, PhoneSafety.type(null, "4111 1111 1111 1111"))
        assertEquals(Level.OK, PhoneSafety.type(UiNode(1, "Search", false, editable = true), "lofi beats 2026"))
    }

    @Test fun parsesActions() {
        assertEquals(AgentStep.Tap(4), PhoneAgent.parse("""Sure: {"action":"tap","id":4}"""))
        assertEquals(AgentStep.Type(2, "lofi"), PhoneAgent.parse("""{"action":"type","id":2,"text":"lofi"}"""))
        assertEquals(AgentStep.Scroll(false), PhoneAgent.parse("""{"action":"scroll","dir":"up"}"""))
        assertEquals(AgentStep.TapXY(0.5f, 0.25f, "Play"), PhoneAgent.parse("""{"action":"tap_xy","x":0.5,"y":0.25,"label":"Play"}"""))
        assertEquals(null, PhoneAgent.parse("""{"action":"tap_xy","x":540,"y":900}"""))
        assertEquals(null, PhoneAgent.parse("no json here"))
        assertEquals(AgentStep.Done("Playing it."), PhoneAgent.parse("""{"action":"done","say":"Playing it."}"""))
    }

    /** A pretend phone: screens change when things are tapped. */
    private class FakePhone(var screens: MutableMap<String, Snapshot>, var cur: String, val answers: ArrayDeque<String>, val vision: ArrayDeque<String> = ArrayDeque()) : PhoneIo {
        val taps = mutableListOf<String>(); val typed = mutableListOf<String>(); val asked = mutableListOf<String>()
        var yes = true; var stopAfter = Int.MAX_VALUE; var nav: (String) -> String? = { null }
        var lookCalls = 0
        override fun snapshot() = screens[cur]
        override fun tap(id: Int): Boolean { val l = screens[cur]!!.nodes.first { it.id == id }.label; taps += l; nav(l)?.let { cur = it }; return true }
        override fun tapXY(x: Float, y: Float): Boolean { taps += "xy"; return true }
        override fun type(id: Int, text: String): Boolean { typed += text; return true }
        override fun scroll(down: Boolean) = true
        override fun back() = true
        override fun home() = true
        override fun open(app: String): Boolean { cur = app; return true }
        override fun pause(ms: Long) {}
        override fun think(prompt: String) = answers.removeFirstOrNull()
        override fun look(prompt: String): String? { lookCalls++; return vision.removeFirstOrNull() }
        override fun confirm(question: String): Boolean { asked += question; return yes }
        override fun say(text: String) {}
        override fun stopRequested() = --stopAfter < 0
    }

    private val yt = Snapshot("com.google.android.youtube", listOf(UiNode(1, "Search", true), UiNode(2, "Home", true), UiNode(3, "Shorts", true), UiNode(4, "", false, editable = true, hint = "Search YouTube")))
    private val cart = Snapshot("in.swiggy.android", listOf(UiNode(1, "Farmhouse Pizza", false), UiNode(2, "Add to cart", true), UiNode(3, "Proceed to Pay ₹459", true), UiNode(4, "Back", true)))

    @Test fun completesASimpleTask() {
        val ph = FakePhone(mutableMapOf("youtube" to yt), "home", ArrayDeque(listOf(
            """{"action":"tap","id":1}""", """{"action":"type","id":4,"text":"lofi beats"}""", """{"action":"done","say":"Searched lofi beats."}""")))
        ph.screens["home"] = yt
        val r = PhoneAgent(ph).run("search lofi beats on youtube")
        assertTrue(r.ok); assertEquals("Searched lofi beats.", r.say)
        assertEquals(listOf("Search"), ph.taps); assertEquals(listOf("lofi beats"), ph.typed)
        assertTrue(ph.asked.isEmpty())
    }

    @Test fun neverTapsPay() {
        val ph = FakePhone(mutableMapOf("s" to cart), "s", ArrayDeque(listOf("""{"action":"tap","id":3}""")))
        ph.yes = true   // even a yes can't unlock paying
        val r = PhoneAgent(ph).run("order the pizza")
        assertFalse(r.ok); assertEquals(Speakable.CANT_PAY, r.say)
        assertTrue(ph.taps.isEmpty())
    }

    @Test fun asksBeforeAddToCartAndRespectsNo() {
        val ph = FakePhone(mutableMapOf("s" to cart), "s", ArrayDeque(listOf("""{"action":"tap","id":2}""", """{"action":"done","say":"Left it."}""")))
        ph.yes = false
        val r = PhoneAgent(ph).run("add pizza")
        assertTrue(r.ok); assertTrue(ph.taps.isEmpty()); assertEquals(1, ph.asked.size)
        assertTrue(r.log.any { it.contains("said no") })
    }

    @Test fun unlabelledNodeTapNeedsYes() {
        val scr = Snapshot("x", listOf(UiNode(1, "", true), UiNode(2, "Home", true), UiNode(3, "Search", true), UiNode(4, "Library", true)))
        val ph = FakePhone(mutableMapOf("s" to scr), "s", ArrayDeque(listOf("""{"action":"tap","id":1}""", """{"action":"done","say":"ok"}""")))
        ph.yes = false
        PhoneAgent(ph).run("tap the icon")
        assertTrue(ph.taps.isEmpty()); assertEquals(1, ph.asked.size)
    }

    @Test fun visionFallbackWhenTreeIsEmptyAndUnlabelledTapNeedsYes() {
        val game = Snapshot("com.mojang.minecraftpe", listOf(UiNode(1, "", false)))
        val ph = FakePhone(mutableMapOf("g" to game), "g", ArrayDeque(), ArrayDeque(listOf("""{"action":"tap_xy","x":0.5,"y":0.5,"label":""}""", """{"action":"done","say":"Tapped play."}""")))
        ph.yes = true
        val r = PhoneAgent(ph).run("tap play")
        assertTrue(r.ok); assertEquals(2, ph.lookCalls); assertEquals(listOf("xy"), ph.taps); assertEquals(1, ph.asked.size)
        val ph2 = FakePhone(mutableMapOf("g" to game), "g", ArrayDeque(), ArrayDeque(listOf("""{"action":"tap_xy","x":0.8,"y":0.9,"label":"Buy 300 Minecoins"}""")))
        assertFalse(PhoneAgent(ph2).run("get coins").ok); assertTrue(ph2.taps.isEmpty())
    }

    @Test fun refusesOtpAndStopsOnStopWordAndStepCap() {
        val otp = Snapshot("x", listOf(UiNode(1, "Enter OTP", false, editable = true), UiNode(2, "Verify", true), UiNode(3, "Resend", true)))
        val ph = FakePhone(mutableMapOf("o" to otp), "o", ArrayDeque(listOf("""{"action":"type","id":1,"text":"482913"}""")))
        assertFalse(PhoneAgent(ph).run("log in").ok); assertTrue(ph.typed.isEmpty())
        val ph2 = FakePhone(mutableMapOf("y" to yt), "y", ArrayDeque(List(20) { """{"action":"scroll","dir":"down"}""" }))
        ph2.stopAfter = 2
        val r2 = PhoneAgent(ph2).run("scroll forever")
        assertEquals(Speakable.STOPPED, r2.say); assertEquals(2, r2.steps)
        val ph3 = FakePhone(mutableMapOf("y" to yt), "y", ArrayDeque(List(20) { """{"action":"scroll","dir":"down"}""" }))
        val r3 = PhoneAgent(ph3, maxSteps = 5).run("scroll forever")
        assertFalse(r3.ok); assertEquals(5, r3.steps)
        val ph4 = FakePhone(mutableMapOf("y" to yt), "y", ArrayDeque(listOf("hmm", "uh", "idk")))
        assertFalse(PhoneAgent(ph4).run("x").ok)
    }
}

class AppNamesTest {
    private val apps = listOf("YouTube" to "com.google.android.youtube", "YouTube Music" to "com.google.android.apps.youtube.music",
        "Maps" to "com.google.android.apps.maps", "Instagram" to "com.instagram.android", "Google Play Store" to "com.android.vending", "Settings" to "com.android.settings")
    @Test fun matches() {
        org.junit.Assert.assertEquals("com.google.android.youtube", AppNames.best("youtube", apps)?.second)
        org.junit.Assert.assertEquals("com.google.android.youtube", AppNames.best("you tube", apps)?.second)
        org.junit.Assert.assertEquals("com.google.android.apps.youtube.music", AppNames.best("youtube music", apps)?.second)
        org.junit.Assert.assertEquals("com.instagram.android", AppNames.best("insta", apps)?.second)
        org.junit.Assert.assertEquals("com.android.vending", AppNames.best("play store", apps)?.second)
        org.junit.Assert.assertEquals(null, AppNames.best("snapchat", apps))
    }
}
