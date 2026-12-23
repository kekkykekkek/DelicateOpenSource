package dev.delicate.util.rotation

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import net.minecraft.client.Minecraft
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket

/** Writes the silent rotation into a passenger's look packet. */
object RotationSpoof : Resettable {
    private val mc
        get() = Minecraft.getInstance()

    /** Returns the packet to send; [packet] itself when nothing needs changing. */
    fun apply(packet: ServerboundMovePlayerPacket): ServerboundMovePlayerPacket {
        if (packet !is ServerboundMovePlayerPacket.Rot) return packet
        if (!RotationManager.spoofing) return packet

        val player = mc.player ?: return packet
        if (!player.isPassenger) return packet

        return ServerboundMovePlayerPacket.Rot(
            RotationManager.yaw,
            RotationManager.pitch,
            player.onGround(),
            player.horizontalCollision,
        )
    }

    override fun onReset(reason: ResetReason) = Unit
}
