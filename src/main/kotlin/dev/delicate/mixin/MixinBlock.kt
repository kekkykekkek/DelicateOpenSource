package dev.delicate.mixin

import dev.delicate.module.guarded
import dev.delicate.module.modules.render.XRay
import net.minecraft.core.Direction
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(Block::class)
abstract class MixinBlock {
    private companion object {
        // Targets keep every face; neighbours are invisible anyway.
        @JvmStatic
        @Inject(method = ["shouldRenderFace"], at = [At("HEAD")], cancellable = true)
        private fun onShouldRenderFace(
            state: BlockState,
            neighbor: BlockState,
            direction: Direction,
            cir: CallbackInfoReturnable<Boolean>,
        ) {
            val xray = XRay.instance ?: return
            if (!xray.enabled) return
            if (xray.guarded { it.isTarget(state.block) } == true) cir.returnValue = true
        }
    }
}
