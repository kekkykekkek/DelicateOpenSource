package dev.delicate.mixin

import dev.delicate.module.modules.render.NoRender
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(HumanoidArmorLayer::class)
abstract class MixinHumanoidArmorLayer {
    @Inject(
        method = [
            "submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I" +
                "Lnet/minecraft/client/renderer/entity/state/HumanoidRenderState;FF)V",
        ],
        at = [At("HEAD")],
        cancellable = true,
    )
    private fun onSubmit(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.armor)) ci.cancel()
    }
}
