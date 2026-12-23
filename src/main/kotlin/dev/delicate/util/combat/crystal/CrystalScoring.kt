package dev.delicate.util.combat.crystal

import dev.delicate.friend.FriendManager
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.entity.EntityTracker
import dev.delicate.util.entity.MotionPrediction
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.boss.enderdragon.EnderDragon
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.monster.warden.Warden
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.arrow.Arrow
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Who AutoCrystal fights and what a blast does to them: targets and friends in range, damage, and whether a hit is worth it. */
class CrystalScoring(
    private val cfg: CrystalSettings,
) {
    private val mc: Minecraft get() = Minecraft.getInstance()

    val targets = ArrayList<LivingEntity>()
    val friends = ArrayList<LivingEntity>()

    /** The tick each target, by entity id, was last seen moving across the ground. */
    val movedAt = HashMap<Int, Int>()
    private val prediction = MotionPrediction()
    private val selfPrediction = MotionPrediction()

    /**
     * Items block our crystals on the target or in a gap beside them, so any hit is taken, at Damage Sync's pace, as
     * the blast clears them.
     */
    var itemBlocked = false

    /** A block near the target is nearly mined out, which lowers the bar a hit must clear. */
    var mineActive = false

    /** Targets an arrow is dropping onto, by entity id, for Anti Quiver. */
    private val quivered = IntOpenHashSet()

    fun reset() {
        movedAt.clear()
        itemBlocked = false
        mineActive = false
        quivered.clear()
    }

    fun collectTargets(player: LocalPlayer) {
        targets.clear()
        friends.clear()
        quivered.clear()
        if (cfg.forceSuicide.value) {
            targets.add(player)
            return
        }
        val filter =
            TargetManager.Filter(
                range = cfg.targetRange.value,
                players = true,
                fakePlayers = true,
                ignoreCreative = true,
                minAgeTicks = if (cfg.assumeInvincibility.value && !selfRecent(player)) (cfg.timeout.value * TICKS_PER_SECOND).toInt() else 0,
            )
        TargetManager.queryAll(filter, targets)
        // A naked player with crystals in hand is still fighting: only the unarmed are let go.
        if (cfg.ignoreNakeds.value) targets.removeIf { it is Player && naked(it) && !holdsCrystals(it) }
        if (cfg.bosses.value) addBosses(player)
        for (target in targets) if (hypot(target.x - target.xo, target.z - target.zo) > MOVING_SPEED) movedAt[target.id] = player.tickCount
        if (movedAt.size > HIT_MEMORY) movedAt.entries.removeIf { player.tickCount - it.value > MOVING_MEMORY }
        val world = mc.level ?: return
        for (other in world.players()) {
            if (other !== player && FriendManager.isFriend(other.uuid) && other.distanceTo(player) <= cfg.targetRange.value) friends.add(other)
        }
        if (cfg.antiQuiver.value) for (target in targets) if (target is Player && arrowDropping(world, target)) quivered.add(target.id)
    }

    /** Bosses: the Ender Dragon, the Wither and the Warden in range, which the player filter leaves out. */
    private fun addBosses(player: LocalPlayer) {
        val rangeSq = (cfg.targetRange.value * cfg.targetRange.value).toDouble()
        for (entity in EntityTracker.living) {
            val boss = entity is EnderDragon || entity is WitherBoss || entity is Warden
            if (boss && entity.isAlive && entity.distanceToSqr(player) <= rangeSq) targets.add(entity)
        }
    }

    private fun naked(player: Player): Boolean = ARMOR_SLOTS.all { player.getItemBySlot(it).isEmpty }

    private fun holdsCrystals(player: Player): Boolean = player.mainHandItem.`is`(Items.END_CRYSTAL) || player.offhandItem.`is`(Items.END_CRYSTAL)

    /** Anti Quiver: an arrow over [target]'s head, close above and in line, the way one shot straight up comes back down. */
    private fun arrowDropping(
        world: Level,
        target: Player,
    ): Boolean {
        val eye = target.eyePosition
        val area = AABB(eye.x - QUIVER_REACH, eye.y, eye.z - QUIVER_REACH, eye.x + QUIVER_REACH, eye.y + QUIVER_HEIGHT, eye.z + QUIVER_REACH)
        return world.getEntitiesOfClass(Arrow::class.java, area) { hypot(it.x - eye.x, it.z - eye.z) < QUIVER_REACH }.isNotEmpty()
    }

    /** Anti Quiver: an arrow is on its way down onto [target], and any hit is worth throwing it off. */
    fun quivering(target: LivingEntity): Boolean = quivered.contains(target.id)

    private fun selfRecent(player: LocalPlayer): Boolean = cfg.assumeInvincibility.value && cfg.self.value && player.tickCount.toFloat() / TICKS_PER_SECOND < cfg.timeout.value

    fun invalid(
        player: LocalPlayer,
        entity: LivingEntity,
    ): Boolean {
        if (cfg.forceSuicide.value) return entity !== player
        if (!entity.isAlive || entity.isDeadOrDying || entity.isSpectator || entity === player) return true
        if (entity is Player && entity.isCreative) return true
        return entity.distanceTo(player) > cfg.targetRange.value || !targets.contains(entity)
    }

    fun boxOf(entity: LivingEntity): AABB {
        if (!cfg.extrapolation.value || entity === mc.player) return entity.boundingBox
        EntityTracker.predictInto(entity, cfg.extraTicks.value, prediction)
        return prediction.box(entity)
    }

    fun damageTo(
        pos: Vec3,
        target: LivingEntity,
        box: AABB,
    ): Float {
        if (!cfg.assumeBestArmor.value || target === mc.player) return DamageManager.crystalDamageAt(pos, target, box)
        // Vanilla's armor and protection reduction for full Protection IV netherite, whatever the target really wears.
        val raw = DamageManager.crystalRawAt(pos, target, box)
        val reduced = raw * (1f - min(MAX_ARMOR_POINTS, max(BEST_ARMOR / 5f, BEST_ARMOR - raw / (2f + BEST_TOUGHNESS / 4f))) / 25f)
        return reduced * (1f - BEST_PROTECTION / 25f)
    }

    fun healthOf(entity: LivingEntity): Float = entity.health + entity.absorptionAmount

    private fun facePlaceNow(target: LivingEntity): Boolean {
        if (!cfg.facePlace.value) return false
        if (healthOf(target) <= cfg.facePlaceHealth.value) return true
        // About to step through to the other dimension: whatever lands before they go is all there will be.
        if (target.level().getBlockState(target.blockPosition()).`is`(Blocks.NETHER_PORTAL)) return true
        if (cfg.shieldBreaker.value && target.itemBlockingWith != null) return true
        val threshold = cfg.facePlaceArmor.value
        if (threshold <= 0) return false
        for (slot in ARMOR_SLOTS) {
            val stack = target.getItemBySlot(slot)
            if (stack.isEmpty) return true
            if (stack.maxDamage > 0 && (stack.maxDamage - stack.damageValue) * 100 <= threshold * stack.maxDamage) return true
        }
        return false
    }

    /** The least a hit on [target] must deal; a nearly mined block lowers it, as the target is about to lose cover. */
    fun minimum(
        target: LivingEntity,
        breaking: Boolean,
    ): Float {
        if (itemBlocked || quivering(target)) return ITEM_BLOCK_MINIMUM
        if (facePlaceNow(target)) return FACE_PLACE_MINIMUM
        val configured =
            when {
                !mineActive -> if (breaking) cfg.minBreakDamage.value else cfg.minPlaceDamage.value
                cfg.mineAlways.value -> FACE_PLACE_MINIMUM
                breaking -> MINE_BREAK_MINIMUM
                else -> min(cfg.minPlaceDamage.value, MINE_PLACE_MINIMUM)
            }
        return min(configured, healthOf(target))
    }

    private fun holdsTotem(entity: LivingEntity): Boolean = entity.offhandItem.`is`(Items.TOTEM_OF_UNDYING) || entity.mainHandItem.`is`(Items.TOTEM_OF_UNDYING)

    /** A hit that kills outright: lethal, and no totem to pop. */
    private fun kills(
        target: LivingEntity,
        damage: Float,
    ): Boolean = damage >= healthOf(target) && !holdsTotem(target)

    /** Our own damage from a blast at [pos]; nothing while we are invincible after joining. */
    fun selfDamage(
        player: LocalPlayer,
        pos: Vec3,
        box: AABB,
    ): Float = if (cfg.forceSuicide.value || selfRecent(player)) 0f else damageTo(pos, player, box)

    /** Where we will be, for scoring placements, as targets are scored where they will be. */
    fun selfBox(player: LocalPlayer): AABB {
        if (!cfg.extrapolation.value) return player.boundingBox
        EntityTracker.predictInto(player, cfg.extraTicks.value, selfPrediction)
        return selfPrediction.box(player)
    }

    /** Whether a hit is refused: a kill is only refused for suicide, unless we hold a totem; anything else must be worth it. */
    fun rejects(
        player: LocalPlayer,
        self: Float,
        damage: Float,
        target: LivingEntity,
        placing: Boolean,
    ): Boolean {
        if (cfg.forceSuicide.value) return false
        val kill = kills(target, damage)
        if (cfg.antiSuicide.value && self >= healthOf(player) && !(kill && holdsTotem(player))) return true
        if (kill) return false
        if (placing && self > 0f && cfg.damageRatio.value > 0f && damage / self < cfg.damageRatio.value) return true
        val maxSelf =
            when {
                selfRecent(player) -> Float.MAX_VALUE
                placing -> cfg.maxSelfPlace.value
                else -> cfg.maxSelfHit.value
            }
        return damage < healthOf(target) && (damage < minimum(target, !placing) || self > maxSelf)
    }

    fun killsFriend(pos: Vec3): Boolean {
        if (!cfg.antiFriendKill.value) return false
        for (friend in friends) {
            if (damageTo(pos, friend, friend.boundingBox) >= healthOf(friend)) return true
        }
        return false
    }

    companion object {
        const val TICKS_PER_SECOND = 20f

        private const val FACE_PLACE_MINIMUM = 0.6f
        private const val ITEM_BLOCK_MINIMUM = 0.1f
        private const val MINE_PLACE_MINIMUM = 5f
        private const val MINE_BREAK_MINIMUM = 3f
        private const val MOVING_SPEED = 0.05
        const val MOVING_MEMORY = 10

        private const val MAX_ARMOR_POINTS = 20f
        private const val BEST_ARMOR = 20f
        private const val BEST_TOUGHNESS = 12f
        private const val BEST_PROTECTION = 16f

        const val HIT_MEMORY = 64

        /** How far off a target's eyes, sideways, an arrow still counts as dropping onto them. */
        private const val QUIVER_REACH = 0.5

        /** How far above their eyes such an arrow is looked for. */
        private const val QUIVER_HEIGHT = 4.0

        private val ARMOR_SLOTS = arrayOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
    }
}
