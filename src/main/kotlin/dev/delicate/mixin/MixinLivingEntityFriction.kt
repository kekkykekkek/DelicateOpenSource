package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.DelicateMod
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.player.NoSlow
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.block.Block
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At

@Mixin(LivingEntity::class)
abstract class MixinLivingEntityFriction {
    /** NoSlow Ice: the local player walks on ice with ordinary ground's grip. */
    @WrapOperation(method = ["travelInAir"], at = [At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/Block;getFriction()F")])
    private fun delicateFriction(block: Block, original: Operation<Float>): Float {
        @Suppress("CAST_NEVER_SUCCEEDS")
        if (this as LivingEntity !== DelicateMod.mc.player) return original.call(block)
        return ModuleManager.get<NoSlow>()?.guarded { it.frictionFor(block) } ?: original.call(block)
    }
}
