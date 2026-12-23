package dev.delicate.mixin

import dev.delicate.DelicateMod
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.movement.Jesus
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.block.PowderSnowBlock
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** Jesus Powder Snow: the local player counts as wearing leather boots. */
@Mixin(PowderSnowBlock::class)
abstract class MixinPowderSnowBlock {
    private companion object {
        @JvmStatic
        @Inject(method = ["canEntityWalkOnPowderSnow"], at = [At("HEAD")], cancellable = true)
        private fun onCanWalk(
            entity: Entity,
            cir: CallbackInfoReturnable<Boolean>,
        ) {
            if (entity !== DelicateMod.mc.player) return
            if (ModuleManager.get<Jesus>()?.guarded { it.walksOnPowderSnow() } == true) cir.returnValue = true
        }
    }
}
