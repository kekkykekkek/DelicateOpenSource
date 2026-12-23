package dev.delicate.mixin

import com.mojang.blaze3d.vertex.PoseStack
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.Nametags
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.entity.player.AvatarRenderer
import net.minecraft.client.renderer.entity.state.AvatarRenderState
import net.minecraft.client.renderer.state.level.CameraRenderState
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(AvatarRenderer::class)
abstract class MixinPlayerEntityRenderer {
    @Inject(
        method = ["submitNameDisplay(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"],
        at = [At("HEAD")],
        cancellable = true,
    )
    private fun onRenderLabel(
        state: AvatarRenderState,
        matrices: PoseStack,
        queue: SubmitNodeCollector,
        cameraState: CameraRenderState,
        ci: CallbackInfo,
    ) {
        val nametags = ModuleManager.get<Nametags>() ?: return
        if (nametags.enabled) ci.cancel()
    }
}
