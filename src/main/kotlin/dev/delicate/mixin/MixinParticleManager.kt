package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.NoRender
import net.minecraft.client.particle.Particle
import net.minecraft.client.particle.ParticleEngine
import net.minecraft.core.particles.ParticleOptions
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(ParticleEngine::class)
abstract class MixinParticleManager {
    @Inject(
        method = ["createParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)Lnet/minecraft/client/particle/Particle;"],
        at = [At("HEAD")],
        cancellable = true,
    )
    private fun onAddParticle(
        parameters: ParticleOptions,
        x: Double,
        y: Double,
        z: Double,
        velocityX: Double,
        velocityY: Double,
        velocityZ: Double,
        ci: CallbackInfoReturnable<Particle?>,
    ) {
        val mod = ModuleManager.get<NoRender>() ?: return
        if (mod.enabled && mod.particles.value) ci.cancel()
    }

    /** Every particle passes through here, including block debris and firework sparks that skip [onAddParticle]. */
    @Inject(method = ["add"], at = [At("HEAD")], cancellable = true)
    private fun onAdd(
        particle: Particle,
        ci: CallbackInfo,
    ) {
        if (NoRender.instance?.guarded { it.hides(particle) } == true) ci.cancel()
    }
}
