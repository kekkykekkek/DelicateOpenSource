package dev.delicate.render.search

/** One chunk's found blocks for Search: a bit per block in each section, their count and centre, and the outline built from them. */
class SearchChunk(
    val bottomY: Int,
    sectionCount: Int,
) {
    val sections = arrayOfNulls<LongArray>(sectionCount)

    var count = 0

    /** Sums of found coordinates, so a chunk's centre of finds costs nothing to read. */
    var sumX = 0L
    var sumY = 0L
    var sumZ = 0L

    var segments = IntArray(0)
    var segCount = 0
    var dirty = true

    fun sectionIndex(y: Int): Int = (y - bottomY) shr 4

    fun contains(
        x: Int,
        y: Int,
        z: Int,
    ): Boolean {
        val si = sectionIndex(y)
        if (si < 0 || si >= sections.size) return false
        val bits = sections[si] ?: return false
        val bit = bitIndex(x, y, z)
        return bits[bit ushr 6] and (1L shl (bit and 63)) != 0L
    }

    fun add(
        x: Int,
        y: Int,
        z: Int,
    ) {
        val si = sectionIndex(y)
        if (si < 0 || si >= sections.size) return
        val bits = sections[si] ?: LongArray(64).also { sections[si] = it }
        val bit = bitIndex(x, y, z)
        val word = bit ushr 6
        val mask = 1L shl (bit and 63)
        if (bits[word] and mask == 0L) {
            bits[word] = bits[word] or mask
            count++
            sumX += x
            sumY += y
            sumZ += z
        }
    }

    fun remove(
        x: Int,
        y: Int,
        z: Int,
    ): Boolean {
        val si = sectionIndex(y)
        if (si < 0 || si >= sections.size) return false
        val bits = sections[si] ?: return false
        val bit = bitIndex(x, y, z)
        val word = bit ushr 6
        val mask = 1L shl (bit and 63)
        if (bits[word] and mask == 0L) return false
        bits[word] = bits[word] and mask.inv()
        count--
        sumX -= x
        sumY -= y
        sumZ -= z
        return true
    }

    companion object {
        /** A chunk position packed as the key of a long map. */
        fun key(
            cx: Int,
            cz: Int,
        ): Long = cx.toLong() shl 32 or (cz.toLong() and 0xFFFFFFFFL)

        private fun bitIndex(
            x: Int,
            y: Int,
            z: Int,
        ): Int = ((y and 15) shl 8) or ((z and 15) shl 4) or (x and 15)
    }
}
