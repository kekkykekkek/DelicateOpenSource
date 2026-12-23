package dev.delicate.util.combat

import dev.delicate.friend.FriendManager
import dev.delicate.util.combat.crystal.CrystalGeometry
import dev.delicate.util.combat.crystal.CrystalTracker
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3

/** What crystals around the player, standing or yet to be placed, could do to them; worked out once per tick. */
object ThreatModel {
    private val mc get() = Minecraft.getInstance()

    private var computedTick = Int.MIN_VALUE
    private var count = 0
    private var distances = DoubleArray(16)
    private var damages = FloatArray(16)

    /** Every tracked crystal's blast on the player, worked out once per tick; queries filter by range. */
    private fun refresh() {
        val player = mc.player ?: return
        if (computedTick == player.tickCount) return
        computedTick = player.tickCount
        count = 0
        for (crystal in CrystalTracker.live) {
            if (!crystal.isAlive) continue
            if (count == damages.size) {
                distances = distances.copyOf(count * 2)
                damages = damages.copyOf(count * 2)
            }
            distances[count] = player.distanceToSqr(crystal)
            damages[count] = DamageManager.crystalDamageAt(crystal.position(), player, player.boundingBox)
            count++
        }
    }

    /** Damage of the worst crystal within [range], were it popped now. */
    fun worstWithin(range: Double): Float {
        refresh()
        val rangeSq = range * range
        var worst = 0f
        for (i in 0 until count) {
            if (distances[i] <= rangeSq && damages[i] > worst) worst = damages[i]
        }
        return worst
    }

    /** Whether a crystal within [range] could take the rest of the player's health, keeping [margin] spare. */
    fun lethalWithin(
        range: Double,
        margin: Float,
    ): Boolean {
        val player = mc.player ?: return false
        return worstWithin(range) + margin >= player.health + player.absorptionAmount
    }

    private var potentialTick = Int.MIN_VALUE
    private var potential = 0f
    private val cursor = BlockPos.MutableBlockPos()

    /**
     * The worst blast a crystal could deal the player from any base around their feet, while an enemy is near enough to
     * place it; 0 with nobody around.
     */
    fun potentialWorst(): Float {
        val player = mc.player ?: return 0f
        val world = mc.level ?: return 0f
        if (potentialTick == player.tickCount) return potential
        potentialTick = player.tickCount
        potential = 0f
        if (!enemyNear(world, player)) return 0f
        val feet = player.blockPosition()
        val box = player.boundingBox
        for (dx in -SPOT_RADIUS..SPOT_RADIUS) {
            for (dz in -SPOT_RADIUS..SPOT_RADIUS) {
                if (dx * dx + dz * dz > SPOT_RADIUS * SPOT_RADIUS) continue
                for (dy in SPOT_BELOW..SPOT_ABOVE) {
                    val x = feet.x + dx
                    val y = feet.y + dy
                    val z = feet.z + dz
                    if (!CrystalGeometry.isBaseBlock(world, x, y, z)) continue
                    if (!world.isEmptyBlock(cursor.set(x, y + 1, z))) continue
                    if (CrystalGeometry.placementBox(x, y, z).intersects(box)) continue
                    val damage = DamageManager.crystalDamageAt(Vec3(x + 0.5, y + 1.0, z + 0.5), player, box)
                    if (damage > potential) potential = damage
                }
            }
        }
        return potential
    }

    /** Whether one crystal, standing or yet to be placed by someone in reach, could take the rest of the player's health. */
    fun lethalSoon(
        range: Double,
        margin: Float,
    ): Boolean {
        val player = mc.player ?: return false
        return maxOf(worstWithin(range), potentialWorst()) + margin >= player.health + player.absorptionAmount
    }

    private fun enemyNear(
        world: Level,
        player: Player,
    ): Boolean {
        for (other in world.players()) {
            if (other === player || !other.isAlive || other.isSpectator || FriendManager.isFriend(other.uuid)) continue
            if (player.distanceToSqr(other) <= ENEMY_RANGE * ENEMY_RANGE) return true
        }
        return false
    }

    private const val SPOT_RADIUS = 4
    private const val SPOT_BELOW = -3
    private const val SPOT_ABOVE = 1

    /** How close an enemy must be to place a crystal by our feet: their reach plus a step. */
    private const val ENEMY_RANGE = 10.0

    fun holdsTotem(): Boolean {
        val player = mc.player ?: return false
        return player.offhandItem.`is`(Items.TOTEM_OF_UNDYING) || player.mainHandItem.`is`(Items.TOTEM_OF_UNDYING)
    }
}
