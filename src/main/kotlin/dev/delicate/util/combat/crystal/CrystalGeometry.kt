package dev.delicate.util.combat.crystal

import dev.delicate.util.rotation.RotationManager
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

/** Where crystals can go, what can reach them, and where to look to act on them. */
object CrystalGeometry {
    private const val CRYSTAL_HALF_WIDTH = 1.0
    private const val CRYSTAL_HEIGHT = 2.0
    private const val FACE_INSET = 0.1
    private const val FACE_STEPS = 4
    private const val AIM_MARGIN = 0.15
    private const val FACE_EPSILON = 1.0e-6
    private const val HALF_BLOCK = 0.5
    private const val NEAREST_AIM_INSET = 0.05

    private val SAMPLE_SIDE = doubleArrayOf(0.1, 0.9)
    private val SAMPLE_HEIGHT = doubleArrayOf(0.1, 0.9, 0.995)

    private val cursor = BlockPos.MutableBlockPos()

    fun isBaseBlock(
        world: Level,
        x: Int,
        y: Int,
        z: Int,
    ): Boolean {
        val block = world.getBlockState(cursor.set(x, y, z)).block
        return block == Blocks.OBSIDIAN || block == Blocks.BEDROCK
    }

    /** Fire, which one punch puts out: a spot under it is as good as empty to Extinguish. */
    fun isFire(
        world: Level,
        pos: BlockPos,
    ): Boolean {
        val state = world.getBlockState(pos)
        return state.`is`(Blocks.FIRE) || state.`is`(Blocks.SOUL_FIRE)
    }

    /** The crystal entity a placement on this base makes: 2 wide, 2 tall, centred on the block above. */
    fun crystalEntityBox(
        baseX: Int,
        baseY: Int,
        baseZ: Int,
    ): AABB = AABB(
        baseX - CRYSTAL_HALF_WIDTH + 0.5,
        baseY + 1.0,
        baseZ - CRYSTAL_HALF_WIDTH + 0.5,
        baseX + CRYSTAL_HALF_WIDTH + 0.5,
        baseY + 1.0 + CRYSTAL_HEIGHT,
        baseZ + CRYSTAL_HALF_WIDTH + 0.5,
    )

    /**
     * The entity reach the server and Grim allow, 3 in survival: the attribute, not entityInteractionRange(), which Reach raises on
     * our side only.
     */
    fun vanillaEntityReach(player: LocalPlayer): Double = player.getAttributeValue(Attributes.ENTITY_INTERACTION_RANGE)

    /** A hit on [box] the server and Grim take: the nearest point of the box within [vanillaEntityReach] of the eye. */
    fun inVanillaReach(
        player: LocalPlayer,
        box: AABB,
    ): Boolean {
        val reach = vanillaEntityReach(player)
        return box.distanceToSqr(player.eyePosition) < reach * reach
    }

    /**
     * Where to look to hit [box] as near as it comes: just inside its nearest point, so the look still meets it once
     * rounded to whole mouse steps.
     */
    fun nearestAim(
        box: AABB,
        eye: Vec3,
    ): Vec3 {
        val inner = box.deflate(NEAREST_AIM_INSET)
        return Vec3(eye.x.coerceIn(inner.minX, inner.maxX), eye.y.coerceIn(inner.minY, inner.maxY), eye.z.coerceIn(inner.minZ, inner.maxZ))
    }

    /** The box vanilla checks for blocking entities: one block wide, two tall, above the base. */
    fun placementBox(
        baseX: Int,
        baseY: Int,
        baseZ: Int,
    ): AABB = AABB(baseX.toDouble(), baseY + 1.0, baseZ.toDouble(), baseX + 1.0, baseY + 3.0, baseZ + 1.0)

    fun canReachBase(
        player: LocalPlayer,
        baseX: Int,
        baseY: Int,
        baseZ: Int,
        config: CrystalConfig,
    ): Boolean {
        // Grim PositionPlace: the top face must face the eye.
        if (config.strictDirection && player.eyeY < baseY + 1.0) return false
        if (config.vanillaReach) return player.isWithinBlockInteractionRange(cursor.set(baseX, baseY, baseZ), 0.0)
        val dx = baseX + 0.5 - player.x
        val dy = baseY + 1.0 - player.eyeY
        val dz = baseZ + 0.5 - player.z
        return dx * dx + dy * dy + dz * dz <= (config.placeRange * config.placeRange).toDouble()
    }

