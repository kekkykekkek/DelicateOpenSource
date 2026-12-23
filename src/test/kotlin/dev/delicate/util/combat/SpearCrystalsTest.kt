package dev.delicate.util.combat

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpearCrystalsTest {
    @Test
    fun `on foot, a crystal to place this tick hands AutoCrystal the turn`() {
        assertTrue(SpearCrystals.crystalTurn(onFoot = true, shotTick = 100, now = 100))
    }

    @Test
    fun `gliding, the spear keeps the hand whatever AutoCrystal has`() {
        assertFalse(SpearCrystals.crystalTurn(onFoot = false, shotTick = 100, now = 100))
    }

    @Test
    fun `the turn holds through the ticks a placed crystal takes its spot`() {
        assertTrue(SpearCrystals.crystalTurn(onFoot = true, shotTick = 100, now = 110))
    }

    @Test
    fun `the turn ends once AutoCrystal has had nothing for a while`() {
        assertFalse(SpearCrystals.crystalTurn(onFoot = true, shotTick = 100, now = 111))
        assertFalse(SpearCrystals.crystalTurn(onFoot = true, shotTick = Int.MIN_VALUE / 2, now = 100))
    }
}
