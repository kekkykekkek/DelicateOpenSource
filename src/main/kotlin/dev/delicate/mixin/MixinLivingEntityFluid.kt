package dev.delicate.mixin

import dev.delicate.DelicateMod
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.movement.Jesus
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.block.LiquidBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.EntityCollisionContext
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** Jesus Solid: the question `LiquidBlock.getCollisionShape` asks of the entity standing over it. */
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
}

/**
 * Jesus Solid, the shape half: 1.21.11's LiquidBlock hands every entity the same stable shape instead of asking the
 * entity for one, so the shape it settles on for the local player is swapped for the module's floor.
 */
@Mixin(LiquidBlock::class)
abstract class MixinLiquidBlockJesus {
    @Inject(method = ["getCollisionShape"], at = [At("RETURN")], cancellable = true)
    private fun onLiquidShape(
        state: BlockState,
        level: BlockGetter,
        pos: BlockPos,
        context: CollisionContext,
        cir: CallbackInfoReturnable<VoxelShape>,
    ) {
        if (cir.returnValue.isEmpty || cir.returnValue === Shapes.block()) return
        val entity = (context as? EntityCollisionContext)?.entity ?: return
        if (entity !== DelicateMod.mc.player) return
        val jesus = ModuleManager.get<Jesus>() ?: return
        if (jesus.enabled) cir.returnValue = jesus.floorShape
    }
}
