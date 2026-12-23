package dev.delicate.util.player

import dev.delicate.util.player.AvoidState.Act
import dev.delicate.util.player.AvoidState.Event
import dev.delicate.util.player.AvoidState.Phase
import net.minecraft.world.phys.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AvoidStateTest {
    private val idleTicks = 60
    private val returnTicks = 100
    private val config =
        AvoidState.Config(distance = 32.0, idleTicks = idleTicks, flyBack = true, returnTicks = returnTicks, disconnect = false, disconnectDistance = 6.0)
    private val here = Vec3(0.5, 200.0, 0.5)
    private val far = Double.POSITIVE_INFINITY

    private fun sight(
        nearest: Double = far,
        input: Boolean = false,
        flying: Boolean = true,
        spear: Boolean = false,
        at: Vec3 = here,
        watched: Boolean = false,
    ) = AvoidState.Sight(input, flying, spear, at, nearest, watched)

    /** A state that has been idle long enough and is fleeing someone 20 blocks off. */
    private fun fleeing(config: AvoidState.Config = this.config): AvoidState {
        val state = AvoidState()
        repeat(idleTicks) { state.tick(config, sight()) }
        assertEquals(Act.FLEE, state.tick(config, sight(20.0)))
        return state
    }

    @Test
    fun `nothing happens before Idle Time without movement input`() {
        val state = AvoidState()
        repeat(idleTicks - 1) { assertEquals(Act.NONE, state.tick(config, sight(20.0))) }
        assertEquals(Act.FLEE, state.tick(config, sight(20.0)))
        assertEquals(Event.FLED, state.event)
        assertEquals(here, state.spot)
    }

    @Test
    fun `a movement key hands the flight back at once and forgets the spot`() {
        val state = fleeing()
        assertEquals(Act.NONE, state.tick(config, sight(20.0, input = true)))
        assertEquals(Phase.IDLE, state.phase)
        assertNull(state.spot)
        // And Idle Time starts over from the key.
        repeat(idleTicks - 1) { assertEquals(Act.NONE, state.tick(config, sight(20.0))) }
        assertEquals(Act.FLEE, state.tick(config, sight(20.0)))
    }

    @Test
    fun `Only When Idle off takes over as soon as the keys are let go, but never while one is held`() {
        val now = AvoidState.Config(32.0, 0, true, returnTicks, false, 6.0)
        val state = AvoidState()
        assertEquals(Act.NONE, state.tick(now, sight(20.0, input = true)))
        assertEquals(Act.FLEE, state.tick(now, sight(20.0)))
    }

    @Test
    fun `it flees until everyone is past Distance and the margin, waits Return Delay, then flies back`() {
        val state = fleeing()
        val away = here.add(0.0, 0.0, -300.0)
        assertEquals(Act.FLEE, state.tick(config, sight(39.0, at = away)))
        assertEquals(Act.NONE, state.tick(config, sight(41.0, at = away)))
        assertEquals(Phase.WAIT, state.phase)
        repeat(returnTicks - 1) { assertEquals(Act.NONE, state.tick(config, sight(far, at = away))) }
        assertEquals(Act.RETURN, state.tick(config, sight(far, at = away)))
        assertEquals(Event.RETURNING, state.event)
        assertEquals(Act.RETURN, state.tick(config, sight(far, at = here.add(0.0, 0.0, -1.5))))
        // There: one still move, then another as it hands back, and the spot is done with.
        assertEquals(Act.STOP, state.tick(config, sight(far, at = here)))
        assertEquals(Act.STOP, state.tick(config, sight(far, at = here)))
        assertEquals(Event.ARRIVED, state.event)
        assertEquals(Phase.IDLE, state.phase)
        assertNull(state.spot)
        assertEquals(Act.NONE, state.tick(config, sight(far, at = here)))
    }

    @Test
    fun `someone near but past Distance holds the wait without fleeing`() {
        val state = fleeing()
        state.tick(config, sight(45.0))
        repeat(returnTicks * 2) { assertEquals(Act.NONE, state.tick(config, sight(36.0))) }
        assertEquals(Phase.WAIT, state.phase)
    }

    @Test
    fun `someone coming back during the return sends it off again, still headed for the same spot later`() {
        val state = fleeing()
        state.tick(config, sight(45.0, at = here.add(100.0, 0.0, 0.0)))
        repeat(returnTicks) { state.tick(config, sight(far, at = here.add(100.0, 0.0, 0.0))) }
        assertEquals(Phase.RETURN, state.phase)
        assertEquals(Act.FLEE, state.tick(config, sight(30.0, at = here.add(60.0, 0.0, 0.0))))
        assertNull(state.event, "the same chase, not news")
        assertEquals(here, state.spot)
    }

    @Test
    fun `with Return off it stays where the flee ended`() {
        val off = AvoidState.Config(32.0, idleTicks, false, returnTicks, false, 6.0)
        val state = fleeing(off)
        state.tick(off, sight(45.0))
        assertEquals(Act.NONE, state.tick(off, sight(far)))
        assertEquals(Phase.IDLE, state.phase)
        assertNull(state.spot)
        repeat(returnTicks * 2) { assertEquals(Act.NONE, state.tick(off, sight(far))) }
    }

    @Test
    fun `someone waiting at the spot keeps it from flying back`() {
        val state = fleeing()
        state.tick(config, sight(45.0))
        repeat(returnTicks * 3) { assertEquals(Act.NONE, state.tick(config, sight(far, watched = true))) }
        assertEquals(Phase.WAIT, state.phase)
        assertEquals(Act.RETURN, state.tick(config, sight(far, at = here.add(50.0, 0.0, 0.0))))
    }

    @Test
    fun `it stands down while SpearGun has a target, and carries on after`() {
        val state = fleeing()
        repeat(50) { assertEquals(Act.NONE, state.tick(config, sight(10.0, spear = true))) }
        assertEquals(Phase.FLEE, state.phase)
        assertEquals(Act.FLEE, state.tick(config, sight(10.0)))
    }

    @Test
    fun `busy ticks pause a return without counting toward giving up`() {
        val state = fleeing()
        val away = here.add(0.0, 0.0, -300.0)
        state.tick(config, sight(41.0, at = away))
        repeat(returnTicks) { state.tick(config, sight(far, at = away)) }
        assertEquals(Phase.RETURN, state.phase)
        val stuck = Vec3(50.5, 200.0, 0.5)
        repeat(AvoidState.GIVE_UP_TICKS + 100) {
            assertEquals(Act.NONE, state.tick(config, AvoidState.Sight(input = false, flying = true, busy = true, position = stuck, nearest = far)))
        }
        assertEquals(Act.RETURN, state.tick(config, sight(at = stuck)))
    }

    @Test
    fun `out of flight it does nothing and forgets the spot`() {
        val state = fleeing()
        assertEquals(Act.NONE, state.tick(config, sight(10.0, flying = false)))
        assertEquals(Phase.IDLE, state.phase)
        assertNull(state.spot)
    }

    @Test
    fun `Disconnect off never disconnects, however close`() {
        val state = fleeing()
        repeat(100) { assertEquals(Act.FLEE, state.tick(config, sight(1.0))) }
    }

    @Test
    fun `Disconnect fires when someone gets within Disconnect Distance once you are idle, flying or not`() {
        val on = AvoidState.Config(32.0, idleTicks, true, returnTicks, true, 6.0)
        val state = fleeing(on)
        assertEquals(Act.FLEE, state.tick(on, sight(6.5)))
        assertEquals(Act.DISCONNECT, state.tick(on, sight(5.9)))
        assertEquals(Act.DISCONNECT, state.tick(on, sight(5.0, spear = true)))
        // Standing, not flying at all, after Idle Time.
        val standing = AvoidState()
        repeat(idleTicks - 1) { standing.tick(on, sight(far, flying = false)) }
        assertEquals(Act.DISCONNECT, standing.tick(on, sight(4.0, flying = false)))
    }

    @Test
    fun `with Only When Idle on, Disconnect never fires while you are playing`() {
        val on = AvoidState.Config(32.0, idleTicks, true, returnTicks, true, 6.0)
        val state = AvoidState()
        repeat(200) { assertEquals(Act.NONE, state.tick(on, sight(2.0, input = true, flying = false))) }
        // Let go: it waits out Idle Time like a flee does, then leaves.
        repeat(idleTicks - 1) { assertEquals(Act.NONE, state.tick(on, sight(2.0, flying = false))) }
        assertEquals(Act.DISCONNECT, state.tick(on, sight(2.0, flying = false)))
        // Only When Idle off: the last resort whatever you are doing.
        val off = AvoidState.Config(32.0, 0, true, returnTicks, true, 6.0)
        assertEquals(Act.DISCONNECT, AvoidState().tick(off, sight(2.0, input = true)))
    }

    @Test
    fun `a glide that holds its own height arrives across only, within its own radius`() {
        val glide = AvoidState.Config(32.0, idleTicks, true, returnTicks, false, 6.0, arrive = 8.0, level = true)
        val state = fleeing(glide)
        val away = here.add(0.0, 0.0, -100.0)
        state.tick(glide, sight(45.0, at = away))
        repeat(returnTicks) { state.tick(glide, sight(far, at = away)) }
        assertEquals(Phase.RETURN, state.phase)
        assertEquals(Act.RETURN, state.tick(glide, sight(far, at = here.add(9.0, 0.0, 0.0))))
        // 7 across and 30 higher than the spot: there.
        assertEquals(Act.STOP, state.tick(glide, sight(far, at = here.add(7.0, 30.0, 0.0))))
    }

    @Test
    fun `a Grim return is not there until it has stopped with a rocket`() {
        val grim = AvoidState.Config(32.0, idleTicks, true, returnTicks, false, 6.0, arrive = 1.5)
        val state = fleeing(grim)
        val away = here.add(0.0, 0.0, -100.0)
        state.tick(grim, sight(45.0, at = away))
        repeat(returnTicks) { state.tick(grim, sight(far, at = away)) }
        assertEquals(Phase.RETURN, state.phase)
        // Within reach but still moving, or between rockets: it keeps at it.
        val near = here.add(0.0, 0.0, -1.0)
        repeat(5) { assertEquals(Act.RETURN, state.tick(grim, AvoidState.Sight(false, true, false, near, far, settled = false))) }
        assertEquals(Phase.RETURN, state.phase)
        assertEquals(Act.STOP, state.tick(grim, AvoidState.Sight(false, true, false, near, far, settled = true)))
    }

    @Test
    fun `a return that gets no nearer gives up and holds`() {
        val state = fleeing()
        val stuck = here.add(0.0, 0.0, -80.0)
        state.tick(config, sight(45.0, at = stuck))
        repeat(returnTicks) { state.tick(config, sight(far, at = stuck)) }
        assertEquals(Phase.RETURN, state.phase)
        repeat(AvoidState.GIVE_UP_TICKS) { assertEquals(Act.RETURN, state.tick(config, sight(far, at = stuck))) }
        assertEquals(Act.STOP, state.tick(config, sight(far, at = stuck)))
        assertEquals(Event.GAVE_UP, state.event)
        assertEquals(Phase.IDLE, state.phase)
    }

    @Test
    fun `a return held off by ElytraFly (chunks loading) waits instead of giving up`() {
        val state = fleeing()
        val away = here.add(0.0, 0.0, -80.0)
        state.tick(config, sight(45.0, at = away))
        repeat(returnTicks) { state.tick(config, sight(far, at = away)) }
        val held = AvoidState.Sight(false, true, false, away, far, steerable = false)
        repeat(AvoidState.GIVE_UP_TICKS * 3) { assertEquals(Act.RETURN, state.tick(config, held)) }
        assertEquals(Phase.RETURN, state.phase)
    }
}
