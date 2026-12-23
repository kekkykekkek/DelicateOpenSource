package dev.delicate.mixin.accessor

import net.minecraft.world.entity.projectile.FishingHook
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(FishingHook::class)
interface FishingHookAccessor {
    /** The server's own "a fish is on the hook", synced through `DATA_BITING`. */
    @Accessor("biting")
    fun delicateBiting(): Boolean
}
