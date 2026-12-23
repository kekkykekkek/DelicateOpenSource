package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.Skybox
import net.minecraft.client.renderer.CloudRenderer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyVariable
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Recolours or hides the clouds. */
@Mixin(CloudRenderer::class)
abstract class MixinCloudRenderer {
    @ModifyVariable(
        // Named in full: the reload listener has a prepare(...) of its own.
        method = ["prepare(ILnet/minecraft/client/CloudStatus;FILnet/minecraft/world/phys/Vec3;JF)V"],
        at = [At("HEAD")],
        argsOnly = true,
        ordinal = 0,
    )
    private fun onCloudColor(original: Int): Int {
        val module = ModuleManager.get<Skybox>() ?: return original
        if (!module.enabled) return original
        return module.guarded { it.cloudArgb() } ?: original
    }

    @Inject(method = ["render"], at = [At("HEAD")], cancellable = true)
    private fun onRender(ci: CallbackInfo) {
        if (ModuleManager.get<Skybox>()?.guarded { it.cloudsHidden() } == true) ci.cancel()
    }
}
