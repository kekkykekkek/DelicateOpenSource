package dev.delicate.util.combat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpearPickTest {
    // Spear multipliers run from wood's 0.7 to netherite's 1.2.
    private val wood = 0.7f
    private val diamond = 1.075f
    private val netherite = 1.2f

    @Test
    fun `gliding, the harder-hitting material wins whatever its Lunge`() {
        val netheriteBare = SpearPick.chargeScore(netherite, 0, 0, gliding = true, lunging = false)
        val woodLunge = SpearPick.chargeScore(wood, 0, 3, gliding = true, lunging = false)
        assertTrue(netheriteBare > woodLunge)
    }

    @Test
    fun `gliding, Sharpness breaks a tie between spears of one material`() {
        val plain = SpearPick.chargeScore(netherite, 0, 0, gliding = true, lunging = false)
        val sharp = SpearPick.chargeScore(netherite, 5, 0, gliding = true, lunging = false)
        assertEquals(3.0, sharp - plain, 1.0e-9)
    }

    @Test
    fun `on foot and lunging, a Lunge spear beats a bare one, as before`() {
        val netheriteBare = SpearPick.chargeScore(netherite, 5, 0, gliding = false, lunging = true)
        val woodLunge = SpearPick.chargeScore(wood, 0, 1, gliding = false, lunging = true)
        assertTrue(woodLunge > netheriteBare)
    }

    @Test
    fun `on foot without lunging, Lunge counts for nothing`() {
        val netheriteBare = SpearPick.chargeScore(netherite, 0, 0, gliding = false, lunging = false)
        val woodLunge = SpearPick.chargeScore(wood, 0, 3, gliding = false, lunging = false)
        assertTrue(netheriteBare > woodLunge)
    }

    @Test
    fun `a stronger material can outweigh a level of Lunge`() {
        val diamondLunge2 = SpearPick.chargeScore(diamond, 0, 2, gliding = false, lunging = true)
        val woodLunge3 = SpearPick.chargeScore(wood, 0, 3, gliding = false, lunging = true)
        assertTrue(diamondLunge2 > woodLunge3)
    }

    @Test
    fun `Sharpness gives half a point a level plus half`() {
        assertEquals(0.0, SpearPick.sharpnessBonus(0), 1.0e-9)
        assertEquals(1.0, SpearPick.sharpnessBonus(1), 1.0e-9)
        assertEquals(3.0, SpearPick.sharpnessBonus(5), 1.0e-9)
    }

    @Test
    fun `a spear at Min Durability is left alone, one past it is used`() {
        assertFalse(SpearPick.durable(5, 5))
        assertTrue(SpearPick.durable(6, 5))
        assertTrue(SpearPick.durable(1, 0))
        assertTrue(SpearPick.durable(Int.MAX_VALUE, 200))
    }

    @Test
    fun `a pop in the last 5 s is the most exposed, then armour with no totem in hand`() {
        assertEquals(SpearPick.JUST_POPPED, SpearPick.exposure(1200L, armoured = true, holdsTotem = true))
        assertEquals(SpearPick.NO_TOTEM, SpearPick.exposure(null, armoured = true, holdsTotem = false))
        assertEquals(SpearPick.NO_TOTEM, SpearPick.exposure(9000L, armoured = true, holdsTotem = false))
        assertEquals(SpearPick.GUARDED, SpearPick.exposure(9000L, armoured = true, holdsTotem = true))
    }

    @Test
    fun `a fresh spawn in no armour is not exposed for holding no totem`() {
        assertEquals(SpearPick.GUARDED, SpearPick.exposure(null, armoured = false, holdsTotem = false))
    }

    private data class Seen(
        val name: String,
        val exposure: Int,
        val metric: Double,
    )

    @Test
    fun `the most exposed target wins first, then the best by Priority`() {
        val near = Seen("near", SpearPick.GUARDED, 4.0)
        val popped = Seen("popped", SpearPick.JUST_POPPED, 64.0)
        val bare = Seen("bare", SpearPick.NO_TOTEM, 25.0)
        assertEquals(popped, SpearPick.best(listOf(near, bare, popped), { it.exposure }, { it.metric }))
        assertEquals(bare, SpearPick.best(listOf(near, bare), { it.exposure }, { it.metric }))
    }

    @Test
    fun `with exposure all alike it is the Priority alone`() {
        val near = Seen("near", SpearPick.GUARDED, 4.0)
        val far = Seen("far", SpearPick.GUARDED, 64.0)
        assertEquals(near, SpearPick.best(listOf(far, near), { it.exposure }, { it.metric }))
        assertEquals(null, SpearPick.best(emptyList<Seen>(), { it.exposure }, { it.metric }))
    }
}
