package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.ViewModel
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.component.SwingAnimation
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** How long a swing animation runs for. */
@Mixin(LivingEntity::class)
abstract class MixinLivingEntitySwing {
    @Inject(method = ["getModifiedSwingDuration"], at = [At("HEAD")], cancellable = true)
    @Suppress("UNUSED")
    private fun onSwingDuration(
        animation: SwingAnimation,
        cir: CallbackInfoReturnable<Int>,
    ) {
        if ((this as Any) !== Minecraft.getInstance().player) return
        val duration = ModuleManager.get<ViewModel>()?.takeIf { it.enabled }?.guarded { it.swingDuration() } ?: return
        cir.returnValue = duration
    }
}
