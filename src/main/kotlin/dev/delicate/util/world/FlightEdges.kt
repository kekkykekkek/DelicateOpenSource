package dev.delicate.util.world

import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import it.unimi.dsi.fastutil.longs.LongSet
import kotlin.math.abs

/**
 * The edges of your own flights: land the server generated around you and saved, but never sent you.
 *
 * A vanilla server builds a square to its view distance plus three but sends only a circle, so flying through new land
 * leaves a fresh band either side of your path. Later that band loads from disk and reads as old between new land, just
 * like a trail. This remembers it so TrailFinder and TrailFollower can leave it out.
 *
 * A chunk joins the band when it was in reach, never arrived, was left behind, and the nearest judged land was new.
 * Keys are packed as NewChunks packs them. Client thread only.
 */
class FlightEdges {
    /** The band, saved with NewChunks' chunks. Most of it never arrives; what does and reads old is land you made. */
    val edges = LongOpenHashSet()

    /** Chunks in reach that have not arrived: each one arrives, or joins the band when you leave it behind. */
    private val pending = LongOpenHashSet()

    /** Chunks that arrived while in reach, so one the client has since let go of is not taken for one never sent. */
    private val arrived = LongOpenHashSet()

    private var lastX = 0
    private var lastZ = 0

    /** The reach last tracked with, or -1 while nothing is tracked. */
    private var lastReach = -1

    val pendingCount: Int get() = pending.size

    /** Chunk [key] arrived from the server. */
    fun arrived(key: Long) {
        pending.remove(key)
        if (lastReach >= 0) arrived.add(key)
    }

    /** Chunk [key] read new after all: the server had not made it before, so it is not part of the band. */
    fun readNew(key: Long) {
        edges.remove(key)
    }

    /**
     * You are in chunk [cx], [cz], and the server builds land [reach] chunks around you. [fresh] and [old] are the
     * chunks judged so far. True when the band grew.
     */
    fun moved(
        cx: Int,
        cz: Int,
        reach: Int,
        fresh: LongSet,
        old: LongSet,
    ): Boolean {
        if (cx == lastX && cz == lastZ && reach == lastReach) return false
        lastX = cx
        lastZ = cz
        lastReach = reach

        val gone = arrived.iterator()
        while (gone.hasNext()) {
            if (!near(gone.nextLong(), cx, cz, reach)) gone.remove()
        }

        var grew = false
        val left = pending.iterator()
        while (left.hasNext()) {
            val key = left.nextLong()
            if (near(key, cx, cz, reach)) continue
            left.remove()
            if (leftUnsent(key, fresh, old)) grew = true
        }

        for (x in cx - reach..cx + reach) {
            for (z in cz - reach..cz + reach) {
                val key = TrailMath.key(x, z)
                if (!fresh.contains(key) && !old.contains(key) && !arrived.contains(key) && !edges.contains(key)) pending.add(key)
            }
        }
        return grew
    }

    /** You left everything around you at once (another dimension, a disconnect, tracking off). True when the band grew. */
    fun leftAll(
        fresh: LongSet,
        old: LongSet,
    ): Boolean {
        var grew = false
        val left = pending.iterator()
        while (left.hasNext()) {
            if (leftUnsent(left.nextLong(), fresh, old)) grew = true
        }
        pending.clear()
        arrived.clear()
        lastReach = -1
        return grew
    }

    private fun leftUnsent(
        key: Long,
        fresh: LongSet,
        old: LongSet,
    ): Boolean {
        if (fresh.contains(key) || old.contains(key)) return false
        return nearestJudgedIsNew(TrailMath.x(key), TrailMath.z(key), fresh, old) && edges.add(key)
    }

    /**
     * Whether the judged chunk nearest chunk [x], [z] is new (a tie goes to the majority). Your own band that has read
     * as old counts as new, since you made it.
     */
    private fun nearestJudgedIsNew(
        x: Int,
        z: Int,
        fresh: LongSet,
        old: LongSet,
    ): Boolean {
        var best = Int.MAX_VALUE
        var newer = 0
        var older = 0
        for (d in 1..CONTEXT) {
            // A ring d out is at least d away, so once something nearer is found the search is done.
            if (d * d > best) break
            for (i in -d..d) {
                for (side in 0 until 4) {
                    // The ring's top and bottom rows, then its sides without the corners the rows had.
                    if (side >= 2 && (i == -d || i == d)) continue
                    val dx =
                        when (side) {
                            0, 1 -> i
                            2 -> -d
                            else -> d
                        }
                    val dz =
                        when (side) {
                            0 -> -d
                            1 -> d
                            else -> i
                        }
                    val key = TrailMath.key(x + dx, z + dz)
                    val isNew = fresh.contains(key) || (old.contains(key) && edges.contains(key))
                    if (!isNew && !old.contains(key)) continue
                    val distance = dx * dx + dz * dz
                    if (distance > best) continue
                    if (distance < best) {
                        best = distance
                        newer = 0
                        older = 0
                    }
                    if (isNew) newer++ else older++
                }
            }
        }
        return newer > older
    }

    private fun near(
        key: Long,
        cx: Int,
        cz: Int,
        reach: Int,
    ): Boolean = abs(TrailMath.x(key) - cx) <= reach && abs(TrailMath.z(key) - cz) <= reach

    companion object {
        /**
         * How far past its view distance a vanilla server builds land that reads old later: chunks are full two
         * further, and the ring past those gets its features before it is saved.
         */
        const val BEYOND_VIEW = 3

        /** How far out to look for land that arrived: past the widest band, even where you set off before much had come in. */
        private const val CONTEXT = 16
    }
}
