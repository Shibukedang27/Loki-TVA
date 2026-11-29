package com.loki.agent.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.abs

class EditorCoreTest {
    private fun clip(id: String, len: Long = 10_000) = Clip(id, "/v/$id.mp4", len)
    private fun proj(vararg c: Clip) = Project("p1", "Test", clips = c.toList())

    @Test fun totalAndStartsFollowSpeed() {
        val p = proj(clip("a"), clip("b").copy(speed = 2f), clip("c", 4_000).copy(inMs = 1_000, outMs = 3_000))
        assertEquals(10_000 + 5_000 + 2_000, Timeline.totalMs(p))
        assertEquals(listOf(0L, 10_000L, 15_000L), Timeline.starts(p))
        assertEquals(1 to 2_000L, Timeline.locate(p, 12_000))
        assertNull(Timeline.locate(p, 17_000))
    }

    @Test fun rampIsSteppedAndShorterWhenFaster() {
        val c = clip("a").copy(ramp = RampPreset.MONTAGE.points(10_000))
        val segs = Timeline.segments(c)
        assertTrue(segs.size > 5)
        assertEquals(10_000L, segs.last().srcEnd)
        assertTrue(Timeline.clipOutMs(c) < 10_000)
        assertTrue(Timeline.clipOutMs(clip("b").copy(ramp = RampPreset.HERO.points(10_000))) > 10_000)
        // out -> src -> out round trip
        for (t in listOf(0L, 1_234L, 3_000L, Timeline.clipOutMs(c) - 1)) assertTrue(abs(Timeline.srcToOut(c, Timeline.outToSrc(c, t)) - t) <= 2)
    }

    @Test fun splitKeepsLengthAndMovesRampAndKeys() {
        val p = proj(clip("a").copy(keys = listOf(Key(1_000, scale = 1.2f), Key(8_000, scale = 2f))), clip("b"))
        val q = Ops.split(p, 4_000)
        assertEquals(3, q.clips.size)
        assertEquals(Timeline.totalMs(p), Timeline.totalMs(q))
        assertEquals(4_000L, q.clips[0].outMs); assertEquals(4_000L, q.clips[1].inMs)
        assertEquals(listOf(1_000L), q.clips[0].keys.map { it.t })
        assertEquals(listOf(4_000L), q.clips[1].keys.map { it.t })
        assertEquals(p, Ops.split(p, 50))          // too close to the start
        assertEquals(p, Ops.split(p, 9_950))       // too close to the end
    }

    @Test fun trimStaysInsideFileAndMinLength() {
        val p = proj(clip("a"))
        val q = Ops.trim(p, "a", -500, 99_999)
        assertEquals(0L, q.clips[0].inMs); assertEquals(10_000L, q.clips[0].outMs)
        val r = Ops.trim(p, "a", 9_990, 9_995)
        assertTrue(r.clips[0].srcLenMs >= Timeline.MIN_CLIP_MS)
        assertTrue(r.clips[0].outMs <= 10_000)
    }

    @Test fun moveSpeedAndClamps() {
        val p = proj(clip("a"), clip("b"), clip("c"))
        assertEquals(listOf("c", "a", "b"), Ops.move(p, "c", 0).clips.map { it.id })
        assertEquals(listOf("b", "c", "a"), Ops.move(p, "a", 99).clips.map { it.id })
        assertEquals(Timeline.MAX_SPEED, Ops.speed(p, "a", 100f).clips[0].speed)
        val ramped = Ops.ramp(p, "a", RampPreset.BUILD)
        assertTrue(Ops.speed(ramped, "a", 1.5f).clips[0].ramp.isEmpty())
        assertEquals(p, Ops.crop(p, "a", CropRect(0.5f, 0f, 0.52f, 1f)))  // too thin
        assertEquals(60, Ops.export(p, 1080, 60).fps); assertEquals(720, Ops.export(p, 480, 24).height)
    }

