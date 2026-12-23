package dev.delicate.util.world

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import it.unimi.dsi.fastutil.longs.LongSet
import java.util.function.BooleanSupplier
import java.util.function.LongPredicate
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Finds chunk trails and where they stop, from the chunks the server generated as you arrived (new) and those that
 * already existed (old). Ported from TT (MIT, trime). Keys are packed with x in the high half and z in the low half,
 * the other way round from TT's.
 *
 * A trail is a thin line of old chunks with new chunks on both sides. The edge of a big old region has them on one side
 * only, so it does not count.
 *
 * An end is [Kind.CLOSED] when the land beyond it is new: the trail really stops, usually at a portal or base. It is
 * [Kind.OPEN] when the land beyond was never loaded by you.
 */
object TrailMath {
    /** How far either side to look for new chunks. A trail is at most twice this wide. */
    const val THIN_REACH = 4

    /** Gaps up to this many chunks still join two pieces into one trail. */
    private const val BRIDGE = 4

    /** Pieces smaller than this are noise from patchy terrain. */
    const val MIN_PIECE = 12

    /** Radius around a trail used to judge whether it really runs through new land. */
    private const val RING = 4

    /** Radius around an end checked for the trail carrying on in another direction. */
    private const val BRANCH_REACH = 8

    /**
     * Trail chunks nearer an end than this are its own sides, not a branch: a trail can be seven chunks wide, and from
     * a corner of its tip they lie up to four away.
     */
    const val BRANCH_FROM = 5.0

    /** Trail chunks more than this many degrees off the way the trail came in count as a branch. */
    private const val BRANCH_ANGLE = 60.0
    private const val BRANCH_CHUNKS = 3

    /** How far back from an end, through the trail, its centre line there is taken from, in chunks. */
    private const val TIP_REACH = 12.0

    /** Trail chunks a centre line needs, and how far it must run, before it gives a heading. */
    private const val TIP_CHUNKS = 4
    private const val TIP_RUN = 3.0

    private val AXES = arrayOf(intArrayOf(1, 0), intArrayOf(0, 1), intArrayOf(1, 1), intArrayOf(1, -1))

    enum class Kind { CLOSED, OPEN }

    /** One end of a trail, in chunk coordinates. [dirX], [dirZ] point away from the trail, out of the end. */
    data class End(
        val kind: Kind,
        val x: Int,
        val z: Int,
        val dirX: Double,
        val dirZ: Double,
        val length: Double,
        val quality: Double,
    ) {
        /** Longer trails through cleaner new land rank first. */
        val score: Double get() = length * quality
    }

    /** The chunks of every trail kept, and their ends. */
    class Found(
        val trail: LongOpenHashSet,
        val ends: List<End>,
    )

    fun key(
        x: Int,
        z: Int,
    ): Long = x.toLong() shl 32 or (z.toLong() and 0xFFFFFFFFL)

    fun x(key: Long): Int = (key shr 32).toInt()

    fun z(key: Long): Int = key.toInt()

    /** True when new chunks sit on both sides of this chunk along some axis, within [THIN_REACH]. */
    fun isThin(
        x: Int,
        z: Int,
        newChunks: LongSet,
    ): Boolean {
        for (axis in AXES) {
            if (newAlong(x, z, axis[0], axis[1], newChunks) && newAlong(x, z, -axis[0], -axis[1], newChunks)) return true
        }
        return false
    }

    private fun newAlong(
        x: Int,
        z: Int,
        dx: Int,
        dz: Int,
        newChunks: LongSet,
    ): Boolean {
        for (k in 1..THIN_REACH) {
            if (newChunks.contains(key(x + dx * k, z + dz * k))) return true
        }
        return false
    }

    /**
     * [isThin] as far as can be told with land still loading: new chunks on one side along some axis, and new or
     * unjudged ones on the other.
     */
    fun isThinSoFar(
        x: Int,
        z: Int,
        newChunks: LongSet,
        oldChunks: LongSet,
    ): Boolean {
        for (axis in AXES) {
            if (newAlong(x, z, axis[0], axis[1], newChunks) && openAlong(x, z, -axis[0], -axis[1], newChunks, oldChunks)) return true
            if (newAlong(x, z, -axis[0], -axis[1], newChunks) && openAlong(x, z, axis[0], axis[1], newChunks, oldChunks)) return true
        }
        return false
    }

