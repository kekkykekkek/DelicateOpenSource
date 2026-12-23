package dev.delicate.util.combat.crystal

import dev.delicate.util.combat.DamageManager
import dev.delicate.util.player.BlockBreaker
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3

/**
 * Picks a floor block beside a target on plain ground to mine out for a crystal base, so the crystal stands level with
 * their feet. Shared by AutoCity's Terrain and AutoCrystal's Dig Floor.
 */
object FloorOpening {
    private val config = CrystalConfig()
    private val cursor = BlockPos.MutableBlockPos()

    /** A dig this long or shorter, with the best tool at hand, is worth waiting for; Base Place doesn't wait for a longer one. */
    const val QUICK_TICKS = 10

    /**
     * The floor block within [reach] of [target]'s feet to mine out, with room for a crystal above and dealing more
     * than [least]; null when a floor spot already does that, or none would. [usable] rules out blocks the caller must
     * not touch.
     */
    fun choose(
        player: LocalPlayer,
        world: Level,
        target: LivingEntity,
        least: Float,
        legacy: Boolean,
        reach: Int,
        usable: (BlockPos) -> Boolean,
    ): BlockPos? {
        val base = BlockPos.containing(target.x, target.y, target.z)
        var best: BlockPos? = null
        var bestValue = maxOf(least, VALUE_FLOOR)
        for (dx in -reach..reach) {
            for (dz in -reach..reach) {
                val pos = cursor.set(base.x + dx, base.y - 1, base.z + dz)
                if (!roomAbove(world, pos, legacy)) continue
                val state = world.getBlockState(pos)
                val ready = state.canBeReplaced() || CrystalGeometry.isBaseBlock(world, pos.x, pos.y, pos.z)
                if (!ready && (!BlockBreaker.isBreakable(state, world, pos) || !usable(pos))) continue
                val value = floorValue(player, target, pos)
                // A spot that needs no mining already does it.
                if (ready && value >= least) return null
                if (!ready && value > bestValue) {
                    best = pos.immutable()
                    bestValue = value
                }
            }
        }
        return best
    }

    /**
     * Room for a crystal on [pos]: the space above empty (two blocks of it on 1.12) and no one standing in it. Dropped
     * items don't count, as the next blast clears them.
     */
    private fun roomAbove(
        world: Level,
        pos: BlockPos,
        legacy: Boolean,
    ): Boolean {
        if (!world.isEmptyBlock(pos.above())) return false
        if (legacy && !world.isEmptyBlock(pos.above(2))) return false
        val box = CrystalGeometry.placementBox(pos.x, pos.y, pos.z)
        return world.getEntitiesOfClass(Entity::class.java, box) { it.isAlive && it !is EndCrystal && it !is ItemEntity }.isEmpty()
    }

    /** What a crystal on a base at [pos] would do to [target]; 0 when it is out of reach or hurts you too much. */
    private fun floorValue(
        player: LocalPlayer,
        target: LivingEntity,
        pos: BlockPos,
    ): Float {
        if (!CrystalGeometry.canReachBase(player, pos.x, pos.y, pos.z, config)) return 0f
        if (!CrystalGeometry.canReachFutureCrystal(player, pos.x, pos.y, pos.z, config)) return 0f
        val crystal = Vec3(pos.x + 0.5, pos.y + 1.0, pos.z + 0.5)
        if (DamageManager.crystalDamageAt(crystal, player, player.boundingBox) > config.maxSelfDamage) return 0f
        return DamageManager.crystalDamageAt(crystal, target, target.boundingBox)
    }

    /** Least damage a floor block has to open up to be worth a dig of its own. */
    private const val VALUE_FLOOR = 0.01f
}
