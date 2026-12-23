package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.TimeChanger
import net.minecraft.client.multiplayer.ClientLevel
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/**
 * The client's time of day, which the sky, light and fog sample. 1.21.11 has no world clocks: each client level
 * keeps one day time in its level data, so that reading is the one replaced.
 */
@Mixin(ClientLevel.ClientLevelData::class)
abstract class MixinClientClockInstance {
    @Inject(method = ["getDayTime"], at = [At("RETURN")], cancellable = true)
    private fun onTotalTicks(cir: CallbackInfoReturnable<Long>) {
        val module = ModuleManager.get<TimeChanger>() ?: return
        if (!module.enabled) return
        module.guarded { it.override(cir.returnValue) }?.let { cir.returnValue = it }
    }
}
