package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.AspectRatio
import net.minecraft.client.renderer.GameRenderer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.ModifyArg

/**
 * AspectRatio: 1.21.11 builds the world's projection fresh every frame in getProjectionMatrix, and the culling
 * projection goes through the same method, so one hook keeps the view and culling on the same ratio.
 */
@Mixin(GameRenderer::class)
abstract class MixinProjection {
    @ModifyArg(
        method = ["getProjectionMatrix"],
        at = [At(value = "INVOKE", target = "Lorg/joml/Matrix4f;perspective(FFFF)Lorg/joml/Matrix4f;")],
        index = 1,
    )
    @Suppress("UNUSED")
    private fun onAspect(aspect: Float): Float = ModuleManager.get<AspectRatio>()?.guarded { it.apply(aspect) }?.takeIf { !it.isNaN() } ?: aspect
}
