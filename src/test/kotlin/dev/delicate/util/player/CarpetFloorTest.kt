package dev.delicate.util.player

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CarpetFloorTest {
    private val eye = Vec3(0.5, 65.62, 0.5)

    @Test
    fun `spots come nearest first and none lies beyond reach`() {
        val order = CarpetFloor.order(eye, 63, 4.5)
        assertEquals(BlockPos(0, 63, 0), order.first())
        val dists = order.map { (it.x - 0).let { x -> x * x + it.z * it.z } }
        assertEquals(dists.sorted(), dists)
        for (p in order) {
            val dx = eye.x - eye.x.coerceIn(p.x.toDouble(), p.x + 1.0)
            val dz = eye.z - eye.z.coerceIn(p.z.toDouble(), p.z + 1.0)
            val dy = eye.y - eye.y.coerceIn(p.y.toDouble(), p.y + 1.0)
            assertTrue(dx * dx + dy * dy + dz * dz <= 4.5 * 4.5)
        }
        assertTrue(BlockPos(6, 63, 0) !in order)
    }

    @Test
    fun `only a spot with a solid neighbour is picked, working outward`() {
        val order = CarpetFloor.order(eye, 63, 4.5)
        val solid = mutableSetOf(BlockPos(0, 62, 0))
        val free = { p: BlockPos -> p !in solid }
        val isSolid = { p: BlockPos -> p in solid }
        // Only the block under the feet's own underside is solid: that spot comes first, then its ring.
        assertEquals(BlockPos(0, 63, 0), CarpetFloor.next(order, free, isSolid))
        solid += BlockPos(0, 63, 0)
        val second = CarpetFloor.next(order, free, isSolid)!!
        assertEquals(1, Math.abs(second.x) + Math.abs(second.z))
        assertEquals(63, second.y)
    }

    @Test
    fun `nothing is picked with no neighbour or a full floor`() {
        val order = CarpetFloor.order(eye, 63, 4.5)
        assertNull(CarpetFloor.next(order, { true }, { false }))
        assertNull(CarpetFloor.next(order, { false }, { true }))
    }
}
