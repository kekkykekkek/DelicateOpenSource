package dev.delicate.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ConcurrentReadTest {
    @Test
    fun `a clean read returns on the first try`() {
        var calls = 0
        val result =
            ConcurrentRead.retrying(3) {
                calls++
                "steve"
            }
        assertEquals("steve", result)
        assertEquals(1, calls)
    }

    @Test
    fun `a map changed mid-iteration is read again and still finds the name`() {
        // Mirrors the vanilla crash: iterating the tab list's values while another write lands.
        val players = HashMap((1..10).associateWith { "p$it" })
        var calls = 0
        val found =
            ConcurrentRead.retrying(3) {
                calls++
                players.values.firstOrNull { name ->
                    if (calls == 1 && name == players.values.first()) players[99] = "late joiner"
                    name.equals("P7", ignoreCase = true)
                }
            }
        assertEquals("p7", found)
        assertEquals(2, calls)
    }

    @Test
    fun `a read that keeps colliding gives up with null`() {
        var calls = 0
        val result =
            ConcurrentRead.retrying(3) {
                calls++
                throw ConcurrentModificationException()
            }
        assertNull(result)
        assertEquals(3, calls)
    }

    @Test
    fun `a missing player stays missing`() {
        assertNull(ConcurrentRead.retrying<String?>(3) { null })
    }

    @Test
    fun `other errors are not swallowed`() {
        assertFailsWith<IllegalStateException> { ConcurrentRead.retrying(3) { error("boom") } }
    }
}
