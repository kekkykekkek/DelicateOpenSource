package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.AspectRatio
import net.minecraft.client.renderer.Projection
import org.joml.Matrix4f
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Shadow
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyArg
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(Projection::class)
abstract class MixinProjection {
    @Shadow
    private var isMatrixDirty = false

    @Shadow
    private var width = 0f

    @Shadow
    private var height = 0f

    private var appliedAspect = 0f

    @Inject(method = ["getMatrix"], at = [At("HEAD")])
    @Suppress("UNUSED")
    private fun onGetMatrix(
        dest: Matrix4f,
        cir: CallbackInfoReturnable<Matrix4f>,
    ) {
        val aspect = ModuleManager.get<AspectRatio>()?.guarded { it.apply(width / height) } ?: return
        if (aspect.isNaN()) return
        // Vanilla caches the matrix until the window resizes, so a new ratio has to dirty it.
        if (aspect != appliedAspect) {
            appliedAspect = aspect
            isMatrixDirty = true
        }
    }

    @ModifyArg(
        method = ["getMatrix"],
        at = [At(value = "INVOKE", target = "Lorg/joml/Matrix4f;setPerspective(FFFFZ)Lorg/joml/Matrix4f;")],
        index = 1,
    )
    @Suppress("UNUSED")
    private fun onAspect(aspect: Float): Float = ModuleManager.get<AspectRatio>()?.guarded { it.apply(aspect) } ?: aspect
}
