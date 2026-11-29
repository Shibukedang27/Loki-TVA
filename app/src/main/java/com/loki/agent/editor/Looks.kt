package com.loki.agent.editor

/** Colour maths for filters, LUT files and fades. Matrices are 4x4 column-major (OpenGL order), as Media3 wants. */
object Looks {
    fun identity() = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    /** rows given as r', g', b' = row · (r, g, b), plus an offset (applied as the 4th column). */
    private fun rows(r: FloatArray, g: FloatArray, b: FloatArray, off: Float = 0f) = floatArrayOf(
        r[0], g[0], b[0], 0f, r[1], g[1], b[1], 0f, r[2], g[2], b[2], 0f, off, off, off, 1f)

    fun matrix(f: Filter): FloatArray = when (f) {
        Filter.NONE -> identity()
        Filter.MONO -> floatArrayOf(0.299f, 0.587f, 0.114f).let { rows(it, it, it) }
        Filter.SEPIA -> rows(floatArrayOf(0.393f, 0.769f, 0.189f), floatArrayOf(0.349f, 0.686f, 0.168f), floatArrayOf(0.272f, 0.534f, 0.131f))
        Filter.WARM -> rows(floatArrayOf(1.08f, 0f, 0f), floatArrayOf(0f, 1.0f, 0f), floatArrayOf(0f, 0f, 0.86f))
        Filter.COOL -> rows(floatArrayOf(0.88f, 0f, 0f), floatArrayOf(0f, 1.0f, 0f), floatArrayOf(0f, 0f, 1.12f))
        Filter.VIVID -> saturation(1.45f)
        Filter.FADED -> rows(floatArrayOf(0.8f, 0.1f, 0.1f), floatArrayOf(0.1f, 0.8f, 0.1f), floatArrayOf(0.1f, 0.1f, 0.8f), 0.06f)
        Filter.NOIR -> floatArrayOf(0.38f, 0.75f, 0.15f).let { rows(it, it, it, -0.08f) }
    }

    fun saturation(s: Float): FloatArray {
        val lr = 0.299f * (1 - s); val lg = 0.587f * (1 - s); val lb = 0.114f * (1 - s)
        return rows(floatArrayOf(lr + s, lg, lb), floatArrayOf(lr, lg + s, lb), floatArrayOf(lr, lg, lb + s))
    }

    /** Blend between identity and [m] by [amount] (0..1). */
    fun mix(m: FloatArray, amount: Float): FloatArray { val id = identity(); return FloatArray(16) { id[it] + (m[it] - id[it]) * amount.coerceIn(0f, 1f) } }

    /** Scale RGB by [k] and add [add] (fade to black: k<1, add 0; fade from white: add > 0). */
    fun fade(base: FloatArray, k: Float, add: Float = 0f): FloatArray {
        val m = base.copyOf()
        for (c in 0 until 3) for (r in 0 until 3) m[c * 4 + r] *= k
        for (r in 0 until 3) m[12 + r] = m[12 + r] * k + add
        return m
    }

    fun apply(m: FloatArray, rgb: FloatArray): FloatArray = FloatArray(3) { r -> m[r] * rgb[0] + m[4 + r] * rgb[1] + m[8 + r] * rgb[2] + m[12 + r] }

    /** Transition factor at [t] ms into a clip: (scale, add). FADE dips from black, WHITE from white. */
    fun transitionAt(tr: Transition, t: Long, ms: Long): Pair<Float, Float> {
        val f = Timeline.fadeIn(t, ms)
        return when (tr) {
            Transition.FADE -> f to 0f
            Transition.WHITE -> f to (1 - f)
            else -> 1f to 0f
        }
    }

    /** Zoom punch: starts at 1.15x and settles to 1x over the transition. */
    fun zoomAt(t: Long, ms: Long) = 1f + 0.15f * (1 - Timeline.fadeIn(t, ms))
}

/** A .cube 3D LUT. [rgb] has size³ entries, red changing fastest (the .cube order), values 0..1. */
class CubeLut(val size: Int, val rgb: FloatArray) {
    /** Media3's SingleColorLut wants [r][g][b] of ARGB ints. */
    fun toArgbCube(): Array<Array<IntArray>> = Array(size) { r -> Array(size) { g -> IntArray(size) { b ->
        val i = (r + g * size + b * size * size) * 3
        fun c(v: Float) = (v.coerceIn(0f, 1f) * 255 + 0.5f).toInt()
        (0xFF shl 24) or (c(rgb[i]) shl 16) or (c(rgb[i + 1]) shl 8) or c(rgb[i + 2])
    } } }

    companion object {
        const val MAX_SIZE = 65

        /** Parses Adobe/Resolve .cube text. Throws IllegalArgumentException with a short reason. */
        fun parse(text: String): CubeLut {
            var size = 0
            var dMin = floatArrayOf(0f, 0f, 0f); var dMax = floatArrayOf(1f, 1f, 1f)
            val vals = ArrayList<Float>()
            for (raw in text.lineSequence()) {
                val l = raw.substringBefore('#').trim()
                if (l.isEmpty()) continue
                val p = l.split(Regex("\\s+"))
                when (p[0].uppercase()) {
                    "TITLE" -> {}
                    "LUT_3D_SIZE" -> size = p.getOrNull(1)?.toIntOrNull() ?: throw IllegalArgumentException("bad size")
                    "LUT_1D_SIZE" -> throw IllegalArgumentException("1D LUTs aren't supported")
                    "DOMAIN_MIN" -> dMin = p.drop(1).map { it.toFloat() }.toFloatArray()
                    "DOMAIN_MAX" -> dMax = p.drop(1).map { it.toFloat() }.toFloatArray()
                    else -> {
                        if (p.size < 3) throw IllegalArgumentException("bad line: $l")
                        for (k in 0 until 3) {
                            val v = p[k].toFloatOrNull() ?: throw IllegalArgumentException("bad number: ${p[k]}")
                            vals += (v - dMin[k]) / (dMax[k] - dMin[k])
                        }
                    }
                }
            }
            if (size < 2 || size > MAX_SIZE) throw IllegalArgumentException("LUT_3D_SIZE must be 2-$MAX_SIZE")
            if (vals.size != size * size * size * 3) throw IllegalArgumentException("expected ${size * size * size} colours, found ${vals.size / 3}")
            return CubeLut(size, vals.toFloatArray())
        }
    }
}
