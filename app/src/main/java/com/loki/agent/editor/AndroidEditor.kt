package com.loki.agent.editor

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.media3.common.util.UnstableApi
import com.loki.agent.game.GameEditor
import com.loki.agent.voice.Speech
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Phone side of the editor: files, MediaStore, Media3 export and Vosk captions. */
@UnstableApi
class AndroidEditorEnv(private val ctx: Context) : EditorEnv {
    override val store = ProjectStore(File(ctx.filesDir, "projects"))

    companion object {
        const val GAME_FLAG = "game.flag"
        const val KEEP_GAME_RAWS = 2

        fun retriever(ctx: Context, path: String) = MediaMetadataRetriever().apply {
            if (path.startsWith("content://")) setDataSource(ctx, Uri.parse(path)) else setDataSource(path)
        }

        fun thumb(ctx: Context, path: String, atMs: Long, w: Int = 160): Bitmap? = try {
            val r = retriever(ctx, path)
            try {
                if (path.endsWith(".jpg", true) || path.endsWith(".png", true) || path.endsWith(".webp", true)) android.graphics.BitmapFactory.decodeFile(path)?.let { Bitmap.createScaledBitmap(it, w, (it.height * w / it.width.coerceAtLeast(1)).coerceAtLeast(1), true) }
                else r.getScaledFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, w * 2)
            } finally { r.release() }
        } catch (e: Exception) { null }
    }

    override fun latestVideo(kind: String): Pair<String, Long>? {
        val game = store.all().firstOrNull { File(store.folder(it.id), GAME_FLAG).exists() && it.clips.isNotEmpty() && File(it.clips[0].src).canRead() }
            ?.let { it.clips[0].src to it.clips[0].srcDurMs }
        if (kind == "game") return game
        // newest video Loki can see in MediaStore (its own exports, or anything if video access was granted)
        val uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val c = ctx.contentResolver.query(uri, arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DURATION), null, null, "${MediaStore.Video.Media.DATE_ADDED} DESC")
        val newest = c?.use { if (it.moveToFirst()) ContentUris.withAppendedId(uri, it.getLong(0)).toString() to it.getLong(1) else null }
        return newest?.takeIf { it.second > 0 } ?: game
    }

    override fun probe(path: String): Long? = try {
        val r = retriever(ctx, path)
        try { r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() } finally { r.release() }
    } catch (e: Exception) { null }

    /** Copies into the project's media folder so the project keeps working if the original is moved. */
    override fun importFile(projectId: String, path: String): String? {
        return try {
            val media = store.media(projectId)
            if (path.startsWith(media.absolutePath)) return path
            val name = if (path.startsWith("content://")) "import-${System.currentTimeMillis()}.mp4" else File(path).name
            val dest = File(media, name)
            val input = (if (path.startsWith("content://")) ctx.contentResolver.openInputStream(Uri.parse(path)) else File(path).inputStream()) ?: return null
            input.use { i -> dest.outputStream().use { i.copyTo(it) } }
            dest.absolutePath
        } catch (e: Exception) { null }
    }

    override fun transcribe(p: Project): Map<String, List<Word>>? {
        val model = Speech.acquire(ctx) ?: return null
        return try { p.clips.filter { !it.isImage }.associate { it.id to Stt.words(model, it.src, it.inMs, it.outMs) } } finally { Speech.release() }
    }

    override fun export(p: Project): String = export(p) {}

    fun export(p: Project, progress: (Int) -> Unit): String {
        val tmp = File(ctx.cacheDir, "edit-${p.id}.mp4")
        val err = VideoExporter(ctx).render(p, tmp, progress)
        if (err != null) { tmp.delete(); return "!$err" }
        val slug = p.name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(24).ifEmpty { "edit" }
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        return GameEditor.save(ctx, tmp, "loki-$slug-$stamp.mp4")
    }

    /** Game sessions keep their raw recording so the edit can be redone; only the newest few, they're big. */
    fun pruneGameRaws() {
        store.all().filter { File(store.folder(it.id), GAME_FLAG).exists() }.drop(KEEP_GAME_RAWS).forEach { store.delete(it.id) }
    }
}
