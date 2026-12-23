package dev.delicate.util.entity

import dev.delicate.friend.FriendManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Where a projectile will fly and whether it meets a box on the way, for ArrowDodge and ArrowAvoid. A moving box is
 * given as an offset per tick, and each step is tested against all the space it takes up over that tick.
 */
object ProjectileThreat {
    /** Vanilla inflates a target's box this much against a projectile. */
    const val HIT_MARGIN = 0.3

    /** Vanilla: a shot can hit its owner only once this far clear of the owner's box. */
    const val OWNER_CLEAR = 1.0
    const val DRAG = 0.99
    const val MIN_SPEED_SQ = 0.01
    private const val SAMPLE = 0.25

    /** Whether a projectile counts: arrows and tridents always, the rest with [all]; own and friends' shots as set. */
    fun watched(
        arrow: Boolean,
        own: Boolean,
        friend: Boolean,
        all: Boolean,
        ignoreOwn: Boolean,
        ignoreFriends: Boolean,
    ): Boolean {
        if (!arrow && !all) return false
        if (own && ignoreOwn) return false
        return !(friend && ignoreFriends)
    }

    fun watched(
        player: LocalPlayer,
        projectile: Projectile,
        all: Boolean,
        ignoreOwn: Boolean,
        ignoreFriends: Boolean,
    ): Boolean {
        val owner = projectile.owner
        return watched(
            arrow = projectile is AbstractArrow,
            own = owner === player,
            friend = owner is Player && FriendManager.isFriend(owner.uuid),
            all = all,
            ignoreOwn = ignoreOwn,
            ignoreFriends = ignoreFriends,
        )
    }

    /**
     * The path from [start], one point a tick: [ticks] steps under drag and gravity, ending with the step that meets a
     * block ([blocked] from, to). That last step still counts for a hit.
     */
    fun path(
        start: Vec3,
        motion: Vec3,
        gravity: Double,
        ticks: Int,
        blocked: (Vec3, Vec3) -> Boolean,
    ): List<Vec3> {
        val path = ArrayList<Vec3>(ticks + 1)
        path.add(start)
        var pos = start
        var step = motion
        repeat(ticks) {
            val next = pos.add(step)
            path.add(next)
            if (blocked(pos, next)) return path
            pos = next
            step = step.scale(DRAG).add(0.0, -gravity, 0.0)
        }
        return path
    }

    /** A projectile's way from where the server has it, stopping at the first block it meets. */
    fun path(
        level: Level,
        projectile: Projectile,
        ticks: Int,
    ): List<Vec3> {
        val start = ProjectileSync.position(projectile)
        return path(start, projectile.deltaMovement, projectile.gravity, ticks) { from, to ->
            val clip = ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, projectile)
            level.clip(clip).type == HitResult.Type.BLOCK
        }
    }

    /** The first step k (path`k` to path[k+1]) that meets [box] moving by [offset], or null. */
    fun hitTick(
        path: List<Vec3>,
        box: AABB,
        offset: (Int) -> Vec3 = { Vec3.ZERO },
        own: Boolean = false,
    ): Int? {
        for (k in firstStep(path, box, offset, own) until path.size - 1) {
            val hit = swept(box, offset, k).inflate(HIT_MARGIN)
            if (hit.contains(path[k]) || hit.clip(path[k], path[k + 1]).isPresent) return k
        }
        return null
    }

    /** The least distance between the steps and [box] (not inflated) moving by [offset]; +inf with no step to test. */
    fun gap(
        path: List<Vec3>,
        box: AABB,
        offset: (Int) -> Vec3 = { Vec3.ZERO },
        own: Boolean = false,
    ): Double {
        var least = Double.POSITIVE_INFINITY
        for (k in firstStep(path, box, offset, own) until path.size - 1) {
            val area = swept(box, offset, k)
            val samples = max(1, ceil(path[k].distanceTo(path[k + 1]) / SAMPLE).toInt())
            for (i in 0..samples) {
                least = minOf(least, distance(area, path[k].lerp(path[k + 1], i.toDouble() / samples)))
                if (least == 0.0) return 0.0
            }
        }
        return least
    }

    /** The space [box] takes up over step [k], moving from offset k to offset k + 1. */
    private fun swept(
        box: AABB,
        offset: (Int) -> Vec3,
        k: Int,
    ): AABB {
        val from = offset(k)
        return box.move(from).expandTowards(offset(k + 1).subtract(from))
    }

    /** The first step that can hit: with [own], none before the shot is first clear of the owner's box. */
    private fun firstStep(
        path: List<Vec3>,
        box: AABB,
        offset: (Int) -> Vec3,
        own: Boolean,
    ): Int {
        if (!own) return 0
        val clear = box.inflate(OWNER_CLEAR)
        for (k in path.indices) if (!clear.move(offset(k)).contains(path[k])) return k
        return path.size
    }

    private fun distance(
        box: AABB,
        point: Vec3,
    ): Double {
        val dx = max(0.0, max(box.minX - point.x, point.x - box.maxX))
        val dy = max(0.0, max(box.minY - point.y, point.y - box.maxY))
        val dz = max(0.0, max(box.minZ - point.z, point.z - box.maxZ))
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}
