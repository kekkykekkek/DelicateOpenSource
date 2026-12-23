package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.exploits.TickShift
import dev.delicate.module.modules.exploits.Timer
import dev.delicate.module.modules.movement.FastClimb
import dev.delicate.util.anticheat.TimerBalance
import net.minecraft.client.Minecraft
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** The one number that decides how fast the client ticks. */
@Mixin(Minecraft::class)
abstract class MixinMinecraftTimer {
    @Inject(method = ["getTickTargetMillis"], at = [At("RETURN")], cancellable = true)
    private fun onTickTargetMillis(
        fallback: Float,
        cir: CallbackInfoReturnable<Float>,
    ) {
        // TickShift, while it is charging or spending, has the clock; then a climb; otherwise Timer.
        val shift = ModuleManager.get<TickShift>()?.takeIf { it.enabled }?.guarded { it.multiplier() }
        val multiplier =
            shift?.toFloat()
                ?: ModuleManager.get<FastClimb>()?.guarded { it.clock() }
                ?: ModuleManager.get<Timer>()?.takeIf { it.enabled }?.guarded { it.effective() }

        TimerBalance.clockMultiplier = multiplier?.toDouble() ?: 1.0
        if (multiplier == null) return

        // Fewer milliseconds per tick is more ticks per second.
        cir.returnValue = cir.returnValue / multiplier.coerceAtLeast(0.01f)
    }
}