    /** A new chunk, or one not judged at all, within [THIN_REACH] along ([dx], [dz]). */
    private fun openAlong(
        x: Int,
        z: Int,
        dx: Int,
        dz: Int,
        newChunks: LongSet,
        oldChunks: LongSet,
    ): Boolean {
        for (k in 1..THIN_REACH) {
            val n = key(x + dx * k, z + dz * k)
            if (newChunks.contains(n) || !oldChunks.contains(n)) return true
        }
        return false
    }

    /**
     * Every trail of at least [minLength] chunks through land at least [minQuality] (0 to 1) new, and its ends; null
     * when [cancelled]. Takes seconds on millions of chunks, so call it off the game thread.
     */
    fun find(
        newChunks: LongSet,
        oldChunks: LongSet,
        minLength: Double,
        minQuality: Double,
        cancelled: BooleanSupplier,
    ): Found? {
        val thin = LongOpenHashSet()
        var checked = 0
        val olds = oldChunks.iterator()
        while (olds.hasNext()) {
            val k = olds.nextLong()
            // A chunk both sets claim is ambiguous; leave it out rather than guess.
            if (!newChunks.contains(k) && isThin(x(k), z(k), newChunks)) thin.add(k)
            if ((++checked and 0xFFFF) == 0 && cancelled.asBoolean) return null
        }

        val trail = LongOpenHashSet()
        val ends = ArrayList<End>()
        val visited = LongOpenHashSet()
        val starts = thin.iterator()
        while (starts.hasNext()) {
            if (cancelled.asBoolean) return null

            val start = starts.nextLong()
            if (visited.contains(start)) continue

            val piece = collect(start, thin, visited)
            if (piece.size < MIN_PIECE) continue

            val members = LongOpenHashSet(piece)
            val quality = quality(piece, members, newChunks, oldChunks)
            if (quality < minQuality) continue

            // A trail's two ends are its two members farthest apart: walk from anywhere to the farthest member (a),
            // then from a to the farthest again (b).
            val a = farthest(piece.getLong(0), members, null)
            val fromA = Long2LongOpenHashMap()
            val b = farthest(a, members, fromA)

            val length = pathLength(b, fromA)
            if (length < minLength) continue

            trail.addAll(members)
            addEnd(ends, a, members, length, quality, thin, newChunks, oldChunks)
            addEnd(ends, b, members, length, quality, thin, newChunks, oldChunks)
        }
        return Found(trail, ends)
    }

    private fun collect(
        start: Long,
        thin: LongSet,
        visited: LongSet,
    ): LongArrayList {
        val piece = LongArrayList()
        val stack = LongArrayList()
        stack.add(start)
        visited.add(start)

        while (!stack.isEmpty) {
            val k = stack.removeLong(stack.size - 1)
            piece.add(k)
            val x = x(k)
            val z = z(k)
            for (i in -BRIDGE..BRIDGE) {
                for (j in -BRIDGE..BRIDGE) {
                    val n = key(x + i, z + j)
                    if (thin.contains(n) && visited.add(n)) stack.add(n)
                }
            }
        }
        return piece
    }

    /** Share of the land around the trail that is new, as opposed to other old chunks. */
    private fun quality(
        piece: LongArrayList,
        members: LongSet,
        newChunks: LongSet,
        oldChunks: LongSet,
    ): Double {
        val ring = LongOpenHashSet()
        for (idx in 0 until piece.size) {
            val k = piece.getLong(idx)
            val x = x(k)
            val z = z(k)
            for (i in -RING..RING) {
                for (j in -RING..RING) {
                    val n = key(x + i, z + j)
                    if (!members.contains(n)) ring.add(n)
                }
            }
        }

        var fresh = 0
        var old = 0
        val around = ring.iterator()
        while (around.hasNext()) {
            val n = around.nextLong()
            if (newChunks.contains(n)) {
                fresh++
            } else if (oldChunks.contains(n)) {
                old++
            }
        }
        return if (fresh + old == 0) 0.0 else fresh.toDouble() / (fresh + old)
    }