    /** Whether the crystal a placement here makes could be hit from where the player stands. */
    fun canReachFutureCrystal(
        player: LocalPlayer,
        baseX: Int,
        baseY: Int,
        baseZ: Int,
        config: CrystalConfig,
    ): Boolean {
        val box = crystalEntityBox(baseX, baseY, baseZ)
        if (config.vanillaReach) return player.isWithinEntityInteractionRange(box, 0.0)
        return box.center.distanceToSqr(player.eyePosition) <= (config.breakRange * config.breakRange).toDouble()
    }

    fun inView(
        player: LocalPlayer,
        config: CrystalConfig,
        x: Double,
        y: Double,
        z: Double,
    ): Boolean {
        if (config.viewCos <= -1.0) return true
        val dx = x - player.x
        val dy = y - player.eyeY
        val dz = z - player.z
        val lengthSq = dx * dx + dy * dy + dz * dz
        if (lengthSq < 1.0e-8) return true
        val look = player.getViewVector(1f)
        return dx * look.x + dy * look.y + dz * look.z >= config.viewCos * sqrt(lengthSq)
    }

    /** Where to look to click a base's top face: its point nearest the eye. */
    fun topFacePoint(
        player: LocalPlayer,
        baseX: Int,
        baseY: Int,
        baseZ: Int,
    ): Vec3 {
        val eye = player.eyePosition
        return Vec3(eye.x.coerceIn(baseX + FACE_INSET, baseX + 1.0 - FACE_INSET), baseY + 1.0, eye.z.coerceIn(baseZ + FACE_INSET, baseZ + 1.0 - FACE_INSET))
    }

    /** A point on a base's top face whose look also meets [crystal], nearest the eye's own point first; null when none does. */
    fun sharedFaceAim(
        player: LocalPlayer,
        baseX: Int,
        baseY: Int,
        baseZ: Int,
        crystal: EndCrystal,
    ): Vec3? = sharedFaceAim(player, baseX, baseY, baseZ, crystal.boundingBox)

    /** [sharedFaceAim] for a crystal [box] that may not exist yet. */
    fun sharedFaceAim(
        player: LocalPlayer,
        baseX: Int,
        baseY: Int,
        baseZ: Int,
        box: AABB,
    ): Vec3? {
        // A look that only grazes the crystal misses it once the rotation is rounded to what the client can send.
        val inner = box.deflate(AIM_MARGIN)
        val near = topFacePoint(player, baseX, baseY, baseZ)
        if (sharesLook(player, inner, near.x, near.y, near.z)) return near
        var best: Vec3? = null
        var bestDistance = Double.MAX_VALUE
        val span = 1.0 - 2 * FACE_INSET
        for (i in 0..FACE_STEPS) {
            for (j in 0..FACE_STEPS) {
                val x = baseX + FACE_INSET + span * i / FACE_STEPS
                val z = baseZ + FACE_INSET + span * j / FACE_STEPS
                if (!sharesLook(player, inner, x, baseY + 1.0, z)) continue
                val distance = (x - near.x) * (x - near.x) + (z - near.z) * (z - near.z)
                if (distance < bestDistance) {
                    best = Vec3(x, baseY + 1.0, z)
                    bestDistance = distance
                }
            }
        }
        return best
    }

    /** Whether a look at (aimX, aimY, aimZ) also meets [crystal] within entity reach. */
    fun sharesLook(
        player: LocalPlayer,
        crystal: EndCrystal,
        aimX: Double,
        aimY: Double,
        aimZ: Double,
    ): Boolean = sharesLook(player, crystal.boundingBox, aimX, aimY, aimZ)

    /** Whether a look at (aimX, aimY, aimZ) also meets a crystal [box] within entity reach. */
    fun sharesLook(
        player: LocalPlayer,
        box: AABB,
        aimX: Double,
        aimY: Double,
        aimZ: Double,
    ): Boolean {
        val eye = player.getEyePosition(1f)
        if (box.contains(eye)) return true
        val direction = Vec3(aimX - eye.x, aimY - eye.y, aimZ - eye.z)
        if (direction.lengthSqr() < 1.0e-8) return false
        return box.clip(eye, eye.add(direction.normalize().scale(player.entityInteractionRange()))).isPresent
    }

