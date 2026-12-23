package dev.delicate.mixin.accessor

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.inventory.Slot
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor
import org.spongepowered.asm.mixin.gen.Invoker

@Mixin(AbstractContainerScreen::class)
interface AbstractContainerScreenAccessor {
    @Accessor("leftPos")
    fun getLeftPos(): Int

    @Accessor("topPos")
    fun getTopPos(): Int

    @Accessor("imageWidth")
    fun getImageWidth(): Int

    @Accessor("imageHeight")
    fun getImageHeight(): Int
}
