package dev.delicate.mixin

import dev.delicate.module.modules.render.XRay
import net.minecraft.client.renderer.block.LiquidBlockRenderer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(LiquidBlockRenderer::class)
abstract class MixinFluidRenderer {
    @Inject(method = ["tesselate"], at = [At("HEAD")], cancellable = true)
    private fun onTesselate(ci: CallbackInfo) {
        val xray = XRay.instance ?: return
        if (xray.enabled && !xray.fluids.value) ci.cancel()
    }
}
