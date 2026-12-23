package dev.delicate.mixin

import com.mojang.blaze3d.vertex.PoseStack
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.NoRender
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.ScreenEffectRenderer
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.texture.TextureAtlasSprite
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(ScreenEffectRenderer::class)
abstract class MixinInGameOverlayRenderer {
    @Inject(method = ["renderItemActivationAnimation"], at = [At("HEAD")], cancellable = true)
    private fun onRenderFloatingItem(
        matrices: PoseStack,
        tickDelta: Float,
        queue: SubmitNodeCollector,
        ci: CallbackInfo,
    ) {
        val mod = ModuleManager.get<NoRender>()
        if (mod != null && mod.enabled && mod.totemAnim.value) {
            ci.cancel()
        }
    }

    private companion object {
        @JvmStatic
        @Inject(method = ["renderFire"], at = [At("HEAD")], cancellable = true)
        private fun onFire(
            matrices: PoseStack,
            buffers: MultiBufferSource,
            sprite: TextureAtlasSprite,
            ci: CallbackInfo,
        ) {
            val mod = NoRender.instance ?: return
            if (mod.on(mod.fire)) ci.cancel()
        }

        @JvmStatic
        @Inject(method = ["renderWater"], at = [At("HEAD")], cancellable = true)
        private fun onWater(
            minecraft: Minecraft,
            matrices: PoseStack,
            buffers: MultiBufferSource,
            ci: CallbackInfo,
        ) {
            val mod = NoRender.instance ?: return
            if (mod.on(mod.water)) ci.cancel()
        }

        /** The block the camera is inside (suffocation view); 1.21.11 draws it from the block's sprite. */
        @JvmStatic
        @Inject(method = ["renderTex"], at = [At("HEAD")], cancellable = true)
        private fun onBlockSprite(
            sprite: TextureAtlasSprite,
            matrices: PoseStack,
            buffers: MultiBufferSource,
            ci: CallbackInfo,
        ) {
            val mod = NoRender.instance ?: return
            if (mod.on(mod.blockOverlay)) ci.cancel()
        }
    }
}
