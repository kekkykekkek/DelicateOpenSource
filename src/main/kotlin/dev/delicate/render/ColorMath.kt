package dev.delicate.render

import kotlin.math.roundToInt

/** Colour maths: channel blends, and hue, saturation and value (each 0 to 1) to and from RGB; hue wraps and the others clamp. */
object ColorMath {
    /** A 0-255 colour channel [t] of the way from [from] to [to]. */
    fun channel(
        from: Int,
        to: Int,
        t: Float,
    ): Int = (from + (to - from) * t).roundToInt().coerceIn(0, 255)

    fun rgbToHsv(
        r: Int,
        g: Int,
        b: Int,
    ): FloatArray {
        val rf = r / 255f
        val gf = g / 255f
        val bf = b / 255f
        val max = maxOf(rf, gf, bf)
        val min = minOf(rf, gf, bf)
        val delta = max - min
        val s = if (max == 0f) 0f else delta / max
        val h =
            when {
                delta == 0f -> 0f
                max == rf -> (((gf - bf) / delta) % 6f) / 6f
                max == gf -> ((bf - rf) / delta + 2f) / 6f
                else -> ((rf - gf) / delta + 4f) / 6f
            }.let { if (it < 0f) it + 1f else it }
        return floatArrayOf(h, s, max)
    }

    fun hsvToRgb(
        hue: Float,
        saturation: Float,
        value: Float,
    ): Int {
        val h = ((hue % 1f) + 1f) % 1f
        val s = saturation.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val i = (h * 6f).toInt()
        val f = h * 6f - i
        val p = v * (1f - s)
        val q = v * (1f - f * s)
        val t = v * (1f - (1f - f) * s)
        val (r, g, b) =
            when (i % 6) {
                0 -> Triple(v, t, p)
                1 -> Triple(q, v, p)
                2 -> Triple(p, v, t)
                3 -> Triple(p, q, v)
                4 -> Triple(t, p, v)
                else -> Triple(v, p, q)
            }
        return ((r * 255).toInt() shl 16) or ((g * 255).toInt() shl 8) or (b * 255).toInt()
    }
}
