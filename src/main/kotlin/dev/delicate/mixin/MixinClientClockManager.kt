package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.render.TimeChanger
import net.minecraft.client.ClientClockManager
import net.minecraft.core.Holder
import net.minecraft.world.clock.WorldClock
import net.minecraft.world.clock.WorldClocks
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** The client's clock readings, which the sky, light and timelines sample for the time of day. */
@Mixin(ClientClockManager::class)
abstract class MixinClientClockManager {
    @Inject(
        method = ["getInstance(Lnet/minecraft/core/Holder;)Lnet/minecraft/client/ClientClockManager\$ClientClockInstance;"],
        at = [At("RETURN")],
    )
    private fun onGetInstance(
        definition: Holder<WorldClock>,
        cir: CallbackInfoReturnable<ClientClockManager.ClientClockInstance>,
    ) {
        if (definition.`is`(WorldClocks.OVERWORLD)) TimeChanger.overworldClock = cir.returnValue
    }
}

@Mixin(ClientClockManager.ClientClockInstance::class)
abstract class MixinClientClockInstance {
    @Inject(method = ["totalTicks"], at = [At("RETURN")], cancellable = true)
    private fun onTotalTicks(cir: CallbackInfoReturnable<Long>) {
        if ((this as Any) !== TimeChanger.overworldClock) return
        val module = ModuleManager.get<TimeChanger>() ?: return
        if (!module.enabled) return
        module.guarded { it.override(cir.returnValue) }?.let { cir.returnValue = it }
    }
}
