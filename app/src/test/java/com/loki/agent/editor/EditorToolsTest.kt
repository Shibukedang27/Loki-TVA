package com.loki.agent.editor

import com.loki.agent.brain.tools.Guard
import com.loki.agent.brain.tools.ToolCall
import com.loki.agent.brain.tools.ToolResult
import com.loki.agent.brain.tools.ToolRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeEditorEnv(dir: java.io.File) : EditorEnv {
    override val store = ProjectStore(dir)
    var transcript: Map<String, List<Word>>? = null
    val exported = mutableListOf<Project>()
    var exportResult = "Movies/Loki/loki-edit.mp4"
    override fun latestVideo(kind: String) = if (kind == "game") "/rec/game.mp4" to 300_000L else "/dcim/clip.mp4" to 20_000L
    override fun probe(path: String) = if (path.endsWith(".mp3") || path.endsWith(".mp4")) 90_000L else null
    override fun importFile(projectId: String, path: String) = null
    override fun transcribe(p: Project) = transcript?.let { t -> p.clips.associate { it.id to (t["*"] ?: emptyList()) } }
    override fun export(p: Project): String { exported += p; return exportResult }
}

class EditorToolsTest {
    private val dir = kotlin.io.path.createTempDirectory("ed").toFile()
    private val env = FakeEditorEnv(dir)
    private fun run(name: String, vararg a: Pair<String, String>): ToolResult {
        val r = EditorTools.run(ToolCall(name, mapOf(*a)), env)
        assertFalse("reply claims a final step: ${r.reply}", Guard.claimsFinal(r.reply))
        return r
    }

    @Test fun toolsAreRegistered() {
        assertTrue(EditorTools.NAMES.all { it in ToolRunner.ALL })
        assertFalse(EditorTools.run(ToolCall("video_projects", emptyMap()), null).ok)
    }

    @Test fun quickEditThenEditAndExport() {
        val r = run("video_quick_edit", "source" to "latest_game", "seconds" to "30", "aspect" to "9:16")
        assertTrue(r.reply, r.ok)
        val p = env.store.find("latest")!!
        assertEquals("/rec/game.mp4", p.clips[0].src)
        assertEquals(30_000L, Timeline.totalMs(p))
        assertTrue(run("video_edit", "op" to "filter", "value" to "vivid").ok)
        assertTrue(env.store.find("latest")!!.clips.all { it.filter == Filter.VIVID })
        assertTrue(run("video_edit", "op" to "speed", "value" to "2x", "clip" to "1").ok)
        assertEquals(2f, env.store.find("latest")!!.clips[0].speed)
        assertTrue(run("video_edit", "op" to "title", "value" to "Day 4").ok)
        assertTrue(run("video_edit", "op" to "transition", "value" to "fade").ok)
        assertFalse(run("video_edit", "op" to "filter", "value" to "rainbow").ok)
        assertFalse(run("video_edit", "op" to "music", "value" to "song").ok)
        assertTrue(run("video_edit", "op" to "music", "value" to "/music/song.mp3").ok)
        val e = run("video_export", "quality" to "1080", "fps" to "60")
        assertTrue(e.reply, e.ok)
        assertEquals(60, env.exported.single().fps)
        assertTrue(e.reply.contains("1080x1920"))
        assertTrue(run("video_projects").lines.isNotEmpty())
    }

    @Test fun captionsNeedTheModel() {
        run("video_new", "source" to "latest", "name" to "Talk")
        assertFalse(run("video_captions", "project" to "Talk").ok)
        env.transcript = mapOf("*" to listOf(Word("hello", 1_000, 1_400), Word("there.", 1_500, 1_900)))
        val r = run("video_captions", "project" to "Talk")
        assertTrue(r.reply, r.ok)
        assertEquals(1, env.store.find("Talk")!!.texts.count { it.style == TextStyle.CAPTION })
    }

    @Test fun exportFailureAndMissingProject() {
        assertFalse(run("video_export", "project" to "nope").ok)
        run("video_new", "source" to "latest")
        env.exportResult = "!the phone ran out of space"
        val r = run("video_export")
        assertFalse(r.ok); assertTrue(r.reply.contains("ran out of space"))
    }
}