    @Test fun undoRedo() {
        val e = Editor(proj(clip("a"), clip("b")), limit = 3)
        assertFalse(e.apply("nothing") { it })
        assertTrue(e.apply("speed") { Ops.speed(it, "a", 2f) })
        assertTrue(e.apply("split") { Ops.split(it, 1_000) })
        assertEquals(3, e.project.clips.size)
        assertEquals("split", e.undo()); assertEquals(2, e.project.clips.size)
        assertEquals("speed", e.undo()); assertEquals(1f, e.project.clips[0].speed)
        assertNull(e.undo())
        assertEquals("speed", e.redo()); assertEquals(2f, e.project.clips[0].speed)
        e.apply("aspect") { Ops.aspect(it, Aspect.R1_1) }
        assertNull(e.redo())  // a new edit clears redo
        repeat(5) { i -> e.apply("v$i") { Ops.volume(it, "b", 0.1f * (i + 1)) } }
        var n = 0; while (e.undo() != null) n++
        assertEquals(3, n)   // limit
    }

    @Test fun codecRoundTripAndOldFiles() {
        val p = Project("p9", "Round trip", Aspect.R16_9, 720, 60,
            clips = listOf(clip("a").copy(speed = 1.5f, ramp = RampPreset.HERO.points(10_000), filter = Filter.NOIR, filterAmount = 0.5f,
                lut = "/l.cube", crop = CropRect(0.1f, 0.1f, 0.9f, 0.9f), keys = listOf(Key(0, 0.1f, -0.2f, 1.3f, 5f)), transition = Transition.WHITE, mute = true)),
            texts = listOf(TextItem("t1", "Hi \"there\"", 0, 1_000, style = TextStyle.TITLE, keys = listOf(Key(500, y = 0.3f)))),
            overlays = listOf(Overlay("o1", "/i.png", false, 0, 2_000)),
            audio = listOf(AudioItem("m1", "/m.mp3", 60_000, duck = false)), duckTo = 0.4f, created = 5, updated = 6)
        assertEquals(p, ProjectCodec.decode(ProjectCodec.encode(p)))
        val old = ProjectCodec.decode("""{"id":"x","name":"Old","clips":[{"id":"c","src":"/a.mp4","srcDur":5000}]}""")
        assertEquals(Aspect.R9_16, old.aspect); assertEquals(5_000L, old.clips[0].outMs); assertEquals(1f, old.clips[0].speed)
    }

    @Test fun captionsGroupAndPlaceWithSpeed() {
        val words = "so this is the clutch moment. watch the left side".split(' ').mapIndexed { i, w -> Word(w, 1_000L + i * 300, 1_000L + i * 300 + 250) }
        val lines = Captions.lines(words)
        assertEquals("so this is the clutch moment.", lines[0].text)
        assertTrue(lines.all { it.text.length <= Captions.MAX_CHARS })
        val p = proj(clip("a").copy(inMs = 500, speed = 2f))
        val placed = Captions.place(p, mapOf("a" to words))
        assertEquals(250L, placed[0].startMs)  // (1000-500)/2
        assertTrue(placed.all { it.style == TextStyle.CAPTION })
        val w = Captions.fromVosk("""{"result":[{"conf":1.0,"word":"hello","start":1.5,"end":1.9}],"text":"hello"}""", 10_000)
        assertEquals(listOf(Word("hello", 11_500, 11_900)), w)
        assertTrue(Captions.fromVosk("garbage").isEmpty())
        // captions replace old captions, keep titles
        val withTitle = Ops.addText(p, TextItem("t", "Title", 0, 1000, style = TextStyle.TITLE))
        val twice = Ops.captions(Ops.captions(withTitle, placed), placed.take(1))
        assertEquals(2, twice.texts.size)
    }

    @Test fun duckingDropsUnderSpeechOnly() {
        val a = AudioItem("m", "/m.mp3", 120_000, volume = 0.8f)
        val segs = Timeline.duckSegments(a, listOf(2_000L..4_000L, 4_100L..5_000L, 9_000L..9_500L), 0.25f, 12_000)
        assertEquals(0L, segs.first().first); assertEquals(12_000L, segs.last().second)
        val ducked = segs.filter { it.third < 0.8f }
        assertEquals(2, ducked.size)                 // the two close ranges merge
        assertEquals(1_850L, ducked[0].first); assertEquals(5_150L, ducked[0].second)
        assertEquals(0.2f, ducked[0].third, 1e-4f)
        for (i in 1 until segs.size) assertEquals(segs[i - 1].second, segs[i].first)
        assertEquals(listOf(Triple(0L, 12_000L, 0.8f)), Timeline.duckSegments(a.copy(duck = false), listOf(1L..2_000L), 0.25f, 12_000))
        assertEquals(30_000L, Timeline.duckSegments(a.copy(loop = false, outMs = 30_000), emptyList(), 0.25f, 60_000).last().second)
    }

