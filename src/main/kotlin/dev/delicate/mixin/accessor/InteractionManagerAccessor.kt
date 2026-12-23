package dev.delicate.mixin.accessor

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.multiplayer.prediction.PredictiveAction
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.phys.BlockHitResult
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor
import org.spongepowered.asm.mixin.gen.Invoker

@Mixin(MultiPlayerGameMode::class)
interface InteractionManagerAccessor {
    @Accessor("destroyDelay")
    fun getBlockBreakingCooldown(): Int

    @Accessor("destroyDelay")
    fun setBlockBreakingCooldown(cooldown: Int)

    @Accessor("destroyBlockPos")
    fun getDestroyBlockPos(): BlockPos

    /** Vanilla's sequenced send: registers the prediction and hands the action its sequence id (Grim `BadPacketsH`). */
    @Invoker("startPrediction")
    fun invokeStartPrediction(
        level: ClientLevel,
        action: PredictiveAction,
    )

    /** Vanilla's client half of a block click, with no packet: a click sent another way still shows at once. */
    @Invoker("performUseItemOn")
    fun invokePerformUseItemOn(
        player: LocalPlayer,
        hand: InteractionHand,
        hit: BlockHitResult,
    ): InteractionResult

    /** The hotbar slot the server was last told is held. */
    @Accessor("carriedIndex")
    fun getCarriedIndex(): Int

    @Accessor("carriedIndex")
    fun setCarriedIndex(slot: Int)

    /** Vanilla's held-slot sync: sends only on change, so ids never repeat (Grim `BadPacketsA`). */
    @Invoker("ensureHasSentCarriedItem")
    fun syncCarriedItem()
}
