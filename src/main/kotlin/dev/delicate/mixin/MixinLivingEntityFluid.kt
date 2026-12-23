package dev.delicate.mixin

import dev.delicate.DelicateMod
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.movement.Jesus
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.phys.shapes.VoxelShape
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** Jesus Solid: the two questions `LiquidBlock.getCollisionShape` asks of the entity standing over it. */
@Mixin(LivingEntity::class)
abstract class MixinLivingEntityFluid {
    @Inject(method = ["canStandOnFluid"], at = [At("RETURN")], cancellable = true)
    private fun onCanStandOnFluid(
        fluid: FluidState,
        cir: CallbackInfoReturnable<Boolean>,
    ) {
        if (cir.returnValue) return
        @Suppress("CAST_NEVER_SUCCEEDS")
        if (this as LivingEntity !== DelicateMod.mc.player) return
        val jesus = ModuleManager.get<Jesus>() ?: return
        if (jesus.guarded { it.standsOn(fluid) } == true) cir.returnValue = true
    }

    @Inject(method = ["getLiquidCollisionShape"], at = [At("RETURN")], cancellable = true)
    private fun onLiquidShape(cir: CallbackInfoReturnable<VoxelShape>) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        if (this as LivingEntity !== DelicateMod.mc.player) return
        val jesus = ModuleManager.get<Jesus>() ?: return
        if (jesus.enabled && cir.returnValue.isEmpty) cir.returnValue = jesus.floorShape
    }
}
