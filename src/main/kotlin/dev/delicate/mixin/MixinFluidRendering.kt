package dev.delicate.mixin

import dev.delicate.module.modules.render.XRay
import net.fabricmc.fabric.api.client.render.fluid.v1.FluidRendering
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Fabric's fluid path: Sodium meshes fluids through it, never reaching vanilla's renderer that [MixinFluidRenderer] hooks. */
@Mixin(FluidRendering::class)
abstract class MixinFluidRendering {
    private companion object {
        @JvmStatic
        @Inject(method = ["render"], at = [At("HEAD")], cancellable = true, remap = false)
        private fun onRender(ci: CallbackInfo) {
            val xray = XRay.instance ?: return
            if (xray.enabled && !xray.fluids.value) ci.cancel()
        }
    }
}
