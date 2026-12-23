package dev.delicate.mixin.accessor

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(BlockStatePredictionHandler::class)
interface BlockStatePredictionHandlerAccessor {
    /** Blocks changed ahead of the server, by position, until the server acknowledges the click that changed them. */
    @Accessor("serverVerifiedStates")
    fun getServerVerifiedStates(): Long2ObjectOpenHashMap<*>
}
