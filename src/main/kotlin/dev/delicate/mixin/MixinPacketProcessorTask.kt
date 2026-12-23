package dev.delicate.mixin

import dev.delicate.DelicateMod
import dev.delicate.event.EventBus
import dev.delicate.event.events.PacketHandleEvent
import net.minecraft.network.PacketListener
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientGamePacketListener
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Pseudo
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Redirect

/**
 * Posts [PacketHandleEvent] for client game packets, on the client thread, so they can be dropped there. Pseudo: if
 * this game version queues packets elsewhere, the client still starts and plugins simply see no incoming packets.
 */
@Pseudo
@Mixin(targets = ["net.minecraft.network.PacketProcessor\$ListenerAndPacket"])
abstract class MixinPacketProcessorTask {
    @Redirect(
        method = ["handle"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/Packet;handle(Lnet/minecraft/network/PacketListener;)V")],
    )
    @Suppress("UNCHECKED_CAST", "UNUSED")
    private fun delicateHandle(
        packet: Packet<PacketListener>,
        listener: PacketListener,
    ) {
        // - The integrated server shares this class; only the client's packets
        if (listener is ClientGamePacketListener && DelicateMod.mc.isSameThread && EventBus.post(PacketHandleEvent(packet)).cancelled) return
        packet.handle(listener)
    }
}
