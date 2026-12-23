package dev.delicate.util.combat

import kotlin.test.Test
import kotlin.test.assertEquals

class ChargeReportTest {
    @Test
    fun `a charge the server shows the health for says what it took and what is left`() {
        assertEquals(
            "charge landed on §fSteve§r for §c6.9§r, §f13.1§r left",
            ChargeReport.describe("Steve", 6.9f, 13.1f, popped = false, killed = false),
        )
    }

    @Test
    fun `whole points drop the tenth`() {
        assertEquals(
            "charge landed on §fSteve§r for §c12§r, §f8§r left",
            ChargeReport.describe("Steve", 12f, 8f, popped = false, killed = false),
        )
    }

    @Test
    fun `a pop or a kill is said instead of what is left`() {
        assertEquals("charge landed on §fSteve§r, §cpopped a totem§r", ChargeReport.describe("Steve", null, null, popped = true, killed = false))
        assertEquals(
            "charge landed on §fSteve§r for §c20§r, §ckilled§r",
            ChargeReport.describe("Steve", 20f, null, popped = false, killed = true),
        )
    }

    @Test
    fun `a server hiding health gets the plain line`() {
        assertEquals("charge landed on §fSteve§r", ChargeReport.describe("Steve", null, 20f, popped = false, killed = false))
    }
}
