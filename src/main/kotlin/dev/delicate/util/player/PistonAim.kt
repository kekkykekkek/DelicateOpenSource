package dev.delicate.util.player

import dev.delicate.util.ServerStats
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Placing a piston that faces a chosen way: vanilla takes its facing from the look that placed it, not from the face clicked. */
object PistonAim {
    /** How far the chosen axis must lead the next one, as a share of the look vector. */
    private const val MIN_LEAD = 0.06f

    /** Server ticks a look took to reach the head in a real client: a click sooner than this came out on the old yaw every time. */
    private const val HEAD_LAG_TICKS = 2f
    private const val FULL_TPS = 20f

    private val GRID = doubleArrayOf(0.5, 0.25, 0.75, 0.1, 0.9)

    class Aim(
        val target: PlacementTarget,
        val yaw: Float,
        val pitch: Float,
        val margin: Float,
    )

    /**
     * A click placing a piston at [pos] that faces back along [direction]: a point on a support's face whose look has
     * [direction] as the nearest of the six. [assumed] counts as standing and [excluded] as gone.
     */
    fun find(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
        direction: Direction,
        raytrace: Boolean,
        assumed: BlockPos? = null,
        excluded: BlockPos? = null,
    ): Aim? {
        val eye = Vec3(player.x, player.eyeY, player.z)
        val reach = player.blockInteractionRange()
        var best: Aim? = null

        for (toSupport in Direction.entries) {
            val support = pos.relative(toSupport)
            if (support == excluded) continue
            val face = toSupport.opposite
            val box = supportBox(level, player, support, face, assumed) ?: continue

            for (u in GRID) {
                for (v in GRID) {
                    val hit = pointOnFace(box, face, u, v)
                    if (hit.distanceTo(eye) > reach) continue
                    val (yaw, pitch) = RotationUtil.rotationsTo(eye, hit)
                    val margin = lead(yaw, pitch, direction)
                    if (margin < MIN_LEAD || (best != null && margin <= best.margin)) continue
                    if (raytrace && !clearLine(level, player, hit, support)) continue
                    best = Aim(PlacementTarget(pos, support, face, hit), yaw, pitch, margin)
                }
            }
        }
        return best
    }

    /**
     * As [find], but with the look the server already holds. Null when that look would turn the piston another way or,
     * with [meetSupport], misses every block it could go against.
     */
    fun fromHeldLook(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
        direction: Direction,
        meetSupport: Boolean,
        raytrace: Boolean,
        assumed: BlockPos? = null,
        excluded: BlockPos? = null,
    ): Aim? {
        val look = RotationManager.heldLook() ?: return null
        val margin = lead(look.x, look.y, direction)
        if (margin < MIN_LEAD) return null
        val eye = Vec3(player.x, player.eyeY, player.z)
        val reach = player.blockInteractionRange()

        for (toSupport in Direction.entries) {
            val support = pos.relative(toSupport)
            if (support == excluded) continue
            val face = toSupport.opposite
            val box = supportBox(level, player, support, face, assumed) ?: continue
            if (meetSupport && !Interactions.lookMeets(player, look.x, look.y, AABB(support), reach)) continue
            val hit = pointOnFace(box, face, 0.5, 0.5)
            if (hit.distanceTo(eye) > reach) continue
            if (raytrace && !clearLine(level, player, hit, support)) continue
            return Aim(PlacementTarget(pos, support, face, hit), look.x, look.y, margin)
        }
        return null
    }

    /** The box of [support], when a piston can go against it through [face] from here. */
    private fun supportBox(
        level: Level,
        player: LocalPlayer,
        support: BlockPos,
        face: Direction,
        assumed: BlockPos?,
    ): AABB? {
        val state = level.getBlockState(support)
        if (support != assumed && (state.isAir || state.canBeReplaced() || !state.fluidState.isEmpty)) return null
        if (!player.isWithinBlockInteractionRange(support, 0.0)) return null
        if (AntiCheatConfig.strictDirection && !BlockPlacer.isFaceVisible(level, player, support, face)) return null
        val shape = state.getCollisionShape(level, support)
        return if (shape.isEmpty) AABB(support) else shape.bounds().move(support)
    }

    /**
     * Whether the look has stood long enough to place a piston by. The server takes the pitch from the look packet but
     * the yaw from the head, which only catches up in the player's own tick.
     */
    fun settled(): Boolean {
        val tps = if (ServerStats.hasData) ServerStats.tps.coerceIn(1f, FULL_TPS) else FULL_TPS
        return RotationManager.heldTicks() > ceil(HEAD_LAG_TICKS * FULL_TPS / tps)
    }

    /** Whether nothing stands between the eye and [hit] but [support], the block it lands on. */
    fun clearLine(
        level: Level,
        player: LocalPlayer,
        hit: Vec3,
        support: BlockPos,
    ): Boolean {
        val eye = Vec3(player.x, player.eyeY, player.z)
        val result = level.clip(ClipContext(eye, hit, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
        return result.type == HitResult.Type.MISS || result.blockPos == support
    }

    /**
     * How far [direction]'s axis leads the others for a look at [yaw]/[pitch], or a negative number when it is not the
     * nearest. Vanilla picks the axis with the largest share of the look vector.
     */
    fun lead(
        yaw: Float,
        pitch: Float,
        direction: Direction,
    ): Float {
        val yawRad = Math.toRadians(yaw.toDouble())
        val pitchRad = Math.toRadians(pitch.toDouble())
        val x = (-sin(yawRad) * cos(pitchRad)).toFloat()
        val y = (-sin(pitchRad)).toFloat()
        val z = (cos(yawRad) * cos(pitchRad)).toFloat()

        val along = (direction.stepX * x + direction.stepY * y + direction.stepZ * z)
        if (along <= 0f) return -1f
        val others =
            when (direction.axis) {
                Direction.Axis.X -> max(abs(y), abs(z))
                Direction.Axis.Y -> max(abs(x), abs(z))
                Direction.Axis.Z -> max(abs(x), abs(y))
            }
        return along - others
    }

    private fun pointOnFace(
        box: AABB,
        face: Direction,
        u: Double,
        v: Double,
    ): Vec3 {
        fun lerp(
            a: Double,
            b: Double,
            t: Double,
        ) = a + (b - a) * t

        return when (face) {
            Direction.UP -> Vec3(lerp(box.minX, box.maxX, u), box.maxY, lerp(box.minZ, box.maxZ, v))
            Direction.DOWN -> Vec3(lerp(box.minX, box.maxX, u), box.minY, lerp(box.minZ, box.maxZ, v))
            Direction.NORTH -> Vec3(lerp(box.minX, box.maxX, u), lerp(box.minY, box.maxY, v), box.minZ)
            Direction.SOUTH -> Vec3(lerp(box.minX, box.maxX, u), lerp(box.minY, box.maxY, v), box.maxZ)
            Direction.WEST -> Vec3(box.minX, lerp(box.minY, box.maxY, v), lerp(box.minZ, box.maxZ, u))
            Direction.EAST -> Vec3(box.maxX, lerp(box.minY, box.maxY, v), lerp(box.minZ, box.maxZ, u))
        }
    }
}
