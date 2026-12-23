package dev.delicate.util.player

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.SectionPos
import net.minecraft.tags.BlockTags
import net.minecraft.util.Mth
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.material.FluidIds
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** A level stretch of path as a polyline of block centres, measured along its length. */
class BounceCourse(
    private val xs: DoubleArray,
    private val zs: DoubleArray,
    /** A Baritone tick at the player's landing keeps its path. */
    val syncSafe: Boolean,
    /** Planned path left past the player, beyond this stretch too. */
    val remaining: Double,
    /** False while coasting on the last path Baritone had. */
    val live: Boolean,
    /** Baritone's executor has fallen far behind the player; it must catch up before it walks again. */
    val lagging: Boolean,
) {
    private val along = DoubleArray(xs.size)

    init {
        for (i in 1 until xs.size) along[i] = along[i - 1] + Mth.length(xs[i] - xs[i - 1], zs[i] - zs[i - 1])
    }

    val length: Double get() = along.last()

    /** Distance along the course of the point nearest (x, z), searching segments around [hint]. */
    fun project(
        x: Double,
        z: Double,
        hint: Int,
    ): Projection {
        var best = Projection(0.0, 0, Double.MAX_VALUE)
        for (i in max(0, hint - 2)..min(xs.size - 2, hint + 8)) {
            val sx = xs[i + 1] - xs[i]
            val sz = zs[i + 1] - zs[i]
            val segment = along[i + 1] - along[i]
            val t = (((x - xs[i]) * sx + (z - zs[i]) * sz) / (segment * segment)).coerceIn(0.0, 1.0)
            val gap = Mth.lengthSquared(xs[i] + sx * t - x, zs[i] + sz * t - z)
            if (gap < best.gapSq) {
                // Past the far end the distance keeps counting, so an overshoot shows.
                val beyond = if (i == xs.size - 2 && t >= 1.0) sqrt(gap) else 0.0
                best = Projection(along[i] + segment * t + beyond, i, gap)
            }
        }
        return best
    }

    /** The point [distance] along the course, walking forward from segment [from]. */
    fun pointAt(
        distance: Double,
        from: Int,
        out: DoubleArray,
    ) {
        var i = from.coerceIn(0, xs.size - 2)
        while (i < xs.size - 2 && along[i + 1] < distance) i++
        val segment = along[i + 1] - along[i]
        val t = ((distance - along[i]) / segment).coerceIn(0.0, 1.0)
        out[0] = xs[i] + (xs[i + 1] - xs[i]) * t
        out[1] = zs[i] + (zs[i + 1] - zs[i]) * t
    }

    class Projection(
        val distance: Double,
        val segment: Int,
        val gapSq: Double,
    )
}

/**
 * Simulates vanilla's bounce physics (`jumpFromGround`, `updateFallFlyingMovement`) along a course to pick the look and
 * push: the fastest choice whose flight, and the stop after it, touches nothing.
 */
class BouncePlanner {
    enum class Action { DRIVE, COAST, BRAKE }

    class Plan(
        val yaw: Float,
        val action: Action,
        /** Course left ahead of the player. */
        val ahead: Double,
    )

    /** What the flight may not touch, cached per block for one planning pass. */
    private class Cell(
        val minY: Double,
        val maxY: Double,
        val danger: Boolean,
        val burns: Boolean,
    )

    private val cells = HashMap<Long, Cell>()
    private val cursor = BlockPos.MutableBlockPos()
    private val point = DoubleArray(2)

    private lateinit var level: Level
    private lateinit var course: BounceCourse
    private var floor = 0.0
    private var pitch = 0.0
    private var boostBelow = Double.MAX_VALUE
    private var closeTicks = 1
    private var friction = 0.546

    /** [boostBelow] is the speed under which a jump may add the sprint boost; [closeTicks] how long a landed glider stays open. */
    fun plan(
        level: Level,
        course: BounceCourse,
        x: Double,
        y: Double,
        z: Double,
        vx: Double,
        vy: Double,
        vz: Double,
        grounded: Boolean,
        gliding: Boolean,
        floor: Double,
        pitch: Float,
        boostBelow: Double,
        closeTicks: Int,
    ): Plan {
        this.level = level
        this.course = course
        this.floor = floor
        this.pitch = Math.toRadians(pitch.toDouble())
        this.boostBelow = boostBelow
        this.closeTicks = closeTicks
        cells.clear()

        friction = level.getBlockState(BlockPos.containing(x, floor - 0.5, z)).block.friction * AIR_DRAG

        val start = Body(x, y - floor, z, vx, vy, vz, grounded, gliding)
        start.segment = course.project(x, z, 0).segment
        val now = steer(start)
        val ahead = course.length - now.distance

        // Nothing pressed in the air changes the flight before it lands, so every choice is made at the landing.
        val landing = start.copy()
        if (!landing.grounded && !hop(landing, Action.COAST)) return Plan(now.yaw, Action.BRAKE, ahead)

        val drive = reach(landing, Action.DRIVE, DEPTH)
        val coast = reach(landing, Action.COAST, DEPTH)
        val action =
            when {
                drive >= 0.0 && drive >= coast - TIE -> Action.DRIVE

                coast >= 0.0 -> Action.COAST

                // Nothing flies through: stop if that is clean, else hopping on beats braking into a hole.
                stops(landing.copy()) || !hop(landing.copy(), Action.DRIVE) -> Action.BRAKE

                else -> Action.DRIVE
            }
        return Plan(now.yaw, action, ahead)
    }

