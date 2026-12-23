package dev.delicate.util.anticheat

import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.protocol.game.ServerboundInteractPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.phys.Vec3

/**
 * 1.21.11 sends an attack as a [ServerboundInteractPacket] with the attack action (26.3 split it out into its own
 * attack packet). These read what the ledger and the anti-cheat models need off one.
 */
object AttackPackets {
    /** Whether [packet] is an attack rather than a right click on the entity. */
    fun isAttack(packet: ServerboundInteractPacket): Boolean {
        var attack = false
        packet.dispatch(
            object : ServerboundInteractPacket.Handler {
                override fun onInteraction(hand: InteractionHand) {}

                override fun onInteraction(
                    hand: InteractionHand,
                    location: Vec3,
                ) {}

                override fun onAttack() {
                    attack = true
                }
            },
        )
        return attack
    }

    /** The id of the entity [packet] targets: the packet's first field on the wire, so no private field is read. */
    fun entityId(packet: ServerboundInteractPacket): Int {
        val buf = FriendlyByteBuf(Unpooled.buffer())
        return try {
            ServerboundInteractPacket.STREAM_CODEC.encode(buf, packet)
            buf.readVarInt()
        } finally {
            buf.release()
        }
    }
}
