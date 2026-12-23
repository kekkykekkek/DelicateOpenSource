package dev.delicate.module.modules.movement

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.input.Keys
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.world.level.Level

/** Catches a fall into the void by going quiet. */
class AntiVoid :
    Module(
        name = "AntiVoid",
        description = "Holds position packets when you start falling into the void",
        category = Category.MOVEMENT,
        key = Keys.UNKNOWN,
    ) {
    val triggerHeight = int("Trigger", "Blocks of open air below before it engages", 12, 4, 64)
    val maxTicks = int("Max Ticks", "Longest the client may stay silent", 60, 10, 200)
    val minFall = float("Min Fall", "Blocks already fallen before it engages", 3f, 0f, 20f)

    val ignoreElytra = bool("Ignore Elytra", "Do nothing while gliding", true)
    val ignoreFlying = bool("Ignore Flying", "Do nothing while flying", true)
    val warn = bool("Warn", "Say when it catches you", true)

    private var holding = false
    private var heldTicks = 0

    /** The hold ran out; nothing is held again until the danger has cleared once. */
    private var capped = false

    override fun onEnable() {
        release()

        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val world = event.mc.level ?: return@onEvent

            val danger = inDanger(world, player)
            if (!danger) capped = false

            if (danger && !capped && heldTicks < maxTicks.value) {
                if (!holding && warn.value) {
                    player.displayClientMessage(Component.literal("[AntiVoid] holding position"), true)
                }

                holding = true
                heldTicks++
                return@onEvent
            }

            if (holding && danger) capped = true

            if (holding && warn.value && !danger) {
                player.displayClientMessage(Component.literal("[AntiVoid] released"), true)
            }

            holding = false
            heldTicks = 0
        }

        onEvent<PacketSendEvent> { event ->
            if (!holding) return@onEvent
            if (event.packet !is ServerboundMovePlayerPacket) return@onEvent

            event.cancelled = true
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        holding = false
        heldTicks = 0
        capped = false
    }

    private fun inDanger(
        world: Level,
        player: LocalPlayer,
    ): Boolean {
        if (player.onGround() || player.isPassenger()) return false
        if (player.deltaMovement.y >= 0.0) return false
        if (player.fallDistance < minFall.value) return false

        if (ignoreElytra.value && player.isFallFlying) return false
        if (ignoreFlying.value && player.abilities.flying) return false
        if (player.isInWater || player.isInLava) return false

        return !hasGroundBelow(world, player)
    }

    /** Walks straight down from the feet looking for anything that would stop the fall. */
    private fun hasGroundBelow(
        world: Level,
        player: LocalPlayer,
    ): Boolean {
        val x = player.blockX
        val z = player.blockZ
        val top = player.blockY - 1
        val bottom = maxOf(top - triggerHeight.value, world.minY)

        val cursor = BlockPos.MutableBlockPos()

        for (y in top downTo bottom) {
            cursor.set(x, y, z)

            val state = world.getBlockState(cursor)
            if (state.isAir) continue
            if (state.getCollisionShape(world, cursor).isEmpty) continue

            return true
        }

        return false
    }
}
