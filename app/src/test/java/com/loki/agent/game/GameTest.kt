package com.loki.agent.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameTest {
    @Test fun parsesVisionActions() {
        val s = GameActionParser.parse("""Sure! {"note":"collecting","actions":[{"type":"tap","x":0.5,"y":0.8,"label":"collect gold"},
            {"type":"swipe","x1":0.5,"y1":0.7,"x2":0.5,"y2":0.3,"ms":400},{"type":"hold","x":50,"y":50,"ms":99999},{"type":"wait","ms":1}]}""")!!
        assertEquals("collecting", s.note)
        assertEquals(4, s.actions.size)
        assertEquals(GameAction.Tap(0.5f, 0.8f, "collect gold"), s.actions[0])
        assertEquals(GameAction.Hold(0.5f, 0.5f, GameActionParser.MAX_HOLD), s.actions[2])
        assertEquals(GameAction.Wait(100), s.actions[3])
    }

    @Test fun dropsBadAndSpendingActions() {
        val s = GameActionParser.parse("""{"actions":[{"type":"tap","x":1.7,"y":0.2},{"type":"tap","x":0.9,"y":0.1,"label":"Buy gems"},
            {"type":"tap","x":0.2,"y":0.2,"label":"Special offer ₹89"},{"type":"jump"},{"type":"tap","x":0.3},{"type":"tap","x":0.3,"y":0.3,"label":"shop"},
            {"type":"tap","x":0.3,"y":0.4,"label":"train archers"}]}""")!!
        assertEquals(listOf<GameAction>(GameAction.Tap(0.3f, 0.4f, "train archers")), s.actions)
        assertEquals(6, s.dropped)
    }

    @Test fun capsActionsAndStopsAtStop() {
        val many = (1..10).joinToString(",") { """{"type":"tap","x":0.1,"y":0.1}""" }
        assertEquals(GameActionParser.MAX_ACTIONS, GameActionParser.parse("""{"actions":[$many]}""")!!.actions.size)
        val st = GameActionParser.parse("""{"actions":[{"type":"stop","reason":"login screen"},{"type":"tap","x":0.1,"y":0.1}]}""")!!
        assertEquals(listOf<GameAction>(GameAction.Stop("login screen")), st.actions)
        assertNull(GameActionParser.parse("no json here"))
    }

    @Test fun scriptsStayOnScreenAndNeverSpend() {
        for (g in Game.entries) for (i in 0 until 12) for (a in GameScripts.step(g, i).actions) {
            assertFalse(GameActionParser.isSpend(a.caption()))
            when (a) {
                is GameAction.Tap -> assertTrue(a.x in 0f..1f && a.y in 0f..1f)
                is GameAction.Swipe -> assertTrue(listOf(a.x1, a.y1, a.x2, a.y2).all { it in 0f..1f })
                is GameAction.Hold -> assertTrue(a.x in 0f..1f && a.ms <= GameActionParser.MAX_HOLD)
                else -> {}
            }
        }
        assertEquals(Game.COC, Game.find("Clash of Clans"))
        assertEquals(Game.MINECRAFT, Game.find("mc"))
        assertTrue(GameActionParser.prompt(Game.COC, "farm").contains("Never tap anything that spends"))
    }

    @Test fun autoEditDropsIdleAndRampsCalmParts() {
        // 10s busy, 20s idle, 10s calm, 5s busy
        val act = List(10) { 0.5f } + List(20) { 0.01f } + List(10) { 0.1f } + List(5) { 0.6f }
        val p = AutoEdit.plan(act, listOf(Caption(2_000, "collect gold"), Caption(15_000, "idle"), Caption(32_000, "train")), EditConfig(minMs = 0))
        assertEquals(listOf(Clip(0, 10_000, 1f), Clip(30_000, 40_000, 2f), Clip(40_000, 45_000, 1f)), p.clips)
        assertEquals(20_000, p.outMs)
        assertEquals(listOf(Caption(2_000, "collect gold"), Caption(11_000, "train")), p.captions)
        assertEquals(1080 to 1920, p.width to p.height)
    }

    @Test fun autoEditFitsTheMaxLength() {
        val act = List(600) { i -> if (i in 300..330) 0.9f else 0.3f }   // 10 min with one busy bit
        val cfg = EditConfig()
        val p = AutoEdit.plan(act, emptyList(), cfg)
        assertTrue(p.outMs in 1..cfg.maxMs)
        assertTrue("busiest part kept", p.clips.any { it.startMs <= 305_000 && it.endMs >= 310_000 })
        assertTrue(p.clips.zipWithNext().all { (a, b) -> a.endMs <= b.startMs })
    }

    @Test fun autoEditKeepsShortPausesAndHandlesEmpty() {
        val p = AutoEdit.plan(listOf(0.5f, 0.0f, 0.5f), emptyList())
        assertEquals(listOf(Clip(0, 1000, 1f), Clip(1000, 2000, 2f), Clip(2000, 3000, 1f)), p.clips)
        assertFalse(AutoEdit.plan(emptyList(), emptyList()).ok)
        assertFalse(AutoEdit.plan(List(30) { 0f }, emptyList()).ok)
    }

    @Test fun frameDiff() {
        assertEquals(0f, AutoEdit.diff(IntArray(4) { 10 }, IntArray(4) { 12 }))
        assertEquals(0.5f, AutoEdit.diff(intArrayOf(0, 0, 0, 0), intArrayOf(0, 100, 0, 100)))
        assertEquals(10 * 60_000L, SessionConfig(Game.COC, minutes = 10).limitMs)
        assertEquals(60 * 60_000L, SessionConfig(Game.COC, minutes = 500).limitMs)
    }
}
