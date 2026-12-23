package dev.delicate.util.player

import dev.delicate.util.player.ElytraDrive.Drive
import net.minecraft.world.phys.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ElytraDriveTest {
    @Test
    fun `the modes another module can fly, and how`() {
        assertEquals(Drive.LENT, ElytraDrive.driveOf("Control"))
        assertEquals(Drive.LENT, ElytraDrive.driveOf("Packet"))
        for (m in listOf("Grim", "Firework", "Pitch40")) assertEquals(Drive.VIEW, ElytraDrive.driveOf(m))
        assertNull(ElytraDrive.driveOf("Bounce"))
    }

    @Test
    fun `each mode turns short of the heights by what it carries past`() {
        assertEquals(1.0, ElytraDrive.heightMargin("Control"))
        assertEquals(4.0, ElytraDrive.heightMargin("Grim"))
        assertEquals(12.0, ElytraDrive.heightMargin("Pitch40"))
        assertEquals(4.0, ElytraDrive.heightMargin("Bounce"))
    }

    @Test
    fun `a move's view and Grim's climb keys`() {
        val (yaw, pitch) = ElytraDrive.aim(Vec3(1.0, 0.0, 0.0))!!
        assertEquals(-90f, yaw, 1e-4f)
        assertEquals(0f, pitch, 1e-4f)
        assertEquals(-45f, ElytraDrive.aim(Vec3(0.0, 1.0, 1.0))!!.second, 1e-4f)
        assertNull(ElytraDrive.aim(Vec3(0.0, 0.5, 0.0)))
        assertEquals(true to false, ElytraDrive.climbKeys(Vec3(1.0, 0.3, 0.0), 0.5))
        assertEquals(false to false, ElytraDrive.climbKeys(Vec3(1.0, 0.1, 0.0), 0.5))
        assertEquals(false to true, ElytraDrive.climbKeys(Vec3(1.0, -0.3, 0.0), 0.5))
    }
}
