package dev.delicate.mixin.accessor

import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.projectile.FireworkRocketEntity
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(FireworkRocketEntity::class)
interface FireworkRocketAccessor {
    /** Entity the rocket boosts; null on the client until the rocket's first tick. */
    @Accessor("attachedToEntity")
    fun getAttachedToEntity(): LivingEntity?

    /** Ticks since it was fired, counted on the client too. */
    @Accessor("life")
    fun getLife(): Int
}
