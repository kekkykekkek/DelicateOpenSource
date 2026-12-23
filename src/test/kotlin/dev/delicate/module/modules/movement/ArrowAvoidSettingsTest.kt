package dev.delicate.module.modules.movement

import dev.delicate.module.Category
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ArrowAvoidSettingsTest {
    @Test
    fun `defaults are safe for every user`() {
        val m = ArrowAvoid()
        assertEquals(480, m.maxHeight.value)
        assertEquals(-64, m.minHeight.value)
        assertTrue(m.onlyWhenIdle.value)
        assertTrue(m.flyBack.value)
        assertTrue(m.ignoreOwn.value)
        assertTrue(m.ignoreFriends.value)
        assertFalse(m.allProjectiles.value)
        assertEquals(20, m.lookAhead.value)
        assertTrue(m.notify.value)
        assertEquals(Category.MOVEMENT, m.category)
        assertFalse(m.enabled)
    }

    @Test
    fun `settings read in the design's order`() {
        val names = listOf("All Projectiles", "Ignore Own", "Ignore Friends", "Look Ahead", "Only When Idle", "Return", "Max Height", "Min Height", "Notify")
        assertEquals(names, ArrowAvoid().settings.map { it.name }.filter { it in names })
    }
}
