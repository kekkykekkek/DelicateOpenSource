package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.NoRender
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.WeatherEffectRenderer
import net.minecraft.client.renderer.state.WeatherRenderState
import net.minecraft.world.phys.Vec3
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** NoRender's weather switch: stops the one method that draws rain and snow. */
@Mixin(WeatherEffectRenderer::class)
abstract class MixinWeatherEffectRenderer {
    @Inject(method = ["render"], at = [At("HEAD")], cancellable = true)
    @Suppress("UNUSED")
    private fun onRender(
        buffers: MultiBufferSource,
        cameraPos: Vec3,
        renderState: WeatherRenderState,
        ci: CallbackInfo,
    ) {
        if (hidden()) ci.cancel()
    }

    private fun hidden(): Boolean {
        val mod = ModuleManager.get<NoRender>() ?: return false
        return mod.enabled && mod.weather.value
    }
}
