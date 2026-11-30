package com.loki.agent.brain

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File

/** Reads attached files from app storage for [Attach.expand]. Only files under Loki's own folder. */
class AttachFiles(private val ctx: Context) : Attach.Loader {
    private fun safe(path: String): File? {
        val f = File(path)
        val root = File(ctx.filesDir, "attachments").canonicalPath
        return f.takeIf { it.isFile && it.canonicalPath.startsWith(root) }
    }

    private fun jpeg(b: Bitmap): String {
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, 82, out)
        return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    override fun imageDataUrl(path: String): String? = try {
        val f = safe(path) ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / sample > 1280) sample *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })?.let { jpeg(it) }
    } catch (e: Throwable) { null }

    override fun pdfPages(path: String, max: Int): List<String> = try {
        val f = safe(path) ?: return emptyList()
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                (0 until minOf(max, r.pageCount, 2)).map { i ->
                    r.openPage(i).use { p ->
                        val scale = 1100f / maxOf(p.width, p.height)
                        val bmp = Bitmap.createBitmap((p.width * scale).toInt(), (p.height * scale).toInt(), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        jpeg(bmp)
                    }
                }
            }
        }
    } catch (e: Throwable) { emptyList() }

    override fun text(path: String, max: Int): String? = try {
        safe(path)?.bufferedReader()?.use { r -> val buf = CharArray(max); val n = r.read(buf); if (n <= 0) "" else String(buf, 0, n) }
    } catch (e: Throwable) { null }
}
