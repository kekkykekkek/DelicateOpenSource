package dev.delicate.render.search

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList

/** Builds Search's outlines from the [found] blocks: segments packed as x, y, z and (axis shl 24 or length). */
class SearchOutline(
    private val found: Long2ObjectOpenHashMap<SearchChunk>,
) {
    private val keysX = LongArrayList()
    private val keysY = LongArrayList()
    private val keysZ = LongArrayList()
    private var segScratch = IntArray(1024)
    private var segCount = 0

    /** Rebuilds [data]'s outline: the edges of its found blocks no found neighbour hides, merged into runs. */
    fun rebuild(
        key: Long,
        data: SearchChunk,
        bottomY: Int,
    ) {
        forget()

        val startX = (key shr 32).toInt() shl 4
        val startZ = key.toInt() shl 4

        keysX.clear()
        keysY.clear()
        keysZ.clear()

        for (si in data.sections.indices) {
            val bits = data.sections[si] ?: continue
            val sectionBaseY = data.bottomY + si * 16

            for (word in 0 until 64) {
                var w = bits[word]
                while (w != 0L) {
                    val bit = (word shl 6) or java.lang.Long.numberOfTrailingZeros(w)
                    w = w and (w - 1)

                    val x = startX + (bit and 15)
                    val z = startZ + ((bit ushr 4) and 15)
                    val y = sectionBaseY + (bit ushr 8)

                    val mask = edgeMask(x, y, z)
                    if (mask == 0) continue

                    val lx = x - startX
                    val lz = z - startZ
                    val ly = y - bottomY

                    if (mask and 0x001 != 0) keysX.add(keyX(ly, lz, lx))
                    if (mask and 0x002 != 0) keysX.add(keyX(ly, lz + 1, lx))
                    if (mask and 0x004 != 0) keysX.add(keyX(ly + 1, lz, lx))
                    if (mask and 0x008 != 0) keysX.add(keyX(ly + 1, lz + 1, lx))

                    if (mask and 0x010 != 0) keysY.add(keyY(lx, lz, ly))
                    if (mask and 0x020 != 0) keysY.add(keyY(lx, lz + 1, ly))
                    if (mask and 0x040 != 0) keysY.add(keyY(lx + 1, lz, ly))
                    if (mask and 0x080 != 0) keysY.add(keyY(lx + 1, lz + 1, ly))

                    if (mask and 0x100 != 0) keysZ.add(keyZ(lx, ly, lz))
                    if (mask and 0x200 != 0) keysZ.add(keyZ(lx, ly + 1, lz))
                    if (mask and 0x400 != 0) keysZ.add(keyZ(lx + 1, ly, lz))
                    if (mask and 0x800 != 0) keysZ.add(keyZ(lx + 1, ly + 1, lz))
                }
            }
        }

        segCount = 0
        mergeRuns(keysX, AXIS_X, startX, bottomY, startZ)
        mergeRuns(keysY, AXIS_Y, startX, bottomY, startZ)
        mergeRuns(keysZ, AXIS_Z, startX, bottomY, startZ)

        data.segments = segScratch.copyOf(segCount * 4)
        data.segCount = segCount
        data.dirty = false
    }

    private fun mergeRuns(
        keys: LongArrayList,
        axis: Int,
        startX: Int,
        bottomY: Int,
        startZ: Int,
    ) {
        val n = keys.size
        if (n == 0) return

        val arr = keys.elements()
        java.util.Arrays.sort(arr, 0, n)

        var i = 0
        while (i < n) {
            val base = arr[i]
            var len = 1
            while (i + len < n && arr[i + len] == base + len) len++

            val lx: Int
            val ly: Int
            val lz: Int
            when (axis) {
                AXIS_X -> {
                    lx = (base and 31L).toInt()
                    lz = ((base shr 5) and 31L).toInt()
                    ly = (base shr 10).toInt()
                }

                AXIS_Y -> {
                    ly = (base and 0xFFFFFL).toInt()
                    lz = ((base shr 20) and 31L).toInt()
                    lx = ((base shr 25) and 31L).toInt()
                }

                else -> {
                    lz = (base and 31L).toInt()
                    ly = ((base shr 5) and 0xFFFFFL).toInt()
                    lx = ((base shr 25) and 31L).toInt()
                }
            }

            appendSegment(startX + lx, bottomY + ly, startZ + lz, axis, len)
            i += len
        }
    }

    private fun appendSegment(
        x: Int,
        y: Int,
        z: Int,
        axis: Int,
        len: Int,
    ) {
        val need = (segCount + 1) * 4
        if (need > segScratch.size) {
            segScratch = segScratch.copyOf(maxOf(256, segScratch.size * 2))
        }
        val o = segCount * 4
        segScratch[o] = x
        segScratch[o + 1] = y
        segScratch[o + 2] = z
        segScratch[o + 3] = (axis shl 24) or len
        segCount++
    }

    private fun keyX(
        ly: Int,
        lz: Int,
        lx: Int,
    ): Long = (ly.toLong() shl 10) or (lz.toLong() shl 5) or lx.toLong()

    private fun keyY(
        lx: Int,
        lz: Int,
        ly: Int,
    ): Long = (lx.toLong() shl 25) or (lz.toLong() shl 20) or ly.toLong()

    private fun keyZ(
        lx: Int,
        ly: Int,
        lz: Int,
    ): Long = (lx.toLong() shl 25) or (ly.toLong() shl 5) or lz.toLong()

    private fun edgeMask(
        x: Int,
        y: Int,
        z: Int,
    ): Int {
        val xm = isFound(x - 1, y, z)
        val xp = isFound(x + 1, y, z)
        val ym = isFound(x, y - 1, z)
        val yp = isFound(x, y + 1, z)
        val zm = isFound(x, y, z - 1)
        val zp = isFound(x, y, z + 1)

        var m = 0
        // Edges along X
        if (!ym && !zm && !isFound(x, y - 1, z - 1)) m = m or 0x001
        if (!ym && !zp && !isFound(x, y - 1, z + 1)) m = m or 0x002
        if (!yp && !zm && !isFound(x, y + 1, z - 1)) m = m or 0x004
        if (!yp && !zp && !isFound(x, y + 1, z + 1)) m = m or 0x008
        // Edges along Y
        if (!xm && !zm && !isFound(x - 1, y, z - 1)) m = m or 0x010
        if (!xm && !zp && !isFound(x - 1, y, z + 1)) m = m or 0x020
        if (!xp && !zm && !isFound(x + 1, y, z - 1)) m = m or 0x040
        if (!xp && !zp && !isFound(x + 1, y, z + 1)) m = m or 0x080
        // Edges along Z
        if (!xm && !ym && !isFound(x - 1, y - 1, z)) m = m or 0x100
        if (!xm && !yp && !isFound(x - 1, y + 1, z)) m = m or 0x200
        if (!xp && !ym && !isFound(x + 1, y - 1, z)) m = m or 0x400
        if (!xp && !yp && !isFound(x + 1, y + 1, z)) m = m or 0x800
        return m
    }

    private var lastChunkKey = Long.MIN_VALUE
    private var lastChunkData: SearchChunk? = null

    /** Drops the cached chunk lookup, which a rebuild or a reset makes stale. */
    fun forget() {
        lastChunkKey = Long.MIN_VALUE
        lastChunkData = null
    }

    private fun isFound(
        x: Int,
        y: Int,
        z: Int,
    ): Boolean {
        val key = SearchChunk.key(x shr 4, z shr 4)
        if (key != lastChunkKey) {
            lastChunkKey = key
            lastChunkData = found.get(key)
        }
        return lastChunkData?.contains(x, y, z) ?: false
    }

    companion object {
        const val AXIS_X = 0
        const val AXIS_Y = 1
        const val AXIS_Z = 2
    }
}
