package dev.delicate.mixin.accessor

import net.minecraft.client.gui.render.state.GuiRenderState
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

/**
 * `GuiGraphics.state` is package-private, and the only way to submit a custom `GuiElementRenderState`.
 */
@Mixin(net.minecraft.client.gui.GuiGraphics::class)
interface DrawContextAccessor {
    @Accessor("guiRenderState")
    fun getGuiRenderState(): GuiRenderState
}
