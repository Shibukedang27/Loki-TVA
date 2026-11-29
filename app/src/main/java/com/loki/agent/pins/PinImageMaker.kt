package com.loki.agent.pins

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import java.io.File

/** Draws the final 1000x1500 pin: picture, dark band, title and brand line drawn on the phone. */
object PinImageMaker {
    private fun titlePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        setShadowLayer(6f, 0f, 2f, Color.argb(160, 0, 0, 0))
    }

    /** Loads a picture scaled down to roughly the size we need, so big photos don't run out of memory. */
    fun load(path: String, target: Int = 1500): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /**
     * [background] fills the pin (centre crop). With [photo] as well, the photo sits on a white
     * card on top of the background. Either can be null but not both.
     */
    fun make(background: Bitmap?, photo: Bitmap?, title: String, brand: String, out: File): File {
        val bmp = Bitmap.createBitmap(PinLayout.W, PinLayout.H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(245, 242, 236))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val tp = titlePaint()
        val layout = PinLayout.title(title, brand, { s, size -> tp.textSize = size; tp.measureText(s) })

        val full = background ?: if (photo != null && background == null) photo else null
        if (full != null) {
            val crop = PinLayout.coverCrop(full.width, full.height, PinLayout.W, PinLayout.H)
            c.drawBitmap(full, Rect(crop.left.toInt(), crop.top.toInt(), crop.right.toInt(), crop.bottom.toInt()),
                Rect(0, 0, PinLayout.W, PinLayout.H), paint)
        }
        if (background != null && photo != null) {
            val spot = PinLayout.fitInside(photo.width, photo.height, PinLayout.photoArea(layout.band))
            val card = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; setShadowLayer(18f, 0f, 6f, Color.argb(90, 0, 0, 0)) }
            c.drawRoundRect(RectF(spot.left - 18, spot.top - 18, spot.right + 18, spot.bottom + 18), 24f, 24f, card)
            c.drawBitmap(photo, null, RectF(spot.left, spot.top, spot.right, spot.bottom), paint)
        }

        val band = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(185, 20, 20, 24) }
        c.drawRoundRect(RectF(layout.band.left, layout.band.top, layout.band.right, layout.band.bottom), 28f, 28f, band)
        tp.textSize = layout.size
        tp.textAlign = Paint.Align.CENTER
        layout.lines.forEachIndexed { i, line -> c.drawText(line, PinLayout.W / 2f, layout.baselines[i], tp) }
        layout.brandBaseline?.let { y ->
            val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(220, 255, 255, 255); textSize = layout.brandSize; textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL); letterSpacing = 0.08f
            }
            c.drawText(brand.uppercase(), PinLayout.W / 2f, y, bp)
        }
        out.parentFile?.mkdirs()
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bmp.recycle()
        return out
    }
}
