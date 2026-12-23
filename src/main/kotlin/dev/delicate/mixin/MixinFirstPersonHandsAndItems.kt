package dev.delicate.mixin

import com.mojang.blaze3d.vertex.PoseStack
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.ViewModel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.client.renderer.ItemInHandRenderer
import net.minecraft.client.renderer.SubmitNodeCollector
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(ItemInHandRenderer::class)
abstract class MixinFirstPersonHandsAndItems {
    /** ViewModel No Sway: the hands' trailing look is read here, so it is set before. */
    @Inject(method = ["renderHandsWithItems"], at = [At("HEAD")])
    @Suppress("UNUSED")
    private fun onExtract(
        partialTick: Float,
        poseStack: PoseStack,
        collector: SubmitNodeCollector,
        player: LocalPlayer,
        light: Int,
        ci: CallbackInfo,
    ) {
        ModuleManager.get<ViewModel>()?.takeIf { it.enabled }?.guarded { it.steady(player, partialTick) }
    }
}
