package dev.delicate.module.modules.player

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.mixin.accessor.PlayerMoveC2SPacketAccessor
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.input.Keys
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket

/** Saves hunger while you run, by keeping part of what you're doing from the server. */
class AntiHunger :
    Module(
        name = "AntiHunger",
        description = "Saves hunger while you run, on servers without Grim",
        category = Category.PLAYER,
        key = Keys.UNKNOWN,
    ) {
    private val mode =
        enum(
            "Mode",
            listOf(MODE_SPRINT, MODE_GROUND),
            0,
            "Sprint hides your sprinting: running is free and jumps cost a quarter, but hits lose sprint knockback. " +
                "Ground reports you airborne while you run: running is nearly free, knockback stays, jumps cost the same",
        )

    /** Blocks the server has counted you falling, from what it has been told. */
    private var serverFall = 0.0

    /** The last movement packet told the server you were airborne when you weren't. */
    private var spoofedLast = false

    /** Whether the server is being kept from seeing your sprint. */
    private var hiding = false

    /** Counts this module's ticks, which unlike the player's survive a respawn. */
    private var ticks = 0
    private var lastDigTick = Int.MIN_VALUE / 2

    /** Set while this module sends its own packet, so its filter lets it through. */
    private var sendingOwn = false

    override fun onEnable() {
        serverFall = mc.player?.fallDistance ?: 0.0
        spoofedLast = false
        hiding = false
        lastDigTick = Int.MIN_VALUE / 2

        onEvent<PreTickEvent> { event ->
            ticks++
            val player = event.mc.player ?: return@onEvent

            val hide = hidingSprint(player)
            if (hide) {
                // Covers a sprint the server heard about before this took over.
                if (PacketLedger.serverSprinting) sendSprint(player, false)
            } else if (hiding) {
                // Into water, or a mode change: tell the truth once, then leave sprint to vanilla.
                if (player.isSprinting && !PacketLedger.serverSprinting) sendSprint(player, true)
            }
            hiding = hide
        }

        // Last, so it sees what other modules made of the packet.
        onEvent<PacketSendEvent>(EventBus.Priority.LOWEST) { event ->
            if (sendingOwn) return@onEvent
            val player = mc.player ?: return@onEvent

            when (val packet = event.replacement ?: event.packet) {
                is ServerboundPlayerCommandPacket -> {
                    if (packet.action == ServerboundPlayerCommandPacket.Action.START_SPRINTING && hidingSprint(player)) {
                        event.cancelled = true
                    }
                }

                is ServerboundMovePlayerPacket -> onMove(event, packet, player)

                is ServerboundPlayerActionPacket -> if (PacketLedger.isDig(packet.action)) onDig(player)

                else -> Unit
            }
        }
    }

    override fun onDisable() {
        val player = mc.player
        if (hiding && player != null && player.isSprinting && !PacketLedger.serverSprinting) sendSprint(player, true)
        hiding = false
    }

    override fun onReset(reason: ResetReason) {
        // A new world or a respawn starts the server over: on the ground, not sprinting.
        serverFall = 0.0
        spoofedLast = false
        hiding = false
    }

    private fun hidingSprint(player: LocalPlayer): Boolean {
        if (mode.current != MODE_SPRINT) return false
        return !player.isInWater && !player.isInLava && !player.isSwimming && !player.isPassenger
    }

    private fun sendSprint(
        player: LocalPlayer,
        sprinting: Boolean,
    ) {
        val action =
            if (sprinting) ServerboundPlayerCommandPacket.Action.START_SPRINTING else ServerboundPlayerCommandPacket.Action.STOP_SPRINTING
        sendOwn(player, ServerboundPlayerCommandPacket(player, action))
    }

    private fun onMove(
        event: PacketSendEvent,
        packet: ServerboundMovePlayerPacket,
        player: LocalPlayer,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val acc = packet as PlayerMoveC2SPacketAccessor

        var onGround = acc.isOnGround()
        spoofedLast = false

        // A teleport answer is left as it is.
        if (onGround && mode.current == MODE_GROUND && serverFall <= 0.0 && !PacketLedger.isTeleportAnswer(packet) &&
            canSpoofGround(player)
        ) {
            val replacement = airborne(packet, acc)
            if (replacement != null) {
                event.replacement = replacement
                onGround = false
                spoofedLast = true
            }
        }

        // The server counts a fall the way vanilla does: every drop while airborne, cleared on landing.
        val drop = if (packet.hasPosition()) PacketLedger.lastY - acc.getY() else 0.0
        serverFall = if (onGround) 0.0 else serverFall + maxOf(drop, 0.0)
    }

    private fun canSpoofGround(player: LocalPlayer): Boolean {
        // Walking costs nothing, so only a sprint has anything to save.
        if (!player.isSprinting) return false
        if (player.isCreative || player.isSpectator || player.abilities.flying) return false
        if (player.isPassenger || player.isFallFlying) return false
        if (player.isInWater || player.isInLava || player.onClimbable()) return false

        // The server mines five times slower for a player it thinks is in the air.
        if (mc.gameMode?.isDestroying == true || mc.options.keyAttack.isDown) return false
        return ticks - lastDigTick >= DIG_GRACE_TICKS
    }

    /** A dig is about to go out. */
    private fun onDig(player: LocalPlayer) {
        lastDigTick = ticks
        if (!spoofedLast) return

        sendOwn(player, ServerboundMovePlayerPacket.StatusOnly(true, player.horizontalCollision))
        spoofedLast = false
        serverFall = 0.0
    }

    private fun sendOwn(
        player: LocalPlayer,
        packet: Packet<*>,
    ) {
        sendingOwn = true
        try {
            player.connection.send(packet)
        } finally {
            sendingOwn = false
        }
    }

    /** [packet] with its ground flag cleared. */
    private fun airborne(
        packet: ServerboundMovePlayerPacket,
        acc: PlayerMoveC2SPacketAccessor,
    ): ServerboundMovePlayerPacket? {
        val horizontalCollision = acc.isHorizontalCollision()

        return when (packet) {
            is ServerboundMovePlayerPacket.PosRot ->
                ServerboundMovePlayerPacket.PosRot(
                    acc.getX(),
                    acc.getY(),
                    acc.getZ(),
                    acc.getYaw(),
                    acc.getPitch(),
                    false,
                    horizontalCollision,
                )

            is ServerboundMovePlayerPacket.Pos ->
                ServerboundMovePlayerPacket.Pos(acc.getX(), acc.getY(), acc.getZ(), false, horizontalCollision)

            is ServerboundMovePlayerPacket.Rot ->
                ServerboundMovePlayerPacket.Rot(acc.getYaw(), acc.getPitch(), false, horizontalCollision)

            is ServerboundMovePlayerPacket.StatusOnly ->
                ServerboundMovePlayerPacket.StatusOnly(false, horizontalCollision)

            else -> null
        }
    }

    private companion object {
        const val MODE_SPRINT = "Sprint"
        const val MODE_GROUND = "Ground"

        /** Ticks after a dig during which the ground is reported truthfully, for a delayed break. */
        const val DIG_GRACE_TICKS = 10
    }
}
