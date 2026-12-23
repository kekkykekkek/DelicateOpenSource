package dev.delicate.mixin.accessor

import net.minecraft.client.multiplayer.MultiPlayerGameMode
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(MultiPlayerGameMode::class)
interface MultiPlayerGameModeAccessor {
    /** How far the block under the crosshair has been broken, 0 to 1. */
    @Accessor("destroyProgress")
    fun delicateDestroyProgress(): Float

    /** Ticks left of the pause vanilla takes between finishing one break and starting the next. */
    @Accessor("destroyDelay")
    fun delicateDestroyDelay(): Int

    @Accessor("destroyDelay")
    fun delicateSetDestroyDelay(ticks: Int)
}
