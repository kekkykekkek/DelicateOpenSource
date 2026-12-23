package dev.delicate.util.player

import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FleePlannerTest {
    private val speed = 2.78
    private val vertical = 1.54
    private val me = Vec3(0.5, 200.0, 0.5)

    private fun level(v: Vec3) = Vec3(v.x, 0.0, v.z).normalize()

    private fun across(v: Vec3) = sqrt(v.x * v.x + v.z * v.z)

    private fun threat(
        offset: Vec3,
        velocity: Vec3 = Vec3.ZERO,
    ) = FleePlanner.Threat(me.add(offset), velocity)

    @Test
    fun `one player coming at us sends us straight away at full speed, climbing`() {
        val move = FleePlanner().flee(me, listOf(threat(Vec3(0.0, 0.0, 30.0), Vec3(0.0, 0.0, -3.0))), speed, vertical)
        assertEquals(speed, across(move), 1e-9)
        assertTrue(level(move).z < -0.999, "not straight away: $move")
        assertEquals(vertical, move.y, 1e-9)
    }

    @Test
    fun `away from a player on any side`() {
        for (degrees in 0 until 360 step 30) {
            val angle = Math.toRadians(degrees.toDouble())
            val offset = Vec3(-sin(angle) * 30.0, 0.0, cos(angle) * 30.0)
            val move = FleePlanner().flee(me, listOf(threat(offset, offset.normalize().scale(-2.5))), speed, vertical)
            val away = level(offset.scale(-1.0))
            assertTrue(level(move).dot(away) > 0.999, "$degrees degrees: $move")
        }
    }

    @Test
    fun `a player above sends us diving away, one below climbing`() {
        val down = FleePlanner().flee(me, listOf(threat(Vec3(4.0, 20.0, 0.0))), speed, vertical)
        assertEquals(-vertical, down.y, 1e-9)
        assertTrue(level(down).x < -0.999, "not away across: $down")
        val up = FleePlanner().flee(me, listOf(threat(Vec3(4.0, -20.0, 0.0))), speed, vertical)
        assertEquals(vertical, up.y, 1e-9)
    }

    @Test
    fun `a player straight above still gets full speed across`() {
        val move = FleePlanner().flee(me, listOf(threat(Vec3(0.0, 25.0, 0.0))), speed, vertical)
        assertEquals(speed, across(move), 1e-9)
        assertEquals(-vertical, move.y, 1e-9)
    }

    @Test
    fun `two players on either side send us off between them`() {
        val east = threat(Vec3(30.0, 0.0, 0.0), Vec3(-2.5, 0.0, 0.0))
        val west = threat(Vec3(-30.0, 0.0, 0.0), Vec3(2.5, 0.0, 0.0))
        val move = FleePlanner().flee(me, listOf(east, west), speed, vertical)
        assertTrue(abs(level(move).x) < 0.3, "toward one of them: $move")
    }

    @Test
    fun `the nearer of two players weighs more`() {
        val near = threat(Vec3(0.0, 0.0, 12.0))
        val far = threat(Vec3(40.0, 0.0, 0.0))
        val move = FleePlanner().flee(me, listOf(near, far), speed, vertical)
        assertTrue(level(move).z < -0.9, "not away from the near one: $move")
    }

    @Test
    fun `a player flying straight at us is never predicted past us`() {
        val at = FleePlanner.predict(threat(Vec3(0.0, 0.0, 32.0), Vec3(0.0, 0.0, -3.0)), me)
        assertEquals(me.z + 16.0, at.z, 1e-9)
    }

    @Test
    fun `prediction reaches a second and a half ahead at most`() {
        val at = FleePlanner.predict(threat(Vec3(0.0, 0.0, 300.0), Vec3(0.0, 0.0, -3.0)), me)
        assertEquals(me.z + 300.0 - 90.0, at.z, 1e-9)
    }

    @Test
    fun `a pursuer copying our climb is not taken for one above us`() {
        // Level with us and 20 behind, climbing as we climb: against our motion it holds still, so we keep climbing.
        val copying = threat(Vec3(0.0, 0.0, 20.0), Vec3(0.0, vertical, -speed))
        assertEquals(me.z + 20.0, FleePlanner.predict(copying, me, Vec3(0.0, vertical, -speed)).z, 1e-9)
        val move = FleePlanner().flee(me, listOf(copying), speed, vertical, ours = Vec3(0.0, vertical, -speed))
        assertEquals(vertical, move.y, 1e-9)
    }

    @Test
    fun `a pursuer gaining on us is predicted by how fast it gains`() {
        // 20 behind at 3.5 a tick to our 2.78: half way to its nearest pass is 10 nearer, the same as from a standstill.
        val gaining = threat(Vec3(0.0, 0.0, 20.0), Vec3(0.0, 0.0, -3.5))
        assertEquals(me.z + 10.0, FleePlanner.predict(gaining, me, Vec3(0.0, 0.0, -speed)).z, 1e-9)
    }

    @Test
    fun `a player flying away is taken where it is`() {
        val at = FleePlanner.predict(threat(Vec3(0.0, 0.0, 30.0), Vec3(0.0, 0.0, 3.0)), me)
        assertEquals(me.z + 30.0, at.z, 1e-9)
    }

    @Test
    fun `the gap is led on their motion against ours, so a fast one close behind stays behind`() {
        // 8 behind, 3.5 a tick to our 2.78, 4 ticks of lead: 0.72 a tick nearer, not 14 blocks on and in front of us.
        val gap = FleePlanner.gap(me.add(0.0, 0.0, 8.0), Vec3(0.0, 0.0, -3.5), me, Vec3(0.0, 0.0, -2.78), 4.0)
        assertEquals(8.0 - 0.72 * 4, gap, 1e-9)
    }

    @Test
    fun `the gap is never led past where they pass nearest`() {
        // Head on, 10 apart, closing at 5.78 a tick: they meet in 1.73 ticks, so 4 ticks of lead stop there.
        assertEquals(0.0, FleePlanner.gap(me.add(0.0, 0.0, -10.0), Vec3(0.0, 0.0, 3.0), me, Vec3(0.0, 0.0, -2.78), 4.0), 1e-9)
        // Hovering, one coming at 3 a tick from 40 off: 12 nearer.
        assertEquals(28.0, FleePlanner.gap(me.add(0.0, 0.0, 40.0), Vec3(0.0, 0.0, -3.0), me, Vec3.ZERO, 4.0), 1e-9)
        // Flying off: where it is.
        assertEquals(40.0, FleePlanner.gap(me.add(0.0, 0.0, 40.0), Vec3(0.0, 0.0, 3.0), me, Vec3.ZERO, 4.0), 1e-9)
    }

    @Test
    fun `a player passing by sends us away from where it is going, not along its path`() {
        // 30 south and 20 west, flying east: it will pass 30 blocks south of us.
        val passer = threat(Vec3(-20.0, 0.0, 30.0), Vec3(3.0, 0.0, 0.0))
        val move = level(FleePlanner().flee(me, listOf(passer), speed, vertical))
        val fromWhereItIs = level(Vec3(20.0, 0.0, -30.0))
        assertTrue(move.z < 0.0, "not away: $move")
        assertTrue(move.x < fromWhereItIs.x - 0.05, "runs along its path: $move")
    }

    @Test
    fun `a heading whose way ahead has not loaded is passed over for the next best`() {
        val move = FleePlanner().flee(me, listOf(threat(Vec3(0.0, 0.0, 30.0))), speed, vertical) { level(it).z > -0.99 }
        assertTrue(level(move).z < -0.9, "not away: $move")
        assertTrue(level(move).z > -0.99)
    }

    @Test
    fun `the floor stops a dive and the ceiling a climb`() {
        val dive = FleePlanner().flee(me, listOf(threat(Vec3(4.0, 20.0, 0.0))), speed, vertical, floor = me.y - 3.0)
        assertTrue(me.y + dive.y * 30 >= me.y - 3.0 - 1e-9, "dives through the floor: $dive")
        val climb = FleePlanner().flee(me, listOf(threat(Vec3(4.0, -20.0, 0.0))), speed, vertical, ceiling = me.y)
        assertTrue(climb.y <= 1e-9, "climbs through the ceiling: $climb")
        // Right on top of us (as one that has caught up seems, its place lagging ours): across, not a dive they follow.
        val onUs = FleePlanner().flee(me, listOf(threat(Vec3(0.3, 0.9, 0.2))), speed, vertical, ceiling = me.y)
        assertTrue(onUs.y >= -1e-9, "dives from a player right on us: $onUs")
        assertTrue(sqrt(onUs.x * onUs.x + onUs.z * onUs.z) > speed * 0.5, "does not flee across: $onUs")
        // Well over the ceiling with someone below: it flees across, not down into them to get back under it.
        val over = FleePlanner().flee(me, listOf(threat(Vec3(4.0, -20.0, 0.0))), speed, vertical, ceiling = me.y - 60.0)
        assertTrue(abs(over.y) <= 1e-9, "over the ceiling, climbs or dives: $over")
    }

    @Test
    fun `the heading holds steady while nothing changes`() {
        val planner = FleePlanner()
        val players = listOf(threat(Vec3(30.0, 0.0, 0.0)), threat(Vec3(-30.0, 0.0, 0.0)))
        val first = planner.flee(me, players, speed, vertical)
        repeat(20) { assertEquals(first, planner.flee(me, players, speed, vertical)) }
    }

    @Test
    fun `the way back flies straight at the spot as fast as it can, then exactly onto it`() {
        val spot = me.add(100.0, -40.0, 30.0)
        val far = FleePlanner.toward(me, spot, speed, vertical)
        val way = spot.subtract(me).normalize()
        assertTrue(far.normalize().dot(way) > 1 - 1e-9, "not straight at it: $far")
        assertTrue(across(far) <= speed + 1e-9 && abs(far.y) <= vertical + 1e-9, "too fast: $far")
        assertTrue(abs(across(far) - speed) < 1e-9 || abs(abs(far.y) - vertical) < 1e-9, "not at full speed: $far")
        val near = me.add(1.0, -0.5, 1.0)
        assertEquals(near.subtract(me), FleePlanner.toward(me, near, speed, vertical))
        assertEquals(Vec3.ZERO, FleePlanner.toward(spot, spot, speed, vertical))
    }

    // ---- Chases, flown tick by tick: the planner against a pursuer flying ElytraFly Control at us ----

    /**
     * The closest a pursuer gets in [ticks], and the tick it first got within 3 blocks (-1 if never). It starts
     * [offset] from us and flies straight at us at [pursuer] blocks a tick, climbing or diving at up to [vertical]. We
     * fly the planner's moves from the first tick.
     */
    private fun chase(
        offsets: List<Vec3>,
        pursuer: Double,
        ticks: Int,
    ): Pair<Double, Int> {
        val planner = FleePlanner()
        var us = me
        val them = offsets.map { me.add(it) }.toMutableList()
        val moved = MutableList(them.size) { Vec3.ZERO }
        var closest = Double.MAX_VALUE
        var touched = -1
        var last = Vec3.ZERO
        for (t in 0 until ticks) {
            val move = planner.flee(us, them.indices.map { FleePlanner.Threat(them[it], moved[it]) }, speed, vertical, ours = last)
            us = us.add(move)
            last = move
            for (i in them.indices) {
                val way = us.subtract(them[i])
                val flat = sqrt(way.x * way.x + way.z * way.z).coerceAtLeast(1e-9)
                val acrossStep = min(pursuer, flat)
                val step = Vec3(way.x / flat * acrossStep, way.y.coerceIn(-vertical, vertical), way.z / flat * acrossStep)
                moved[i] = step
                them[i] = them[i].add(step)
                val gap = them[i].distanceTo(us)
                closest = min(closest, gap)
                if (gap < 3.0 && touched < 0) touched = t
            }
        }
        return closest to touched
    }

    private val sides =
        listOf(
            Vec3(0.0, 0.0, 32.0),
            Vec3(32.0, 0.0, 0.0),
            Vec3(0.0, 0.0, -32.0),
            Vec3(-32.0, 0.0, 0.0),
            Vec3(10.0, 30.0, 0.0),
            Vec3(10.0, -30.0, 0.0),
        )

    @Test
    fun `a pursuer as fast as us never closes in, from any side`() {
        for (side in sides) {
            val (closest, touched) = chase(listOf(side), speed, 1200)
            assertTrue(closest > side.length() - 1.0 && touched < 0, "from $side: closest $closest, touched at $touched")
        }
    }

    @Test
    fun `a slower pursuer falls behind`() {
        for (side in sides) {
            val (closest, _) = chase(listOf(side), 2.0, 600)
            assertTrue(closest > side.length() - 1.0, "from $side: closest $closest")
        }
    }

    @Test
    fun `a faster pursuer closes in only as fast as it is faster`() {
        // 3.2 against our 2.78: 0.42 a tick across, so 29 blocks in about 69 ticks; fleeing anywhere but straight away loses that.
        for (side in sides.take(4)) {
            val (_, touched) = chase(listOf(side), 3.2, 600)
            assertTrue(touched >= 60, "from $side: within 3 blocks at tick $touched")
        }
    }

    /** Grim mode's speed across a heading at the user's Speed 2.13: Grim lets a rocket move each axis 1.7 a tick, less ElytraFly's Margin. */
    private val grimPace: (Double, Double) -> Double = { x, z -> min(2.13, 1.67 / maxOf(abs(x), abs(z))) }

    /**
     * [chase] flown the way Grim mode flies: a heading goes no faster than [grimPace] allows. With [aware] the planner
     * is told so; without, it plans 2.13 every way. Returns the closest the pursuer came and the gap at the end.
     */
    private fun grimChase(
        offset: Vec3,
        pursuer: Double,
        ticks: Int,
        aware: Boolean,
    ): Pair<Double, Double> {
        val planner = FleePlanner()
        var us = me
        var them = me.add(offset)
        var moved = Vec3.ZERO
        var last = Vec3.ZERO
        var closest = Double.MAX_VALUE
        for (t in 0 until ticks) {
            val move = planner.flee(us, listOf(FleePlanner.Threat(them, moved)), 2.13, 0.0, ours = last, pace = grimPace.takeIf { aware })
            val flat = across(move)
            val allowed = if (flat > 1e-9) min(flat, grimPace(move.x / flat, move.z / flat)) else 0.0
            val flown = if (flat > 1e-9) Vec3(move.x / flat * allowed, 0.0, move.z / flat * allowed) else Vec3.ZERO
            us = us.add(flown)
            last = flown
            val way = us.subtract(them)
            val gap = sqrt(way.x * way.x + way.z * way.z).coerceAtLeast(1e-9)
            moved = Vec3(way.x / gap * min(pursuer, gap), 0.0, way.z / gap * min(pursuer, gap))
            them = them.add(moved)
            closest = min(closest, them.distanceTo(us))
        }
        return closest to them.distanceTo(us)
    }

    @Test
    fun `where a heading between the axes is faster, it outruns a pursuer an axis heading cannot`() {
        // 1.8 a tick, from each side and from between: straight away along an axis Grim mode makes only 1.67.
        for (side in listOf(Vec3(0.0, 0.0, 32.0), Vec3(32.0, 0.0, 0.0), Vec3(0.0, 0.0, -32.0), Vec3(-22.6, 0.0, 22.6))) {
            val (closest, end) = grimChase(side, 1.8, 600, aware = true)
            assertTrue(closest > 25.0 && end > side.length() + 40.0, "from $side: closest $closest, gap at the end $end")
        }
        // Told nothing, it flies straight away along the axis and is caught.
        val (blind, _) = grimChase(Vec3(0.0, 0.0, 32.0), 1.8, 600, aware = false)
        assertTrue(blind < 3.0, "the plan that ignores the axes got away: closest $blind")
    }

    @Test
    fun `two pursuers from either side never get within 3 blocks`() {
        val (closest, touched) = chase(listOf(Vec3(32.0, 0.0, 0.0), Vec3(-32.0, 0.0, 0.0)), speed, 1200)
        assertTrue(touched < 0 && closest > 10.0, "closest $closest, touched at $touched")
    }
}
