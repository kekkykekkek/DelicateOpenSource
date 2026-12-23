package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.DelicateMod
import dev.delicate.event.EventBus
import dev.delicate.event.events.AttackEvent
import dev.delicate.mixin.accessor.InteractionManagerAccessor
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.misc.FakePlayer
import dev.delicate.module.modules.player.AutoTool
import dev.delicate.module.modules.player.InventoryTweaks
import dev.delicate.module.modules.world.NoGlitchBlocks
import dev.delicate.module.modules.world.VeinMiner
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.FastBreakModel
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(MultiPlayerGameMode::class)
abstract class MixinClientPlayerInteractionManager {
    /** InventoryTweaks Anti Drop: the drop key does nothing on a protected stack. */
    @Inject(method = ["dropItem"], at = [At("HEAD")], cancellable = true)
    private fun hookDropItem(
        player: LocalPlayer,
        all: Boolean,
        ci: CallbackInfo,
    ) {
        if (ModuleManager.get<InventoryTweaks>()?.guarded { it.blocksDrop(player.mainHandItem) } == true) ci.cancel()
    }

    @Inject(method = ["attack"], at = [At("HEAD")], cancellable = true)
    private fun onAttackEntity(
        player: Player,
        entity: Entity,
        ci: CallbackInfo,
    ) {
        val event = EventBus.post(AttackEvent(player, entity))
        Interactions.attackHeld = event.cancelled
        if (event.cancelled) {
            ci.cancel()
            return
        }

        ModuleManager.get<FakePlayer>()?.guarded { it.onEntityAttacked(player, entity) }
    }

    /** The per-tick slot sync stands aside while a server-only slot is held or the slot is locked; every interaction still syncs first. */
    @WrapOperation(
        method = ["tick"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;ensureHasSentCarriedItem()V")],
    )
    private fun keepServerSlot(self: MultiPlayerGameMode, original: Operation<Void>) {
        if (InventoryManager.serverHeldSlot() >= 0 || InventoryManager.slotLocked()) return
        original.call(self)
    }

    /** Inside a server-only slot action the interaction goes out with that slot, not the one on screen. */
    @Inject(method = ["ensureHasSentCarriedItem"], at = [At("HEAD")], cancellable = true)
    private fun holdServerAction(ci: CallbackInfo) {
        if (InventoryManager.serverAction) ci.cancel()
    }

    @Inject(method = ["useItemOn"], at = [At("HEAD")])
    private fun beforeClickOnBlock(
        player: LocalPlayer,
        hand: InteractionHand,
        hit: BlockHitResult,
        cir: CallbackInfoReturnable<InteractionResult>,
    ) {
        Interactions.clickPlacedBlock = false
    }

    /**
     * After a click on a block, the attack timer follows the server's ([Interactions.followServerReset]).
     *
     * With the NoCheatPlus setting a placed block is also followed by a punch: 26.3 sends nothing for a place's swing,
     * and NoCheatPlus's NoSwing refuses placements without one.
     */
    @Inject(method = ["useItemOn"], at = [At("RETURN")])
    private fun afterClickOnBlock(
        player: LocalPlayer,
        hand: InteractionHand,
        hit: BlockHitResult,
        cir: CallbackInfoReturnable<InteractionResult>,
    ) {
        val placed = Interactions.clickPlacedBlock
        Interactions.clickPlacedBlock = false
        Interactions.followServerReset(player, cir.returnValue)
        if (placed && AntiCheatConfig.ncp) player.connection.send(ServerboundPunchPacket.INSTANCE)
    }

    /** After a use in the air, such as a pearl, a snowball or a rocket while gliding: the attack timer follows the server's. */
    @Inject(method = ["useItem"], at = [At("RETURN")])
    private fun afterUseItem(
        player: Player,
        hand: InteractionHand,
        cir: CallbackInfoReturnable<InteractionResult>,
    ) {
        Interactions.followServerReset(player, cir.returnValue)
    }

    /**
     * After a click on an entity the client swings for, the attack timer follows the server's. Swings only the server
     * makes are handled in MixinClientPlayNetworkHandler.
     */
    @Inject(method = ["interact"], at = [At("RETURN")])
    private fun afterInteract(
        player: Player,
        entity: Entity,
        hit: EntityHitResult,
        hand: InteractionHand,
        cir: CallbackInfoReturnable<InteractionResult>,
    ) {
        Interactions.followServerReset(player, cir.returnValue)
    }

    /** NoGlitchBlocks: your own break is not predicted; the server's update removes the block. */
    @Inject(method = ["destroyBlock"], at = [At("HEAD")], cancellable = true)
    private fun onPredictBreak(
        pos: BlockPos,
        cir: CallbackInfoReturnable<Boolean>,
    ) {
        ModuleManager.get<VeinMiner>()?.guarded { it.onBroken(pos) }
        if (ModuleManager.get<NoGlitchBlocks>()?.guarded { it.holdsBreak(pos) } == true) cir.returnValue = false
    }

    /** Records the block before prediction breaks it client-side, so FastBreak timing sees what the server sees. */
    @Inject(method = ["startDestroyBlock", "continueDestroyBlock"], at = [At("HEAD")])
    private fun onDestroyBlock(
        pos: BlockPos,
        direction: Direction,
        ci: CallbackInfoReturnable<Boolean>,
    ) {
        val level = DelicateMod.mc.level ?: return
        // Before the capture: the tool AutoTool picks is the one this dig is timed with.
        AutoTool.onDestroyBlock(pos)
        FastBreakModel.capture(pos, level.getBlockState(pos))
    }
}
