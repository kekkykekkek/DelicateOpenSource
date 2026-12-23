package dev.delicate.util.anticheat

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PingOrderTest {
    private val ping = Any()
    private val other = Any()

    @AfterTest
    fun clear() = PingOrder.reset()

    private fun arrive(packet: Any) = PingOrder.arrived(packet, ping = packet === ping, update = packet !== ping && packet !== other)

    private fun handled(packet: Any): Boolean {
        PingOrder.handling(packet)
        val mark = PingOrder.afterPing()
        PingOrder.handling(null)
        return mark
    }

    @Test
    fun `an update straight after a ping is marked, one after anything else is not`() {
        val first = Any()
        val second = Any()
        arrive(ping)
        arrive(first)
        arrive(other)
        arrive(second)
        assertTrue(handled(first))
        assertFalse(handled(second))
    }

    @Test
    fun `updates queued together keep their own marks`() {
        // R1 arrives with nothing before it, R2 straight after a ping, and both wait for the main thread.
        val r1 = Any()
        val r2 = Any()
        arrive(other)
        arrive(r1)
        arrive(ping)
        arrive(r2)
        assertFalse(handled(r1))
        assertTrue(handled(r2))
    }

    @Test
    fun `two updates after one ping, only the first came straight after it`() {
        val first = Any()
        val second = Any()
        arrive(ping)
        arrive(first)
        arrive(second)
        assertTrue(handled(first))
        assertFalse(handled(second))
    }

    @Test
    fun `nothing being handled, or a packet that was never marked, reads as no ping`() {
        assertFalse(PingOrder.afterPing())
        assertFalse(handled(Any()))
    }

    @Test
    fun `a mark is gone once its update has been handled`() {
        val update = Any()
        arrive(ping)
        arrive(update)
        assertTrue(handled(update))
        assertFalse(handled(update))
    }
}
