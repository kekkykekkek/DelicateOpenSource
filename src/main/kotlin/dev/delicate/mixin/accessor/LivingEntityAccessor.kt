package dev.delicate.mixin.accessor

import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor
import org.spongepowered.asm.mixin.gen.Invoker

@Mixin(LivingEntity::class)
interface LivingEntityAccessor {
    @Accessor("noJumpDelay")
    fun getJumpingCooldown(): Int

    @Accessor("noJumpDelay")
    fun setJumpingCooldown(cooldown: Int)

    /** Ticks since the last swing or item change: the attack charge before it is clamped. */
    @Accessor("attackStrengthTicker")
    fun delicateAttackStrengthTicker(): Int

    /** Vanilla's one-tick elytra step (drag included), the same step Grim predicts with. */
    @Invoker("updateFallFlyingMovement")
    fun invokeUpdateFallFlyingMovement(movement: Vec3): Vec3
}