    /** Breadth-first walk through the trail. Returns the last member reached; records parents if asked. */
    private fun farthest(
        from: Long,
        members: LongSet,
        parents: Long2LongOpenHashMap?,
    ): Long {
        val seen = LongOpenHashSet()
        val queue = LongArrayFIFOQueue()
        queue.enqueue(from)
        seen.add(from)
        var last = from

        while (!queue.isEmpty) {
            val k = queue.dequeueLong()
            last = k
            val x = x(k)
            val z = z(k)
            for (i in -BRIDGE..BRIDGE) {
                for (j in -BRIDGE..BRIDGE) {
                    val n = key(x + i, z + j)
                    if (members.contains(n) && seen.add(n)) {
                        parents?.put(n, k)
                        queue.enqueue(n)
                    }
                }
            }
        }
        return last
    }

    private fun pathLength(
        end: Long,
        parents: Long2LongOpenHashMap,
    ): Double {
        var length = 0.0
        var k = end
        while (parents.containsKey(k)) {
            val p = parents.get(k)
            length += hypot((x(k) - x(p)).toDouble(), (z(k) - z(p)).toDouble())
            k = p
        }
        return length
    }

    /**
     * Looks past [end] along the trail's own centre line and judges what is there. The farthest chunk of a wide trail
     * often sits at a corner of its tip, so the line is the long axis of the trail chunks within [TIP_REACH].
     */
    private fun addEnd(
        ends: MutableList<End>,
        end: Long,
        members: LongSet,
        length: Double,
        quality: Double,
        thin: LongSet,
        newChunks: LongSet,
        oldChunks: LongSet,
    ) {
        val near = nearEnd(end, members)
        if (near.size < TIP_CHUNKS) return
        var mx = 0.0
        var mz = 0.0
        for (i in 0 until near.size) {
            mx += x(near.getLong(i))
            mz += z(near.getLong(i))
        }
        mx /= near.size
        mz /= near.size
        var sxx = 0.0
        var szz = 0.0
        var sxz = 0.0
        for (i in 0 until near.size) {
            val dx = x(near.getLong(i)) - mx
            val dz = z(near.getLong(i)) - mz
            sxx += dx * dx
            szz += dz * dz
            sxz += dx * dz
        }
        val angle = 0.5 * atan2(2 * sxz, sxx - szz)
        var ux = cos(angle)
        var uz = sin(angle)
        // Out of the end, not back along the trail.
        if ((x(end) - mx) * ux + (z(end) - mz) * uz < 0) {
            ux = -ux
            uz = -uz
        }

        // How far the trail runs along the line here, and where it leaves the trail.
        var back = 0.0
        var front = 0.0
        for (i in 0 until near.size) {
            val along = (x(near.getLong(i)) - mx) * ux + (z(near.getLong(i)) - mz) * uz
            back = minOf(back, along)
            front = maxOf(front, along)
        }
        if (front - back < TIP_RUN) return
        val lineX = mx + ux * front
        val lineZ = mz + uz * front
        var tip = end
        var best = Double.MAX_VALUE
        for (i in 0 until near.size) {
            val k = near.getLong(i)
            val d = hypot(x(k) - lineX, z(k) - lineZ)
            if (d < best) {
                best = d
                tip = k
            }
        }

        // The far point of a trail is often a short stub just past a sharp turn, with the trail carrying on sideways.
        // That is a bend, not an end.
        val isTrail = LongPredicate { thin.contains(it) }
        if (branchDirection(x(tip), z(tip), ux, uz, BRANCH_FROM, bodyHalfWidth(x(tip), z(tip), ux, uz, isTrail), isTrail) != null) return

        val kind = judgeBeyond(x(tip), z(tip), ux, uz, newChunks, oldChunks) ?: return
        ends.add(End(kind, x(tip), z(tip), ux, uz, length, quality))
    }

