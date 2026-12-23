package dev.delicate.mixin

import com.mojang.blaze3d.vertex.PoseStack
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.ViewModel
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.client.renderer.ItemInHandRenderer
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.ItemStack
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyVariable
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** ViewModel's hook into the first-person hand. */
@Mixin(ItemInHandRenderer::class)
abstract class MixinItemInHandRenderer {
    @Inject(method = ["renderArmWithItem"], at = [At("HEAD")])
    @Suppress("UNUSED", "LongParameterList")
    private fun onArmHead(
        player: AbstractClientPlayer,
        partialTick: Float,
        pitch: Float,
        hand: InteractionHand,
        swingProgress: Float,
        stack: ItemStack,
        equipProgress: Float,
        poseStack: PoseStack,
        collector: SubmitNodeCollector,
        light: Int,
        ci: CallbackInfo,
    ) {
        poseStack.pushPose()
        ModuleManager.get<ViewModel>()?.takeIf { it.enabled }?.guarded { it.transform(poseStack, hand) }
    }

    @Inject(method = ["renderArmWithItem"], at = [At("RETURN")])
    @Suppress("UNUSED", "LongParameterList")
    private fun onArmReturn(
        player: AbstractClientPlayer,
        partialTick: Float,
        pitch: Float,
        hand: InteractionHand,
        swingProgress: Float,
        stack: ItemStack,
        equipProgress: Float,
        poseStack: PoseStack,
        collector: SubmitNodeCollector,
        light: Int,
        ci: CallbackInfo,
    ) {
        poseStack.popPose()
    }

    /** The float arguments are, in order: partial tick, pitch, swing progress, equip progress. */
    @ModifyVariable(method = ["renderArmWithItem"], at = [At("HEAD")], argsOnly = true, ordinal = 2)
    @Suppress("UNUSED")
    private fun onSwingProgress(progress: Float): Float = ModuleManager.get<ViewModel>()?.takeIf { it.enabled }?.guarded { it.swing(progress) } ?: progress

    @ModifyVariable(method = ["renderArmWithItem"], at = [At("HEAD")], argsOnly = true, ordinal = 3)
    @Suppress("UNUSED")
    private fun onEquipProgress(progress: Float): Float = ModuleManager.get<ViewModel>()?.takeIf { it.enabled }?.guarded { it.equipProgress(progress) } ?: progress
}
