package dev.delicate.util.anticheat

import kotlin.test.Test
import kotlin.test.assertEquals

class ServerVersionTest {
    @Test
    fun `26 point 3 and later restart on clicks, older versions do not`() {
        val cases =
            mapOf(
                "26.3" to true,
                "26.3.1" to true,
                "26.4" to true,
                "27.1" to true,
                "26.2" to false,
                "26.1.2" to false,
                "1.21.4" to false,
                "1.21.11" to false,
                "1.12.2" to false,
            )
        for ((version, restarts) in cases) assertEquals(restarts, ServerVersion.restartsOnClicks(version), version)
    }

    @Test
    fun `a version not named or not read counts as one that restarts`() {
        assertEquals(true, ServerVersion.restartsOnClicks(null))
        assertEquals(true, ServerVersion.restartsOnClicks(""))
        assertEquals(true, ServerVersion.restartsOnClicks("25w45a"))
        assertEquals(true, ServerVersion.restartsOnClicks("custom"))
    }
}
