package dev.delicate.util.player

import dev.delicate.mixin.accessor.InteractionManagerAccessor
import dev.delicate.util.ActionScheduler
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.FastBreakModel
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.Registries
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundSwingPacket
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil

/**
 * One block dug by packets: aim at an open face, START, a punch a tick, the tool in hand for the last ticks (on the
 * server only when quiet), then STOP once the server and Grim's FastBreak would have it broken. [owner] keys the aim
 * and slot holds.
 */
class PacketDig(
    private val owner: Any,
    private val rotationPriority: Int,
    private val slotPriority: Int,
) {
    private val mc
        get() = Minecraft.getInstance()

    /** The block being dug, or null. */
    var pos: BlockPos? = null
        private set

    /** The level that block is in: after a world change the dig is gone, and nothing about it goes to the server. */
    private var level: Level? = null

    var face = Direction.UP
        private set

    var started = false
        private set

    var startTick = -1
        private set

    /** Ticks [RotationManager] has been settled on our aim point. */
    private var aimSettled = 0

    /** Tick the tool was first seen at full speed on this dig, or -1. */
    private var fullSpeedTick = -1

    var progress = 0f
        private set

    /** Break progress gained per tick on the current dig, so a render can run between ticks. */
    var progressPerTick = 0f
        private set

    /** Ticks since the START on the last [step] that had sent one, else -1. */
    var lastElapsed = -1
        private set

    enum class Step { WAITING, DIGGING, STOPPED }

    fun begin(
        player: LocalPlayer,
        world: Level,
        next: BlockPos,
    ) {
        pos = next
        level = world
        face = pickFace(player, world, next)
        started = false
        startTick = -1
        aimSettled = 0
        fullSpeedTick = -1
        progress = 0f
    }

    /** Another START took the server's dig: the block stays ours to dig, from the beginning. */
    fun lose() {
        pos?.let { CombatCoordinator.stopMining(it) }
        started = false
        startTick = -1
        aimSettled = 0
        fullSpeedTick = -1
        progress = 0f
    }

    /** Forgets the block without a word to the server. */
    fun clear() {
        pos = null
        level = null
        started = false
        startTick = -1
        aimSettled = 0
        fullSpeedTick = -1
        progress = 0f
        lastElapsed = -1
    }

    /** A fresh face and aim count for [at], a block the server's dig still points at (a rebreak's lone STOP). */
    fun faceTo(
        player: LocalPlayer,
        world: Level,
        at: BlockPos,
    ) {
        aimSettled = 0
        face = pickFace(player, world, at)
    }

    /**
     * One tick of the dig at [tick] (server ticks): [tool] the hotbar slot it digs with, -1 for the hand, [delta] its
     * progress a tick, [ticksNeeded] how long before the STOP may go.
     */
    fun step(
        player: LocalPlayer,
        world: Level,
        tick: Int,
        tool: Int,
        delta: Float,
        ticksNeeded: Int,
        rotate: Boolean,
        rotateSpeed: Float,
        quiet: Boolean,
    ): Step {
        lastElapsed = -1
        val pos = pos ?: return Step.WAITING
        if (world !== level) {
            clear()
            return Step.WAITING
        }
        val needsAim = !started || AntiCheatConfig.experimental
        if (!needsAim) RotationManager.withdraw(owner)
        if (rotate && needsAim && !aim(player, pos, rotateSpeed)) {
            progress = 0f
            return Step.WAITING
        }

        if (!started) {
            if (!FastBreakModel.startAllowed() || !PacketLedger.canSend(PacketLedger.Category.ACTION)) return Step.WAITING

            send(world, ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos)
            swing(player)

            startTick = tick
            started = true
        }

        val elapsed = tick - startTick
        lastElapsed = elapsed
        progress = (delta * (elapsed + 1)).coerceAtMost(1f)
        progressPerTick = delta
        CombatCoordinator.mining(pos, progress, (ticksNeeded - elapsed).coerceAtLeast(0))

        val finishing = elapsed >= ticksNeeded - toolLead()
        if (tool >= 0 && finishing) holdTool(tool, quiet)
        if (tool >= 0 && fullSpeedTick < 0 && toolInHand(tool, quiet) && serverSpeedReady(player, tool)) {
            fullSpeedTick = tick
        }

        if (elapsed < ticksNeeded || !PacketLedger.canSend(PacketLedger.Category.ACTION)) {
            if (elapsed > 0) swing(player)
            return Step.DIGGING
        }

        // The tool has to have been in hand, at full speed, before this tick.
        val fullSpeedSent = fullSpeedTick in 0 until tick || elapsed - ticksNeeded >= FULL_SPEED_TIMEOUT_TICKS
        if (tool >= 0 && (!toolInHand(tool, quiet) || !fullSpeedSent)) {
            holdTool(tool, quiet)
            // Grim re-reads the speed on swings and movement alone: standing still, this swing is what shows it the tool.
            swing(player)
            return Step.DIGGING
        }

        if (tool >= 0 && quiet) InventoryManager.sendServerSlot()
        send(world, ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos)
        swing(player)
        CombatCoordinator.breakSent(pos)

        restore()

        this.pos = null
        started = false
        startTick = -1
        aimSettled = 0
        fullSpeedTick = -1
        progress = 0f
        return Step.STOPPED
    }

    /** Cancels an in-flight dig so the server doesn't keep us flagged as mining, and lets go of the slot and, with [rotate], the aim. */
    fun abort(
        player: LocalPlayer,
        rotate: Boolean,
    ) {
        val at = pos
        at?.let { CombatCoordinator.stopMining(it) }

        if (started && at != null && level === player.level()) {
            val conn = player.connection
            val packet = ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, at, Direction.DOWN)
            if (ActionScheduler.inActionWindow) conn.send(packet) else ActionScheduler.submit(owner) { conn.send(packet) }
        }

        restore()

        if (rotate) {
            RotationManager.withdraw(owner)
        }

        clear()
    }

    /** Aims at [at]'s break face; true once the look has been settled long enough for the server to have it. */
    fun aim(
        player: LocalPlayer,
        at: BlockPos,
        rotateSpeed: Float,
    ): Boolean {
        val (yaw, pitch) = RotationUtil.rotationsTo(Vec3(player.x, player.eyeY, player.z), faceCenter(at, face))
        RotationManager.submit(owner, yaw, pitch, priority = rotationPriority, speed = rotateSpeed)
        aimSettled = if (RotationManager.isSettled(owner)) aimSettled + 1 else 0
        // Settled at a tick start means last tick's movement packet carried the aim.
        return aimSettled >= AIM_SETTLE_TICKS
    }

    /** START/STOP through vanilla's prediction handler, so each carries the next sequence id (Grim `BadPacketsH`). */
    fun send(
        level: Level,
        action: ServerboundPlayerActionPacket.Action,
        at: BlockPos,
    ) {
        val gameMode = mc.gameMode ?: return
        val clientLevel = level as? ClientLevel ?: return
        val face = face

        @Suppress("CAST_NEVER_SUCCEEDS")
        (gameMode as InteractionManagerAccessor).invokeStartPrediction(clientLevel) { sequence ->
            ServerboundPlayerActionPacket(action, at, face, sequence)
        }
    }

    /** Vanilla punches after every dig tick; packet-only, so nothing animates on screen. */
    fun swing(player: LocalPlayer) {
        if (!AntiCheatConfig.miningSwing) return
        // Grim reads the tool off punches and movement packets, and a player standing still sends no movement.
        InventoryManager.sendServerSlot()
        player.connection.send(ServerboundSwingPacket(net.minecraft.world.InteractionHand.MAIN_HAND))
    }

    fun holdTool(
        tool: Int,
        quiet: Boolean,
    ) {
        if (InventoryManager.totemGuard(mc.player ?: return)) return
        if (quiet) InventoryManager.holdServerSlot(owner, tool) else InventoryManager.holdSlot(owner, tool, slotPriority)
    }

    fun toolInHand(
        tool: Int,
        quiet: Boolean,
    ): Boolean = if (quiet) InventoryManager.serverHeldSlot() == tool else mc.player?.inventory?.selectedSlot == tool

    /** Whether the tool's Efficiency has reached the server and come back to us: Grim times the dig with that attribute. */
    fun serverSpeedReady(
        player: LocalPlayer,
        tool: Int,
    ): Boolean {
        val stack = player.inventory.getItem(tool)
        val level =
            player.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT).get(Enchantments.EFFICIENCY)
                .map { EnchantmentHelper.getItemEnchantmentLevel(it, stack) }.orElse(0)
        if (level <= 0) return true
        return player.getAttributeValue(Attributes.MINING_EFFICIENCY) >= level * level + 1 - SPEED_EPSILON
    }

    /** Lets go of the slot held for the tool. */
    fun restore() {
        InventoryManager.releaseSlot(owner)
        InventoryManager.releaseServerSlot(owner)
    }

    /** Ticks before STOP the tool goes into hand: the server's tick, the attribute's round trip, one spare. */
    private fun toolLead(): Int = TOOL_LEAD_TICKS + ceil(NetworkModel.rttMs() / TICK_MS).toInt()

    companion object {
        const val AIM_SETTLE_TICKS = 2
        const val TOOL_LEAD_TICKS = 2
        const val TICK_MS = 50.0
        const val SPEED_EPSILON = 1.0e-3

        /** STOP goes out anyway this many ticks late, should the speed never show up in full. */
        const val FULL_SPEED_TIMEOUT_TICKS = 10

        /** Prefer an exposed face, closest to the eyes — never a blind `Direction.UP`. */
        fun pickFace(
            player: LocalPlayer,
            world: Level,
            pos: BlockPos,
        ): Direction {
            val eyes = Vec3(player.x, player.eyeY, player.z)

            return Direction.entries
                .filter { world.getBlockState(pos.relative(it)).isAir }
                .minByOrNull { faceCenter(pos, it).distanceToSqr(eyes) }
                ?: Direction.entries.minByOrNull { faceCenter(pos, it).distanceToSqr(eyes) }
                ?: Direction.UP
        }

        fun faceCenter(
            pos: BlockPos,
            face: Direction,
        ): Vec3 = Vec3.atCenterOf(pos).add(face.unitVec3.scale(0.5))
    }
}
