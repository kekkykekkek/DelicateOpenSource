package dev.delicate.mixin

import dev.delicate.module.guarded
import dev.delicate.module.modules.render.XRay
import dev.delicate.module.modules.world.Collisions
import net.minecraft.core.BlockPos
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.block.RenderShape
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.VoxelShape
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(BlockBehaviour.BlockStateBase::class)
abstract class MixinBlockStateBase {
    @Inject(method = ["getRenderShape"], at = [At("HEAD")], cancellable = true)
    private fun onGetRenderShape(cir: CallbackInfoReturnable<RenderShape>) {
        val xray = XRay.instance ?: return
        if (!xray.enabled) return
        @Suppress("CAST_NEVER_SUCCEEDS")
        val block = (this as BlockState).block
        if (xray.guarded { it.isTarget(block) } == false) cir.returnValue = RenderShape.INVISIBLE
    }

    // Light lookups check this first, on every render path.
    @Inject(method = ["emissiveRendering"], at = [At("HEAD")], cancellable = true)
    private fun onEmissiveRendering(cir: CallbackInfoReturnable<Boolean>) {
        val xray = XRay.instance ?: return
        if (!xray.enabled || !xray.glow.value) return
        @Suppress("CAST_NEVER_SUCCEEDS")
        val block = (this as BlockState).block
        if (xray.guarded { it.isTarget(block) } == true) cir.returnValue = true
    }

    @Inject(
        method = ["getCollisionShape(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;"],
        at = [At("HEAD")],
        cancellable = true,
    )
    private fun onGetCollisionShape(
        level: BlockGetter,
        pos: BlockPos,
        context: CollisionContext,
        cir: CallbackInfoReturnable<VoxelShape>,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        Collisions.shape(this as BlockState, level, pos, context)?.let { cir.returnValue = it }
    }
}