    private class Body(
        var x: Double,
        var y: Double,
        var z: Double,
        var vx: Double,
        var vy: Double,
        var vz: Double,
        var grounded: Boolean,
        var gliding: Boolean,
    ) {
        /** Jumped without the glider: air physics until it reopens. */
        var airTicks = 0
        var segment = 0
        var distance = 0.0
        var lastX = x
        var lastZ = z

        fun copy(): Body = Body(x, y, z, vx, vy, vz, grounded, gliding).also {
            it.airTicks = airTicks
            it.segment = segment
            it.distance = distance
            it.lastX = lastX
            it.lastZ = lastZ
        }
    }

    private class Steer(
        val yaw: Float,
        val distance: Double,
        val segment: Int,
    )

    /** Pure pursuit on the course, leading the look ahead of the velocity, which only swings a tenth of the way per tick. */
    private fun steer(body: Body): Steer {
        val projection = course.project(body.x, body.z, body.segment)
        val speed = Mth.length(body.vx, body.vz)
        val lookahead = (speed * LOOK_PER_SPEED).coerceIn(LOOK_MIN, LOOK_MAX)
        course.pointAt(min(projection.distance + lookahead, course.length), projection.segment, point)

        val dx = point[0] - body.x
        val dz = point[1] - body.z
        var yaw = if (dx * dx + dz * dz < 0.25) yawOf(body.vx, body.vz) else yawOf(dx, dz)

        if (speed > LEAD_SPEED) {
            val travel = yawOf(body.vx, body.vz)
            yaw = travel + (Mth.wrapDegrees(yaw - travel) * (1.0 + LEAD_GAIN)).coerceIn(-MAX_LEAD, MAX_LEAD)
        }
        return Steer(Mth.wrapDegrees(yaw).toFloat(), projection.distance, projection.segment)
    }

    /**
     * Furthest course distance [depth] hops can reach, the first under [first] and the rest pushing or coasting, from
     * where a clean stop is still possible; -1 if none can.
     */
    private fun reach(
        body: Body,
        first: Action,
        depth: Int,
    ): Double {
        val next = body.copy()
        if (!hop(next, first)) return -1.0

        var best = -1.0
        if (depth > 1) {
            for (action in HOPS) best = max(best, reach(next, action, depth - 1))
        }
        if (best < 0.0 && stops(next.copy())) best = next.distance
        return best
    }

    /** Jumps (when on the ground) with [action] and flies to the next landing; false if the flight hits anything. */
    private fun hop(
        body: Body,
        action: Action,
    ): Boolean {
        var airborne = !body.grounded
        for (tick in 1..HOP_TICKS) {
            step(body, jump = tick == 1 && body.grounded, boost = action == Action.DRIVE)
            if (!clear(body) || body.distance > course.length + OVERSHOOT) return false
            if (!body.grounded) {
                airborne = true
            } else if (airborne) {
                return true
            }
        }
        return false
    }

    /** Lands without jumping and skids to a stop once the server closes the glider; false if that hits anything. */
    private fun stops(body: Body): Boolean {
        var groundTicks = 0
        for (tick in 1..STOP_TICKS) {
            step(body, jump = false, boost = false)
            if (body.grounded && ++groundTicks > closeTicks) body.gliding = false
            if (!clear(body) || body.distance > course.length + OVERSHOOT) return false
            if (body.grounded && !body.gliding && Mth.length(body.vx, body.vz) < STOPPED) return true
        }
        return false
    }

