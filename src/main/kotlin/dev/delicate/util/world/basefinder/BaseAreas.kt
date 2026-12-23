package dev.delicate.util.world.basefinder

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A box of block positions, empty until something is put in it. */
class BlockBox {
    var minX = Int.MAX_VALUE
    var minY = Int.MAX_VALUE
    var minZ = Int.MAX_VALUE
    var maxX = Int.MIN_VALUE
    var maxY = Int.MIN_VALUE
    var maxZ = Int.MIN_VALUE

    val isEmpty: Boolean get() = minX > maxX

    fun include(
        x: Int,
        y: Int,
        z: Int,
    ) {
        if (x < minX) minX = x
        if (y < minY) minY = y
        if (z < minZ) minZ = z
        if (x > maxX) maxX = x
        if (y > maxY) maxY = y
        if (z > maxZ) maxZ = z
    }

    fun include(other: BlockBox) {
        if (other.isEmpty) return
        include(other.minX, other.minY, other.minZ)
        include(other.maxX, other.maxY, other.maxZ)
    }

    fun centerX() = (minX + maxX) / 2

    fun centerY() = (minY + maxY) / 2

    fun centerZ() = (minZ + maxZ) / 2

    fun toArray(): IntArray = if (isEmpty) IntArray(0) else intArrayOf(minX, minY, minZ, maxX, maxY, maxZ)

    fun clear() {
        minX = Int.MAX_VALUE
        minY = Int.MAX_VALUE
        minZ = Int.MAX_VALUE
        maxX = Int.MIN_VALUE
        maxY = Int.MIN_VALUE
        maxZ = Int.MIN_VALUE
    }

    companion object {
        fun of(array: IntArray?): BlockBox {
            val box = BlockBox()
            if (array != null && array.size == 6) {
                box.include(array[0], array[1], array[2])
                box.include(array[3], array[4], array[5])
            }
            return box
        }
    }
}

/**
 * What one chunk showed: its block clues, replaced by each scan, and its entity clues, the most seen at once, each with
 * the box around where they were.
 */
class ChunkRecord(
    val x: Int,
    val z: Int,
) {
    var blocks = ClueTally()
    val blockBox = BlockBox()
    var entities = ClueTally()
    val entityBox = BlockBox()
    var firstSeen = 0L
    var lastSeen = 0L

    val key: Long get() = BaseAreas.key(x, z)

    fun isEmpty() = blocks.isEmpty() && entities.isEmpty()
}

/**
 * Chunks with clues close enough to be one place. An area announced as a base is saved; the rest are candidates that
 * may still grow into one.
 */
class Area(
    var id: Int,
    val dimension: String,
) {
    val chunks = HashMap<Long, ChunkRecord>()
    var announced = false
    var announcedAt = 0L
    var peakScore = 0

    /** The waypoint made for it, so a merge or a clear can take it away again. */
    var waypoint = ""

    private var cached: ClueTally? = null
    private var cachedBox: BlockBox? = null

    fun changed() {
        cached = null
        cachedBox = null
    }

    fun tally(): ClueTally {
        cached?.let { return it }
        val total = ClueTally()
        for (record in chunks.values) {
            total.addAll(record.blocks)
            total.addAll(record.entities)
        }
        cached = total
        return total
    }

    /** Where its clues are, or the middle of its chunks when none was placed. */
    fun box(): BlockBox {
        cachedBox?.let { return it }
        val box = BlockBox()
        for (record in chunks.values) {
            box.include(record.blockBox)
            box.include(record.entityBox)
        }
        if (box.isEmpty) for (record in chunks.values) box.include(record.x * 16 + 8, 64, record.z * 16 + 8)
        cachedBox = box
        return box
    }

    fun firstSeen(): Long = chunks.values.minOfOrNull { it.firstSeen } ?: 0L

    fun lastSeen(): Long = chunks.values.maxOfOrNull { it.lastSeen } ?: 0L

    /** Whether a chunk at [cx], [cz] lies within [reach] chunks of one of this area's. */
    fun reaches(
        cx: Int,
        cz: Int,
        reach: Int,
    ): Boolean = chunks.values.any { abs(it.x - cx) <= reach && abs(it.z - cz) <= reach }
}

