package dev.delicate.render

/** Places world labels on screen nearest first; a label that would overlap one already placed is left out. */
class LabelLayout {
    private var rects = FloatArray(4 * 32)
    private var count = 0

    fun clear() {
        count = 0
    }

    /** Claims the rectangle for a label, or returns false when a label placed earlier covers part of it. */
    fun claim(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
    ): Boolean {
        for (i in 0 until count) {
            val o = i * 4
            if (x1 < rects[o + 2] && x2 > rects[o] && y1 < rects[o + 3] && y2 > rects[o + 1]) return false
        }
        if ((count + 1) * 4 > rects.size) rects = rects.copyOf(rects.size * 2)
        val o = count * 4
        rects[o] = x1
        rects[o + 1] = y1
        rects[o + 2] = x2
        rects[o + 3] = y2
        count++
        return true
    }
}
