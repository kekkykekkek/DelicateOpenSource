package dev.delicate.util.player

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.tags.FluidTags
import net.minecraft.world.effect.MobEffectUtil
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState

/** Break progress per tick for a tool that is not necessarily in your hand. */
object MiningMath {
    fun progressWith(
        player: Player,
        level: Level,
        pos: BlockPos,
        state: BlockState,
        tool: ItemStack,
    ): Float = progress(player, level, pos, state, tool, enchantedEfficiency(level, tool))

    /**
     * [progressWith] as the server and Grim count it right now: with Efficiency from the synced attribute, which a tool
     * only has after being held through a server tick.
     */
    fun progressHeld(
        player: Player,
        level: Level,
        pos: BlockPos,
        state: BlockState,
        tool: ItemStack,
    ): Float = progress(player, level, pos, state, tool, player.getAttributeValue(Attributes.MINING_EFFICIENCY).toFloat())

    private fun progress(
        player: Player,
        level: Level,
        pos: BlockPos,
        state: BlockState,
        tool: ItemStack,
        efficiency: Float,
    ): Float {
        val hardness = state.getDestroySpeed(level, pos)
        if (hardness < 0f) return 0f
        if (hardness == 0f) return 1f
        val correct = !state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state)
        return speedWith(player, state, tool, efficiency) / hardness / (if (correct) 30f else 100f)
    }

    private fun enchantedEfficiency(
        level: Level,
        tool: ItemStack,
    ): Float {
        val efficiency =
            level
                .registryAccess()
                .lookupOrThrow(Registries.ENCHANTMENT)
                .get(Enchantments.EFFICIENCY)
                .map { EnchantmentHelper.getItemEnchantmentLevel(it, tool) }
                .orElse(0)
        return if (efficiency > 0) (efficiency * efficiency + 1).toFloat() else 0f
    }

    private fun speedWith(
        player: Player,
        state: BlockState,
        tool: ItemStack,
        efficiency: Float,
    ): Float {
        var speed = tool.getDestroySpeed(state)
        if (speed > 1f) speed += efficiency
        if (MobEffectUtil.hasDigSpeed(player)) speed *= 1f + (MobEffectUtil.getDigSpeedAmplification(player) + 1) * 0.2f
        player.getEffect(MobEffects.MINING_FATIGUE)?.let {
            speed *=
                when (it.amplifier) {
                    0 -> 0.3f
                    1 -> 0.09f
                    2 -> 0.0027f
                    else -> 8.1e-4f
                }
        }
        speed *= player.getAttributeValue(Attributes.BLOCK_BREAK_SPEED).toFloat()
        if (player.isEyeInFluid(FluidTags.WATER)) speed *= player.getAttributeValue(Attributes.SUBMERGED_MINING_SPEED).toFloat()
        if (!player.onGround()) speed /= 5f
        return speed
    }
}
