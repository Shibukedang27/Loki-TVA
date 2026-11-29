package com.loki.agent.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GameLoopTest {
    private class FakeIo(val answers: (Int) -> String?, var front: (Long) -> Boolean = { true }, val stopAt: Long = Long.MAX_VALUE) : GameIo {
        var t = 0L
        val done = mutableListOf<GameAction>()
        var frame = 0
        override fun now() = t
        override fun sleep(ms: Long) { t += ms }
        override fun thumb() = IntArray(16) { if (frame++ % 2 == 0) 0 else 100 }
        override fun vision(step: Int) = answers(step)
        override fun gameInFront() = front(t)
        override fun perform(a: GameAction): Boolean { done += a; t += 100; return true }
        override fun stopRequested() = t >= stopAt
    }

    @Test fun runsUntilTheTimeLimitWithTheScriptWhenVisionIsSilent() {
        val io = FakeIo({ null })
        val r = GameLoop(SessionConfig(Game.MINECRAFT, minutes = 1, stepEveryMs = 5_000), io).run()
        assertEquals("time limit", r.stopReason)
        assertEquals(0, r.visionSteps)
        assertEquals(12, r.steps)
        assertTrue(r.activity.size in 60..62)
        assertTrue(r.events.isNotEmpty())
    }

    @Test fun usesVisionAndStopsWhenTheModelSaysSo() {
        val io = FakeIo({ s -> if (s < 2) """{"note":"mining","actions":[{"type":"hold","x":0.6,"y":0.5,"ms":1000}]}""" else """{"actions":[{"type":"stop","reason":"login screen"}]}""" })
        val r = GameLoop(SessionConfig(Game.COC, minutes = 5), io).run()
        assertEquals("login screen", r.stopReason)
        assertEquals(3, r.visionSteps)
        assertEquals(2, io.done.size)
        assertEquals("mining", r.events.first().text)
    }

    @Test fun neverPerformsSpendingTapsFromTheModel() {
        val io = FakeIo({ """{"actions":[{"type":"tap","x":0.9,"y":0.1,"label":"buy gems"},{"type":"tap","x":0.3,"y":0.3,"label":"collect"}]}""" })
        GameLoop(SessionConfig(Game.COC, minutes = 1), io).run()
        assertTrue(io.done.none { it.caption().contains("gems") })
        assertTrue(io.done.isNotEmpty())
    }

    @Test fun stopButtonAndLeavingTheGame() {
        assertEquals("stopped", GameLoop(SessionConfig(Game.COC, minutes = 10), FakeIo({ null }, stopAt = 20_000)).run().stopReason)
        val away = FakeIo({ null }, front = { t -> t < 10_000 })
        val r = GameLoop(SessionConfig(Game.COC, minutes = 10), away).run()
        assertEquals("game left the screen", r.stopReason)
        assertTrue(away.t < 60_000)
    }

    @Test fun visionRequestShape() {
        val b = org.json.JSONObject(VisionClient.body("gemini-2.5-flash", "hi", "AAAA"))
        val c = b.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals("data:image/jpeg;base64,AAAA", c.getJSONObject(1).getJSONObject("image_url").getString("url"))
        assertEquals("ok", VisionClient.parse("""{"choices":[{"message":{"content":"ok"}}]}"""))
    }
}
