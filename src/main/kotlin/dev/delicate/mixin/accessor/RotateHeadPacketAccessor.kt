package dev.delicate.mixin.accessor

import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(ClientboundRotateHeadPacket::class)
interface RotateHeadPacketAccessor {
    /** The packet only hands the entity over for a level; this is the id alone, safe to read on the network thread. */
    @Accessor("entityId")
    fun getEntityId(): Int
}
