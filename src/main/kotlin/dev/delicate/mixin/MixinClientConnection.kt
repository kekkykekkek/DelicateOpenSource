package dev.delicate.mixin

import dev.delicate.event.EventBus
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.anticheat.PositionTicks
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationSpoof
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import net.minecraft.client.Minecraft
import net.minecraft.network.Connection
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Shadow
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(Connection::class)
abstract class MixinClientConnection {
    /** The two-argument overload is what `send(Packet)` delegates to, and it is not hooked. */
    @Shadow
    abstract fun send(
        packet: Packet<*>,
        listener: ChannelFutureListener?,
    )

    @Inject(
        method = [
            "send(Lnet/minecraft/network/protocol/Packet;)V",
        ],
        at = [
            At("HEAD"),
        ],
        cancellable = true,
    )
    private fun onSendPacket(
        packet: Packet<*>,
        ci: CallbackInfo,
    ) {
        // Ahead of the event, so every listener sees the tick-end before the position it makes room for.
        if (PositionTicks.needsTickEnd(packet)) sendTickEnd()

        val event =
            EventBus.post(
                PacketSendEvent(packet),
            )

        if (event.cancelled) {
            ci.cancel()
            return
        }

        var outgoing: Packet<*> = event.replacement ?: packet

        if (outgoing is ServerboundMovePlayerPacket) {
            // Passenger look packets only; applied after module replacements so they compose.
            outgoing = RotationSpoof.apply(outgoing)

            // Track the rotation the server now holds.
            if (outgoing.hasRotation()) {
                RotationManager.recordSent(outgoing.getYRot(0f), outgoing.getXRot(0f))
            }
        }

        // A replacement that gained a position.
        if (outgoing !== packet && PositionTicks.needsTickEnd(outgoing)) sendTickEnd()

        // Exactly what goes on the wire, after every replacement.
        PositionTicks.onSent(outgoing)
        PacketLedger.onSent(outgoing)

        // A 26.3 server restarts the attack strength for every punch it receives, digging included, while the client
        // restarts nothing. The client's timer follows each one sent so later hits are timed correctly.
        if (outgoing is ServerboundPunchPacket) {
            val mc = Minecraft.getInstance()
            if (mc.isSameThread()) mc.player?.resetOnlyAttackStrengthTicker()
        }

        if (outgoing !== packet) {
            ci.cancel()
            send(outgoing, null)
        }
    }

    /** Through the hooked send, so listeners and the ledger count it like any tick-end. */
    private fun sendTickEnd() {
        (this as Any as Connection).send(ServerboundClientTickEndPacket.INSTANCE)
    }

    @Inject(
        method = [
            "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V",
        ],
        at = [
            At("HEAD"),
        ],
        cancellable = true,
    )
    private fun onReceivePacket(
        ctx: ChannelHandlerContext,
        packet: Packet<*>,
        ci: CallbackInfo,
    ) {
        val event =
            EventBus.post(
                PacketReceiveEvent(packet),
            )

        if (event.cancelled) {
            ci.cancel()
        }
    }
}
