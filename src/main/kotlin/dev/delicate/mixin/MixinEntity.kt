package dev.delicate.mixin

import dev.delicate.DelicateMod
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.combat.Hitboxes
import dev.delicate.module.modules.combat.SpearGun
import dev.delicate.module.modules.combat.Velocity
import dev.delicate.module.modules.player.NoSlow
import dev.delicate.module.modules.player.RotationLock
import dev.delicate.module.modules.render.FreeLook
import dev.delicate.module.modules.render.Freecam
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.block.Block
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyVariable
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(Entity::class)
abstract class MixinEntity {
    /**
     * NoSlow No Bounce: slime and beds give the local player no bounce. On 1.21.11 both blocks skip the bounce for
     * an entity that suppresses it (vanilla: while sneaking), so the local player is made to suppress it.
     */
    @Inject(method = ["isSuppressingBounce"], at = [At("RETURN")], cancellable = true)
    private fun hookBlockBounciness(ci: CallbackInfoReturnable<Boolean>) {
        if (ci.returnValue) return
        @Suppress("CAST_NEVER_SUCCEEDS")
        if (this as Entity !== DelicateMod.mc.player) return
        if (ModuleManager.get<NoSlow>()?.guarded { it.liftsBounce() } == true) ci.returnValue = true
    }

    /** Steers the mouse into Freecam's own angle instead of the player's. */
    @Inject(method = ["turn"], at = [At("HEAD")], cancellable = true)
    private fun hookChangeLookDirection(
        cursorDeltaX: Double,
        cursorDeltaY: Double,
        ci: CallbackInfo,
    ) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        if (this as Entity !== DelicateMod.mc.player) return

        val freecam = ModuleManager.get<Freecam>()
        if (freecam != null && freecam.enabled && freecam.active) {
            freecam.guarded { it.applyLook(cursorDeltaX, cursorDeltaY) } ?: return
            ci.cancel()
            return
        }

        val freeLook = ModuleManager.get<FreeLook>() ?: return
        if (!freeLook.enabled || freeLook.onlyPitchMode) return
        freeLook.guarded { it.applyLook(cursorDeltaX, cursorDeltaY) } ?: return
        ci.cancel()
    }

    /** FreeLook's Only Pitch mode; RotationLock Hard and SpearGun's Lock View keep the vertical half of the mouse. */
    @ModifyVariable(method = ["turn"], at = [At("HEAD")], argsOnly = true, ordinal = 1)
    private fun hookTurnPitch(cursorDeltaY: Double): Double {
        @Suppress("CAST_NEVER_SUCCEEDS")
        if (this as Entity !== DelicateMod.mc.player) return cursorDeltaY
        val freecam = ModuleManager.get<Freecam>()
        if (freecam != null && freecam.enabled && freecam.active) return cursorDeltaY
        val freeLook = ModuleManager.get<FreeLook>()
        if (freeLook != null && freeLook.enabled) {
            if (!freeLook.onlyPitchMode) return cursorDeltaY
            freeLook.guarded { it.applyLook(0.0, cursorDeltaY) } ?: return cursorDeltaY
            return 0.0
        }
        return if (ModuleManager.get<RotationLock>()?.guarded { it.blocksPitch() } == true || spearHoldsView()) 0.0 else cursorDeltaY
    }

    /** RotationLock Hard and SpearGun's Lock View: the horizontal half of the mouse never reaches the player. */
    @ModifyVariable(method = ["turn"], at = [At("HEAD")], argsOnly = true, ordinal = 0)
    private fun hookTurnYaw(cursorDeltaX: Double): Double {
        @Suppress("CAST_NEVER_SUCCEEDS")
        if (this as Entity !== DelicateMod.mc.player) return cursorDeltaX
        val freecam = ModuleManager.get<Freecam>()
        if (freecam != null && freecam.enabled && freecam.active) return cursorDeltaX
        if (ModuleManager.get<FreeLook>()?.enabled == true) return cursorDeltaX
        return if (ModuleManager.get<RotationLock>()?.guarded { it.blocksYaw() } == true || spearHoldsView()) 0.0 else cursorDeltaX
    }

    /** SpearGun's Lock View turns the view through a chase; the mouse waits until forward is let go. */
    private fun spearHoldsView(): Boolean = ModuleManager.get<SpearGun>()?.guarded { it.holdsView() } == true

    /** Velocity No Entity Push: cancels pushes in either direction involving the local player. */
    @Inject(method = ["push(Lnet/minecraft/world/entity/Entity;)V"], at = [At("HEAD")], cancellable = true)
    private fun hookPushEntity(
        other: Entity,
        ci: CallbackInfo,
    ) {
        val player = DelicateMod.mc.player ?: return

        @Suppress("CAST_NEVER_SUCCEEDS")
        if (this as Entity !== player && other !== player) return

        val velocity = ModuleManager.get<Velocity>() ?: return
        if (!velocity.enabled || !velocity.noEntityPush.value) return

        ci.cancel()
    }

    @Inject(method = ["getPickRadius"], at = [At("HEAD")], cancellable = true)
    private fun onGetPickRadius(cir: CallbackInfoReturnable<Float>) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val radius = Hitboxes.pickRadius(this as Entity)
        if (radius > 0f) cir.returnValue = radius
    }
}
