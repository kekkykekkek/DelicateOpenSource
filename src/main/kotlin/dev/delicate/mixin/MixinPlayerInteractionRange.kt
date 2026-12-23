package dev.delicate.mixin

import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.exploits.Reach
import net.minecraft.world.entity.player.Player
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** Widens the ranges the client checks before it sends an interaction. */
@Mixin(Player::class)
abstract class MixinPlayerInteractionRange {
    @Inject(method = ["blockInteractionRange"], at = [At("RETURN")], cancellable = true)
    private fun onBlockRange(cir: CallbackInfoReturnable<Double>) {
        val module = ModuleManager.get<Reach>() ?: return
        if (!module.enabled) return
        val self = this
        module.guarded { if (it.appliesTo(self)) cir.returnValue = it.resolveBlockRange(cir.returnValue) }
    }

    @Inject(method = ["entityInteractionRange"], at = [At("RETURN")], cancellable = true)
    private fun onEntityRange(cir: CallbackInfoReturnable<Double>) {
        val module = ModuleManager.get<Reach>() ?: return
        if (!module.enabled) return
        val self = this
        module.guarded { if (it.appliesTo(self)) cir.returnValue = it.resolveEntityRange(cir.returnValue) }
    }
}
