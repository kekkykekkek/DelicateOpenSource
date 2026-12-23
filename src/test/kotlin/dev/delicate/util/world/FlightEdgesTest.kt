package dev.delicate.util.world

import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FlightEdgesTest {
    /**
     * A vanilla server and a client with NewChunks, in small. The server makes or loads land in a square [reach] around
     * you, saves what falls out, and sends the nearest [perStep] chunks of a circle [view] around you each step. The
     * client's first verdict on a chunk is kept.
     */
    private class Sim(
        val view: Int,
        val perStep: Int = Int.MAX_VALUE,
    ) {
        val reach = view + FlightEdges.BEYOND_VIEW
        val disk = LongOpenHashSet()
        private val loaded = Long2BooleanOpenHashMap()
        private val client = LongOpenHashSet()
        val fresh = LongOpenHashSet()
        val old = LongOpenHashSet()
        val edges = FlightEdges()

        fun fly(path: List<Pair<Int, Int>>) {
            for ((x, z) in path) step(x, z)
        }

        fun step(
            px: Int,
            pz: Int,
        ) {
            for (x in px - reach..px + reach) {
                for (z in pz - reach..pz + reach) {
                    val key = TrailMath.key(x, z)
                    if (!loaded.containsKey(key)) loaded.put(key, !disk.contains(key))
                }
            }
            val unload = loaded.keys.iterator()
            while (unload.hasNext()) {
                val key = unload.nextLong()
                if (abs(TrailMath.x(key) - px) > reach || abs(TrailMath.z(key) - pz) > reach) {
                    disk.add(key)
                    unload.remove()
                }
            }
            val forget = client.iterator()
            while (forget.hasNext()) {
                if (!inView(forget.nextLong(), px, pz)) forget.remove()
            }

            val due = LongArrayList()
            for (x in px - view - 1..px + view + 1) {
                for (z in pz - view - 1..pz + view + 1) {
                    val key = TrailMath.key(x, z)
                    if (inView(key, px, pz) && !client.contains(key)) due.add(key)
                }
            }
            val nearest = due.toLongArray().sortedBy { abs(TrailMath.x(it) - px) + abs(TrailMath.z(it) - pz) }
            for (key in nearest.take(perStep)) {
                client.add(key)
                edges.arrived(key)
                if (fresh.contains(key) || old.contains(key)) continue
                if (loaded.get(key)) {
                    fresh.add(key)
                    edges.readNew(key)
                } else {
                    old.add(key)
                }
            }
            edges.moved(px, pz, reach, fresh, old)
        }

        /** The old chunks less your own edges, as NewChunks hands them to TrailFinder. */
        fun kept(): LongOpenHashSet {
            val out = LongOpenHashSet()
            val all = old.iterator()
            while (all.hasNext()) {
                val key = all.nextLong()
                if (!edges.edges.contains(key)) out.add(key)
            }
            return out
        }

        private fun inView(
            key: Long,
            px: Int,
            pz: Int,
        ): Boolean {
            val dx = max(0, abs(TrailMath.x(key) - px) - 1)
            val dz = max(0, abs(TrailMath.z(key) - pz) - 1)
            return dx * dx + dz * dz < view * view
        }
    }

    /** The chunks from [x0], [z0] to [x1], [z1], one step at a time. */
    private fun line(
        x0: Int,
        z0: Int,
        x1: Int,
        z1: Int,
    ): List<Pair<Int, Int>> {
        val steps = max(abs(x1 - x0), abs(z1 - z0))
        return (0..steps).map { s -> (x0 + (x1 - x0) * s / steps) to (z0 + (z1 - z0) * s / steps) }
    }

    private fun band(
        xs: IntRange,
        zs: IntRange,
    ): LongOpenHashSet {
        val out = LongOpenHashSet()
        for (x in xs) for (z in zs) out.add(TrailMath.key(x, z))
        return out
    }

    private fun trails(
        fresh: LongOpenHashSet,
        old: LongOpenHashSet,
    ): TrailMath.Found = TrailMath.find(fresh, old, 16.0, 0.5) { false }!!

    /** East, then back west a little south, then east further south, then west to the north: a mower's rows. */
    private val backAndForth =
        line(0, 0, 80, 0) + line(80, 0, 80, 6) + line(80, 6, 0, 6) + line(0, 6, 0, 12) + line(0, 12, 80, 12) +
            line(80, 12, 80, -6) + line(80, -6, 0, -6)

    @Test
    fun `your own back and forth over new land shows no trail`() {
        val sim = Sim(view = 10)
        sim.fly(backAndForth)

        // Without the edges, the band your first row left unsent reads old on the next and looks like a trail.
        assertTrue(sim.old.size > 100, "old chunks: ${sim.old.size}")
        assertTrue(trails(sim.fresh, sim.old).trail.isNotEmpty())
        val kept = sim.kept()
        assertEquals(0, kept.size, "old chunks that are not your own edges")
        assertTrue(trails(sim.fresh, kept).trail.isEmpty())
    }

    @Test
    fun `chunks a fast flight never got sent count as edges too`() {
        // A column of a view-10 circle is 21 chunks: sending 12 a step leaves its far ends behind.
        val sim = Sim(view = 10, perStep = 12)
        sim.fly(backAndForth)

        val inside = sim.edges.edges.count { abs(TrailMath.z(it)) <= 9 && TrailMath.x(it) in 10..70 }
        assertTrue(inside > 0, "edges inside the first row's view")
        assertTrue(sim.old.size > 100, "old chunks: ${sim.old.size}")
        assertEquals(0, sim.kept().size)
        assertTrue(trails(sim.fresh, sim.kept()).trail.isEmpty())
    }

    @Test
    fun `a trail you crossed still counts when you come back along it`() {
        val sim = Sim(view = 10)
        val trail = band(39..41, -60..60)
        sim.disk.addAll(trail)
        sim.fly(line(0, 0, 80, 0) + line(40, 40, 40, -40))

        val judged = trail.filter { sim.fresh.contains(it) || sim.old.contains(it) }
        assertTrue(judged.size > 200, "trail chunks seen: ${judged.size}")
        assertTrue(judged.all { sim.old.contains(it) && !sim.edges.edges.contains(it) }, "the trail stays old and none of it is an edge")
        val kept = sim.kept()
        assertTrue(kept.all { trail.contains(it) }, "everything old left is the trail")
        val found = trails(sim.fresh, kept)
        assertTrue(judged.count { found.trail.contains(it) } * 10 >= judged.size * 9, "trail found: ${found.trail.size} of ${judged.size}")
    }

    @Test
    fun `a trail ahead stays old as you reach it`() {
        val sim = Sim(view = 10)
        val trail = band(60..62, -60..60)
        sim.disk.addAll(trail)
        sim.fly(line(0, 0, 55, 0))
        sim.edges.leftAll(sim.fresh, sim.old)

        assertTrue(trail.count { sim.old.contains(it) } > 30)
        assertTrue(trail.none { sim.edges.edges.contains(it) })
        assertEquals(0, sim.edges.pendingCount)
    }

    @Test
    fun `old land you fly over leaves no edges`() {
        val sim = Sim(view = 10)
        sim.disk.addAll(band(-40..120, -40..40))
        sim.fly(line(0, 0, 80, 0) + line(80, 0, 80, 6) + line(80, 6, 0, 6))

        assertTrue(sim.fresh.isEmpty())
        assertEquals(0, sim.edges.edges.size)
    }

    @Test
    fun `leaving all at once turns what is pending into edges`() {
        val sim = Sim(view = 10)
        sim.fly(line(0, 0, 20, 0))
        val pending = sim.edges.pendingCount
        assertTrue(pending > 0)
        val before = sim.edges.edges.size
        sim.edges.leftAll(sim.fresh, sim.old)
        assertEquals(0, sim.edges.pendingCount)
        assertTrue(sim.edges.edges.size > before)
    }
}
