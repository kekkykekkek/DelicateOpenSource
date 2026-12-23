package dev.delicate.util.combat

import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

/**
 * Geometry for blocks floating on their own in the sky, as round 6b6t's spawn: something narrow to pass beside, not a
 * wall to go round.
 */
object StrayBlocks {
    /**
     * Whether the line from [from] to [to], blocked straight on, has something narrow in its way: the lines [OFFSET] to
     * the left and right, or over and under, are both clear ([clear] tells whether a line is).
     */
    fun narrowInWay(
        from: Vec3,
        to: Vec3,
        clear: (Vec3, Vec3) -> Boolean,
    ): Boolean {
        val line = to.subtract(from)
        val length = line.length()
        if (length < EPSILON) return false
        val along = line.scale(1.0 / length)
        val flat = sqrt(along.x * along.x + along.z * along.z)
        // Square off the line across, and square off both over it: for a line straight up or down, any way across.
        val side = if (flat > EPSILON) Vec3(-along.z / flat, 0.0, along.x / flat) else Vec3(1.0, 0.0, 0.0)
        val over = side.cross(along).normalize()
        for (axis in arrayOf(side, over)) {
            val shift = axis.scale(OFFSET)
            if (clear(from.add(shift), to.add(shift)) && clear(from.subtract(shift), to.subtract(shift))) return true
        }
        return false
    }

    /** How far beside the line the two others run: past a block or a pair of them, whichever way it crosses. */
    const val OFFSET = 1.5

    private const val EPSILON = 1.0e-7
}
