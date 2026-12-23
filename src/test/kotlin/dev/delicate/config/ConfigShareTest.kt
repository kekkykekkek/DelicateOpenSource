package dev.delicate.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ConfigShareTest {
    @Test
    fun `a code over 256 KiB is refused before it is unpacked`() {
        val problem = assertFailsWith<IllegalArgumentException> { ConfigShare.decode("DLC1:" + "A".repeat(262_140)) }
        assertTrue("too long to be a config" in problem.message.orEmpty(), problem.message)
    }

    @Test
    fun `the share line says the code is public and how to take it down`() {
        GlobalSettings.prefix = "!"
        try {
            val line = ConfigShare.shareLine(ConfigShare.ShareResult("7K2Q-X9MD", "DLC1:x", "1 module, 0 changed settings", null, canTakeDown = true))
            assertTrue("It is public" in line, line)
            assertTrue("180 days" in line, line)
            assertTrue("!config unshare 7K2Q-X9MD" in line, line)
            val before = ConfigShare.shareLine(ConfigShare.ShareResult("7K2Q-X9MD", "DLC1:x", "1 module, 0 changed settings", null, canTakeDown = false))
            assertTrue("cannot take the code down" in before, before)
        } finally {
            GlobalSettings.prefix = "."
        }
    }

    @Test
    fun `a code round-trips`() {
        assertEquals(1, ConfigShare.decode(ConfigShare.PREFIX + ConfigShare.encode("""{"format":1}"""))["format"].asInt)
    }
}
