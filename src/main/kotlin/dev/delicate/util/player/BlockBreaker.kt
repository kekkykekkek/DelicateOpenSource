package dev.delicate.util.player

import dev.delicate.mixin.accessor.InteractionManagerAccessor
import dev.delicate.util.ActionScheduler
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.FastBreakModel
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

object BlockBreaker {
    private val mc
        get() = Minecraft.getInstance()

    private val FACE_ORDER = Direction.entries.toTypedArray()

    private const val YAW_DEADZONE = 0.15

    fun canBreak(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        val state = world.getBlockState(pos)
        if (!isBreakable(state, world, pos)) return false
        return player.isWithinBlockInteractionRange(pos, 0.0)
    }

    fun isBreakable(
        state: BlockState,
        world: Level,
        pos: BlockPos,
    ): Boolean {
        if (state.isAir) return false

        if (!state.fluidState.isEmpty && state.getShape(world, pos).isEmpty) return false
        return state.getDestroySpeed(world, pos) >= 0f
    }

    fun bestFace(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): Direction {
        val eyes = Vec3(player.x, player.eyeY, player.z)

        var best = Direction.UP
        var bestDist = Double.MAX_VALUE
        var bestExposed = false

        for (face in FACE_ORDER) {
            val neighbourPos = pos.relative(face)
            val neighbour = world.getBlockState(neighbourPos)
            val exposed = neighbour.isAir || !neighbour.isRedstoneConductor(world, neighbourPos)

            if (bestExposed && !exposed) continue

            val dist = hitVec(pos, face).distanceToSqr(eyes)

            if (exposed && !bestExposed) {
                best = face
                bestDist = dist
                bestExposed = true
                continue
            }

            if (dist < bestDist) {
                best = face
                bestDist = dist
            }
        }

        return best
    }

    private fun hitVec(
        pos: BlockPos,
        face: Direction,
    ): Vec3 = Vec3.atCenterOf(pos).add(face.unitVec3.scale(0.5))

    fun aimThen(
        owner: Any,
        pos: BlockPos,
        face: Direction,
        priority: Int = 0,
        speed: Float = 180f,
        action: () -> Unit,
    ) {
        val player = mc.player ?: return

        val (yaw, pitch) = rotationsTo(player, hitVec(pos, face))

        RotationManager.submit(owner, yaw, pitch, priority, speed, silent = false)
        ActionScheduler.submit(owner) {
            if (RotationManager.isSettled(owner)) action()
        }
    }

    private fun rotationsTo(
        player: LocalPlayer,
        hit: Vec3,
    ): Pair<Float, Float> {
        val eyes = Vec3(player.x, player.eyeY, player.z)
        val (yaw, pitch) = RotationUtil.rotationsTo(eyes, hit)

        val horizontal = abs(hit.x - eyes.x) + abs(hit.z - eyes.z)
        return if (horizontal < YAW_DEADZONE) player.yRot to pitch else yaw to pitch
    }

    /** One tick of digging, as `Minecraft.continueAttack` does it: dig, then swing. */
    fun progress(
        pos: BlockPos,
        face: Direction,
        swing: Boolean = true,
    ) {
        val interaction = mc.gameMode ?: return
        val player = mc.player ?: return

        if (!PacketLedger.canSend(PacketLedger.Category.ACTION, 2)) return

        interaction.continueDestroyBlock(pos, face)
        digTick = player.tickCount
        if (swing) Interactions.swingAttack(player)
    }

    /** The player tick of the last [progress]. */
    private var digTick = -1

    /** A module dug this player tick, so vanilla's abort for a released attack key must leave the dig alone. */
    fun moduleDigging(): Boolean = mc.player?.tickCount == digTick

    /** Skips vanilla's five-tick pause after a break, when the mining profile allows it. */
    fun clearCooldown() {
        if (AntiCheatConfig.mining != AntiCheatConfig.Mining.GRIM) return
        if (!FastBreakModel.mayStartNow(AntiCheatConfig.breakMargin)) return

        val interaction = mc.gameMode ?: return

        @Suppress("CAST_NEVER_SUCCEEDS")
        (interaction as InteractionManagerAccessor).setBlockBreakingCooldown(0)
    }

    fun cancelBreaking() {
        val interaction = mc.gameMode ?: return
        if (!interaction.isDestroying) return

        interaction.stopDestroyBlock()
    }
}
