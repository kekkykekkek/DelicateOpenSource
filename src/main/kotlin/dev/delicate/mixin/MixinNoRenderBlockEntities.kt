package dev.delicate.mixin

import dev.delicate.module.modules.render.NoRender
import net.minecraft.client.gui.components.toasts.ToastManager
import net.minecraft.client.renderer.blockentity.AbstractSignRenderer
import net.minecraft.client.renderer.blockentity.BeaconRenderer
import net.minecraft.client.renderer.blockentity.EnchantTableRenderer
import net.minecraft.client.renderer.blockentity.SpawnerRenderer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

// NoRender's block entity and toast switches: each cancels one renderer's submit.

@Mixin(BeaconRenderer::class)
abstract class MixinNoRenderBeacon {
    @Inject(method = ["submit"], at = [At("HEAD")], cancellable = true)
    private fun onSubmit(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.beaconBeams)) ci.cancel()
    }
}

@Mixin(AbstractSignRenderer::class)
abstract class MixinNoRenderSign {
    @Inject(method = ["submitSignText"], at = [At("HEAD")], cancellable = true)
    private fun onSubmitText(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.signText)) ci.cancel()
    }
}

@Mixin(SpawnerRenderer::class)
abstract class MixinNoRenderSpawner {
    @Inject(method = ["submit"], at = [At("HEAD")], cancellable = true)
    private fun onSubmit(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.spawnerMobs)) ci.cancel()
    }
}

@Mixin(EnchantTableRenderer::class)
abstract class MixinNoRenderEnchantTable {
    @Inject(method = ["submit"], at = [At("HEAD")], cancellable = true)
    private fun onSubmit(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.enchantBook)) ci.cancel()
    }
}

@Mixin(ToastManager::class)
abstract class MixinNoRenderToasts {
    @Inject(method = ["extractRenderState"], at = [At("HEAD")], cancellable = true)
    private fun onExtract(ci: CallbackInfo) {
        val mod = NoRender.instance ?: return
        if (mod.on(mod.toasts)) ci.cancel()
    }
}
