package dev.delicate.mixin

import dev.delicate.module.modules.render.NoRender
import net.minecraft.client.renderer.fog.environment.BlindnessFogEnvironment
import net.minecraft.client.renderer.fog.environment.DarknessFogEnvironment
import net.minecraft.client.renderer.fog.environment.MobEffectFogEnvironment
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(MobEffectFogEnvironment::class)
abstract class MixinFogEnvironment {
    @Inject(method = ["isApplicable"], at = [At("HEAD")], cancellable = true)
    private fun onIsApplicable(cir: CallbackInfoReturnable<Boolean>) {
        val mod = NoRender.instance ?: return
        val self: Any = this
        val blocked =
            when (self) {
                is BlindnessFogEnvironment -> mod.on(mod.blindness)
                is DarknessFogEnvironment -> mod.on(mod.darkness)
                else -> false
            }
        if (blocked) cir.returnValue = false
    }
}
