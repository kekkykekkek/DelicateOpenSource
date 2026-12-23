package dev.delicate.util.player

import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GrimFireworkBoxTest {
    private val margin = 0.03

    @Test
    fun `along the look a rocket allows up to 1_7 a tick, and back only the padding`() {
        assertEquals(1.7 - margin, GrimFireworkBox.within(5.0, 0.0, 0.0, 1.0, 1.0, margin, 0.0), 1e-9)
        assertEquals(-0.17 + margin, GrimFireworkBox.within(-5.0, 0.0, 0.0, 1.0, 1.0, margin, 0.0), 1e-9)
        assertEquals(0.0, GrimFireworkBox.within(0.0, 0.0, 0.0, 1.0, 1.0, margin, 0.0), 1e-9)
    }

    @Test
    fun `the range is measured from the start velocity, so a push the prediction does not know of is not in it`() {
        // A tick that starts at rest: whatever a rocket pushed into our motion since, Grim's range is about the start.
        val stop = GrimFireworkBox.clamp(Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3(0.0, 0.0, 1.0), Vec3(0.0, 0.0, 1.0), margin, Vec3.ZERO)
        assertEquals(Vec3.ZERO, stop)
        // Starting at 1.2 forward, the box still reaches 1.7 forward and back down to a stop.
        assertEquals(0.0, GrimFireworkBox.within(0.0, 1.2, 1.2, 1.0, 1.0, margin, 1.2), 1e-9)
        assertEquals(1.7 - margin, GrimFireworkBox.within(3.0, 1.2, 1.2, 1.0, 1.0, margin, 1.2), 1e-9)
    }

    @Test
    fun `each axis has its own 1_7, so a heading between the axes goes faster`() {
        val diagonal = Vec3(sqrt(0.5), 0.0, sqrt(0.5))
        val move = GrimFireworkBox.clamp(Vec3(3.0, 0.0, 3.0), Vec3.ZERO, Vec3.ZERO, diagonal, diagonal, margin, Vec3.ZERO)
        assertEquals(1.7 - margin, move.x, 1e-9)
        assertEquals(1.7 - margin, move.z, 1e-9)
        assertTrue(sqrt(move.x * move.x + move.z * move.z) > 2.3)
    }

    @Test
    fun `a margin wider than the box leaves the fallback`() {
        assertEquals(0.4, GrimFireworkBox.within(1.0, 0.0, 0.0, 0.0, 0.0, 0.2, 0.4), 1e-9)
    }

    @Test
    fun `a sideways axis opens only once the view turns toward it`() {
        assertEquals(0.14, GrimFireworkBox.within(1.4, 0.0, 0.0, 0.0, 0.0, 0.03, 0.0), 1e-9)
        assertEquals(1.257, GrimFireworkBox.within(1.4, 0.0, 0.0, 0.7071, 0.0, 0.03, 0.0), 1e-3)
    }
}