    /** One tick of `LivingEntity.aiStep`: the jump, then gliding, air or ground travel. */
    private fun step(
        body: Body,
        jump: Boolean,
        boost: Boolean,
    ) {
        val steer = steer(body)
        body.segment = steer.segment
        body.distance = steer.distance
        val yaw = Math.toRadians(steer.yaw.toDouble())

        if (jump) {
            body.vy = max(JUMP_POWER, body.vy)
            if (boost && Mth.length(body.vx, body.vz) < boostBelow) {
                body.vx -= sin(yaw) * SPRINT_BOOST
                body.vz += cos(yaw) * SPRINT_BOOST
            }
            // The glider reopens on the second tick off the ground, once jump is pressed again.
            if (!body.gliding) body.airTicks = REOPEN_TICKS
        }

        when {
            body.gliding -> {
                glide(body, yaw)
                move(body)
            }

            body.airTicks > 0 || !body.grounded -> {
                // The jump tick still counts as on the ground: walking acceleration and the block's friction.
                val takeoff = body.grounded
                val control = if (takeoff) (if (boost) SPRINT_WALK else WALK) else AIR_CONTROL
                val drag = if (takeoff) friction else AIR_DRAG
                body.vx -= sin(yaw) * control
                body.vz += cos(yaw) * control
                move(body)
                body.vx *= drag
                body.vz *= drag
                body.vy = (body.vy - GRAVITY) * VERTICAL_DRAG
                if (body.airTicks > 0 && --body.airTicks == 0) body.gliding = true
            }

            else -> {
                move(body)
                body.vx *= friction
                body.vz *= friction
                body.vy = 0.0
            }
        }
    }

    private fun move(body: Body) {
        body.lastX = body.x
        body.lastZ = body.z
        body.x += body.vx
        body.z += body.vz
        body.y += body.vy
        body.grounded = body.y <= 0.0
        if (body.grounded) {
            body.y = 0.0
            body.vy = 0.0
        }
    }

    /** `LivingEntity.updateFallFlyingMovement`. */
    private fun glide(
        body: Body,
        yaw: Double,
    ) {
        val lookX = -sin(yaw) * cos(pitch)
        val lookZ = cos(yaw) * cos(pitch)
        val lookHorizontal = cos(pitch)
        val horizontal = Mth.length(body.vx, body.vz)
        val lift = cos(pitch) * cos(pitch)

        body.vy += GRAVITY * (-1.0 + lift * 0.75)
        if (body.vy < 0.0) {
            val convert = body.vy * -0.1 * lift
            body.vx += lookX * convert / lookHorizontal
            body.vz += lookZ * convert / lookHorizontal
            body.vy += convert
        }
        if (pitch < 0.0) {
            val convert = horizontal * -sin(pitch) * 0.04
            body.vx += -lookX * convert / lookHorizontal
            body.vy += convert * 3.2
            body.vz += -lookZ * convert / lookHorizontal
        }
        body.vx += (lookX / lookHorizontal * horizontal - body.vx) * 0.1
        body.vz += (lookZ / lookHorizontal * horizontal - body.vz) * 0.1

        body.vx *= HORIZONTAL_DRAG
        body.vy *= VERTICAL_DRAG
        body.vz *= HORIZONTAL_DRAG
    }

    /** The gliding box at this height is free of blocks and hazards, over loaded ground that holds it near landing. */
    private fun clear(body: Body): Boolean {
        if (!level.chunkSource.hasChunk(SectionPos.posToSectionCoord(body.x), SectionPos.posToSectionCoord(body.z))) return false

        // Lips under step height are stepped onto or hopped.
        val bottom = floor + max(body.y, STEP_HEIGHT)
        val top = floor + body.y + BOX_HEIGHT + MARGIN

        // Vanilla moves one axis at a time, so a diagonal flight also sweeps both corners of its step.
        if (blocked(body.x, body.z, bottom, top, floor + body.y)) return false
        if (blocked(body.x, body.lastZ, bottom, top, floor + body.y)) return false
        if (blocked(body.lastX, body.z, bottom, top, floor + body.y)) return false

        // Holes are flown over, lava and fire never; ground must hold the glider only where it comes down.
        val below = Mth.floor(floor - 0.01)
        val low = body.grounded || (body.vy < 0.0 && body.y < SUPPORT_HEIGHT)
        var held = false
        for (bx in Mth.floor(body.x - HALF_WIDTH)..Mth.floor(body.x + HALF_WIDTH)) {
            for (bz in Mth.floor(body.z - HALF_WIDTH)..Mth.floor(body.z + HALF_WIDTH)) {
                val cell = cell(bx, below, bz)
                if (cell.danger || (cell.burns && body.grounded)) return false
                if (!cell.minY.isNaN() && below + cell.maxY >= floor - 0.05) held = true
            }
        }
        return held || !low
    }

