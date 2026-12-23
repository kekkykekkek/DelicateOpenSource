package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.exploits.MultiTask
import dev.delicate.module.modules.movement.Fireworks
import dev.delicate.module.modules.movement.TridentBoost
import dev.delicate.module.modules.player.GhostHand
import dev.delicate.module.modules.player.NoInteract
import dev.delicate.module.modules.world.NoGlitchBlocks
import dev.delicate.module.modules.world.SpeedMine
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.player.Interactions
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.component.SwingAnimation
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** Removes the two guards that stop the client doing two things at once. */
@Mixin(net.minecraft.client.Minecraft::class)
abstract class MixinMinecraftMultiTask {
    @WrapOperation(
        method = ["continueAttack"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;isUsingItem()Z")],
    )
    private fun allowMiningWhileUsing(player: LocalPlayer, original: Operation<Boolean>): Boolean {
        val module = ModuleManager.get<MultiTask>()
        if (module != null && module.enabled && module.mineWhileUsing.value) return false

        return original.call(player)
    }

    @WrapOperation(
        method = ["startUseItem"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;isDestroying()Z")],
    )
    private fun allowUsingWhileMining(gameMode: MultiPlayerGameMode, original: Operation<Boolean>): Boolean {
        val module = ModuleManager.get<MultiTask>()
        if (module != null && module.enabled && module.useWhileMining.value) return false

        return original.call(gameMode)
    }

    /** GhostHand: the right-click goes to the container behind the block under the crosshair. */
    @Inject(method = ["startUseItem"], at = [At("HEAD")])
    private fun aimGhostHand(ci: CallbackInfo) {
        ModuleManager.get<GhostHand>()?.guarded { it.aim() }
    }

    @Inject(method = ["startUseItem"], at = [At("RETURN")])
    private fun restoreGhostHand(ci: CallbackInfo) {
        ModuleManager.get<GhostHand>()?.guarded { it.restore() }
    }

    /** NoInteract: the right-click on a block, only when the player's own use key made it. */
    @WrapOperation(
        method = ["startUseItem"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;useItemOn(Lnet/minecraft/client/player/LocalPlayer;" +
                    "Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;",
            ),
        ],
    )
    private fun filterUseItemOn(
        gameMode: MultiPlayerGameMode,
        player: LocalPlayer,
        hand: InteractionHand,
        hit: BlockHitResult,
        original: Operation<InteractionResult>,
    ): InteractionResult {
        val noInteract = ModuleManager.get<NoInteract>()
        if (noInteract?.guarded { it.blocks(player.level(), hit.blockPos) } == true) return InteractionResult.FAIL
        // Fireworks Anti Waste: passing over the block makes vanilla use the rocket as an item, a boost.
        if (ModuleManager.get<Fireworks>()?.guarded { it.skipsBlock(player, hand) } == true) return InteractionResult.PASS
        // NoGlitchBlocks holds back the placement this click predicts.
        return NoGlitchBlocks.manual { original.call(gameMode, player, hand, hit) }
    }

    /**
     * Fireworks One At A Time and TridentBoost Pitch Lock: the right-click that uses the held item, only when the
     * player pressed the key. Optional, so a renamed target only loses this feature.
     */
    @WrapOperation(
        method = ["startUseItem"],
        require = 0,
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;useItem(Lnet/minecraft/world/entity/player/Player;" +
                    "Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
            ),
        ],
    )
    private fun filterUseItem(
        gameMode: MultiPlayerGameMode,
        player: Player,
        hand: InteractionHand,
        original: Operation<InteractionResult>,
    ): InteractionResult {
        if (player is LocalPlayer && ModuleManager.get<Fireworks>()?.guarded { it.holdsBack(player, hand) } == true) return InteractionResult.PASS
        if (ModuleManager.get<TridentBoost>()?.guarded { it.holdsBack(player, hand) } == true) return InteractionResult.PASS
        return original.call(gameMode, player, hand)
    }

    /** NoInteract: your own left-click on an entity it protects does nothing. */
    @WrapOperation(
        method = ["startAttack"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;attack(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;)V",
            ),
        ],
    )
    private fun filterAttack(
        gameMode: MultiPlayerGameMode,
        player: Player,
        entity: Entity,
        original: Operation<Void>,
    ) {
        if (ModuleManager.get<NoInteract>()?.guarded { it.protectsFromHit(entity) } == true) return
        original.call(gameMode, player, entity)
    }

