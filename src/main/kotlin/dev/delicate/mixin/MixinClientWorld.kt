package dev.delicate.mixin

import dev.delicate.event.EventBus
import dev.delicate.event.events.BlockBreakingEvent
import dev.delicate.event.events.BlockUpdateEvent
import dev.delicate.util.player.ClickAcks
import dev.delicate.util.player.DigVisuals
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(ClientLevel::class)
abstract class MixinClientWorld {
    @Inject(method = ["setServerVerifiedBlockState"], at = [At("TAIL")])
    private fun onBlockUpdate(
        pos: BlockPos,
        state: BlockState,
        flags: Int,
        ci: CallbackInfo,
    ) {
        EventBus.post(BlockUpdateEvent(pos, state))
    }

    /** The server has answered every block click up to [sequence], refused ones included, after the block updates they caused. */
    @Inject(method = ["handleBlockChangedAck"], at = [At("TAIL")])
    private fun onBlockChangedAck(
        sequence: Int,
        ci: CallbackInfo,
    ) {
        ClickAcks.acknowledged(this as Any as ClientLevel, sequence)
    }

    @Inject(method = ["destroyBlockProgress"], at = [At("HEAD")])
    private fun onBlockBreakingInfo(
        entityId: Int,
        pos: BlockPos,
        stage: Int,
        ci: CallbackInfo,
    ) {
        // A crack SpeedMine draws for its own packet dig is no one else's break.
        if (DigVisuals.isOwnCrack(entityId)) return
        EventBus.post(BlockBreakingEvent(entityId, pos, stage))
    }
}
