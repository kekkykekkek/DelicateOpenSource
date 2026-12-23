package dev.delicate.util.combat

import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpearAimTest {
    @Test
    fun `an update a tick early carries the ticks that fit the speed it had`() {
        val gliding = Vec3(0.0, 0.0, -2.85)
        // A hit's knockback makes the server send a tick early: one tick of motion, not two.
        assertEquals(1, SpearAim.serverTicks(Vec3(0.0, 0.0, -2.85), 1, 2, gliding))
        // A normal update that came in a tick after a late one still carries its two.
        assertEquals(2, SpearAim.serverTicks(Vec3(0.0, 0.0, -5.7), 1, 2, gliding))
        // On time or a little late: one interval; long after: the ticks it took.
        assertEquals(2, SpearAim.serverTicks(Vec3(0.0, 0.0, -5.7), 3, 2, gliding))
        assertEquals(7, SpearAim.serverTicks(Vec3(0.0, 0.0, -20.0), 7, 2, gliding))
        // With no speed to go by yet, one interval.
        assertEquals(2, SpearAim.serverTicks(Vec3(0.0, 0.0, -2.85), 1, 2, Vec3.ZERO))
    }

    @Test
    fun `a target flying straight is led along its line, as before`() {
        val velocity = Vec3(0.3, -0.05, -2.8)
        val aim = SpearAim()
        var last = Vec3.ZERO
        for (tick in 0..60) {
            if (tick % 2 == 0) last = Vec3(5.0, 80.0, 3.0).add(velocity.scale(tick.toDouble()))
            aim.observe(1, last, tick, 2, true)
        }
        for (ahead in listOf(0.0, 1.0, 2.5, 4.0, 8.0, 12.0)) {
            val expected = last.add(velocity.scale(ahead))
            assertTrue(aim.predict(ahead).distanceTo(expected) < 1.0e-9, "$ahead ticks on: ${aim.predict(ahead)} not $expected")
            assertTrue(aim.aimPoint(ahead).distanceTo(expected) < 1.0e-9, "$ahead ticks on: ${aim.aimPoint(ahead)} not $expected")
        }
    }

    @Test
    fun `a target in a steady turn is led round the turn`() {
        // 2.85 b/t, turning 6 degrees a tick: a straight lead 4 ticks on is about 2.4 blocks wide of it.
        val (turned, straight) = misses(4.0) { t -> heading(t * 6.0) }
        assertTrue(turned.mean < 0.4, "turn-aware miss ${turned.mean}")
        assertTrue(turned.mean < straight.mean / 4, "turn-aware ${turned.mean} against straight ${straight.mean}")
        assertTrue(turned.close > 0.9, "turn-aware within half a block ${turned.close}")
    }

    @Test
    fun `a target banking in a climbing turn is led round it too`() {
        val (turned, straight) = misses(5.0) { t -> heading(t * -9.0, 20.0 * sin(t * 0.05)) }
        assertTrue(turned.mean < straight.mean / 3, "turn-aware ${turned.mean} against straight ${straight.mean}")
    }

    @Test
    fun `a turn with a wobbly hand on the mouse is still led round`() {
        val wobble = java.util.Random(5).let { r -> DoubleArray(300) { (r.nextDouble() * 2 - 1) * 2.0 } }
        val (turned, straight) = misses(3.0) { t -> heading(t * 6.0 + wobble[t.toInt()], wobble[t.toInt() + 1] / 2) }
        assertTrue(turned.mean < straight.mean / 3, "turn-aware ${turned.mean} against straight ${straight.mean}")
    }

    @Test
    fun `a target that flies straight with a wobbly hand is led as straight`() {
        val wobble = java.util.Random(5).let { r -> DoubleArray(300) { (r.nextDouble() * 2 - 1) * 2.0 } }
        val (turned, straight) = misses(3.0) { t -> heading(20.0 + wobble[t.toInt()], wobble[t.toInt() + 1] / 2) }
        assertTrue(turned.close >= straight.close, "turn-aware within half a block ${turned.close} against straight ${straight.close}")
        assertTrue(turned.mean <= straight.mean * 1.05, "turn-aware ${turned.mean} against straight ${straight.mean}")
    }

    @Test
    fun `a target that snaps from side to side is still led exactly between its turns`() {
        // ElytraFly's instant turns: 45 degrees either side every 8 ticks. No lead sees a snap coming, but reading one
        // as a turn must not throw off the straight ticks between.
        val (turned, straight) = misses(3.0, snap = true) { t -> heading(if ((t / 8).toInt() % 2 == 0) 45.0 else -45.0) }
        assertTrue(turned.close >= straight.close, "turn-aware within half a block ${turned.close} against straight ${straight.close}")
    }

    @Test
    fun `a target that jinks off its way and back is led about as well as along its last move`() {
        // Flies its way, snaps 70 degrees off it for 7 ticks, back for 9, and so on.
        val (turned, straight) = misses(3.0, snap = true) { t -> heading(if (t.toInt() % 16 in 9..15) 70.0 else 0.0) }
        assertTrue(turned.close >= straight.close - 0.02, "turn-aware within half a block ${turned.close} against straight ${straight.close}")
        assertTrue(turned.mean <= straight.mean * 1.05, "turn-aware ${turned.mean} against straight ${straight.mean}")
    }

    /** The target's motion along [yaw] and [pitch] (degrees, yaw 0 = +Z, pitch up negative as in game) at 2.85 b/t. */
    private fun heading(
        yaw: Double,
        pitch: Double = 0.0,
    ): Vec3 {
        val y = Math.toRadians(yaw)
        val p = Math.toRadians(pitch)
        return Vec3(-sin(y) * cos(p), -sin(p), cos(y) * cos(p)).scale(2.85)
    }

    private class Misses(
        val mean: Double,
        /** The share of leads within half a block: about what a charge's ray needs on a glider's box. */
        val close: Double,
    )

    /**
     * Flies a target with the per-tick motion [motion] (turning at most 15 degrees a tick, or at once with [snap]),
     * sending its position every 2 ticks as a server does. Returns how far off [SpearAim.aimPoint] and a straight lead
     * were [ahead] ticks past each sent position.
     */
    private fun misses(
        ahead: Double,
        snap: Boolean = false,
        motion: (Double) -> Vec3,
    ): Pair<Misses, Misses> {
        val path = ArrayList<Vec3>()
        var at = Vec3(0.0, 100.0, 0.0)
        var velocity = motion(0.0)
        repeat(280) { t ->
            path += at
            velocity = if (snap) motion(t.toDouble()) else turnToward(velocity, motion(t.toDouble()), Math.toRadians(15.0))
            at = at.add(velocity)
        }
        val aim = SpearAim()
        aim.horizon = ahead
        var turned = 0.0
        var straight = 0.0
        var turnedClose = 0
        var straightClose = 0
        var count = 0
        var held = path[0]
        for (tick in 0 until 260) {
            if (tick % 2 == 0) held = path[tick]
            aim.observe(1, held, tick, 2, true)
            if (tick % 2 != 0 || tick < 30) continue
            val truth = path[tick + ahead.toInt()]
            val miss = aim.aimPoint(ahead).distanceTo(truth)
            val straightMiss = held.add(aim.velocity.scale(ahead)).distanceTo(truth)
            turned += miss
            straight += straightMiss
            if (miss < 0.5) turnedClose++
            if (straightMiss < 0.5) straightClose++
            count++
        }
        return Misses(turned / count, turnedClose.toDouble() / count) to Misses(straight / count, straightClose.toDouble() / count)
    }

    private fun turnToward(
        from: Vec3,
        to: Vec3,
        most: Double,
    ): Vec3 {
        val angle = kotlin.math.acos((from.normalize().dot(to.normalize())).coerceIn(-1.0, 1.0))
        if (angle <= most) return to
        val f = most / angle
        return from.normalize().scale(1 - f).add(to.normalize().scale(f)).normalize().scale(to.length())
    }
}