    @Inject(method = ["startAttack"], at = [At("HEAD")])
    private fun clearHeldAttack(cir: CallbackInfoReturnable<Boolean>) {
        Interactions.attackHeld = false
    }

    /** A click whose attack was held (Criticals) swings no arm and sends no punch: the server's punch resets the attack cooldown. */
    @WrapOperation(
        method = ["startAttack"],
        require = 0,
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/player/LocalPlayer;swing(Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/item/component/SwingAnimation;Z)Z",
            ),
        ],
    )
    private fun skipHeldSwing(
        player: LocalPlayer,
        hand: InteractionHand,
        animation: SwingAnimation,
        sendToSwingingEntity: Boolean,
        original: Operation<Boolean>,
    ): Boolean {
        if (Interactions.attackHeld) return false
        return original.call(player, hand, animation, sendToSwingingEntity)
    }

    @WrapOperation(
        method = ["startAttack"],
        require = 0,
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientPacketListener;send(Lnet/minecraft/network/protocol/Packet;)V")],
    )
    private fun skipHeldPunch(
        connection: ClientPacketListener,
        packet: Packet<*>,
        original: Operation<Void>,
    ) {
        if (Interactions.attackHeld && packet is ServerboundPunchPacket) {
            Interactions.attackHeld = false
            return
        }
        original.call(connection, packet)
    }

    /** NoInteract: your own right-click on an entity it protects passes on to the held item. */
    @WrapOperation(
        method = ["startUseItem"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;interact(Lnet/minecraft/world/entity/player/Player;" +
                    "Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/EntityHitResult;Lnet/minecraft/world/InteractionHand;)" +
                    "Lnet/minecraft/world/InteractionResult;",
            ),
        ],
    )
    private fun filterInteract(
        gameMode: MultiPlayerGameMode,
        player: Player,
        entity: Entity,
        hit: EntityHitResult,
        hand: InteractionHand,
        original: Operation<InteractionResult>,
    ): InteractionResult {
        if (ModuleManager.get<NoInteract>()?.guarded { it.protectsFromUse(entity) } == true) return InteractionResult.PASS
        return original.call(gameMode, player, entity, hit, hand)
    }

    /** SpeedMine Packet: your first left-click on a block. */
    @WrapOperation(
        method = ["startAttack"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;startDestroyBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z",
            ),
        ],
    )
    private fun takeStartClick(
        gameMode: MultiPlayerGameMode,
        pos: BlockPos,
        face: Direction,
        original: Operation<Boolean>,
    ): Boolean {
        if (ModuleManager.get<SpeedMine>()?.guarded { it.takeClick(pos, face) } == true) return true
        return NoGlitchBlocks.manual { original.call(gameMode, pos, face) }
    }

    /** Vanilla aborts any dig on every tick the attack key is up; a module's dig is kept, as a held key would keep it. */
    @WrapOperation(
        method = ["continueAttack"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;stopDestroyBlock()V")],
    )
    private fun keepModuleDig(gameMode: MultiPlayerGameMode, original: Operation<Void>) {
        if (!BlockBreaker.moduleDigging()) original.call(gameMode)
    }

    /** SpeedMine Packet: holding the button, including onto another block. */
    @WrapOperation(
        method = ["continueAttack"],
        at = [
            At(
                value = "INVOKE",
                target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;continueDestroyBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z",
            ),
        ],
    )
    private fun takeHeldClick(
        gameMode: MultiPlayerGameMode,
        pos: BlockPos,
        face: Direction,
        original: Operation<Boolean>,
    ): Boolean {
        if (ModuleManager.get<SpeedMine>()?.guarded { it.takeClick(pos, face) } == true) return true
        return NoGlitchBlocks.manual { original.call(gameMode, pos, face) }
    }
}
