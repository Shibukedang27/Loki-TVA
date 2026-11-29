package com.loki.agent.editor

import java.io.File

/**
 * Projects on disk: <dir>/<id>/project.json plus a media/ folder for imported files.
 * Saves go through a temp file and a rename, so a crash mid-save never leaves a broken project.
 */
class ProjectStore(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    init { dir.mkdirs() }

    fun folder(id: String) = File(dir, id)
    fun media(id: String) = File(folder(id), "media").apply { mkdirs() }

    fun create(name: String, aspect: Aspect = Aspect.R9_16): Project {
        val now = clock()
        val p = Project(Ops.newId("p"), name.trim().take(40).ifEmpty { "Untitled" }, aspect, created = now, updated = now)
        save(p); return p
    }

    @Synchronized
    fun save(p: Project): Project {
        val q = p.copy(updated = clock())
        val f = File(folder(q.id).apply { mkdirs() }, "project.json")
        val tmp = File(f.path + ".tmp")
        tmp.writeText(ProjectCodec.encode(q))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        return q
    }

    fun load(id: String): Project? = try { ProjectCodec.decode(File(folder(id), "project.json").readText()) } catch (e: Exception) { null }

    /** Newest first. Broken files are skipped. */
    fun all(): List<Project> = (dir.listFiles() ?: emptyArray()).filter { it.isDirectory }.mapNotNull { load(it.name) }.sortedByDescending { it.updated }

    /** By id or (case-insensitive) name; "latest" = the newest. */
    fun find(key: String?): Project? {
        val k = key?.trim() ?: return null
        if (k.isEmpty() || k.equals("latest", true) || k.equals("last", true)) return all().firstOrNull()
        return load(k) ?: all().firstOrNull { it.name.equals(k, true) } ?: all().firstOrNull { it.name.contains(k, true) }
    }

    fun delete(id: String) = folder(id).deleteRecursively()

    fun duplicate(id: String): Project? {
        val p = load(id) ?: return null
        val now = clock()
        val q = p.copy(id = Ops.newId("p"), name = "${p.name} copy".take(40), created = now)
        folder(p.id).copyRecursively(folder(q.id), overwrite = true)
        return save(q)
    }
}

/** Makes projects without the editor screen: from a game session's plan, or a quick cut of any video. */
object AutoProject {
    /** Game session: one clip per kept piece, captions from what the bot did, title on top. */
    fun fromPlan(p: Project, src: String, srcDurMs: Long, plan: com.loki.agent.game.EditPlan): Project {
        var q = p.copy(aspect = if (plan.width < plan.height) Aspect.R9_16 else Aspect.R16_9)
        for ((i, c) in plan.clips.withIndex()) q = Ops.addClip(q, Clip(Ops.newId("c"), src, srcDurMs, c.startMs, c.endMs.coerceAtMost(srcDurMs), c.speed, mute = true,
            transition = if (i == 0) Transition.FADE else Transition.NONE))
        if (plan.title.isNotBlank()) q = Ops.addText(q, TextItem(Ops.newId("t"), plan.title, 0, 2_200, y = 0.75f, sizePx = 64, style = TextStyle.TITLE))
        for ((i, cap) in plan.captions.withIndex()) {
            val end = plan.captions.getOrNull(i + 1)?.atMs?.coerceAtMost(cap.atMs + 2_000) ?: (cap.atMs + 2_000)
            q = Ops.addText(q, TextItem(Ops.newId("t"), cap.text, cap.atMs, end, y = -0.7f, sizePx = 46, style = TextStyle.LABEL))
        }
        return q
    }

    /**
     * Quick cut of any video to about [targetMs]: evenly spaced pieces (short videos are kept whole),
     * cuts as quick fades, speed-up for long sources. No activity data, so it can't pick "the good bits".
     */
    fun quick(p: Project, src: String, srcDurMs: Long, targetMs: Long = 45_000, pieces: Int = 6): Project {
        var q = p
        if (srcDurMs <= targetMs) return Ops.addClip(q, Clip(Ops.newId("c"), src, srcDurMs, transition = Transition.FADE))
        val n = pieces.coerceIn(1, 20)
        val each = targetMs / n
        val gap = srcDurMs / n
        for (i in 0 until n) {
            val s = i * gap + (gap - each).coerceAtLeast(0) / 2
            q = Ops.addClip(q, Clip(Ops.newId("c"), src, srcDurMs, s, (s + each).coerceAtMost(srcDurMs),
                transition = if (i == 0) Transition.FADE else Transition.ZOOM, transitionMs = 300))
        }
        return q
    }
}
