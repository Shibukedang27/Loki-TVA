package com.loki.agent.images

import com.loki.agent.glyph.Glyph
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.loki.agent.brain.Redact
import com.loki.agent.data.Settings
import java.io.File

data class ImageOutcome(val file: File?, val provider: String, val errors: List<String>)

/** Runs the image providers in order, keeps a copy in the app and one in Pictures/Loki. Blocking. */
object ImageGen {
    fun dir(ctx: Context) = File(ctx.filesDir, "images").apply { mkdirs() }

    fun gallery(ctx: Context): List<File> = dir(ctx).listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun generate(ctx: Context, prompt: String, w: Int, h: Int, toPictures: Boolean = true, only: ImageProviderId? = null): ImageOutcome {
        val s = Settings(ctx)
        val cfgs = s.imageConfigs().filter { only == null || it.id == only }
        val secrets = cfgs.map { it.apiKey }
        val errors = mutableListOf<String>()
        val stopLights = if (cfgs.any { it.usable }) Glyph.imageProgress(ctx) else ({})
        try { for (c in cfgs) {
            if (!c.usable) { if (only != null) errors += "${c.id.label}: not set up"; continue }
            try {
                val bytes = ImageApi.generate(c, prompt, w, h)
                val ext = if (bytes[0] == 0x89.toByte()) "png" else if (bytes[0] == 'R'.code.toByte()) "webp" else "jpg"
                val f = File(dir(ctx), "loki_${System.currentTimeMillis()}.$ext")
                f.writeBytes(bytes)
                if (toPictures) saveToPictures(ctx, f)
                return ImageOutcome(f, c.id.label, errors)
            } catch (e: Exception) {
                errors += Redact.secrets("${c.id.label}: ${e.message ?: e.javaClass.simpleName}", secrets)
            }
        } } finally { stopLights() }
        if (errors.isEmpty()) errors += "No image provider set up. Add a Gemini or NVIDIA key in Settings."
        return ImageOutcome(null, "", errors)
    }

    /** Copies the file into Pictures/Loki so it shows up in the gallery app. */
    fun saveToPictures(ctx: Context, f: File): Boolean = try {
        val mime = when (f.extension) { "png" -> "image/png"; "webp" -> "image/webp"; else -> "image/jpeg" }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, f.name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Loki")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        uri?.let { u -> ctx.contentResolver.openOutputStream(u)?.use { out -> f.inputStream().use { it.copyTo(out) } } }
        uri != null
    } catch (e: Exception) { false }

    fun shareIntent(ctx: Context, f: File): Intent {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        return Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            "Share image",
        )
    }
}
