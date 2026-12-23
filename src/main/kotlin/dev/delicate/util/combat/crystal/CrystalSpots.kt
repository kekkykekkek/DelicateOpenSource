package dev.delicate.util.combat.crystal

import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.combat.crystal.CrystalScoring.Companion.MOVING_MEMORY
import dev.delicate.util.entity.EntityTracker
import dev.delicate.util.entity.MotionPrediction
import dev.delicate.util.player.Interactions
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Where AutoCrystal can put a crystal, scored by [scoring], and whether a standing crystal is in break reach. */
class CrystalSpots(
    private val cfg: CrystalSettings,
    private val scoring: CrystalScoring,
    private val minedKeys: LongOpenHashSet,
    private val stoppedKeys: LongOpenHashSet,
    private val hitTimes: Map<Int, Long>,
) {
    enum class SpotKind { NONE, RAYTRACE, OBSIDIAN }

    class Spot(
        val pos: BlockPos,
        val target: LivingEntity,
        val damage: Float,
        val kind: SpotKind,
    )

    private val cursor = BlockPos.MutableBlockPos()
    private val blockers = ArrayList<AABB>()
    private val pathPrediction = MotionPrediction()

    fun gatherBlockers(
        player: LocalPlayer,
        world: Level,
    ) {
        blockers.clear()
        val reach = cfg.placeRange.value + 3.0
        for (entity in world.getEntities(null, player.boundingBox.inflate(reach))) {
            if (entity.isSpectator || !entity.isAlive || entity.isRemoved) continue
            when (entity) {
                // One we can break is popped before the click lands, so the spot under it still counts.
                is EndCrystal -> if (!inBreakRange(player, world, entity)) blockers.add(entity.boundingBox)

                is Player -> if (entity === player) blockers.add(entity.boundingBox) else addPlayerBlocker(world, entity)

                is LivingEntity, is ItemEntity -> blockers.add(entity.boundingBox)
            }
        }
    }

    /** Another player blocks where they stand and, with Extrapolation, where they are about to walk. */
    private fun addPlayerBlocker(
        world: Level,
        other: Player,
    ) {
        var box = other.boundingBox
        if (cfg.hitboxFix.value && !againstWall(world, other)) box = box.inflate(SEARCH_HITBOX_FIX, 0.0, SEARCH_HITBOX_FIX)
        blockers.add(box)
        if (!cfg.extrapolation.value) return
        for (ticks in 1..cfg.extraTicks.value) {
            EntityTracker.predictInto(other, ticks, pathPrediction)
            val ahead = pathPrediction.box(other)
            blockers.add(AABB(ahead.minX, box.minY, ahead.minZ, ahead.maxX, box.maxY, ahead.maxZ))
        }
    }

    private fun againstWall(
        world: Level,
        entity: Entity,
    ): Boolean = !world.noBlockCollision(entity, entity.boundingBox.inflate(WALL_PROBE, 0.0, WALL_PROBE))

    /** The space a crystal on base ([x], [y], [z]) takes, [height] blocks tall. */
    private fun crystalSpace(
        x: Int,
        y: Int,
        z: Int,
        height: Double,
    ): AABB = AABB(x.toDouble(), y + 1.0, z.toDouble(), x + 1.0, y + 1.0 + height, z + 1.0)

    private fun blocked(
        x: Int,
        y: Int,
        z: Int,
    ): Boolean {
        val box = crystalSpace(x, y, z, if (cfg.lowerHitBox.value) 1.0 else CRYSTAL_SPACE_HEIGHT)
        for (other in blockers) if (other.intersects(box)) return true
        return false
    }

    /** Limit: nothing at all, a crystal included, stands in the spot right now. */
    fun spotClear(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        val space = crystalSpace(pos.x, pos.y, pos.z, if (cfg.lowerHitBox.value) LIMIT_LOWER_HEIGHT else CRYSTAL_SPACE_HEIGHT)
        for (entity in world.getEntities(null, space.inflate(LIMIT_HITBOX_FIX))) {
            if (entity.isRemoved || !entity.isAlive) continue
            var box = entity.boundingBox
            if (cfg.hitboxFix.value && entity is Player && entity !== player) box = box.inflate(LIMIT_HITBOX_FIX)
            if (box.intersects(space)) return false
        }
        return true
    }

    /**
     * A block mined out of [target]'s walls drops as an item, and an item in a spot refuses crystals until a blast
     * clears it or someone picks it up.
     */
    fun dropInGap(
        world: Level,
        target: LivingEntity,
    ): Boolean {
        val feet = target.blockPosition()
        for (direction in Direction.Plane.HORIZONTAL) {
            val gap = feet.relative(direction)
            val base = gap.below()
            if (!world.getBlockState(gap).isAir || !CrystalGeometry.isBaseBlock(world, base.x, base.y, base.z)) continue
            val space = CrystalGeometry.placementBox(base.x, base.y, base.z)
            if (world.getEntitiesOfClass(ItemEntity::class.java, space) { it.isAlive }.isNotEmpty()) return true
        }
        return false
    }

    /** A crystal stands in the spot that we have not hit, so a click there would be refused. */
    fun standingCrystal(
        world: Level,
        pos: BlockPos,
    ): Boolean = world.getEntitiesOfClass(EndCrystal::class.java, crystalSpace(pos.x, pos.y, pos.z, CRYSTAL_SPACE_HEIGHT)) { it.isAlive && !hitTimes.containsKey(it.id) }.isNotEmpty()

    private fun spaceAbove(
        world: Level,
        x: Int,
        y: Int,
        z: Int,
    ): Boolean {
        val above = world.getBlockState(cursor.set(x, y + 1, z))
        if (!above.isAir && !CrystalGeometry.isFire(world, cursor) && !stoppedKeys.contains(cursor.asLong())) return false
        if (!cfg.legacyPlace.value) return true
        return world.getBlockState(cursor.set(x, y + 2, z)).isAir || stoppedKeys.contains(cursor.asLong())
    }

    /** The best spot around [player]; [previous] is last tick's choice. */
    fun search(
        player: LocalPlayer,
        world: Level,
        previous: Spot?,
    ): Spot? {
        val range = cfg.placeRange.value
        val reach = ceil(range).toInt()
        val eye = player.eyePosition
        val rangeSq = (range * range).toDouble()

        var best: Spot? = null
        var bestScore = 0f
        // Last tick's spot keeps a small lead, so the choice doesn't flicker between near-equal spots.
        if (previous != null) {
            val obsidianSpot = previous.kind == SpotKind.OBSIDIAN
            val spot =
                if (stillPlaceable(world, previous.pos, obsidianSpot)) evaluate(player, world, previous.pos, obsidianSpot) else null
            if (spot != null) {
                best = spot
                bestScore = worth(spot) + HOLD_BONUS
            }
        }

        val cx = floor(player.x).toInt()
        val cy = floor(eye.y).toInt()
        val cz = floor(player.z).toInt()
        for (dx in -reach..reach) {
            for (dy in -reach..reach) {
                for (dz in -reach..reach) {
                    val x = cx + dx
                    val y = cy + dy
                    val z = cz + dz
                    val ex = x + 0.5 - eye.x
                    val ey = y + 0.5 - eye.y
                    val ez = z + 0.5 - eye.z
                    if (ex * ex + ey * ey + ez * ez > rangeSq) continue

                    if (minedKeys.contains(BlockPos.asLong(x, y, z))) continue
                    val isBase = CrystalGeometry.isBaseBlock(world, x, y, z)
                    if (!isBase && !(cfg.basePlace.value && baseCandidate(world, x, y, z))) continue
                    if (!spaceAbove(world, x, y, z) || blocked(x, y, z)) continue
                    val current = best
                    // A spot that needs obsidian placed first only counts while no ready base has been found.
                    if (current != null && current.kind != SpotKind.OBSIDIAN && !isBase) continue

                    val pos = BlockPos(x, y, z)
                    if (!player.isWithinBlockInteractionRange(pos, 0.0)) continue
                    // A crystal placed out of hitting reach is never broken: the break pass would pick it and stall.
                    if (!canHitAt(player, CrystalGeometry.crystalEntityBox(x, y, z))) continue
                    val spot = evaluate(player, world, pos, !isBase) ?: continue
                    val score = worth(spot)
                    val replaces =
                        current == null || (current.kind == SpotKind.OBSIDIAN && isBase) || score > bestScore ||
                            (score == bestScore && steadier(player, spot, current))
                    if (replaces) {
                        best = spot
                        bestScore = score
                    }
                }
            }
        }
        return best
    }

    /**
     * A spot's damage, with every hit well past what pops or kills the target worth the same. Only well past, as the
     * estimate could be short.
     */
    private fun worth(spot: Spot): Float {
        val health = scoring.healthOf(spot.target)
        return min(spot.damage, health * LETHAL_SCALE + LETHAL_MARGIN)
    }

    /** Breaks a tie: the spot the held look already covers, then one a moving target won't step into, else the harder hit. */
    private fun steadier(
        player: LocalPlayer,
        spot: Spot,
        than: Spot,
    ): Boolean {
        val range = player.blockInteractionRange()
        val aimed = Interactions.heldLookMeets(player, AABB(spot.pos), range)
        if (aimed != Interactions.heldLookMeets(player, AABB(than.pos), range)) return aimed
        if (spot.target === than.target && moving(player, spot.target)) return clearance(spot) > clearance(than)
        return spot.damage > than.damage
    }

    /** Seen moving within the last half second, so a pause at the turn of a strafe still counts. */
    private fun moving(
        player: LocalPlayer,
        target: LivingEntity,
    ): Boolean {
        val at = scoring.movedAt[target.id] ?: return false
        return player.tickCount - at <= MOVING_MEMORY
    }

    /** Ground distance from the crystal's space on [spot] to its target. */
    private fun clearance(spot: Spot): Double {
        val box = spot.target.boundingBox
        val pos = spot.pos
        val dx = max(0.0, max(pos.x - box.maxX, box.minX - (pos.x + 1.0)))
        val dz = max(0.0, max(pos.z - box.maxZ, box.minZ - (pos.z + 1.0)))
        return dx * dx + dz * dz
    }

    fun stillPlaceable(
        world: Level,
        pos: BlockPos,
        obsidian: Boolean,
    ): Boolean {
        if (minedKeys.contains(pos.asLong())) return false
        val isBase = CrystalGeometry.isBaseBlock(world, pos.x, pos.y, pos.z)
        if (obsidian) {
            if (isBase || !cfg.basePlace.value || !baseCandidate(world, pos.x, pos.y, pos.z)) return false
        } else if (!isBase) {
            return false
        }
        return spaceAbove(world, pos.x, pos.y, pos.z) && !blocked(pos.x, pos.y, pos.z)
    }

    private fun baseCandidate(
        world: Level,
        x: Int,
        y: Int,
        z: Int,
    ): Boolean {
        val state = world.getBlockState(cursor.set(x, y, z))
        if (!state.canBeReplaced() || !state.fluidState.isEmpty) return false
        if (cfg.air.value) return true
        for (direction in Direction.entries) {
            val side = world.getBlockState(cursor.set(x + direction.stepX, y + direction.stepY, z + direction.stepZ))
            if (!side.isAir && !side.canBeReplaced() && side.fluidState.isEmpty) return true
        }
        return false
    }

    /** A spot that needs its base placed first is judged with that base in place: it shades the target from part of the blast. */
    fun evaluate(
        player: LocalPlayer,
        world: Level,
        pos: BlockPos,
        obsidian: Boolean,
        recheck: Boolean = false,
    ): Spot? = if (obsidian) {
        DamageManager.withVirtualSolid(pos) { scoreSpot(player, world, pos, true, recheck) }
    } else {
        scoreSpot(player, world, pos, false, recheck)
    }

    private fun scoreSpot(
        player: LocalPlayer,
        world: Level,
        pos: BlockPos,
        obsidian: Boolean,
        recheck: Boolean,
    ): Spot? {
        val crystal = Vec3(pos.x + 0.5, pos.y + 1.0, pos.z + 0.5)
        if (scoring.killsFriend(crystal)) return null
        // Obsidian on a base buries that base's own spot, so it is only worth it to lift the crystal to a target
        // standing higher.
        val buries = obsidian && CrystalGeometry.isBaseBlock(world, pos.x, pos.y - 1, pos.z)

        var best: LivingEntity? = null
        var bestHit = 0f
        for (target in scoring.targets) {
            if (obsidian && pos.y > target.y + HIGH_BASE_LIMIT) continue
            if (buries && pos.y + 1.0 > target.y + BURY_LIFT) continue
            val box = scoring.boxOf(target)
            var damage = scoring.damageTo(crystal, target, box)
            val floor = scoring.minimum(target, breaking = false)
            // Right before the click, a hit that is enough where they stand now is taken even if not where they are headed.
            if (recheck && cfg.extrapolation.value && damage > RECHECK_FLOOR && damage < floor) damage = max(damage, scoring.damageTo(crystal, target, target.boundingBox))
            val lethal = damage >= scoring.healthOf(target)
            val reachable =
                lethal || scoring.itemBlocked ||
                    Vec3(box.center.x, box.minY, box.center.z).distanceTo(Vec3(pos.x + 0.5, pos.y.toDouble(), pos.z + 0.5)) <= cfg.crystalRange.value
            if (!reachable) continue
            if (obsidian && (box.intersects(AABB(pos)) || target.boundingBox.intersects(AABB(pos)))) continue
            if (!lethal && (damage < floor || damage < MIN_TARGET_DAMAGE)) continue
            if (damage > bestHit) {
                best = target
                bestHit = damage
            }
        }
        val target = best ?: return null

        val self = scoring.selfDamage(player, crystal, scoring.selfBox(player))
        if (scoring.rejects(player, self, bestHit, target, placing = true)) return null

        val eye = player.eyePosition
        var kind = if (obsidian) SpotKind.OBSIDIAN else SpotKind.NONE
        // NoCheatPlus and 6b6t cancel a click on a block that cannot be seen from the eye, at any range.
        val wallRange = if (AntiCheatConfig.noWallActions) 0f else cfg.placeWallRange.value
        if (eye.distanceTo(Vec3.atCenterOf(pos)) > wallRange && !visible(player, world, pos)) {
            if (!cfg.smartTrace.value || AntiCheatConfig.noWallActions) return null
            if (kind == SpotKind.NONE) kind = SpotKind.RAYTRACE
        }
        if (cfg.strictDirection.value && CrystalGeometry.visibleFaces(eye, pos).isEmpty()) return null
        return Spot(pos, target, bestHit, kind)
    }

    private fun visible(
        player: LocalPlayer,
        world: Level,
        pos: BlockPos,
    ): Boolean = aimPoint(player, world, pos) != null

    fun aimPoint(
        player: LocalPlayer,
        world: Level,
        pos: BlockPos,
    ): CrystalGeometry.Click? = CrystalGeometry.aimPoint(player, world, pos, cfg.placeRange.value, cfg.strictDirection.value, stoppedKeys)

    /**
     * Within BreakRange, or BreakWallRange when the crystal's own air cell is out of sight, which is 0 where hits
     * through walls are refused. With Break Reach on Grim the hitbox must be in vanilla reach instead, and the wall
     * rule still holds.
     */
    fun inBreakRange(
        player: LocalPlayer,
        world: Level,
        crystal: EndCrystal,
    ): Boolean {
        val eye = player.eyePosition
        val distance = eye.distanceTo(crystal.position())
        val wallRange = if (AntiCheatConfig.noWallActions) 0f else cfg.breakWallRange.value
        if (cfg.grimReach) return CrystalGeometry.inVanillaReach(player, crystal.boundingBox) && (distance <= wallRange || seen(player, world, crystal))
        if (distance > max(cfg.breakRange.value, wallRange)) return false
        if (distance <= min(cfg.breakRange.value, wallRange)) return true
        return distance <= if (seen(player, world, crystal)) cfg.breakRange.value else wallRange
    }

    private fun seen(
        player: LocalPlayer,
        world: Level,
        crystal: EndCrystal,
    ): Boolean {
        val eye = player.eyePosition
        val middle = crystal.position().add(0.0, CRYSTAL_SIGHT_HEIGHT, 0.0)
        return world.clip(ClipContext(eye, middle, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)).type == HitResult.Type.MISS
    }

    /** Whether a crystal with [box] could be hit from here: the server and Grim's reach with Break Reach on Grim, else the client's own. */
    fun canHitAt(
        player: LocalPlayer,
        box: AABB,
    ): Boolean = if (cfg.grimReach) CrystalGeometry.inVanillaReach(player, box) else player.isWithinEntityInteractionRange(box, 0.0)

    /** How far a hit's look may reach into a crystal: vanilla reach with Break Reach on Grim, else the client's, Reach included. */
    fun hitReach(player: LocalPlayer): Double = if (cfg.grimReach) CrystalGeometry.vanillaEntityReach(player) else player.entityInteractionRange()

    /** How far out crystals may stand for [inBreakRange] to take one, from the eye. */
    fun breakSearchRange(player: LocalPlayer): Double = if (cfg.grimReach) CrystalGeometry.vanillaEntityReach(player) else cfg.breakRange.value.toDouble()

    companion object {
        private const val MIN_TARGET_DAMAGE = 0.5f
        private const val RECHECK_FLOOR = 2f
        private const val HOLD_BONUS = 0.5f
        private const val LETHAL_SCALE = 2f
        private const val LETHAL_MARGIN = 4f
        private const val HIGH_BASE_LIMIT = 1.5

        /** A crystal lifted onto a buried base must stand no higher than this over the target's feet. */
        private const val BURY_LIFT = 0.5

        private const val CRYSTAL_SPACE_HEIGHT = 2.0
        private const val LIMIT_LOWER_HEIGHT = 0.9
        private const val SEARCH_HITBOX_FIX = 1.0e-4
        private const val LIMIT_HITBOX_FIX = 0.01
        private const val WALL_PROBE = 0.01
        private const val CRYSTAL_SIGHT_HEIGHT = 0.5
    }
}
