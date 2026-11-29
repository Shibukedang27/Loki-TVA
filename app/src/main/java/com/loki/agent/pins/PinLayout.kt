package com.loki.agent.pins

/** A plain rectangle so the layout maths can be tested without Android. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
}

data class TextLayout(
    val size: Float,          // text size in px
    val lines: List<String>,
    val band: Box,            // the dark strip behind the title
    val baselines: List<Float>,
    val brandBaseline: Float?, // where the brand line goes, null if no brand
    val brandSize: Float,
)

enum class PinImageMode { PHOTO, GENERATED, GENERATED_BG_PHOTO }

/**
 * Where the title, brand and photo go on a 1000x1500 pin. [measure] returns the width of a
 * string at a text size (Paint.measureText on the phone, a fake in tests).
 */
object PinLayout {
    const val W = 1000
    const val H = 1500
    const val MARGIN = 60f
    const val MAX_LINES = 4
    const val MAX_SIZE = 86f
    const val MIN_SIZE = 44f

    /** Greedy word wrap. Words longer than the line are cut. */
    fun wrap(text: String, maxWidth: Float, size: Float, measure: (String, Float) -> Float): List<String> {
        val lines = mutableListOf<String>()
        var line = ""
        for (word0 in text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            var word = word0
            while (measure(word, size) > maxWidth && word.length > 1) {
                var cut = word.length - 1
                while (cut > 1 && measure(word.take(cut), size) > maxWidth) cut--
                if (line.isNotEmpty()) { lines += line; line = "" }
                lines += word.take(cut)
                word = word.drop(cut)
            }
            val test = if (line.isEmpty()) word else "$line $word"
            if (measure(test, size) <= maxWidth) line = test
            else { lines += line; line = word }
        }
        if (line.isNotEmpty()) lines += line
        return lines
    }

    /**
     * Biggest text size (MAX_SIZE down to MIN_SIZE) where the title fits in MAX_LINES lines.
     * If even the smallest size needs more, the last line ends in "...".
     */
    fun title(title: String, brand: String, measure: (String, Float) -> Float, atTop: Boolean = false): TextLayout {
        val maxW = W - 2 * MARGIN - 40f
        var size = MAX_SIZE
        var lines = wrap(title, maxW, size, measure)
        while (lines.size > MAX_LINES && size > MIN_SIZE) {
            size = maxOf(size - 4f, MIN_SIZE)
            lines = wrap(title, maxW, size, measure)
        }
        if (lines.size > MAX_LINES) {
            lines = lines.take(MAX_LINES).toMutableList().also { l ->
                var last = l.last()
                while (last.isNotEmpty() && measure("$last...", size) > maxW) last = last.dropLast(1).trimEnd()
                l[l.size - 1] = "$last..."
            }
        }
        val lineH = size * 1.18f
        val brandSize = 30f
        val pad = 36f
        val textH = lines.size * lineH
        val brandH = if (brand.isNotBlank()) brandSize * 1.8f else 0f
        val bandH = textH + brandH + 2 * pad
        val bandTop = if (atTop) MARGIN else H - MARGIN - bandH
        val band = Box(MARGIN, bandTop, W - MARGIN, bandTop + bandH)
        val baselines = lines.indices.map { i -> bandTop + pad + (i + 1) * lineH - size * 0.25f }
        val brandBase = if (brand.isNotBlank()) band.bottom - pad - brandSize * 0.2f else null
        return TextLayout(size, lines, band, baselines, brandBase, brandSize)
    }

    /** Part of a srcW x srcH picture to use so it fills dstW x dstH without stretching (centre crop). */
    fun coverCrop(srcW: Int, srcH: Int, dstW: Int, dstH: Int): Box {
        val src = srcW.toFloat() / srcH
        val dst = dstW.toFloat() / dstH
        return if (src > dst) {
            val w = srcH * dst
            Box((srcW - w) / 2, 0f, (srcW + w) / 2, srcH.toFloat())
        } else {
            val h = srcW / dst
            Box(0f, (srcH - h) / 2, srcW.toFloat(), (srcH + h) / 2)
        }
    }

    /** Fits a photo inside [area] keeping its shape, centred. */
    fun fitInside(srcW: Int, srcH: Int, area: Box): Box {
        val scale = minOf(area.width / srcW, area.height / srcH)
        val w = srcW * scale
        val h = srcH * scale
        val l = area.left + (area.width - w) / 2
        val t = area.top + (area.height - h) / 2
        return Box(l, t, l + w, t + h)
    }

    /** Space for the product photo on top of a generated background: above the title band. */
    fun photoArea(band: Box): Box = Box(MARGIN + 40f, MARGIN + 40f, W - MARGIN - 40f, band.top - 40f)
}
