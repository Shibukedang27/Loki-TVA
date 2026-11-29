package com.loki.agent.editor

import com.loki.agent.brain.tools.ToolCall
import com.loki.agent.brain.tools.ToolResult

/** What the editor tools need from the phone. The real one uses Media3 and Vosk; tests use a fake. */
interface EditorEnv {
    val store: ProjectStore
    /** Latest file in Movies/Loki or the latest game recording, as a path, with its length in ms. */
    fun latestVideo(kind: String): Pair<String, Long>?
    /** Length of a video file in ms, null if it can't be read. */
    fun probe(path: String): Long?
    /** Copies a file into the project's media folder and returns the new path. */
    fun importFile(projectId: String, path: String): String?
    /** Recognised words per clip id. Null when speech recognition isn't set up. */
    fun transcribe(p: Project): Map<String, List<Word>>?
    /** Renders to Movies/Loki. Returns the saved name or "!reason". Blocking. */
    fun export(p: Project): String
}

/** Video tools for chat and bots. Everything goes through Ops, so the same rules as the editor screen apply. */
object EditorTools {
    val NAMES = listOf("video_projects", "video_new", "video_quick_edit", "video_edit", "video_captions", "video_export")

    val SPEC = """
        |video_projects()  - list video projects
        |video_new(name, source: latest/latest_game/path, aspect: 9:16/1:1/16:9/4:5)
        |video_quick_edit(source: latest/latest_game/path, seconds, aspect)  - cut a short from a long video
        |video_edit(project, op: aspect/filter/speed/ramp/transition/text/title/music/duck/volume, value, clip)  - clip = 1-based number, empty = all
        |video_captions(project)  - on-device speech to text, adds captions
        |video_export(project, quality: 720/1080, fps: 30/60)  - saves to Movies/Loki
    """.trimMargin()

    fun run(call: ToolCall, env: EditorEnv?): ToolResult {
        if (env == null) return ToolResult(false, "NOT AVAILABLE · editor", "The video editor isn't available here.")
        return try {
            when (call.name) {
                "video_projects" -> projects(env)
                "video_new" -> new(call, env, quick = false)
                "video_quick_edit" -> new(call, env, quick = true)
                "video_edit" -> edit(call, env)
                "video_captions" -> captions(call, env)
                "video_export" -> export(call, env)
                else -> ToolResult(false, "NOT AVAILABLE · ${call.name}", "No such video tool.")
            }
        } catch (e: Exception) {
            ToolResult(false, "FAILED · ${e.javaClass.simpleName}", "That edit failed (${e.javaClass.simpleName}). The project wasn't changed.")
        }
    }

