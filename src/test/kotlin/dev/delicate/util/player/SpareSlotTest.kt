package dev.delicate.util.player

import kotlin.test.Test
import kotlin.test.assertEquals

class SpareSlotTest {
    private fun pick(
        empty: Set<Int>,
        selected: Int = 0,
        sent: Int = 0,
    ) = OffhandManager.spareSlot(selected, sent) { it in empty }

    @Test
    fun `takes the last empty hotbar slot`() {
        assertEquals(8, pick(setOf(3, 5, 8)))
        assertEquals(5, pick(setOf(3, 5)))
    }

    @Test
    fun `never takes the slot in hand or the one the server holds`() {
        assertEquals(5, pick(setOf(3, 5, 8), selected = 8))
        assertEquals(3, pick(setOf(3, 5, 8), selected = 8, sent = 5))
    }

    @Test
    fun `a full hotbar has no spare slot`() {
        assertEquals(-1, pick(emptySet()))
        assertEquals(-1, pick(setOf(4), selected = 4))
    }
}
