package dev.delicate.module.modules.combat

import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.BooleanSetting
import dev.delicate.module.setting.FloatSetting
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.combat.crystal.CrystalConfig
import dev.delicate.util.combat.crystal.CrystalGeometry
import dev.delicate.util.combat.crystal.FloorOpening
import dev.delicate.util.player.BlockBreaker
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.BlockTags
import net.minecraft.util.Mth
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.ceil

/**
 * A block for AutoCity to break. [anyBlock] accepts any breakable block there; [opening] marks a floor block mined out
 * for Base Place's obsidian (Terrain).
 */
internal class CityPick(
    val pos: BlockPos,
    val anyBlock: Boolean,
    val opening: Boolean = false,
)

/**
 * Picks which block AutoCity breaks: the burrow or the block under it, a surround side, the head ring, a corner beside
 * an open side, or a floor block for Base Place.
 */
internal class CityPicker(
    private val range: FloatSetting,
    private val burrow: BooleanSetting,
    private val head: BooleanSetting,
    private val safe: BooleanSetting,
    private val fish: BooleanSetting,
    private val corners: BooleanSetting,
    private val terrain: BooleanSetting,
    private val assistant: BooleanSetting,
) {
    private val config = CrystalConfig()
    private val sideValues = FloatArray(4)
    private val headValues = FloatArray(4)
    private val cornerValues = FloatArray(4)
    private val cursor = BlockPos.MutableBlockPos()

    fun select(
        player: LocalPlayer,
        world: Level,
        target: Player,
    ): CityPick? {
        val base = BlockPos.containing(target.x, target.y, target.z)

        if (burrow.value) burrowBlock(player, world, target)?.let { return CityPick(it, false) }
        if (fish.value) fishBlock(player, world, target)?.let { return CityPick(it, true) }

        // One open side is enough: mining another only pulls the aim away from filling it.
        if (SIDES.any { openSide(world, base.relative(it)) }) {
            return if (corners.value) selectCorner(player, world, target, base)?.let { CityPick(it, false) } else null
        }

        val feet = selectFeet(player, world, target, base)
        // A feet block that opens no crystal spot is only worth breaking when nothing else opens one either.
        if (feet != null && sideValues.max() > 0f) return CityPick(feet, false)
        if (head.value) {
            // A face-height spot already open is AutoCrystal's to use; mining anything else only pulls the aim away.
            if (SIDES.any { openFace(world, base.relative(it).above()) }) return null
            selectHead(player, world, target, base)?.let { return CityPick(it, false) }
        }
        if (terrain.value) selectTerrain(player, world, target)?.let { return CityPick(it, true, opening = true) }
        return feet?.let { CityPick(it, false) }
    }

    /**
     * Double Mine's second block beside [first]: the next best surround side, or with Head on and none left, the block
     * over [first]. Null when there is neither.
     */
    fun partner(
        player: LocalPlayer,
        world: Level,
        target: Player,
        first: BlockPos,
    ): BlockPos? {
        val base = BlockPos.containing(target.x, target.y, target.z)
        for (i in SIDES.indices) {
            val pos = base.relative(SIDES[i])
            sideValues[i] = if (pos != first && candidate(player, world, pos)) cityValue(player, world, target, pos) else -1f
        }
        best(player, sideValues, 0f) { base.relative(SIDES[it]) }?.let { return it }
        val over = first.above()
        val feetSide = SIDES.any { first == base.relative(it) }
        return over.takeIf { head.value && feetSide && candidate(player, world, it) }
    }

    /** Whether [pick] is still worth digging: there, in reach, and not one of your own blocks. */
    fun stillValid(
        player: LocalPlayer,
        world: Level,
        pick: CityPick,
    ): Boolean {
        if (!pick.anyBlock) return isCitiable(player, world, pick.pos)
        return BlockBreaker.isBreakable(world.getBlockState(pick.pos), world, pick.pos) && inReach(player, pick.pos) && !isOwn(player, pick.pos)
    }

    /** A block to pick: [isCitiable], and with Assistant on, not one somebody else is already mining. */
    private fun candidate(
        player: LocalPlayer,
        world: Level,
        pos: BlockPos,
    ): Boolean = isCitiable(player, world, pos) && !(assistant.value && CombatCoordinator.theirDigProgress(pos) > 0f)

    /** A blast-proof block of a surround, in reach, that is not one of your own. */
    fun isCitiable(
        player: LocalPlayer,
        world: Level,
        pos: BlockPos,
    ): Boolean = isCityBlock(world.getBlockState(pos)) && inReach(player, pos) && !isOwn(player, pos)

    /** Whether [pos] is [target]'s burrow block, part of their feet or head ring, or with Corners on, a corner. */
    fun inRing(
        target: Player,
        pos: BlockPos,
    ): Boolean {
        val base = BlockPos.containing(target.x, target.y, target.z)
        if (pos == base) return true
        if (SIDES.any { pos == base.relative(it) || pos == base.relative(it).above() }) return true
        return corners.value && pos.y == base.y && abs(pos.x - base.x) == 1 && abs(pos.z - base.z) == 1
    }

    private fun inReach(
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean = player.isWithinBlockInteractionRange(pos, 0.0) &&
        pos.distToCenterSqr(player.x, player.eyeY, player.z) <= (range.value * range.value).toDouble()

    /** Safe: part of your own surround, roof, floor or burrow, which would expose you if mined. */
    private fun isOwn(
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        if (!safe.value) return false
        val y = BlockPos.containing(player.x, player.y + FOOT_INSET, player.z).y
        val top = y + ceil(player.bbHeight - FOOT_INSET).toInt()
        if (pos.y < y - 1 || pos.y > top) return false
        val box = player.boundingBox.deflate(FOOT_INSET, 0.0, FOOT_INSET)
        val minX = Mth.floor(box.minX)
        val maxX = Mth.floor(box.maxX)
        val minZ = Mth.floor(box.minZ)
        val maxZ = Mth.floor(box.maxZ)
        val overX = pos.x in minX..maxX
        val overZ = pos.z in minZ..maxZ
        if (overX && overZ) return true
        if (pos.y == y - 1 || pos.y == top) return false
        return (overX && (pos.z == minZ - 1 || pos.z == maxZ + 1)) || (overZ && (pos.x == minX - 1 || pos.x == maxX + 1))
    }

    /** A block the target stands inside at feet height, the nearest first: a burrow off the block centre still counts. */
    private fun burrowBlock(
        player: LocalPlayer,
        world: Level,
        target: Player,
    ): BlockPos? {
        val box = target.boundingBox.deflate(BURROW_INSET, 0.0, BURROW_INSET)
        val y = BlockPos.containing(target.x, target.y + BURROW_INSET, target.z).y
        var best: BlockPos? = null
        var bestDistance = Double.MAX_VALUE
        for (pos in BlockPos.betweenClosed(BlockPos.containing(box.minX, y.toDouble(), box.minZ), BlockPos.containing(box.maxX, y.toDouble(), box.maxZ))) {
            if (!candidate(player, world, pos)) continue
            val distance = pos.distToCenterSqr(player.x, player.eyeY, player.z)
            if (distance < bestDistance) {
                best = pos.immutable()
                bestDistance = distance
            }
        }
        return best
    }

    /**
     * Fish: a target inside an unbreakable block can't be unburrowed, but mining the block under them drops them out.
     */
    private fun fishBlock(
        player: LocalPlayer,
        world: Level,
        target: Player,
    ): BlockPos? {
        val box = target.boundingBox.deflate(BURROW_INSET, 0.0, BURROW_INSET)
        // Across two cells, the block under the other half still holds them up.
        if (Mth.floor(box.minX) != Mth.floor(box.maxX) || Mth.floor(box.minZ) != Mth.floor(box.maxZ)) return null
        val feet = BlockPos.containing(target.x, target.y + BURROW_INSET, target.z)
        val state = world.getBlockState(feet)
        if (state.isAir || state.getCollisionShape(world, feet).isEmpty || state.getDestroySpeed(world, feet) >= 0f) return null
        val below = feet.below()
        if (!BlockBreaker.isBreakable(world.getBlockState(below), world, below) || !inReach(player, below) || isOwn(player, below)) return null
        return below
    }

    /** The feet-ring block whose crystal would hit hardest, nearest on a tie; [sideValues] holds each side's value. */
    private fun selectFeet(
        player: LocalPlayer,
        world: Level,
        target: Player,
        base: BlockPos,
    ): BlockPos? {
        for (i in SIDES.indices) {
            val pos = base.relative(SIDES[i])
            sideValues[i] = if (candidate(player, world, pos)) cityValue(player, world, target, pos) else -1f
        }
        return best(player, sideValues, 0f) { base.relative(SIDES[it]) }
    }

    /** Head: the trap block beside the target's head whose space, once mined, takes the best crystal on their surround. */
    private fun selectHead(
        player: LocalPlayer,
        world: Level,
        target: Player,
        base: BlockPos,
    ): BlockPos? {
        for (i in SIDES.indices) {
            val pos = base.relative(SIDES[i]).above()
            headValues[i] = if (candidate(player, world, pos)) cityValue(player, world, target, pos) else -1f
        }
        return best(player, headValues, VALUE_FLOOR) { base.relative(SIDES[it]).above() }
    }

    /**
     * Corners: with a side open, the corner beside it on an obsidian floor. Surround refills the side but not the
     * corner, so a second spot stays ready.
     */
    private fun selectCorner(
        player: LocalPlayer,
        world: Level,
        target: Player,
        base: BlockPos,
    ): BlockPos? {
        for (i in CORNER_X.indices) {
            val pos = base.offset(CORNER_X[i], 0, CORNER_Z[i])
            // A corner spot already open is AutoCrystal's to use.
            if (openSide(world, pos)) return null
            val beside = openSide(world, base.offset(CORNER_X[i], 0, 0)) || openSide(world, base.offset(0, 0, CORNER_Z[i]))
            cornerValues[i] = if (beside && candidate(player, world, pos)) cityValue(player, world, target, pos) else -1f
        }
        return best(player, cornerValues, VALUE_FLOOR) { base.offset(CORNER_X[it], 0, CORNER_Z[it]) }
    }

    /**
     * Terrain: a target on plain ground has no obsidian around them, so a floor block beside them is mined for Base
     * Place to fill. Only while Base Place is on, has no good spot, and Dig Floor isn't opening the floor itself.
     */
    private fun selectTerrain(
        player: LocalPlayer,
        world: Level,
        target: Player,
    ): BlockPos? {
        val crystal = ModuleManager.get<AutoCrystal>() ?: return null
        if (!crystal.enabled || !crystal.cfg.basePlace.value || crystal.cfg.digFloor.value) return null
        return FloorOpening.choose(player, world, target, crystal.cfg.minPlaceDamage.value, crystal.cfg.legacyPlace.value, TERRAIN_REACH) {
            inReach(player, it) && !isOwn(player, it)
        }
    }

    /** The cell with the highest value at or over [floor], nearest on a tie; null when none reaches it. */
    private inline fun best(
        player: LocalPlayer,
        values: FloatArray,
        floor: Float,
        cell: (Int) -> BlockPos,
    ): BlockPos? {
        val top = values.max()
        if (top < floor) return null
        var best: BlockPos? = null
        var bestDistance = Double.MAX_VALUE
        for (i in values.indices) {
            if (values[i] < floor || values[i] < top - VALUE_TIE) continue
            val pos = cell(i)
            val distance = pos.distToCenterSqr(player.x, player.eyeY, player.z)
            if (distance < bestDistance) {
                best = pos
                bestDistance = distance
            }
        }
        return best
    }

    /** A face-height space a crystal can stand in now: empty, on the target's obsidian or bedrock surround. */
    private fun openFace(
        world: Level,
        pos: BlockPos,
    ): Boolean {
        if (!world.isEmptyBlock(pos)) return false
        val floor = world.getBlockState(pos.below())
        return floor.`is`(Blocks.OBSIDIAN) || floor.`is`(Blocks.BEDROCK)
    }

    /** A side a crystal can stand in now: empty (with air above too on 1.12), on obsidian or bedrock. */
    private fun openSide(
        world: Level,
        pos: BlockPos,
    ): Boolean {
        if (!world.isEmptyBlock(pos)) return false
        if (ModuleManager.get<AutoCrystal>()?.cfg?.legacyPlace?.value == true && !world.isEmptyBlock(pos.above())) return false
        val floor = world.getBlockState(pos.below())
        return floor.`is`(Blocks.OBSIDIAN) || floor.`is`(Blocks.BEDROCK)
    }

    /** What a crystal standing where [block] is would do to [target] once the block is mined out; 0 if unusable. */
    private fun cityValue(
        player: LocalPlayer,
        world: Level,
        target: LivingEntity,
        block: BlockPos,
    ): Float {
        val base = block.below()
        if (!CrystalGeometry.isBaseBlock(world, base.x, base.y, base.z)) return 0f
        // Standing on the block: mined out from under you, you drop into the gap and fill it yourself.
        if (player.boundingBox.intersects(CrystalGeometry.placementBox(base.x, base.y, base.z))) return 0f
        if (!CrystalGeometry.canReachBase(player, base.x, base.y, base.z, config)) return 0f
        if (!CrystalGeometry.canReachFutureCrystal(player, base.x, base.y, base.z, config)) return 0f
        val crystal = Vec3(block.x + 0.5, block.y.toDouble(), block.z + 0.5)
        // A spot AutoCrystal would refuse for self damage is not worth mining.
        if (DamageManager.crystalDamageWithout(crystal, player, player.boundingBox, block) > config.maxSelfDamage) return 0f
        return DamageManager.crystalDamageWithout(crystal, target, target.boundingBox, block)
    }

    companion object {
        val SIDES = arrayOf(Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST)
        private val CORNER_X = intArrayOf(1, 1, -1, -1)
        private val CORNER_Z = intArrayOf(1, -1, 1, -1)

        /** Shrinks a box so a block it only brushes is not taken for one it stands in. */
        private const val BURROW_INSET = 0.05
        private const val FOOT_INSET = 0.05

        /** Crystal damage within this counts as a tie, settled by distance. */
        private const val VALUE_TIE = 0.5f

        /** Least damage a head, corner or floor block has to open up to be worth a dig of its own. */
        private const val VALUE_FLOOR = 0.01f

        /** How far out from the target Terrain looks for a floor block. */
        private const val TERRAIN_REACH = 2

        /** Explosion resistance from which a crystal's blast leaves a block standing. */
        private const val BLAST_PROOF = 600f

        /**
         * Blast-proof blocks a surround or burrow can be made of. Not cobwebs, which only slow a dig, or anvils, which
         * fall.
         */
        fun isCityBlock(state: BlockState): Boolean {
            if (state.isAir || state.`is`(Blocks.COBWEB) || state.`is`(BlockTags.ANVIL)) return false
            return state.block.explosionResistance >= BLAST_PROOF && state.block.defaultDestroyTime() >= 0f
        }
    }
}
