package dev.delicate.mixin

import com.mojang.blaze3d.vertex.PoseStack
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.Animations
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.entity.EndCrystalRenderer
import net.minecraft.client.renderer.entity.state.EndCrystalRenderState
import net.minecraft.client.renderer.state.level.CameraRenderState
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * Animations' Crystal Scale: draws the crystal scaled about its base. Optional, so a renamed `submit` doesn't stop the
 * game from loading.
 */
@Mixin(EndCrystalRenderer::class)
abstract class MixinEndCrystalRenderer {
    /** Whether this call pushed a pose of its own, for the matching pop. */
    private var delicate_scaled = false

    @Inject(
        method = [
            "submit(Lnet/minecraft/client/renderer/entity/state/EndCrystalRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;" +
                "Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
        ],
        at = [At("HEAD")],
        require = 0,
    )
    @Suppress("UNUSED")
    private fun onSubmitHead(
        state: EndCrystalRenderState,
        poseStack: PoseStack,
        collector: SubmitNodeCollector,
        camera: CameraRenderState,
        ci: CallbackInfo,
    ) {
        val scale = ModuleManager.get<Animations>()?.guarded { it.crystalScaleFor(state) }
        delicate_scaled = scale != null
        if (scale == null) return
        poseStack.pushPose()
        poseStack.scale(scale, scale, scale)
    }

    @Inject(
        method = [
            "submit(Lnet/minecraft/client/renderer/entity/state/EndCrystalRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;" +
                "Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
        ],
        at = [At("RETURN")],
        require = 0,
    )
    @Suppress("UNUSED")
    private fun onSubmitReturn(
        state: EndCrystalRenderState,
        poseStack: PoseStack,
        collector: SubmitNodeCollector,
        camera: CameraRenderState,
        ci: CallbackInfo,
    ) {
        if (!delicate_scaled) return
        delicate_scaled = false
        poseStack.popPose()
    }
}