    @Test fun outputSizesAreEvenAndCapped() {
        assertEquals(1080 to 1920, Timeline.outputSize(Aspect.R9_16, 1080))
        assertEquals(1920 to 1080, Timeline.outputSize(Aspect.R16_9, 1080))
        assertEquals(1080 to 1080, Timeline.outputSize(Aspect.R1_1, 1080))
        assertEquals(720 to 1280, Timeline.outputSize(Aspect.R9_16, 720))
        val (w, h) = Timeline.outputSize(Aspect.R4_5, 1080)
        assertEquals(0, w % 2); assertEquals(0, h % 2); assertTrue(h <= 1920)
    }

    @Test fun keyframesEaseBetweenPoints() {
        val keys = listOf(Key(0, scale = 1f), Key(1_000, x = 0.5f, scale = 2f))
        assertEquals(1f, Timeline.keyAt(keys, -10).scale)
        assertEquals(2f, Timeline.keyAt(keys, 5_000).scale)
        assertEquals(1.5f, Timeline.keyAt(keys, 500).scale, 0.01f)
        assertTrue(Timeline.keyAt(keys, 100).scale < 1.1f)   // eased, not linear
        assertEquals(Key(0), Timeline.keyAt(emptyList(), 300).copy(t = 0))
    }

    @Test fun filtersAndTransitions() {
        val grey = Looks.apply(Looks.matrix(Filter.MONO), floatArrayOf(1f, 0f, 0f))
        assertEquals(grey[0], grey[1], 1e-4f); assertEquals(grey[1], grey[2], 1e-4f)
        assertTrue(Looks.matrix(Filter.NONE).contentEquals(Looks.identity()))
        val half = Looks.mix(Looks.matrix(Filter.MONO), 0.5f)
        val px = Looks.apply(half, floatArrayOf(1f, 0f, 0f))
        assertTrue(px[0] in grey[0]..1f)
        assertEquals(0f to 0f, Looks.transitionAt(Transition.FADE, 0, 400))
        assertEquals(1f to 0f, Looks.transitionAt(Transition.FADE, 400, 400))
        assertEquals(0f to 1f, Looks.transitionAt(Transition.WHITE, 0, 400))
        val white = Looks.apply(Looks.fade(Looks.identity(), 0f, 1f), floatArrayOf(0.2f, 0.3f, 0.4f))
        assertEquals(1f, white[0], 1e-4f)
        assertEquals(1.15f, Looks.zoomAt(0, 300), 1e-4f); assertEquals(1f, Looks.zoomAt(300, 300), 1e-4f)
    }

    @Test fun cubeLutParse() {
        val sb = StringBuilder("TITLE \"t\"\n# comment\nLUT_3D_SIZE 2\n")
        for (b in 0..1) for (g in 0..1) for (r in 0..1) sb.append("$r $g $b\n")   // red changes fastest
        val lut = CubeLut.parse(sb.toString())
        assertEquals(2, lut.size)
        val cube = lut.toArgbCube()
        assertEquals(0xFFFF0000.toInt(), cube[1][0][0]); assertEquals(0xFF00FF00.toInt(), cube[0][1][0]); assertEquals(0xFF0000FF.toInt(), cube[0][0][1])
        for (bad in listOf("LUT_1D_SIZE 4\n0 0 0", "LUT_3D_SIZE 2\n0 0 0", "LUT_3D_SIZE 99\n")) try { CubeLut.parse(bad); fail(bad) } catch (e: IllegalArgumentException) { }
    }

    @Test fun storeSaveLoadFindDuplicate() {
        val dir = kotlin.io.path.createTempDirectory("proj").toFile()
        var now = 1_000L
        val s = ProjectStore(dir) { now++ }
        val a = s.create("Valorant clutch")
        val b = s.save(Ops.addClip(s.create("Second"), clip("x")))
        assertEquals(b.id, s.find("latest")!!.id)
        assertEquals(a.id, s.find("valorant")!!.id)
        assertEquals(a.id, s.find(a.id)!!.id)
        java.io.File(dir, "broken").apply { mkdirs(); java.io.File(this, "project.json").writeText("{nope") }
        assertEquals(2, s.all().size)
        val d = s.duplicate(b.id)!!
        assertNotEquals(b.id, d.id); assertEquals(1, d.clips.size)
        s.delete(a.id); assertNull(s.load(a.id))
        dir.deleteRecursively()
    }

