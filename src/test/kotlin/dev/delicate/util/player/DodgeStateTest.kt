package dev.delicate.util.player

import dev.delicate.util.player.DodgePlanner.Danger
import dev.delicate.util.player.DodgeState.Act
import dev.delicate.util.player.DodgeState.Event
import dev.delicate.util.player.DodgeState.Phase
import net.minecraft.world.phys.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DodgeStateTest {
    private val hover = DodgeState.Config(idleTicks = 20, flyBack = true, toSpot = true, arrive = ReturnHoming.ARRIVE)
    private val here = Vec3(0.5, 200.0, 0.5)

    private fun sight(
        danger: Danger = Danger.CLEAR,
        input: Boolean = false,
        at: Vec3 = here,
        others: Boolean = false,
        spot: Boolean = false,
        busy: Boolean = false,
        flying: Boolean = true,
    ) = DodgeState.Sight(input, flying, busy, danger, at, others, spot)

    private fun dodging(config: DodgeState.Config = hover) = DodgeState().also { s ->
        repeat(config.idleTicks) { s.tick(config, sight()) }
        assertEquals(Act.DODGE, s.tick(config, sight(Danger.HIT)))
    }

    private fun waiting() = dodging().also {
        assertEquals(Act.NONE, it.tick(hover, sight()))
        assertEquals(Phase.WAIT, it.phase)
    }

    @Test
    fun `nothing happens before a second without movement input`() {
        val s = DodgeState()
        repeat(19) { assertEquals(Act.NONE, s.tick(hover, sight(Danger.HIT))) }
        assertEquals(Act.DODGE, s.tick(hover, sight(Danger.HIT)))
        assertEquals(Event.DODGED, s.event)
        assertEquals(here, s.spot)
    }

    @Test
    fun `a key hands the flight back at once with Only When Idle on`() {
        val s = dodging()
        assertEquals(Act.NONE, s.tick(hover, sight(Danger.HIT, input = true)))
        assertEquals(Phase.IDLE, s.phase)
        assertNull(s.spot)
    }

    @Test
    fun `with Only When Idle off it dodges while a key is held, then hands straight back`() {
        val off = DodgeState.Config(0, true, true, ReturnHoming.ARRIVE)
        val s = DodgeState()
        assertEquals(Act.DODGE, s.tick(off, sight(Danger.HIT, input = true)))
        assertNull(s.spot)
        assertEquals(Act.NONE, s.tick(off, sight(input = true)))
        assertEquals(Phase.IDLE, s.phase)
    }

    @Test
    fun `a dodge holds through NEAR and ends only when clear`() {
        val s = dodging()
        assertEquals(Act.DODGE, s.tick(hover, sight(Danger.NEAR)))
        assertEquals(Phase.DODGE, s.phase)
    }

    @Test
    fun `a hover flies back to the spot RETURN_TICKS after the course clears`() {
        val s = waiting()
        repeat(DodgeState.RETURN_TICKS - 1) { assertEquals(Act.NONE, s.tick(hover, sight(at = here.add(3.0, 0.0, 0.0)))) }
        assertEquals(Act.RETURN, s.tick(hover, sight(at = here.add(3.0, 0.0, 0.0))))
        assertEquals(Act.STOP, s.tick(hover, sight()))
        assertEquals(Act.STOP, s.tick(hover, sight()))
        assertEquals(Phase.IDLE, s.phase)
    }

    @Test
    fun `the return waits while an arrow's path still crosses the spot`() {
        val s = waiting()
        repeat(30) { assertEquals(Act.NONE, s.tick(hover, sight(spot = true))) }
        assertEquals(Phase.WAIT, s.phase)
    }

    @Test
    fun `a glide never flies back`() {
        val glide = DodgeState.Config(20, true, false, ElytraDrive.GLIDE_ARRIVE)
        val s = dodging(glide)
        assertNull(s.spot)
        s.tick(glide, sight())
        assertEquals(Phase.IDLE, s.phase)
    }

    @Test
    fun `no return while ElytraAvoid flees or returns`() {
        val s = DodgeState()
        repeat(20) { s.tick(hover, sight(others = true)) }
        assertEquals(Act.DODGE, s.tick(hover, sight(Danger.HIT, others = true)))
        assertNull(s.spot)
        s.tick(hover, sight(others = true))
        assertEquals(Phase.IDLE, s.phase)
        val w = waiting()
        w.tick(hover, sight(others = true))
        assertEquals(Phase.IDLE, w.phase)
        assertNull(w.spot)
    }

    @Test
    fun `dodging is true from the tick the hit is seen`() {
        val s = dodging()
        assertTrue(s.dodging)
        s.tick(hover, sight())
        assertFalse(s.dodging)
    }

    @Test
    fun `a new hit during the return dodges again and keeps the spot`() {
        val s = waiting()
        repeat(DodgeState.RETURN_TICKS) { s.tick(hover, sight(at = here.add(3.0, 0.0, 0.0))) }
        assertEquals(Act.DODGE, s.tick(hover, sight(Danger.HIT, at = here.add(2.0, 0.0, 0.0))))
        assertEquals(here, s.spot)
    }

    @Test
    fun `SpearGun's chase pauses it and keeps the spot`() {
        val s = waiting()
        assertEquals(Act.NONE, s.tick(hover, sight(Danger.HIT, busy = true)))
        assertEquals(Phase.WAIT, s.phase)
        assertEquals(here, s.spot)
    }

    @Test
    fun `leaving flight forgets everything`() {
        val s = waiting()
        s.tick(hover, sight(flying = false))
        assertEquals(Phase.IDLE, s.phase)
        assertNull(s.spot)
    }

    @Test
    fun `rest is still only for a hover nobody else is flying`() {
        val ours = Vec3(1.4, 0.0, 0.0)
        assertEquals(Vec3.ZERO, DodgeState.rest(holdsStill = true, keysHeld = false, othersActive = false, phase = Phase.IDLE, ours = ours))
        assertEquals(Vec3.ZERO, DodgeState.rest(holdsStill = true, keysHeld = false, othersActive = false, phase = Phase.DODGE, ours = ours))
        assertEquals(ours, DodgeState.rest(holdsStill = true, keysHeld = false, othersActive = true, phase = Phase.IDLE, ours = ours))
        assertEquals(ours, DodgeState.rest(holdsStill = true, keysHeld = false, othersActive = false, phase = Phase.RETURN, ours = ours))
        assertEquals(ours, DodgeState.rest(holdsStill = true, keysHeld = true, othersActive = false, phase = Phase.IDLE, ours = ours))
        assertEquals(ours, DodgeState.rest(holdsStill = false, keysHeld = false, othersActive = false, phase = Phase.IDLE, ours = ours))
    }

    @Test
    fun `a return that stops getting nearer gives up`() {
        val s = waiting()
        val stuck = here.add(10.0, 0.0, 0.0)
        repeat(DodgeState.RETURN_TICKS + ReturnHoming.GIVE_UP_TICKS + 1) { s.tick(hover, sight(at = stuck)) }
        assertEquals(Event.GAVE_UP, s.event)
        assertEquals(Phase.IDLE, s.phase)
    }
}
