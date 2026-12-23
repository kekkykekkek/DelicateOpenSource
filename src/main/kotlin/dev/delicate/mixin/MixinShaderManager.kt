package dev.delicate.mixin

import dev.delicate.render.gpu.PostPipelines
import net.minecraft.client.renderer.ShaderManager
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(ShaderManager::class)
abstract class MixinShaderManager {
    /**
     * Vanilla clears the device's pipeline cache and compiles its own pipelines here, on startup
     * and on every resource reload.
     */
    @Inject(
        method = ["apply(Lnet/minecraft/client/renderer/ShaderManager\$Configs;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V"],
        at = [At("TAIL")],
    )
    @Suppress("UNUSED")
    private fun onApply(ci: CallbackInfo) {
        PostPipelines.precompile()
    }
}