    /** Whether the server-held look already meets [box] within [range]. */
    fun heldLookMeets(
        player: LocalPlayer,
        box: AABB,
        range: Double,
    ): Boolean {
        val look = RotationManager.heldLook() ?: return false
        val eye = player.getEyePosition(1f)
        if (box.contains(eye)) return true
        return box.clip(eye, eye.add(dev.delicate.util.rotation.viewVector(look.y, look.x).scale(range))).isPresent
    }

    /** The faces of the block at [pos] that [eye] is outside of: all a strict-direction click may use. */
    fun visibleFaces(
        eye: Vec3,
        pos: BlockPos,
    ): List<Direction> {
        val faces = ArrayList<Direction>(3)
        for (direction in Direction.entries) {
            val outside =
                when (direction) {
                    Direction.UP -> eye.y > pos.y + 1.0
                    Direction.DOWN -> eye.y < pos.y
                    Direction.NORTH -> eye.z < pos.z
                    Direction.SOUTH -> eye.z > pos.z + 1.0
                    Direction.WEST -> eye.x < pos.x
                    Direction.EAST -> eye.x > pos.x + 1.0
                }
            if (outside) faces.add(direction)
        }
        return faces
    }

    /** A point to click on a base, and the face it lands on. */
    class Click(
        val hit: Vec3,
        val face: Direction,
    )

    /**
     * The point on the base at [pos] nearest the eye that it sees within [range], on a face it is outside of when
     * [strict]. A ray stopped by one of the [stopped] blocks, already broken on the server, still counts.
     */
    fun aimPoint(
        player: LocalPlayer,
        world: Level,
        pos: BlockPos,
        range: Float,
        strict: Boolean,
        stopped: LongOpenHashSet,
    ): Click? {
        val eye = player.eyePosition
        val faces = visibleFaces(eye, pos)
        var best: Click? = null
        var bestDistance = Double.MAX_VALUE
        for (sx in SAMPLE_SIDE) {
            for (sy in SAMPLE_HEIGHT) {
                for (sz in SAMPLE_SIDE) {
                    val point = Vec3(pos.x + sx, pos.y + sy, pos.z + sz)
                    val hit = world.clip(ClipContext(eye, point, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
                    if (point.distanceTo(eye) > range) continue
                    val click =
                        when {
                            hit.type == HitResult.Type.MISS -> Click(point, Direction.UP)
                            hit.blockPos == pos -> Click(hit.location, hit.direction)
                            else -> throughStopped(eye, point, pos, hit, stopped) ?: continue
                        }
                    if (strict && click.face !in faces) continue
                    val distance = click.hit.distanceTo(eye)
                    if (distance < bestDistance) {
                        bestDistance = distance
                        best = click
                    }
                }
            }
        }
        return best
    }

    /**
     * Where to click a base the eye cannot see (Place Wall Range): the middle of the nearest face the eye is outside
     * of, as Grim's PositionPlace demands, or the top when there is none.
     */
    fun hiddenClick(
        eye: Vec3,
        pos: BlockPos,
    ): Click {
        val center = Vec3.atCenterOf(pos)
        val face = visibleFaces(eye, pos).minByOrNull { eye.distanceToSqr(center.relative(it, HALF_BLOCK)) } ?: Direction.UP
        return Click(center.relative(face, HALF_BLOCK), face)
    }

    /** A ray stopped by a block our STOP has already broken reaches the base's top face where it leaves that block. */
    private fun throughStopped(
        eye: Vec3,
        point: Vec3,
        pos: BlockPos,
        hit: BlockHitResult,
        stopped: LongOpenHashSet,
    ): Click? {
        if (hit.type != HitResult.Type.BLOCK || hit.blockPos != pos.above() || !stopped.contains(hit.blockPos.asLong())) return null
        val exit = AABB(hit.blockPos).clip(point, eye).orElse(null) ?: return null
        return if (exit.y - (pos.y + 1.0) in -FACE_EPSILON..FACE_EPSILON) Click(exit, Direction.UP) else null
    }
}
