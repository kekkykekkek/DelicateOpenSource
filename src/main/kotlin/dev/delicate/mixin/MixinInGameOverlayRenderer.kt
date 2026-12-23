package dev.delicate.mixin

import com.mojang.blaze3d.vertex.PoseStack
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.NoRender
import net.minecraft.client.renderer.ScreenEffectRenderer
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.state.level.PlayerRenderState
import net.minecraft.client.renderer.texture.TextureAtlasSprite
import net.minecraft.resources.Identifier
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(ScreenEffectRenderer::class)
abstract class MixinInGameOverlayRenderer {
    @Inject(method = ["renderItemActivationAnimation"], at = [At("HEAD")], cancellable = true)
    private fun onRenderFloatingItem(
        playerState: PlayerRenderState,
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
        @Inject(method = ["submitFire"], at = [At("HEAD")], cancellable = true)
        private fun onFire(
            matrices: PoseStack,
            queue: SubmitNodeCollector,
            sprite: TextureAtlasSprite,
            ci: CallbackInfo,
        ) {
            val mod = NoRender.instance ?: return
            if (mod.on(mod.fire)) ci.cancel()
        }

        @JvmStatic
        @Inject(method = ["submitWater"], at = [At("HEAD")], cancellable = true)
        private fun onWater(
            overlay: PlayerRenderState.WaterOverlay,
            matrices: PoseStack,
            queue: SubmitNodeCollector,
            ci: CallbackInfo,
        ) {
            val mod = NoRender.instance ?: return
            if (mod.on(mod.water)) ci.cancel()
        }

        @JvmStatic
        @Inject(method = ["submitBlockSprite"], at = [At("HEAD")], cancellable = true)
        private fun onBlockSprite(
            texture: Identifier,
            r: Float,
            g: Float,
            b: Float,
            a: Float,
            matrices: PoseStack,
            queue: SubmitNodeCollector,
            light: Int,
            ci: CallbackInfo,
        ) {
            val mod = NoRender.instance ?: return
            if (mod.on(mod.blockOverlay)) ci.cancel()
        }
    }
}
