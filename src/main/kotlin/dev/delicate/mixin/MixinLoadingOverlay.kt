package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import dev.delicate.mixin.accessor.LoadingOverlayAccessor
import dev.delicate.ui.loading.LoadingScreen
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.LoadingOverlay
import net.minecraft.client.renderer.texture.TextureManager
import net.minecraft.resources.Identifier
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import java.util.function.IntSupplier

/**
 * Delicate's loading screen ([LoadingScreen]) in place of Mojang's: vanilla keeps its timing, fades and progress, and
 * only what it draws is swapped.
 */
@Mixin(LoadingOverlay::class)
abstract class MixinLoadingOverlay {
    private companion object {
        @JvmStatic
        @Inject(method = ["registerTextures"], at = [At("TAIL")])
        private fun delicateRegisterMark(
            textureManager: TextureManager,
            ci: CallbackInfo,
        ) {
            LoadingScreen.registerTextures(textureManager)
        }
    }

    /** The red (or black) backdrop, cleared and faded the way vanilla does, in the client's background colour. */
    @WrapOperation(method = ["extractRenderState"], at = [At(value = "INVOKE", target = "Ljava/util/function/IntSupplier;getAsInt()I")])
    private fun delicateBackground(
        supplier: IntSupplier,
        original: Operation<Int>,
    ): Int = LoadingScreen.background()

    /**
     * Mojang's logo is drawn in two halves; the first becomes the crystal D, the second nothing.
     * WrapOperation because other clients redirect these calls too.
     */
    @WrapOperation(
        method = ["extractRenderState"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blit(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIFFIIIIIII)V",
                ordinal = 0,
            ),
        ],
    )
    private fun delicateMark(
        graphics: GuiGraphicsExtractor,
        pipeline: RenderPipeline,
        texture: Identifier,
        x: Int,
        y: Int,
        u: Float,
        v: Float,
        width: Int,
        height: Int,
        srcWidth: Int,
        srcHeight: Int,
        textureWidth: Int,
        textureHeight: Int,
        color: Int,
        original: Operation<Void>,
    ) {
        LoadingScreen.drawMark(graphics, color)
    }

    @WrapOperation(
        method = ["extractRenderState"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blit(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIFFIIIIIII)V",
                ordinal = 1,
            ),
        ],
    )
    private fun delicateNoSecondHalf(
        graphics: GuiGraphicsExtractor,
        pipeline: RenderPipeline,
        texture: Identifier,
        x: Int,
        y: Int,
        u: Float,
        v: Float,
        width: Int,
        height: Int,
        srcWidth: Int,
        srcHeight: Int,
        textureWidth: Int,
        textureHeight: Int,
        color: Int,
        original: Operation<Void>,
    ) {
    }

    @Inject(method = ["extractProgressBar"], at = [At("HEAD")], cancellable = true)
    private fun delicateProgress(
        graphics: GuiGraphicsExtractor,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        fade: Float,
        ci: CallbackInfo,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        LoadingScreen.drawProgress(graphics, ((this as Any) as LoadingOverlayAccessor).delicateProgress(), fade)
        ci.cancel()
    }
}
