package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.ViewModel
import net.minecraft.client.player.FirstPersonHandsAndItems
import net.minecraft.client.player.LocalPlayer
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(FirstPersonHandsAndItems::class)
abstract class MixinFirstPersonHandsAndItems {
    /** ViewModel No Sway: the hands' trailing look is read here, so it is set before. */
    @Inject(method = ["extractRenderState"], at = [At("HEAD")])
    @Suppress("UNUSED")
    private fun onExtract(
        player: LocalPlayer,
        partialTick: Float,
        state: FirstPersonHandsAndItemsRenderState,
        ci: CallbackInfo,
    ) {
        ModuleManager.get<ViewModel>()?.takeIf { it.enabled }?.guarded { it.steady(player, partialTick) }
    }
}
