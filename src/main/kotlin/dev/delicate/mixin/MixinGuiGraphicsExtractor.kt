package dev.delicate.mixin

import com.mojang.renderpearl.api.pipeline.RenderPipeline
import dev.delicate.ui.skin.WidgetSkin
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Routes vanilla's widget sprites and menu surfaces through [WidgetSkin]. */
@Mixin(GuiGraphicsExtractor::class)
abstract class MixinGuiGraphicsExtractor {
    @Inject(
        method = ["blitSprite(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIIII)V"],
        at = [At("HEAD")],
        cancellable = true,
    )
    private fun skinSprite(
        pipeline: RenderPipeline,
        sprite: Identifier,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        color: Int,
        ci: CallbackInfo,
    ) {
        if (pipeline !== RenderPipelines.GUI_TEXTURED) return
        @Suppress("CAST_NEVER_SUCCEEDS")
        val context = (this as Any) as GuiGraphicsExtractor
        if (WidgetSkin.drawSprite(context, sprite, x, y, width, height, color)) ci.cancel()
    }

    @Inject(
        method = ["blit(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIFFIIIIIII)V"],
        at = [At("HEAD")],
        cancellable = true,
    )
    private fun skinTexture(
        pipeline: RenderPipeline,
        texture: Identifier,
        x: Int,
        y: Int,
        u: Float,
        v: Float,
        width: Int,
        height: Int,
        uWidth: Int,
        vHeight: Int,
        textureWidth: Int,
        textureHeight: Int,
        color: Int,
        ci: CallbackInfo,
    ) {
        if (pipeline !== RenderPipelines.GUI_TEXTURED) return
        @Suppress("CAST_NEVER_SUCCEEDS")
        val context = (this as Any) as GuiGraphicsExtractor
        if (WidgetSkin.drawTexture(context, texture, x, y, width, height)) ci.cancel()
    }
}
