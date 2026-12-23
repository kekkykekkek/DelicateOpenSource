package dev.delicate.mixin.accessor

import net.minecraft.client.gui.screens.LoadingOverlay
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

/** How far the loading screen's progress line has got, smoothed the way vanilla smooths it. */
@Mixin(LoadingOverlay::class)
interface LoadingOverlayAccessor {
    @Accessor("currentProgress")
    fun delicateProgress(): Float
}
