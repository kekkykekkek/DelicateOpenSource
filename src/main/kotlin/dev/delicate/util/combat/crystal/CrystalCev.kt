package dev.delicate.util.combat.crystal

import dev.delicate.util.combat.DamageManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3

/**
 * Cev Break: for a target in a hole with no side to city and the block over their head open. That block is made
 * obsidian, a crystal goes on it, and the obsidian is mined out so nothing shields them from the blast.
 */
class CrystalCev(
    private val cfg: CrystalSettings,
    private val scoring: CrystalScoring,
) {
    class Plan(
        val head: BlockPos,
        val target: LivingEntity,
        /** What the crystal deals once the block under it is gone. */
        val damage: Float,
    )

    /** The best block over a sealed target's head to work on; null when no target qualifies. */
    fun plan(
        player: LocalPlayer,
        world: Level,
    ): Plan? {
        var best: Plan? = null
        for (target in scoring.targets) {
            val head = headOf(world, target) ?: continue
            if (!player.isWithinBlockInteractionRange(head, 0.0)) continue
            val crystal = Vec3(head.x + 0.5, head.y + 1.0, head.z + 0.5)
            val reached =
                if (cfg.grimReach) {
                    CrystalGeometry.inVanillaReach(player, CrystalGeometry.crystalEntityBox(head.x, head.y, head.z))
                } else {
                    player.eyePosition.distanceTo(crystal) <= cfg.breakRange.value
                }
            if (!reached || scoring.killsFriend(crystal)) continue
            val damage = DamageManager.crystalDamageWithout(crystal, target, scoring.boxOf(target), head)
            val self = if (cfg.forceSuicide.value) 0f else DamageManager.crystalDamageWithout(crystal, player, scoring.selfBox(player), head)
            if (scoring.rejects(player, self, damage, target, placing = false)) continue
            if (best == null || damage > best.damage) best = Plan(head, target, damage)
        }
        return best
    }

    /** Whether [target] stands in a hole Cev Break can work, whatever the damage comes to this tick. */
    fun holds(
        world: Level,
        target: LivingEntity,
    ): Boolean = headOf(world, target) != null

    /** The block over [target]'s head, when they stand in a hole with no side to city and that block is open or obsidian. */
    private fun headOf(
        world: Level,
        target: LivingEntity,
    ): BlockPos? {
        val feet = target.blockPosition()
        if (!world.getBlockState(feet).getCollisionShape(world, feet).isEmpty) return null
        if (!world.getBlockState(feet.above()).getCollisionShape(world, feet.above()).isEmpty) return null
        for (direction in Direction.Plane.HORIZONTAL) {
            if (!sealed(world, feet.relative(direction))) return null
        }
        val head = feet.above(2)
        val state = world.getBlockState(head)
        if (!state.canBeReplaced() && !state.`is`(Blocks.OBSIDIAN)) return null
        if (!world.getBlockState(head.above()).isAir) return null
        if (cfg.legacyPlace.value && !world.getBlockState(head.above(2)).isAir) return null
        return head
    }

    /**
     * Whether [wall] leaves no crystal spot to open there: lava, water, bedrock, or a block whose gap would hold no
     * crystal once mined.
     */
    private fun sealed(
        world: Level,
        wall: BlockPos,
    ): Boolean {
        val state = world.getBlockState(wall)
        if (!state.fluidState.isEmpty) return true
        // An open side: they can walk out of it, and a crystal may stand in it already.
        if (state.getCollisionShape(world, wall).isEmpty) return false
        if (state.getDestroySpeed(world, wall) < 0f) return true
        if (!CrystalGeometry.isBaseBlock(world, wall.x, wall.y - 1, wall.z)) return true
        return floods(world, wall)
    }

    /** Fluid over [pos] or beside it, their own lava included: it runs into the gap once the block there is mined. */
    private fun floods(
        world: Level,
        pos: BlockPos,
    ): Boolean {
        if (!world.getFluidState(pos.above()).isEmpty) return true
        return Direction.Plane.HORIZONTAL.any { !world.getFluidState(pos.relative(it)).isEmpty }
    }
}
