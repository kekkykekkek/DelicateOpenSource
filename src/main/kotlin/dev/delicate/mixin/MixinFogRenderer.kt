package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.NoRender
import dev.delicate.module.modules.render.Skybox
import net.minecraft.client.Camera
import net.minecraft.client.DeltaTracker
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.fog.FogData
import net.minecraft.client.renderer.fog.FogRenderer
import net.minecraft.world.level.material.FogType
import org.joml.Vector4f
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** Recolours the distance fog. */
@Mixin(FogRenderer::class)
abstract class MixinFogRenderer {
    // Water fog is the only colour source underwater, so swap the type, not the environment.
    @Inject(method = ["getFogType"], at = [At("RETURN")], cancellable = true)
    private fun onGetFogType(
        camera: Camera,
        cir: CallbackInfoReturnable<FogType>,
    ) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.water) && cir.returnValue == FogType.WATER) cir.returnValue = FogType.ATMOSPHERIC
    }

    @Inject(method = ["setupFog"], at = [At("RETURN")])
    private fun onSetupFog(
        camera: Camera,
        renderDistance: Int,
        deltaTracker: DeltaTracker,
        darkness: Float,
        level: ClientLevel,
        cir: CallbackInfoReturnable<FogData>,
    ) {
        val mod = NoRender.instance ?: return
        if (!mod.on(mod.fog)) return
        val data = cir.returnValue ?: return
        data.environmentalStart = NO_FOG
        data.environmentalEnd = NO_FOG
        data.renderDistanceStart = NO_FOG
        data.renderDistanceEnd = NO_FOG
    }

    @Inject(method = ["computeFogColor"], at = [At("RETURN")])
    private fun onComputeFogColor(
        camera: Camera,
        partialTick: Float,
        level: ClientLevel,
        renderDistance: Int,
        darkness: Float,
        cir: CallbackInfoReturnable<Vector4f>,
    ) {
        val out = cir.returnValue ?: return
        val module = ModuleManager.get<Skybox>() ?: return
        if (!module.enabled) return

        val argb = module.guarded { it.fogArgb() } ?: return

        out.set(
            ((argb shr 16) and 0xFF) / 255f,
            ((argb shr 8) and 0xFF) / 255f,
            (argb and 0xFF) / 255f,
            out.w,
        )
    }
}

private const val NO_FOG = 1_000_000f
