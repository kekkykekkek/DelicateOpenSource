package dev.delicate.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.combat.Velocity
import dev.delicate.module.modules.misc.PortalGui
import dev.delicate.module.modules.movement.EntitySpeed
import dev.delicate.module.modules.player.InventoryTweaks
import dev.delicate.module.modules.player.NoEntityTrace
import dev.delicate.module.modules.player.NoSlow
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.HitResult
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(LocalPlayer::class)
abstract class MixinClientPlayerEntity {
    /** InventoryTweaks Anti Drop: the drop key does nothing on a protected stack. */
    @Inject(method = ["drop"], at = [At("HEAD")], cancellable = true)
    private fun hookDropItem(
        all: Boolean,
        cir: CallbackInfoReturnable<Boolean>,
    ) {
        val player = (this as Any) as LocalPlayer
        if (ModuleManager.get<InventoryTweaks>()?.guarded { it.blocksDrop(player.mainHandItem) } == true) cir.returnValue = false
    }

    /** Item-use movement multiplier; see [NoSlow]. */
    @Inject(
        method = ["itemUseSpeedMultiplier"],
        at = [At("HEAD")],
        cancellable = true,
    )
    private fun hookGetActiveItemSpeedMultiplier(ci: CallbackInfoReturnable<Float>) {
        val noSlow = ModuleManager.get<NoSlow>() ?: return
        if (!noSlow.enabled) return

        @Suppress("CAST_NEVER_SUCCEEDS")
        val self = this as LocalPlayer
        if (noSlow.guarded { it.liftsItemSlow(self) } != true) return

        ci.returnValue = 1.0f
    }

    @Inject(
        method = ["isMovingSlowly"],
        at = [At("HEAD")],
        cancellable = true,
    )
    private fun hookShouldSlowDown(ci: CallbackInfoReturnable<Boolean>) {
        val noSlow = ModuleManager.get<NoSlow>() ?: return

        @Suppress("CAST_NEVER_SUCCEEDS")
        val self = this as LocalPlayer
        if (noSlow.guarded { it.liftsMovingSlowly(self) } == true) ci.returnValue = false
    }

    /** EntitySpeed Max Jump: a riding jump at full charge. */
    @Inject(method = ["getJumpRidingScale"], at = [At("HEAD")], cancellable = true)
    private fun hookJumpRidingScale(ci: CallbackInfoReturnable<Float>) {
        ModuleManager.get<EntitySpeed>()?.guarded { it.ridingJumpScale() }?.let { ci.returnValue = it }
    }

    /** Velocity No Block Push: no shove out of a block the player is inside. */
    @Inject(method = ["moveTowardsClosestSpace"], at = [At("HEAD")], cancellable = true)
    private fun hookMoveTowardsClosestSpace(
        x: Double,
        z: Double,
        ci: CallbackInfo,
    ) {
        val velocity = ModuleManager.get<Velocity>() ?: return
        if (velocity.enabled && velocity.noBlockPush.value) ci.cancel()
    }

    /** PortalGui: the check that closes an open screen once a portal starts pulling you. */
    @WrapOperation(
        method = ["handlePortalTransitionEffect"],
        at = [At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/Screen;isAllowedInPortal()Z")],
    )
    private fun allowScreenInPortal(screen: Screen, original: Operation<Boolean>): Boolean {
        if (ModuleManager.get<PortalGui>()?.enabled == true) return true
        return original.call(screen)
    }

    /** NoEntityTrace: the crosshair looks past entity hitboxes at the block behind. */
    @Inject(method = ["raycastHitResult"], at = [At("RETURN")], cancellable = true)
    private fun onRaycastHitResult(
        partialTicks: Float,
        cameraEntity: Entity,
        ci: CallbackInfoReturnable<HitResult>,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        NoEntityTrace.replace(this as LocalPlayer, ci.returnValue, cameraEntity, partialTicks)?.let { ci.returnValue = it }
    }
}