    @Test fun autoProjectFromPlanAndQuick() {
        val plan = com.loki.agent.game.EditPlan(listOf(com.loki.agent.game.Clip(0, 5_000, 1f), com.loki.agent.game.Clip(20_000, 30_000, 2f)),
            listOf(com.loki.agent.game.Caption(1_000, "mined iron"), com.loki.agent.game.Caption(6_000, "found a cave")), "Day 3", 1080, 1920)
        val p = AutoProject.fromPlan(Project("p", "g"), "/g.mp4", 60_000, plan)
        assertEquals(2, p.clips.size); assertEquals(10_000L, Timeline.totalMs(p))
        assertEquals(Aspect.R9_16, p.aspect)
        assertEquals(3, p.texts.size); assertEquals(TextStyle.TITLE, p.texts[0].style)
        val q = AutoProject.quick(Project("q", "q"), "/long.mp4", 600_000, 30_000, 6)
        assertEquals(6, q.clips.size); assertEquals(30_000L, Timeline.totalMs(q))
        assertTrue(q.clips.zipWithNext().all { (x, y) -> x.outMs <= y.inMs })
        assertEquals(1, AutoProject.quick(Project("s", "s"), "/s.mp4", 20_000).clips.size)
    }
}

class ExportPlanTest {
    private fun clip(id: String, len: Long = 10_000) = Clip(id, "/v/$id.mp4", len)

    @Test fun constantClipsAreOnePieceEach() {
        val p = Project("p", "x", clips = listOf(clip("a").copy(inMs = 1_000, outMs = 5_000), clip("b").copy(speed = 2f)))
        val ps = ExportPlan.pieces(p)
        assertEquals(2, ps.size)
        assertEquals(Piece(0, 1_000, 5_000, 1f, 0, 0), ps[0])
        assertEquals(4_000L, ps[1].timelineAt)
        assertEquals(Timeline.totalMs(p), ExportPlan.outMs(p))
    }

    @Test fun rampsBecomeAFewPiecesCoveringTheClip() {
        val c = clip("a").copy(ramp = RampPreset.MONTAGE.points(10_000))
        val p = Project("p", "x", clips = listOf(c))
        val ps = ExportPlan.pieces(p)
        assertTrue(ps.size in 3..30)
        assertEquals(0L, ps.first().srcFrom); assertEquals(10_000L, ps.last().srcTo)
        for (i in 1 until ps.size) { assertEquals(ps[i - 1].srcTo, ps[i].srcFrom); assertEquals(ps[i - 1].clipOutAt + ps[i - 1].outMs, ps[i].clipOutAt) }
        assertTrue(abs(ExportPlan.outMs(p) - Timeline.totalMs(p)) < Timeline.totalMs(p) / 20)
    }

    @Test fun musicEnvelopeAndLooping() {
        val a = AudioItem("m", "/m.mp3", 10_000, startMs = 2_000, volume = 1f, fadeMs = 800)
        val env = ExportPlan.envelope(a, listOf(10_000L..12_000L), 0.25f, 30_000)
        assertEquals(Triple(0L, 2_000L, 0f), env.first())
        assertEquals(30_000L, env.last().second)
        for (i in 1 until env.size) assertEquals(env[i - 1].second, env[i].first)
        assertTrue(env[1].third < 1f)                         // fading in
        assertTrue(env.any { it.third == 1f })
        assertTrue(env.any { abs(it.third - 0.25f) < 1e-4f })  // ducked
        assertTrue(env.last().third < 1f)                     // fading out
        val pcs = ExportPlan.music(a, emptyList(), 0.25f, 30_000)
        assertEquals(30_000L, pcs.sumOf { it.fileTo - it.fileFrom })
        assertTrue(pcs.all { it.fileFrom >= 0 && it.fileTo <= 10_000 && it.fileTo > it.fileFrom })
        val once = ExportPlan.music(a.copy(loop = false, startMs = 0), emptyList(), 0.25f, 30_000)
        assertEquals(10_000L, once.sumOf { it.fileTo - it.fileFrom })
    }
}
