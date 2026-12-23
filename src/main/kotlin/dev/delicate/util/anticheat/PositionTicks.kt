package dev.delicate.util.anticheat

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket

/**
 * 26.3 servers kick a second position packet before the client's tick-end packet ("Invalid move player packet
 * received"). A tick-end sent between two positions clears that flag, so multi-position sequences (Criticals' hop,
 * Burrow's fake jump, the clip commands) still work within one server tick.
 */
object PositionTicks : Resettable {
    /** Whether a position has gone out since the last tick-end. */
    @Volatile
    private var positioned = false

    /** Whether [packet] would be this tick's second position, so a tick-end has to go out ahead of it. */
    fun needsTickEnd(packet: Packet<*>): Boolean = positioned && packet is ServerboundMovePlayerPacket && packet.hasPosition()

    /** Every packet that goes out, after every replacement. */
    fun onSent(packet: Packet<*>) {
        if (packet is ServerboundClientTickEndPacket) positioned = false
        if (packet is ServerboundMovePlayerPacket && packet.hasPosition()) positioned = true
    }

    override fun onReset(reason: ResetReason) {
        positioned = false
    }
}
