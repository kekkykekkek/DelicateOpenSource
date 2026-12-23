package dev.delicate.mixin

import dev.delicate.DelicateMod
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.player.NoSlow
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.SlimeBlock
import net.minecraft.world.level.block.state.BlockState
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(SlimeBlock::class)
abstract class MixinSlimeBlock {
    /** NoSlow Slime: skips the walking drag for the local player. */
    @Inject(method = ["stepOn"], at = [At("HEAD")], cancellable = true)
    private fun hookStepOn(
        level: Level,
        pos: BlockPos,
        onState: BlockState,
        entity: Entity,
        ci: CallbackInfo,
    ) {
        if (entity !== DelicateMod.mc.player) return
        val noSlow = ModuleManager.get<NoSlow>() ?: return
        if (noSlow.enabled && noSlow.slime.value) ci.cancel()
    }
}
