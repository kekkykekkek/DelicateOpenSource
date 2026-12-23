package dev.delicate.mixin

import dev.delicate.mixin.accessor.BossHealthOverlayAccessor
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.BossStack
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.BossHealthOverlay
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** BossStack draws the boss bars itself when it is on. */
@Mixin(BossHealthOverlay::class)
abstract class MixinBossHealthOverlay {
    @Inject(method = ["extractRenderState"], at = [At("HEAD")], cancellable = true)
    private fun onExtract(
        graphics: GuiGraphicsExtractor,
        ci: CallbackInfo,
    ) {
        val module = ModuleManager.get<BossStack>() ?: return
        if (!module.enabled) return
        val events = (this as Any as BossHealthOverlayAccessor).delicateEvents()
        module.guarded { it.draw(graphics, events.values) } ?: return
        ci.cancel()
    }
}
