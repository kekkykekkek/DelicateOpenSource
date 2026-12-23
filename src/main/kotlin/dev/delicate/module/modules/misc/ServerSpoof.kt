package dev.delicate.module.modules.misc

import dev.delicate.event.events.PacketSendEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket
import net.minecraft.network.protocol.common.custom.BrandPayload

/** Tells servers you are on the vanilla client. */
class ServerSpoof :
    Module(
        name = "ServerSpoof",
        description = "Reports the vanilla client brand to servers",
        category = Category.MISC,
    ) {
    private val brand = text("Brand", "What to report as the client brand", "vanilla", 32)
    private val hideChannels = bool("Hide Channels", "Also drop Fabric's list of mod channels", false)

    override fun onEnable() {
        onEvent<PacketSendEvent> { event ->
            val packet = event.packet as? ServerboundCustomPayloadPacket ?: return@onEvent
            val payload = packet.payload()
            if (payload is BrandPayload) {
                if (payload.brand() != brand.value) event.replacement = ServerboundCustomPayloadPacket(BrandPayload(brand.value))
                return@onEvent
            }
            val id = payload.type().id().toString()
            if (hideChannels.value && (id == "minecraft:register" || id == "c:register")) event.cancelled = true
        }
    }
}
