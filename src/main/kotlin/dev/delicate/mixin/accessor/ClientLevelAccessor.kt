package dev.delicate.mixin.accessor

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(ClientLevel::class)
interface ClientLevelAccessor {
    /** Vanilla's record of blocks the client changed ahead of the server, until the server answers. */
    @Accessor("blockStatePredictionHandler")
    fun getPredictionHandler(): BlockStatePredictionHandler
}
