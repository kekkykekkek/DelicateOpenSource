package dev.delicate.mixin.accessor

import net.minecraft.client.renderer.state.gui.GuiRenderState
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

/**
 * `GuiGraphicsExtractor.state` is package-private, and the only way to submit a custom
 * `GuiElementRenderState`.
 */
@Mixin(net.minecraft.client.gui.GuiGraphicsExtractor::class)
interface DrawContextAccessor {
    @Accessor("guiRenderState")
    fun getGuiRenderState(): GuiRenderState
}
