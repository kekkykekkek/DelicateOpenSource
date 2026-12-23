package dev.delicate.render

import dev.delicate.DelicateMod
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import net.minecraft.client.renderer.entity.state.AvatarRenderState
import net.minecraft.client.renderer.entity.state.HumanoidRenderState
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Pose
import net.minecraft.world.entity.player.Player
import kotlin.math.floor
import kotlin.math.max

/** Keeps an elytra-bouncing player, or a held glide that keeps closing, looking like it glides the whole way. */
object BounceSmoothing : Resettable {
    /** Asked for the local player: whether to hold your own glide look. */
    var selfEnabled: () -> Boolean = { false }

    /** Asked for the local player: whether a module holds its glide open in the air, through the server's closes. */
    var selfHeld: () -> Boolean = { false }

    /** Asked for everyone else: whether to hold other players' glide look. */
    var othersEnabled: () -> Boolean = { false }

    private class Track {
        var lastGlideTick = Int.MIN_VALUE / 2
        var bounceStartTick = 0
        var bouncing = false
        var held = false
        var wingX = WING_X
        var wingY = 0f
        var wingZ = WING_Z
        var seenTick = Int.MIN_VALUE
    }

    private val tracks = HashMap<Int, Track>()

    /** Whether [entity] is mid-bounce right now, gliding or between two glides. A held glide is not a bounce. */
    fun isBouncing(entity: Entity): Boolean = tracks[entity.id]?.let { it.bouncing && !it.held } == true

    /** Brings [entity]'s bounce state up to this tick. */
    private fun update(entity: Player): Track? {
        val self = entity === DelicateMod.mc.player
        val held = self && selfHeld()
        val wanted = if (self) selfEnabled() || held else othersEnabled()
        if (!wanted) {
            tracks.remove(entity.id)
            return null
        }
        val track = tracks.getOrPut(entity.id) { Track() }
        val tick = entity.tickCount
        if (track.seenTick == tick) return track
        track.seenTick = tick

        val gliding = entity.isFallFlying
        val moving = entity.deltaMovement.horizontalDistanceSqr() >= MIN_SPEED_SQR
        val recentGlide = gliding || tick - track.lastGlideTick <= HOLD_TICKS
        val bouncing = recentGlide && (held || (moving && nearGround(entity)))

        if (bouncing && !track.bouncing) track.bounceStartTick = tick
        track.bouncing = bouncing
        track.held = held
        if (gliding) {
            track.lastGlideTick = tick
            val wings = entity.elytraAnimationState
            track.wingX = wings.getRotX(1f)
            track.wingY = wings.getRotY(1f)
            track.wingZ = wings.getRotZ(1f)
        }
        if (!bouncing && !gliding && tick - track.lastGlideTick > HOLD_TICKS) tracks.remove(entity.id)
        return track
    }

    /** Called with every player's render state: holds the gliding look mid-bounce. */
    fun applyTo(
        entity: Entity,
        state: HumanoidRenderState,
        partialTicks: Float,
    ) {
        if (entity !is Player) return
        val track = update(entity) ?: return
        if (!track.bouncing) return

        state.isFallFlying = true
        state.pose = Pose.FALL_FLYING
        state.isCrouching = false
        if (!entity.isFallFlying) {
            state.elytraRotX = track.wingX
            state.elytraRotY = track.wingY
            state.elytraRotZ = track.wingZ
        }
        // The lean fades in over the first ten ticks of a glide; a bounce is one glide.
        if (state is AvatarRenderState) {
            val sinceStart = entity.tickCount - track.bounceStartTick + partialTicks
            state.fallFlyingTimeInTicks = max(state.fallFlyingTimeInTicks, max(sinceStart, FULL_LEAN_TICKS))
        }
    }

    /**
     * How far to move the first-person camera so it stays at gliding eye height, given the eye
     * height the camera is at now.
     */
    fun eyeCorrection(
        player: Player,
        cameraEye: Float,
    ): Double {
        val track = update(player) ?: return 0.0
        if (!track.bouncing) return 0.0
        val glideEye = player.getDimensions(Pose.FALL_FLYING).eyeHeight()
        return (glideEye - cameraEye).toDouble()
    }

    /** Something solid within a hop's height under the player. */
    private fun nearGround(entity: Entity): Boolean {
        val level = entity.level()
        val x = floor(entity.x).toInt()
        val z = floor(entity.z).toInt()
        val startY = floor(entity.y).toInt()
        val pos = BlockPos.MutableBlockPos()
        for (dy in 0..SCAN_DEPTH) {
            pos.set(x, startY - dy, z)
            if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty) return true
        }
        return false
    }

    override fun onReset(reason: ResetReason) = tracks.clear()

    /** A shut glider is still one bounce if it opens again within this many ticks. */
    private const val HOLD_TICKS = 6

    /** Slower than this is not a bounce; about a third of a normal walk per tick. */
    private const val MIN_SPEED_SQR = 0.2 * 0.2

    private const val SCAN_DEPTH = 3

    /** Ticks after which vanilla's glide lean is at full. */
    private const val FULL_LEAN_TICKS = 10f

    /** Vanilla's resting wing angles, used before any glide has been seen. */
    private const val WING_X = 0.2617994f
    private const val WING_Z = -0.2617994f
}