    /** A block or hazard in the gliding box at (x, z) between [bottom] and [top]; [low] is the box's true underside. */
    private fun blocked(
        x: Double,
        z: Double,
        bottom: Double,
        top: Double,
        low: Double,
    ): Boolean {
        val half = HALF_WIDTH + MARGIN
        for (bx in Mth.floor(x - half)..Mth.floor(x + half)) {
            for (bz in Mth.floor(z - half)..Mth.floor(z + half)) {
                for (by in Mth.floor(bottom) - 1..Mth.floor(top)) {
                    val cell = cell(bx, by, bz)
                    if (cell.danger && by + 1.0 > low && by < top) return true
                    if (!cell.minY.isNaN() && by + cell.maxY > bottom && by + cell.minY < top) return true
                }
            }
        }
        return false
    }

    private fun cell(
        x: Int,
        y: Int,
        z: Int,
    ): Cell = cells.getOrPut(BlockPos.asLong(x, y, z)) {
        cursor.set(x, y, z)
        val state = level.getBlockState(cursor)
        val shape = state.getCollisionShape(level, cursor)
        if (shape.isEmpty) {
            Cell(Double.NaN, Double.NaN, dangerous(state), burns(state))
        } else {
            Cell(shape.min(Direction.Axis.Y), shape.max(Direction.Axis.Y), dangerous(state), burns(state))
        }
    }

    private fun yawOf(
        dx: Double,
        dz: Double,
    ): Double = Math.toDegrees(atan2(-dx, dz))

    companion object {
        /** Blocks that hurt, trap, slow to a crawl, douse the glider or teleport. */
        fun dangerous(state: BlockState): Boolean {
            if (state.fluidState.`is`(FluidIds.LAVA) || state.`is`(Blocks.WATER) || state.`is`(Blocks.BUBBLE_COLUMN)) return true
            if (state.`is`(BlockTags.FIRE) || state.`is`(BlockTags.PORTALS)) return true
            return state.`is`(Blocks.COBWEB) ||
                state.`is`(Blocks.SWEET_BERRY_BUSH) ||
                state.`is`(Blocks.CACTUS) ||
                state.`is`(Blocks.POWDER_SNOW) ||
                state.`is`(Blocks.WITHER_ROSE)
        }

        /** Blocks that hurt only to stand on. */
        fun burns(state: BlockState): Boolean = state.`is`(Blocks.MAGMA_BLOCK) || state.`is`(BlockTags.CAMPFIRES)

        /** Flag cells in the box between [bottom] and [top] that [dangerous] covers. */
        fun dangerIn(
            level: Level,
            x: Double,
            z: Double,
            bottom: Double,
            top: Double,
        ): Boolean {
            val cursor = BlockPos.MutableBlockPos()
            for (bx in Mth.floor(x - HALF_WIDTH)..Mth.floor(x + HALF_WIDTH)) {
                for (bz in Mth.floor(z - HALF_WIDTH)..Mth.floor(z + HALF_WIDTH)) {
                    for (by in Mth.floor(bottom)..Mth.floor(top)) {
                        if (dangerous(level.getBlockState(cursor.set(bx, by, bz)))) return true
                    }
                }
            }
            return false
        }

        private val HOPS = arrayOf(Action.DRIVE, Action.COAST)

        /** Hops planned ahead: about 60 blocks at full speed, plus the stop after. */
        const val DEPTH = 3

        /** Coasting is chosen only when it reaches this much further than pushing. */
        const val TIE = 1.0

        const val GRAVITY = 0.08
        const val JUMP_POWER = 0.42
        const val SPRINT_BOOST = 0.2
        const val HORIZONTAL_DRAG = 0.99
        const val VERTICAL_DRAG = 0.98

        /** Ground friction is the block's slipperiness times this. */
        const val AIR_DRAG = 0.91

        const val HALF_WIDTH = 0.3
        const val BOX_HEIGHT = 0.6
        const val STEP_HEIGHT = 0.6
        const val MARGIN = 0.05
        const val SUPPORT_HEIGHT = 0.5

        const val HOP_TICKS = 40
        const val STOP_TICKS = 80
        const val REOPEN_TICKS = 2

        /** Sprinting air control (`Player.getFlyingSpeed`), and walking speed on the ground with and without sprint. */
        const val AIR_CONTROL = 0.026
        const val SPRINT_WALK = 0.13
        const val WALK = 0.1
        const val STOPPED = 0.05
        const val OVERSHOOT = 0.75

        /** Lookahead per b/t of speed, for a well-damped track with the glider's tenth-per-tick turn. */
        const val LOOK_PER_SPEED = 13.0
        const val LOOK_MIN = 3.0
        const val LOOK_MAX = 28.0

        const val LEAD_SPEED = 0.4
        const val LEAD_GAIN = 1.0
        const val MAX_LEAD = 45.0
    }
}
