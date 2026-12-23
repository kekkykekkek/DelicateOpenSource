package dev.delicate.mixin

import com.mojang.renderpearl.api.commands.RenderPass
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.render.NoRender
import net.minecraft.client.renderer.WeatherEffectRenderer
import net.minecraft.client.renderer.oit.OitStage
import net.minecraft.client.renderer.state.level.WeatherRenderState
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * NoRender's weather switch. Both of vanilla's draw entry points are stopped: the classic one and the one improved
 * transparency uses.
 */
@Mixin(WeatherEffectRenderer::class)
abstract class MixinWeatherEffectRenderer {
    @Inject(method = ["render"], at = [At("HEAD")], cancellable = true)
    @Suppress("UNUSED")
    private fun onRender(
        renderState: WeatherRenderState,
        renderPass: RenderPass,
        ci: CallbackInfo,
    ) {
        if (hidden()) ci.cancel()
    }

    @Inject(method = ["renderOit"], at = [At("HEAD")], cancellable = true)
    @Suppress("UNUSED")
    private fun onRenderOit(
        stage: OitStage,
        renderState: WeatherRenderState,
        renderPass: RenderPass,
        ci: CallbackInfo,
    ) {
        if (hidden()) ci.cancel()
    }

    private fun hidden(): Boolean {
        val mod = ModuleManager.get<NoRender>() ?: return false
        return mod.enabled && mod.weather.value
    }
}
