package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.DelicateMod
import dev.delicate.mixin.accessor.InteractionManagerAccessor
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.combat.Velocity
import dev.delicate.module.modules.movement.SafeWalk
import dev.delicate.module.modules.movement.Sprint
import dev.delicate.module.modules.player.NoSlow
import dev.delicate.module.modules.world.SpeedMine
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.FastBreakModel
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(Player::class)
abstract class MixinPlayerEntity {
    /** SpeedMine's multiplier, local player only. */
    @Inject(method = ["getDestroySpeed"], at = [At("RETURN")], cancellable = true)
    private fun hookBlockBreakingSpeed(
        state: BlockState,
        ci: CallbackInfoReturnable<Float>,
    ) {
        if (FastBreakModel.measuring) return
        if (AntiCheatConfig.mining != AntiCheatConfig.Mining.GRIM) return

        val module = ModuleManager.get<SpeedMine>() ?: return
        if (module.guarded { it.damageMode() } != true) return
        if (module.cfg.multiplier.value <= 1f) return

        @Suppress("CAST_NEVER_SUCCEEDS")
        val self = this as Player
        val mc = DelicateMod.mc
        if (self !== mc.player) return

        val gameMode = mc.gameMode ?: return
        if (!gameMode.isDestroying) return

        @Suppress("CAST_NEVER_SUCCEEDS")
        val pos = (gameMode as InteractionManagerAccessor).getDestroyBlockPos()

        val scale = minOf(module.cfg.multiplier.value, FastBreakModel.speedScale(pos, state))
        ci.returnValue = ci.returnValue * scale
    }

    /** Velocity's No Liquid Push, for the local player only. */
    @Inject(method = ["isPushedByFluid"], at = [At("HEAD")], cancellable = true)
    private fun hookPushedByFluid(ci: CallbackInfoReturnable<Boolean>) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        if (this as Player !== DelicateMod.mc.player) return

        val velocity = ModuleManager.get<Velocity>() ?: return
        if (!velocity.enabled || !velocity.noLiquidPush.value) return

        ci.returnValue = false
    }

    /** SafeWalk Clip: vanilla's sneak edge-stop, without the sneak. */
    @Inject(method = ["isStayingOnGroundSurface"], at = [At("HEAD")], cancellable = true)
    private fun hookStayOnGround(ci: CallbackInfoReturnable<Boolean>) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        if (this as Player !== DelicateMod.mc.player) return
        val safeWalk = ModuleManager.get<SafeWalk>() ?: return
        if (safeWalk.guarded { it.clips() } == true) ci.returnValue = true
    }

    /** NoSlow: webs, berry bushes and powder snow leave the local player's speed alone. */
    @Inject(method = ["makeStuckInBlock"], at = [At("HEAD")], cancellable = true)
    private fun hookStuckInBlock(
        state: BlockState,
        speedMultiplier: Vec3,
        ci: CallbackInfo,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        if (this as Player !== DelicateMod.mc.player) return
        if (ModuleManager.get<NoSlow>()?.guarded { it.liftsStuck(state) } == true) ci.cancel()
    }

    /** NoSlow: soul sand and honey speed factors, local player only. */
    @Inject(method = ["getBlockSpeedFactor"], at = [At("RETURN")], cancellable = true)
    private fun hookBlockSpeedFactor(ci: CallbackInfoReturnable<Float>) {
        if (ci.returnValue >= 1f) return

        @Suppress("CAST_NEVER_SUCCEEDS")
        val self = this as Player
        if (self !== DelicateMod.mc.player) return
        val noSlow = ModuleManager.get<NoSlow>() ?: return
        val level = self.level()
        val here = level.getBlockState(self.blockPosition())
        val below = level.getBlockState(BlockPos.containing(self.x, self.y - 0.500001, self.z))
        if (noSlow.guarded { it.liftsSpeedFactor(here) || it.liftsSpeedFactor(below) } == true) ci.returnValue = 1f
    }

    /** Sprint's Keep Sprint: no 0.6 slow after a sprinting hit, local player only. */
    @WrapOperation(
        method = ["causeExtraKnockback"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/world/entity/player/Player;setDeltaMovement(Lnet/minecraft/world/phys/Vec3;)V")],
    )
    private fun keepSpeedAfterHit(
        self: Player,
        motion: Vec3,
        original: Operation<Void>,
    ) {
        if (self === DelicateMod.mc.player && ModuleManager.get<Sprint>()?.guarded { it.keepsSprint() } == true) return
        original.call(self, motion)
    }

    /** Sprint's Keep Sprint: the hit does not end the sprint either. */
    @WrapOperation(
        method = ["causeExtraKnockback"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/world/entity/player/Player;setSprinting(Z)V")],
    )
    private fun keepSprintAfterHit(
        self: Player,
        sprinting: Boolean,
        original: Operation<Void>,
    ) {
        if (self === DelicateMod.mc.player && ModuleManager.get<Sprint>()?.guarded { it.keepsSprint() } == true) return
        original.call(self, sprinting)
    }
}
