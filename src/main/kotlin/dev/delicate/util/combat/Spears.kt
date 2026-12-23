package dev.delicate.util.combat

import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.Registries
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments

/** Spear facts shared by the jab, AutoLunge and SpearGun. */
object Spears {
    /** Lunge's level on [stack], or 0 for anything that is not a spear with Lunge. */
    fun lungeLevel(
        player: LocalPlayer,
        stack: ItemStack,
    ): Int {
        if (!stack.has(DataComponents.PIERCING_WEAPON)) return 0
        val lunge =
            player
                .registryAccess()
                .lookupOrThrow(Registries.ENCHANTMENT)
                .get(Enchantments.LUNGE)
                .orElse(null) ?: return 0
        return EnchantmentHelper.getItemEnchantmentLevel(lunge, stack)
    }

    /** Sharpness's level on [stack], or 0. The charge gets its bonus as a jab does. */
    fun sharpnessLevel(
        player: LocalPlayer,
        stack: ItemStack,
    ): Int {
        val sharpness =
            player
                .registryAccess()
                .lookupOrThrow(Registries.ENCHANTMENT)
                .get(Enchantments.SHARPNESS)
                .orElse(null) ?: return 0
        return EnchantmentHelper.getItemEnchantmentLevel(sharpness, stack)
    }

    /** Uses left before [stack] breaks, or [Int.MAX_VALUE] for one that never wears. */
    fun usesLeft(stack: ItemStack): Int = if (stack.isDamageableItem) stack.maxDamage - stack.damageValue else Int.MAX_VALUE

    /** The game's own conditions for Lunge's push: not riding, not gliding, not in water, and 7 food unless in creative. */
    fun canLunge(player: LocalPlayer): Boolean = !player.isPassenger &&
        !player.isFallFlying &&
        !player.isInWater &&
        (player.abilities.instabuild || player.foodData.foodLevel > HUNGRY)

    /** Until when the next motion packet for us is our own Lunge rather than knockback. */
    private var lungeUntil = 0L

    /** A jab just went out with [spear] in the server's hand; when it will lunge, Velocity lets the push through. */
    fun jabbed(
        player: LocalPlayer,
        spear: ItemStack,
    ) {
        if (lungeLevel(player, spear) > 0 && canLunge(player)) lungeUntil = System.currentTimeMillis() + LUNGE_WINDOW_MS
    }

    /** Whether a motion packet arriving now is our own Lunge; answers yes once per jab. */
    fun takeLunge(): Boolean {
        if (System.currentTimeMillis() > lungeUntil) return false
        lungeUntil = 0L
        return true
    }

    /** Lunge needs more than 6 food, the same as sprinting. */
    const val HUNGRY = 6

    /** How long after a jab its Lunge may still arrive: the server sends it within a tick, plus the ping. */
    private const val LUNGE_WINDOW_MS = 1500L
}
