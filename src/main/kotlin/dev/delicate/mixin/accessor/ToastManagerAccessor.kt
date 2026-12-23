package dev.delicate.mixin.accessor

import net.minecraft.client.gui.components.toasts.ToastManager
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor
import java.util.BitSet

@Mixin(ToastManager::class)
interface ToastManagerAccessor {
    /** The 32-pixel rows down the top-right corner that toasts on screen hold. */
    @Accessor("occupiedSlots")
    fun delicateOccupiedSlots(): BitSet
}