/** Every area on one server, kept apart by dimension and indexed by chunk. Pure, so merging is tested without a game. */
class BaseAreas(
    /** Chunks with clues this many chunks apart or closer are one area. */
    var mergeChunks: Int = 3,
    /** Candidates kept at most; the longest unseen go first, announced bases never. */
    var maxCandidates: Int = 4000,
) {
    val all = ArrayList<Area>()
    private val byChunk = HashMap<String, HashMap<Long, Area>>()
    private var nextId = 1

    /** What an [update] did: the area the chunk is in now, and any areas merged into it and gone. */
    class Outcome(
        val area: Area?,
        val merged: List<Area>,
    )

    fun areaAt(
        dimension: String,
        x: Int,
        z: Int,
    ): Area? = byChunk[dimension]?.get(key(x, z))

    fun record(
        dimension: String,
        x: Int,
        z: Int,
    ): ChunkRecord? = areaAt(dimension, x, z)?.chunks?.get(key(x, z))

    /**
     * Puts what [change] makes of the chunk's record in place. A chunk left with no clues leaves its area, unless the
     * area was announced.
     */
    fun update(
        dimension: String,
        x: Int,
        z: Int,
        now: Long,
        change: (ChunkRecord) -> Unit,
    ): Outcome {
        val k = key(x, z)
        val index = byChunk.getOrPut(dimension) { HashMap() }
        val existing = index[k]
        val record = existing?.chunks?.get(k) ?: ChunkRecord(x, z).also { it.firstSeen = now }
        change(record)
        record.lastSeen = now

        if (record.isEmpty()) {
            if (existing == null) return Outcome(null, emptyList())
            if (existing.announced) {
                existing.changed()
                return Outcome(existing, emptyList())
            }
            existing.chunks.remove(k)
            index.remove(k)
            existing.changed()
            if (existing.chunks.isEmpty()) all.remove(existing)
            return Outcome(null, emptyList())
        }

        if (existing != null) {
            existing.changed()
            return Outcome(existing, emptyList())
        }

        val near = all.filter { it.dimension == dimension && it.reaches(x, z, mergeChunks) }
        val target =
            when {
                near.isEmpty() -> Area(nextId++, dimension).also { all.add(it) }
                else -> near.minWith(compareBy<Area>({ !it.announced }, { it.id }))
            }
        target.chunks[k] = record
        index[k] = target
        val merged = near.filter { it !== target }
        for (other in merged) absorb(target, other, index)
        target.changed()
        trim()
        return Outcome(target, merged)
    }

    private fun absorb(
        into: Area,
        other: Area,
        index: HashMap<Long, Area>,
    ) {
        for ((k, record) in other.chunks) {
            into.chunks[k] = record
            index[k] = into
        }
        other.chunks.clear()
        into.peakScore = max(into.peakScore, other.peakScore)
        if (other.announced && !into.announced) {
            into.announced = true
            into.announcedAt = other.announcedAt
        } else if (other.announced) {
            into.announcedAt = min(into.announcedAt, other.announcedAt)
        }
        all.remove(other)
    }

    /** Adds an area as it was saved, joining any it touches. */
    fun restore(area: Area) {
        if (area.chunks.isEmpty()) return
        val index = byChunk.getOrPut(area.dimension) { HashMap() }
        nextId = max(nextId, area.id + 1)
        all.add(area)
        for ((k, _) in area.chunks) index[k] = area
    }

    fun remove(area: Area) {
        all.remove(area)
        val index = byChunk[area.dimension] ?: return
        for (k in area.chunks.keys) if (index[k] === area) index.remove(k)
    }

    fun clear() {
        all.clear()
        byChunk.clear()
        nextId = 1
    }

    /** Hands out an id for an area made elsewhere, such as one read back from disk. */
    fun nextId(): Int = nextId++

    private fun trim() {
        val candidates = all.count { !it.announced }
        if (candidates <= maxCandidates) return
        val drop = all.filter { !it.announced }.sortedBy { it.lastSeen() }.take(candidates - maxCandidates)
        for (area in drop) remove(area)
    }

    companion object {
        /** A chunk position as one long, x in the high half, as Search packs it. */
        fun key(
            x: Int,
            z: Int,
        ): Long = (x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL)

        fun keyX(key: Long): Int = (key shr 32).toInt()

        fun keyZ(key: Long): Int = key.toInt()
    }
}
