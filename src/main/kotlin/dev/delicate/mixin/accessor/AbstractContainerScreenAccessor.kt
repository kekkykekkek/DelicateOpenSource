package dev.delicate.mixin.accessor

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.inventory.Slot
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor
import org.spongepowered.asm.mixin.gen.Invoker

@Mixin(AbstractContainerScreen::class)
interface AbstractContainerScreenAccessor {
    /** The slot at a point, as vanilla resolves clicks. */
    @Invoker("getHoveredSlot")
    fun invokeGetHoveredSlot(
        x: Double,
        y: Double,
    ): Slot?

    @Accessor("leftPos")
    fun getLeftPos(): Int

    @Accessor("topPos")
    fun getTopPos(): Int

    @Accessor("imageWidth")
    fun getImageWidth(): Int

    @Accessor("imageHeight")
    fun getImageHeight(): Int

    /** The slot under the mouse, as vanilla worked it out for this frame's render; null over none. */
    @Accessor("hoveredSlot")
    fun getHoveredSlotField(): Slot?
}