    private fun find(call: ToolCall, env: EditorEnv): Project? = env.store.find(call.args["project"] ?: "latest")
    private fun noProject() = ToolResult(false, "NO PROJECT", "I couldn't find that video project. Say video_projects to see them.")
    private fun dur(ms: Long) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)

    private fun projects(env: EditorEnv): ToolResult {
        val all = env.store.all()
        if (all.isEmpty()) return ToolResult(true, "OK · 0 projects", "No video projects yet.")
        return ToolResult(true, "OK · ${all.size} projects", "Your video projects, newest first:",
            lines = all.take(8).map { "${it.name} · ${it.aspect.label} · ${it.clips.size} clips · ${dur(Timeline.totalMs(it))}" })
    }

    private fun source(env: EditorEnv, s: String?): Pair<String, Long>? {
        val k = s?.trim().orEmpty()
        return when {
            k.isEmpty() || k.equals("latest", true) -> env.latestVideo("any")
            k.equals("latest_game", true) || k.contains("game", true) -> env.latestVideo("game")
            k.startsWith("/") || k.startsWith("content://") -> env.probe(k)?.let { k to it }
            else -> null
        }
    }

    private fun new(call: ToolCall, env: EditorEnv, quick: Boolean): ToolResult {
        val (src, len) = source(env, call.args["source"]) ?: return ToolResult(false, "NO SOURCE", "I couldn't find that video. Record a game session or pass a file path.")
        val aspect = Aspect.find(call.args["aspect"]) ?: Aspect.R9_16
        var p = env.store.create(call.args["name"]?.takeIf { it.isNotBlank() } ?: if (quick) "Quick cut" else "New edit", aspect)
        val local = env.importFile(p.id, src) ?: src
        p = if (quick) {
            val secs = call.args["seconds"]?.filter { it.isDigit() }?.toLongOrNull()?.coerceIn(5, 180) ?: 45
            AutoProject.quick(p, local, len, secs * 1000)
        } else Ops.addClip(p, Clip(Ops.newId("c"), local, len))
        p = env.store.save(p)
        return ToolResult(true, "OK · ${p.name}", "Made \"${p.name}\": ${p.clips.size} clip${if (p.clips.size == 1) "" else "s"}, ${dur(Timeline.totalMs(p))}, ${p.aspect.label}. " +
            "Not exported yet; open it in CONFIG → Editor or say export.", detail = p.id)
    }

    private fun edit(call: ToolCall, env: EditorEnv): ToolResult {
        val p = find(call, env) ?: return noProject()
        val op = call.args["op"]?.trim()?.lowercase() ?: return ToolResult(false, "BAD ARGS · op", "Which edit? aspect, filter, speed, ramp, transition, text, title, music, duck or volume.")
        val v = call.args["value"]?.trim().orEmpty()
        val clip = call.args["clip"]?.filter { it.isDigit() }?.toIntOrNull()?.let { p.clips.getOrNull(it - 1) }
        val targets = clip?.let { listOf(it) } ?: p.clips
        val total = Timeline.totalMs(p)
        val q: Project = when (op) {
            "aspect" -> Ops.aspect(p, Aspect.find(v) ?: return bad("aspect (9:16, 1:1, 16:9, 4:5)"))
            "filter" -> Ops.filter(p, clip?.id, Filter.entries.firstOrNull { it.name.equals(v, true) || it.label.equals(v, true) } ?: return bad("filter (${Filter.entries.joinToString("/") { it.label }})"))
            "speed" -> targets.fold(p) { a, c -> Ops.speed(a, c.id, v.removeSuffix("x").toFloatOrNull() ?: return bad("speed like 1.5")) }
            "ramp" -> targets.fold(p) { a, c -> Ops.ramp(a, c.id, RampPreset.entries.firstOrNull { v.contains(it.name, true) || it.label.startsWith(v, true) } ?: return bad("ramp (montage/hero/build/slow_end)")) }
            "transition" -> targets.drop(if (clip == null) 1 else 0).fold(p) { a, c -> Ops.transition(a, c.id, Transition.entries.firstOrNull { it.name.equals(v, true) || it.label.equals(v, true) } ?: return bad("transition (cut/fade/white/zoom)")) }
            "text" -> if (v.isBlank()) return bad("text") else Ops.addText(p, TextItem(Ops.newId("t"), v.take(80), 0, minOf(total, 3_000).coerceAtLeast(1_000)))
            "title" -> if (v.isBlank()) return bad("title") else Ops.addText(p, TextItem(Ops.newId("t"), v.take(60), 0, 2_500, y = 0.75f, sizePx = 66, style = TextStyle.TITLE))
            "music" -> {
                val f = v.takeIf { it.startsWith("/") } ?: return bad("music file path")
                val len = env.probe(f) ?: return ToolResult(false, "BAD FILE", "I couldn't read that music file.")
                Ops.addAudio(p, AudioItem(Ops.newId("a"), env.importFile(p.id, f) ?: f, len))
            }
            "duck" -> Ops.duck(p, !v.equals("off", true))
            "volume" -> targets.fold(p) { a, c -> Ops.volume(a, c.id, (v.removeSuffix("%").toFloatOrNull() ?: return bad("volume 0-200%")).let { if (it > 2) it / 100 else it }) }
            else -> return bad("op")
        }
        if (q == p) return ToolResult(true, "NO CHANGE", "That's already how it is.")
        env.store.save(q)
        return ToolResult(true, "OK · $op", "Done: $op ${v.take(30)} on ${clip?.let { "clip ${p.clips.indexOf(it) + 1}" } ?: "\"${p.name}\""}. Not exported yet.")
    }

    private fun bad(what: String) = ToolResult(false, "BAD ARGS · $what", "I need a valid $what for that.")

    private fun captions(call: ToolCall, env: EditorEnv): ToolResult {
        val p = find(call, env) ?: return noProject()
        val words = env.transcribe(p) ?: return ToolResult(false, "NO SPEECH MODEL", "Captions need the offline speech model. Download it in CONFIG → Voice (about 40 MB).")
        val items = Captions.place(p, words)
        if (items.isEmpty()) return ToolResult(true, "OK · no speech", "I didn't hear any speech in \"${p.name}\", so no captions were added.")
        env.store.save(Ops.captions(p, items))
        return ToolResult(true, "OK · ${items.size} captions", "Added ${items.size} captions to \"${p.name}\". Music ducks under them if ducking is on.",
            lines = items.take(4).map { "${dur(it.startMs)} ${it.text}" })
    }

    private fun export(call: ToolCall, env: EditorEnv): ToolResult {
        var p = find(call, env) ?: return noProject()
        if (p.clips.isEmpty()) return ToolResult(false, "EMPTY", "\"${p.name}\" has no clips to export.")
        val h = call.args["quality"]?.filter { it.isDigit() }?.toIntOrNull() ?: p.height
        val fps = call.args["fps"]?.filter { it.isDigit() }?.toIntOrNull() ?: p.fps
        p = env.store.save(Ops.export(p, h, fps))
        val r = env.export(p)
        if (r.startsWith("!")) return ToolResult(false, "FAILED · export", "Export failed: ${r.drop(1)}.")
        val (w, hh) = Timeline.outputSize(p.aspect, p.height)
        return ToolResult(true, "OK · saved", "Exported \"${p.name}\" (${w}x$hh, ${p.fps} fps, ${dur(Timeline.totalMs(p))}) to $r.", detail = r)
    }
}
