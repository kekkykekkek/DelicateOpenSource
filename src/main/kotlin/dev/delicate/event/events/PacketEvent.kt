package dev.delicate.event.events

import dev.delicate.event.Cancellable
import net.minecraft.network.protocol.Packet

class PacketReceiveEvent(
    val packet: Packet<*>,
    override var cancelled: Boolean = false,
) : Cancellable

class PacketSendEvent(
    val packet: Packet<*>,
    override var cancelled: Boolean = false,
    /** When non-null, the send mixin cancels [packet] and sends this packet in its place instead. */
    var replacement: Packet<*>? = null,
) : Cancellable

/** On the client thread, just before a queued packet is handled. */
class PacketHandleEvent(
    val packet: Packet<*>,
    override var cancelled: Boolean = false,
) : Cancellable
