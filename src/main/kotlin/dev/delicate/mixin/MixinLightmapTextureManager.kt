package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.FullBright
import dev.delicate.module.modules.render.NoRender
import dev.delicate.module.modules.render.Skybox
import dev.delicate.module.modules.render.XRay
import net.minecraft.client.renderer.LightmapRenderStateExtractor
import net.minecraft.client.renderer.state.LightmapRenderState
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import kotlin.math.max

/** Substitutes the gamma the lightmap is built from, and tints its light for Skybox's ambience. */
@Mixin(LightmapRenderStateExtractor::class)
abstract class MixinLightmapTextureManager {
    /** The Darkness effect's pulsing dim, which NoRender and any fullbright both remove. */
    @Inject(
        method = ["extract(Lnet/minecraft/client/renderer/state/LightmapRenderState;F)V"],
        at = [At("TAIL")],
    )
    private fun onExtract(
        state: LightmapRenderState,
        partialTick: Float,
        ci: CallbackInfo,
    ) {
        val noRender = NoRender.instance
        if (noRender != null && noRender.on(noRender.darkness)) state.darknessEffectScale = 0f

        // Ambient light is black, so gamma cannot lift it. Night vision can.
        val gamma = wantedGamma()
        if (gamma != null) {
            state.brightness = max(state.brightness, gamma.toFloat())
            state.nightVisionEffectIntensity = max(state.nightVisionEffectIntensity, (gamma / MAX_GAMMA).toFloat())
            state.darknessEffectScale = 0f
        }
        if (state.needsUpdate) ModuleManager.get<Skybox>()?.takeIf { it.enabled }?.guarded { it.tintLight(state) }
    }

    private fun wantedGamma(): Double? {
        val xray = XRay.instance
        if (xray?.enabled == true && xray.fullbright.value) return MAX_GAMMA
        val mod = ModuleManager.get<FullBright>() ?: return null
        return if (mod.enabled) mod.guarded { it.gammaValue() } else null
    }
}

private const val MAX_GAMMA = 15.0
