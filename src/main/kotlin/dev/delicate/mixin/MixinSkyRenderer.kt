package dev.delicate.mixin

import com.mojang.blaze3d.systems.RenderSystem
import dev.delicate.mixin.accessor.SkyRendererAccessor
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.Skybox
import dev.delicate.render.effect.GradientSky
import dev.delicate.render.effect.NebulaSky
import dev.delicate.render.effect.SynthwaveSky
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.SkyRenderer
import net.minecraft.client.renderer.state.SkyRenderState
import net.minecraft.world.level.dimension.DimensionType
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import java.util.OptionalDouble
import java.util.OptionalInt

/** Rewrites the sky after the game has decided what it should be. */
@Mixin(SkyRenderer::class)
abstract class MixinSkyRenderer {
    /**
     * Synthwave, Gradient, Nebula and Image: draws the End sky's cube with our shader, in a pass opened the way
     * vanilla's renderEndSky opens its own. If no shader has compiled yet, vanilla's End sky still appears.
     */
    @Inject(method = ["renderEndSky"], at = [At("HEAD")], cancellable = true)
    private fun onRenderEndSky(ci: CallbackInfo) {
        val module = ModuleManager.get<Skybox>() ?: return
        if (!module.synthwaveActive() && !module.gradientActive() && !module.nebulaActive()) return
        val cube = (this as Any as SkyRendererAccessor).delicateEndSkyBuffer()
        val target = Minecraft.getInstance().mainRenderTarget
        // Both attachments exist whenever the level is being drawn; if one is missing, leave vanilla's sky alone.
        val color = target.colorTextureView ?: return
        val depth = target.depthTextureView ?: return
        val drawn =
            RenderSystem
                .getDevice()
                .createCommandEncoder()
                .createRenderPass(
                    { "Delicate sky" },
                    color,
                    OptionalInt.empty(),
                    depth,
                    OptionalDouble.empty(),
                ).use { pass ->
                    module.guarded {
                        (it.synthwaveActive() && SynthwaveSky.render(cube, pass)) ||
                            (it.gradientActive() && GradientSky.render(cube, pass)) ||
                            (it.nebulaActive() && NebulaSky.render(cube, pass))
                    }
                }
        if (drawn == true) ci.cancel()
    }

    @Inject(method = ["extractRenderState"], at = [At("RETURN")])
    private fun onExtractRenderState(
        level: ClientLevel,
        partialTick: Float,
        camera: Camera,
        state: SkyRenderState,
        ci: CallbackInfo,
    ) {
        val module = ModuleManager.get<Skybox>() ?: return
        if (!module.enabled) return
        module.guarded { applySky(it, state) }
    }

    private fun applySky(
        module: Skybox,
        state: SkyRenderState,
    ) {
        module.skyboxOverride()?.let { index ->
            state.skybox =
                when (index) {
                    1 -> DimensionType.Skybox.OVERWORLD

                    2 -> DimensionType.Skybox.END

                    // The painted skies ride on the End sky's cube, so they work in any dimension.
                    4, 5, 6, 7 -> DimensionType.Skybox.END

                    else -> DimensionType.Skybox.NONE
                }
        }

        if (state.skybox != DimensionType.Skybox.END) {
            module.skyArgb()?.let { state.skyColor = it }
            module.horizonArgb()?.let { state.sunriseAndSunsetColor = it }
        }

        module.starOverride()?.let { state.starBrightness = it }

        if (module.nebulaActive()) NebulaSky.prepare(module)

        if (!module.darkDisc.value) state.shouldRenderDarkDisc = false
    }
}
