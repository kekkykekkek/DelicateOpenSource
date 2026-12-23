package dev.delicate.util.combat

import dev.delicate.util.player.FlightClearance
import net.minecraft.util.Mth
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Geometry for diving a spear charge onto a target standing on the ground. The last stretch may pass close to the
 * ground and nearby obstacles; the rest keeps the look-ahead's full margin.
 */
object GroundDive {
    /** Whether a box [width] wide with its feet at [feet] stands on the ground: something solid under it within a jump. */
    fun standsOnGround(
        cells: FlightClearance.Cells,
        feet: Vec3,
        width: Double,
    ): Boolean = anySolid(cells, feet, width, Mth.floor(feet.y - JUMP), Mth.floor(feet.y - EPSILON))

    /** Whether something solid hangs over a box [width] wide and [height] tall standing at [feet], within [COVER] of its head. */
    fun covered(
        cells: FlightClearance.Cells,
        feet: Vec3,
        width: Double,
        height: Double,
    ): Boolean = anySolid(cells, feet, width, Mth.floor(feet.y + height), Mth.floor(feet.y + height + COVER))

    /**
     * Whether [box] can fly [offset] straight: [FlightClearance.BOX_MARGIN] round it, but only [CLOSE_MARGIN] over the
     * last [closeIn] blocks. A box already closer than that is judged from where it is. Water and lava count as open
     * air.
     */
    fun clearRun(
        cells: FlightClearance.Cells,
        box: AABB,
        offset: Vec3,
        closeIn: Double,
    ): Boolean {
        val margin = FIT_MARGINS.firstOrNull { FlightClearance.clear(cells, box, Vec3.ZERO, it, FlightClearance.NO_LIQUID) } ?: return false
        val length = offset.length()
        if (length < EPSILON) return true
        val far = ((length - closeIn) / length).coerceIn(0.0, 1.0)
        if (far > 0.0 && !FlightClearance.clear(cells, box, offset.scale(far), margin, FlightClearance.NO_LIQUID)) return false
        return far >= 1.0 || FlightClearance.clear(cells, box.move(offset.scale(far)), offset.scale(1.0 - far), min(margin, CLOSE_MARGIN), FlightClearance.NO_LIQUID)
    }

    /** Whether nothing solid lies on the straight line from [from] to [to], tried every [RAY_STEP] blocks: the charge's ray. */
    fun rayClear(
        cells: FlightClearance.Cells,
        from: Vec3,
        to: Vec3,
    ): Boolean {
        val gap = to.subtract(from)
        val steps = max(1, ceil(gap.length() / RAY_STEP).toInt())
        for (i in 0..steps) {
            val at = from.add(gap.scale(i.toDouble() / steps))
            if (cells.at(Mth.floor(at.x), Mth.floor(at.y), Mth.floor(at.z)) and FlightClearance.SOLID != 0) return false
        }
        return true
    }

    /**
     * Whether a dive from a gliding box [width] by [height], with its eyes at [eye] ([eyeHeight] over its feet), down
     * onto [mid] is clear: the starting box, its run to [stopShort] of [mid] (see [clearRun]) and the charge's ray from
     * there.
     */
    fun clearDive(
        cells: FlightClearance.Cells,
        eye: Vec3,
        mid: Vec3,
        stopShort: Double,
        closeIn: Double,
        width: Double,
        height: Double,
        eyeHeight: Double,
    ): Boolean {
        val line = mid.subtract(eye)
        val length = line.length()
        if (length < EPSILON) return true
        val run = line.scale((length - stopShort).coerceAtLeast(0.0) / length)
        val box = AABB(eye.x - width / 2, eye.y - eyeHeight, eye.z - width / 2, eye.x + width / 2, eye.y - eyeHeight + height, eye.z + width / 2)
        return clearRun(cells, box, run, closeIn) && rayClear(cells, eye.add(run), mid)
    }

    /**
     * Where to start a run at a standing target's middle [mid] that comes in at [slope] (rise over run) and is [length]
     * long: out on [side], or the nearest side to that in 45-degree steps with a clear dive (see [clearDive]); null
     * when none is. The point is the eye position of a gliding box [width] by [height], [eyeHeight] over its feet.
     */
    fun runStart(
        cells: FlightClearance.Cells,
        mid: Vec3,
        side: Vec3,
        slope: Double,
        length: Double,
        stopShort: Double,
        closeIn: Double,
        width: Double,
        height: Double,
        eyeHeight: Double,
    ): Vec3? {
        val across = length / sqrt(1.0 + slope * slope)
        for (turn in RUN_TURNS) {
            val yaw = Math.toRadians(turn)
            val x = side.x * cos(yaw) - side.z * sin(yaw)
            val z = side.x * sin(yaw) + side.z * cos(yaw)
            val start = Vec3(mid.x + x * across, mid.y + slope * across, mid.z + z * across)
            if (clearDive(cells, start, mid, stopShort, closeIn, width, height, eyeHeight)) return start
        }
        return null
    }

    private fun anySolid(
        cells: FlightClearance.Cells,
        feet: Vec3,
        width: Double,
        bottom: Int,
        top: Int,
    ): Boolean {
        val half = width / 2
        for (x in Mth.floor(feet.x - half)..Mth.floor(feet.x + half - EPSILON)) {
            for (z in Mth.floor(feet.z - half)..Mth.floor(feet.z + half - EPSILON)) {
                for (y in bottom..top) {
                    if (cells.at(x, y, z) and FlightClearance.SOLID != 0) return true
                }
            }
        }
        return false
    }

    /** Below its feet within this, it stands on the ground: a jump's height, so a target hopping in place still counts. */
    private const val JUMP = 1.3

    /** Something solid within this over a standing target's head is a roof over it. */
    private const val COVER = 4.0

    /** The look-ahead's margin within the last stretch of a dive: just off touching, as the game's own move check. */
    const val CLOSE_MARGIN = 0.1

    /** Margins tried where the box starts, largest first, as the look-ahead itself does. */
    private val FIT_MARGINS = doubleArrayOf(FlightClearance.BOX_MARGIN, FlightClearance.BOX_MARGIN / 2, 0.0)

    /** The ray is tried this often: under a block, so none slips between two tries. */
    private const val RAY_STEP = 0.25

    /** The sides a run's start is tried on, in degrees off the one asked for: the nearest first, straight across last. */
    private val RUN_TURNS = doubleArrayOf(0.0, 45.0, -45.0, 90.0, -90.0, 135.0, -135.0, 180.0)

    private const val EPSILON = 1.0e-7
}
