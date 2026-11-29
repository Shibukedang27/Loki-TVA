package com.loki.agent.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTest {
    @Test fun parsesSimpleCommands() {
        assertEquals(VoiceCmd.Open("youtube"), VoiceCommands.parse("hey loki open youtube"))
        assertEquals(VoiceCmd.Open("google maps"), VoiceCommands.parse("Open Google Maps app"))
        assertEquals(VoiceCmd.Scroll(true), VoiceCommands.parse("scroll down"))
        assertEquals(VoiceCmd.Scroll(false), VoiceCommands.parse("loki, scroll up"))
        assertEquals(VoiceCmd.Back, VoiceCommands.parse("go back"))
        assertEquals(VoiceCmd.Home, VoiceCommands.parse("go home"))
        assertEquals(VoiceCmd.Tap("subscribe"), VoiceCommands.parse("tap on the subscribe button"))
        assertEquals(VoiceCmd.Type("hello world"), VoiceCommands.parse("type hello world"))
        assertEquals(VoiceCmd.ReadScreen, VoiceCommands.parse("what's on the screen"))
        assertEquals(VoiceCmd.Stop, VoiceCommands.parse("loki stop"))
        assertEquals(VoiceCmd.Stop, VoiceCommands.parse("cancel"))
        assertNull(VoiceCommands.parse("hey loki"))
    }

    @Test fun multiStepGoesToAgentAndRestToChat() {
        assertTrue(VoiceCommands.parse("open youtube and search lofi beats") is VoiceCmd.Task)
        assertTrue(VoiceCommands.parse("search lofi on youtube") is VoiceCmd.Task)
        val c = VoiceCommands.parse("Hey Loki, remind me to call mom at 6")
        assertEquals(VoiceCmd.Chat("remind me to call mom at 6"), c)
        assertEquals(VoiceCmd.Chat("Lokesh is coming at 6"), VoiceCommands.parse("Lokesh is coming at 6"))
    }

    @Test fun yesNoStopWake() {
        for (y in listOf("yes", "Yeah go ahead", "do it", "haan")) assertTrue(y, VoiceCommands.isYes(y))
        for (n in listOf("no", "nope", "don't", "wait", "no yes")) assertFalse(n, VoiceCommands.isYes(n))
        assertTrue(VoiceCommands.isNo("no thanks"))
        assertTrue(VoiceCommands.heardWake("hey loki"))
        assertTrue(VoiceCommands.heardWake("okay loki open maps"))
        assertFalse(VoiceCommands.heardWake("lokesh"))
        assertFalse(VoiceCommands.isYes("okay"))
        assertTrue(VoiceCommands.wakeHit("[unk] hey low key")); assertFalse(VoiceCommands.wakeHit("[unk]"))
        assertTrue(VoiceCommands.busyStop("low key stop")); assertFalse(VoiceCommands.busyStop("it"))
        assertEquals(VoiceCmd.Open("maps"), VoiceCommands.parse("hey low key open maps"))
        assertTrue(VoiceCommands.grammarJson(VoiceCommands.WAKE_GRAMMAR).startsWith("[\"hey low key\""))
        assertFalse(VoiceCommands.inlineOk("on youtube")); assertTrue(VoiceCommands.inlineOk("open youtube"))
        assertTrue(VoiceCommands.inlineOk("what time is it")); assertFalse(VoiceCommands.inlineOk("[unk]"))
        assertTrue(VoiceCommands.isStop("stop"))
        assertFalse(VoiceCommands.isStop("stop the music on spotify and then play the next album please"))
    }

    @Test fun speakableStripsAndShortens() {
        assertEquals("Pizza is 459 rupees on Swiggy.", Speakable.of("**Pizza** is ₹459 on Swiggy."))
        assertEquals("See a link", Speakable.of("See https://x.com/abc"))
        val long = (1..40).joinToString(" ") { "Sentence number $it is here." }
        val s = Speakable.of(long)
        assertTrue(s.length < 320); assertTrue(s.endsWith("More's on screen."))
        assertFalse(Speakable.of("- one\n- two").contains("-"))
    }

    @Test fun batteryPolicy() {
        val cfg = VoicePolicy.Cfg(enabled = true, onlyCharging = false, minBattery = 20)
        assertNull(VoicePolicy.pause(cfg, 80, charging = false, powerSave = false))
        assertEquals("off", VoicePolicy.pause(cfg.copy(enabled = false), 80, true, false))
        assertTrue(VoicePolicy.pause(cfg, 15, false, false)!!.contains("20%"))
        assertNull(VoicePolicy.pause(cfg, 15, true, false))
        assertTrue(VoicePolicy.pause(cfg, 60, false, true)!!.contains("saver"))
        assertEquals("only while charging", VoicePolicy.pause(cfg.copy(onlyCharging = true), 90, false, false))
        assertNull(VoicePolicy.pause(cfg.copy(onlyCharging = true), 90, true, false))
    }
}
