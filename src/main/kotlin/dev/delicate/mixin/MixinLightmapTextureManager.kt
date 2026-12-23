package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.FullBright
import dev.delicate.module.modules.render.NoRender
import dev.delicate.module.modules.render.Skybox
import dev.delicate.module.modules.render.XRay
import net.minecraft.client.Minecraft
import net.minecraft.client.OptionInstance
import net.minecraft.client.renderer.LightTexture
import org.joml.Vector3fc
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.ModifyArg

/**
 * Substitutes the gamma the lightmap is built from, and removes the Darkness effect's dim. 1.21.11 reads both
 * straight from the options while it fills the lightmap's uniforms, so the option reads are what is swapped.
 * Skybox's ambience tints the sky light colour and the end-flash colour on their way into the uniforms (1.21.11 has
 * no block-light tint uniform).
 */
@Mixin(LightTexture::class)
abstract class MixinLightmapTextureManager {
    @WrapOperation(
        method = ["updateLightTexture"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/OptionInstance;get()Ljava/lang/Object;")],
    )
    private fun onOption(
        option: OptionInstance<*>,
        original: Operation<Any?>,
    ): Any? {
        val value = original.call(option)
        val options = Minecraft.getInstance().options
        if (option === options.gamma()) {
            return wantedGamma() ?: value
        }
        if (option === options.darknessEffectScale()) {
            val noRender = NoRender.instance
            if (noRender != null && noRender.on(noRender.darkness)) return 0.0
            if (wantedGamma() != null) return 0.0
        }
        return value
    }

    /** The sky light colour, before it is unpacked into the uniform. */
    @ModifyArg(
        method = ["updateLightTexture"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/util/ARGB;vector3fFromRGB24(I)Lorg/joml/Vector3f;")],
        index = 0,
    )
    private fun onSkyLightColor(rgb: Int): Int = ModuleManager.get<Skybox>()?.takeIf { it.enabled }?.guarded { it.tintLight(rgb) } ?: rgb

    /** The second vec3 is the end-flash / ambient colour vector. */
    @ModifyArg(
        method = ["updateLightTexture"],
        at = [
            At(
                value = "INVOKE",
                target = "Lcom/mojang/blaze3d/buffers/Std140Builder;putVec3(Lorg/joml/Vector3fc;)Lcom/mojang/blaze3d/buffers/Std140Builder;",
                ordinal = 1,
            ),
        ],
        index = 0,
    )
    private fun onFlashColor(light: Vector3fc): Vector3fc = ModuleManager.get<Skybox>()?.takeIf { it.enabled }?.guarded { it.tintLight(light) } ?: light

    private fun wantedGamma(): Double? {
        val xray = XRay.instance
        if (xray?.enabled == true && xray.fullbright.value) return MAX_GAMMA
        val mod = ModuleManager.get<FullBright>() ?: return null
        return if (mod.enabled) mod.guarded { it.gammaValue() } else null
    }
}

private const val MAX_GAMMA = 15.0