    /** The trail's chunks within [TIP_REACH] of [end], reached through the trail. */
    private fun nearEnd(
        end: Long,
        members: LongSet,
    ): LongArrayList {
        val near = LongArrayList()
        val seen = LongOpenHashSet()
        val queue = LongArrayFIFOQueue()
        queue.enqueue(end)
        seen.add(end)
        while (!queue.isEmpty) {
            val k = queue.dequeueLong()
            near.add(k)
            for (i in -BRIDGE..BRIDGE) {
                for (j in -BRIDGE..BRIDGE) {
                    val n = key(x(k) + i, z(k) + j)
                    if (!members.contains(n) || hypot((x(n) - x(end)).toDouble(), (z(n) - z(end)).toDouble()) > TIP_REACH) continue
                    if (seen.add(n)) queue.enqueue(n)
                }
            }
        }
        return near
    }

    /**
     * Looks around ([x], [z]) for trail chunks well off the way the trail came in (the way back is -([ux], [uz])).
     * Returns the summed direction to them when they form a real branch, else null. Chunks closer than [minDist] are
     * ignored.
     */
    fun branchDirection(
        x: Int,
        z: Int,
        ux: Double,
        uz: Double,
        minDist: Double,
        bodyHalfWidth: Double,
        isTrail: LongPredicate,
    ): DoubleArray? {
        val minBackCos = cos(Math.toRadians(BRANCH_ANGLE))
        var sx = 0.0
        var sz = 0.0
        var count = 0

        for (i in -BRANCH_REACH..BRANCH_REACH) {
            for (j in -BRANCH_REACH..BRANCH_REACH) {
                val d = hypot(i.toDouble(), j.toDouble())
                if (d < minDist || d > BRANCH_REACH) continue
                if (-(i * ux + j * uz) / d >= minBackCos) continue // part of the way back
                // The trail's own width beside its tip: not ahead of it, and no farther out than the trail is wide.
                if (i * ux + j * uz <= 1.0 && abs(j * ux - i * uz) <= bodyHalfWidth + 0.5) continue
                if (!isTrail.test(key(x + i, z + j))) continue
                sx += i / d
                sz += j / d
                count++
            }
        }

        return if (count >= BRANCH_CHUNKS) doubleArrayOf(sx, sz) else null
    }

    /**
     * How far trail chunks reach either side of the line through ([x], [z]) along ([ux], [uz]), one to four chunks back
     * from it: the trail's half-width at its tip.
     */
    fun bodyHalfWidth(
        x: Int,
        z: Int,
        ux: Double,
        uz: Double,
        isTrail: LongPredicate,
    ): Double {
        var half = 0.0
        for (i in -BRANCH_REACH..BRANCH_REACH) {
            for (j in -BRANCH_REACH..BRANCH_REACH) {
                val along = i * ux + j * uz
                val side = abs(j * ux - i * uz)
                if (along < -BODY_BACK || along > -1.0 || side > BRANCH_REACH || side <= half) continue
                if (isTrail.test(key(x + i, z + j))) half = side
            }
        }
        return half
    }

    /**
     * Samples a 3-wide strip 2 to 10 chunks past ([x], [z]) in direction ([ux], [uz]). New land is [Kind.CLOSED], land
     * never loaded is [Kind.OPEN], and null means more old land, so this is no end.
     */
    fun judgeBeyond(
        x: Int,
        z: Int,
        ux: Double,
        uz: Double,
        newChunks: LongSet,
        oldChunks: LongSet,
    ): Kind? {
        var fresh = 0
        var old = 0
        var unknown = 0
        for (k in 2..10) {
            for (lat in -1..1) {
                val n = key((x + ux * k - uz * lat).roundToInt(), (z + uz * k + ux * lat).roundToInt())
                when {
                    oldChunks.contains(n) -> old++
                    newChunks.contains(n) -> fresh++
                    else -> unknown++
                }
            }
        }

        val total = fresh + old + unknown
        if (fresh >= CLOSED_SHARE * total) return Kind.CLOSED
        if (unknown >= OPEN_SHARE * total) return Kind.OPEN
        return null
    }

    /** How far back from a tip the trail's width is measured, in chunks. */
    private const val BODY_BACK = 4.0

    private const val CLOSED_SHARE = 0.7
    private const val OPEN_SHARE = 0.5
}
