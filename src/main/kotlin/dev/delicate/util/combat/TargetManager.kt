package dev.delicate.util.combat

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.event.events.EntityDeathEvent
import dev.delicate.event.events.EntitySpawnEvent
import dev.delicate.friend.FriendManager
import dev.delicate.util.entity.BotDetector
import dev.delicate.util.entity.EntityTracker
import dev.delicate.util.entity.FakePlayerRegistry
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.Minecraft
import net.minecraft.util.Mth
import net.minecraft.world.entity.AgeableMob
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.NeutralMob
import net.minecraft.world.entity.OwnableEntity
import net.minecraft.world.entity.monster.Monster
import net.minecraft.world.entity.player.Player
import kotlin.math.abs
import kotlin.math.sqrt

object TargetManager : Resettable {
    private val mc
        get() = Minecraft.getInstance()

    /** Entities the server has said are dead (entity event 3), by id. */
    private val dead = HashMap<Int, LivingEntity>()

    /**
     * Players, by id, whose entity appeared close by while we were already in the world: a join, respawn or portal, all
     * of which leave them unhurtable until their game loads. Matched by instance, as [dead] is.
     */
    private val arrivals = HashMap<Int, LivingEntity>()

    fun init() {
        EventBus.on<EntityDeathEvent> { event ->
            dead.values.removeIf { it.isRemoved }
            dead[event.entity.id] = event.entity
        }

        EventBus.on<EntitySpawnEvent> { event ->
            val entity = event.entity as? Player ?: return@on
            val self = mc.player ?: return@on
            if (entity === self) return@on
            arrivals.values.removeIf { it.isRemoved }
            // When we join, respawn or change dimension the server sends everyone again, and none of them is fresh. A
            // player walking into tracking range appears far out.
            val arrived = self.tickCount >= SETTLE_TICKS && self.distanceToSqr(entity) <= ARRIVAL_RADIUS * ARRIVAL_RADIUS
            if (arrived) arrivals[entity.id] = entity else arrivals.remove(entity.id)
        }
    }

    private fun isDead(entity: LivingEntity): Boolean = dead[entity.id] === entity

    /** Arrived close by fewer than [ticks] ticks ago, so the server may not let them be hurt yet. */
    private fun fresh(
        entity: LivingEntity,
        ticks: Int,
    ): Boolean = entity.tickCount < ticks && arrivals[entity.id] === entity

    enum class Sort {
        DISTANCE,
        HEALTH,

        /** Closest to the crosshair. */
        ANGLE,

        SMART,
    }

    fun smartScore(
        player: Player,
        entity: LivingEntity,
    ): Double {
        val threat = player.lastHurtByMob === entity || (entity is Mob && entity.target === player)
        return entity.health + entity.absorptionAmount + 2.0 * sqrt(player.distanceToSqr(entity)) - if (threat) 8.0 else 0.0
    }

    /** How [entity] ranks as a target by [sort], lowest best; by distance it is the distance squared. */
    fun metric(
        player: Player,
        entity: LivingEntity,
        sort: Sort,
    ): Double = when (sort) {
        Sort.DISTANCE -> player.distanceToSqr(entity)
        Sort.HEALTH -> (entity.health + entity.absorptionAmount).toDouble()
        Sort.ANGLE -> angleTo(player, entity).toDouble()
        Sort.SMART -> smartScore(player, entity)
    }

    private val NAKED_SLOTS = arrayOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)

    data class Filter(
        val range: Float,
        val players: Boolean = true,
        val hostile: Boolean = false,
        val passive: Boolean = false,
        val fakePlayers: Boolean = false,
        val fov: Float = 360f,
        val sort: Sort = Sort.DISTANCE,
        /** Mobs that only fight back (endermen, piglins, wolves, bees). Follows [hostile] unless set. */
        val neutral: Boolean = hostile,
        /** Skip mobs someone has named with a name tag: usually a pet or a farm animal. */
        val ignoreNamed: Boolean = false,
        /** Skip tamed animals. */
        val ignoreTamed: Boolean = false,
        /** Skip players in creative mode, who cannot be hurt. */
        val ignoreCreative: Boolean = false,
        /** Skip entities that are invisible. */
        val ignoreInvisible: Boolean = false,
        /** Skip players wearing no armour at all: fresh spawns, rarely worth the crystals. */
        val ignoreNaked: Boolean = false,
        /** Skip players who joined, respawned or changed dimension fewer than this many ticks ago: the server cannot hurt them yet. */
        val minAgeTicks: Int = 0,
        /** How far a target out of sight may be; past it, only targets in plain view count. */
        val wallsRange: Float = Float.POSITIVE_INFINITY,
        /** Skip players holding up a shield. */
        val ignoreBlocking: Boolean = false,
    )

    private val predictBuffer = DoubleArray(3)

    fun typeOf(entity: LivingEntity): TargetType = when {
        FakePlayerRegistry.isFake(entity) -> TargetType.FAKE_PLAYER
        entity is Player -> TargetType.PLAYER
        entity is Monster -> TargetType.HOSTILE
        entity is AgeableMob -> TargetType.PASSIVE
        else -> TargetType.PASSIVE
    }

    fun query(
        filter: Filter,
        current: LivingEntity? = null,
        stickyMargin: Double = 0.0,
    ): LivingEntity? {
        val player = mc.player ?: return null

        val rangeSq = (filter.range * filter.range).toDouble()

        var best: LivingEntity? = null
        var bestMetric = Double.MAX_VALUE
        var currentMetric = Double.MAX_VALUE

        for (entity in EntityTracker.living) {
            if (entity === player) continue
            if (!eligible(player, entity, filter, rangeSq)) continue

            val metric = metric(player, entity, filter.sort)

            if (entity === current) currentMetric = metric

            if (metric < bestMetric) {
                bestMetric = metric
                best = entity
            }
        }

        if (best == null) return null
        if (current == null || currentMetric == Double.MAX_VALUE) return best
        if (best === current) return current

        val improvement =
            when (filter.sort) {
                Sort.DISTANCE -> sqrt(currentMetric) - sqrt(bestMetric)
                Sort.HEALTH, Sort.ANGLE, Sort.SMART -> currentMetric - bestMetric
            }

        return if (improvement > stickyMargin) best else current
    }

    /** The target the fight already has, when it passes [filter]; otherwise the best by [query]. */
    fun queryShared(
        filter: Filter,
        current: LivingEntity? = null,
        stickyMargin: Double = 0.0,
    ): LivingEntity? {
        val shared = CombatManager.getTarget()
        if (shared != null && shared.isAlive && accepts(shared, filter)) return shared
        return query(filter, current, stickyMargin)
    }

    fun queryAll(
        filter: Filter,
        out: MutableList<LivingEntity>,
    ) {
        out.clear()
        val player = mc.player ?: return
        val rangeSq = (filter.range * filter.range).toDouble()

        for (entity in EntityTracker.living) {
            if (entity === player) continue
            if (!eligible(player, entity, filter, rangeSq)) continue
            out.add(entity)
        }
    }

    /** Whether [entity] passes [filter] as a target right now: range, type, friends, bots, FOV. */
    fun accepts(
        entity: LivingEntity,
        filter: Filter,
    ): Boolean {
        val player = mc.player ?: return false
        if (entity === player) return false
        return eligible(player, entity, filter, (filter.range * filter.range).toDouble())
    }

    fun describe(
        entity: LivingEntity,
        ticksAhead: Int,
        out: TargetInfo,
    ) {
        val player = mc.player

        out.bind(entity)
        out.type = typeOf(entity)
        out.distance = if (player == null) 0.0 else sqrt(player.distanceToSqr(entity))
        out.health = entity.health
        out.absorption = entity.absorptionAmount
        out.armor = entity.armorValue
        out.isFriend = entity is Player && FriendManager.isFriend(entity.uuid)

        EntityTracker.predict(entity, ticksAhead, predictBuffer)
        out.predictedX = predictBuffer[0]
        out.predictedY = predictBuffer[1]
        out.predictedZ = predictBuffer[2]
    }

    private fun eligible(
        player: Player,
        entity: LivingEntity,
        filter: Filter,
        rangeSq: Double,
    ): Boolean {
        if (!entity.isAlive || isDead(entity)) return false
        if (player.distanceToSqr(entity) > rangeSq) return false
        if (!matchesType(entity, filter)) return false
        if (entity is Player && FriendManager.isFriend(entity.uuid)) return false
        if (filter.ignoreNamed && entity !is Player && entity.hasCustomName()) return false
        if (filter.ignoreTamed && entity is OwnableEntity && entity.ownerReference != null) return false
        if (filter.ignoreCreative && entity is Player && entity.isCreative) return false
        if (filter.ignoreInvisible && entity.isInvisible) return false
        if (filter.minAgeTicks > 0 && entity is Player && fresh(entity, filter.minAgeTicks)) return false
        if (filter.ignoreNaked && entity is Player && NAKED_SLOTS.all { entity.getItemBySlot(it).isEmpty }) return false
        if (filter.ignoreBlocking && entity is Player && entity.isBlocking) return false
        if (filter.wallsRange < filter.range && player.distanceToSqr(entity) > filter.wallsRange * filter.wallsRange && !player.hasLineOfSight(entity)) return false
        // AntiBot publishes its verdict here so every targeting module inherits it at once.
        if (entity is Player && BotDetector.isBot(entity)) return false
        if (!isInFov(player, entity, filter.fov)) return false
        return true
    }

    private fun matchesType(
        entity: LivingEntity,
        filter: Filter,
    ): Boolean = if (entity is NeutralMob && entity !is Player) {
        filter.neutral
    } else {
        when (typeOf(entity)) {
            TargetType.FAKE_PLAYER -> filter.fakePlayers
            TargetType.PLAYER -> filter.players && !(entity as Player).isSpectator
            TargetType.HOSTILE -> filter.hostile
            TargetType.PASSIVE -> filter.passive
        }
    }

    /** Degrees between where the player looks and the entity, both axes. */
    private fun angleTo(
        player: Player,
        entity: LivingEntity,
    ): Float {
        val yaw = abs(Mth.wrapDegrees(player.yRot - RotationUtil.yawTo(player.x, player.z, entity.x, entity.z)))
        val dy = entity.y + entity.bbHeight * 0.5 - player.eyeY
        val flat = sqrt(player.distanceToSqr(entity.x, player.eyeY, entity.z))
        val pitchTo = -Math.toDegrees(kotlin.math.atan2(dy, flat)).toFloat()
        return yaw + abs(player.xRot - pitchTo)
    }

    private fun isInFov(
        player: Player,
        entity: LivingEntity,
        fov: Float,
    ): Boolean {
        if (fov >= 360f) return true

        val yawTo = RotationUtil.yawTo(player.x, player.z, entity.x, entity.z)
        return abs(Mth.wrapDegrees(player.yRot - yawTo)) <= (fov / 2f)
    }

    override fun onReset(reason: ResetReason) {
        dead.clear()
        arrivals.clear()
    }

    /** Ticks we have to be in the world before a player appearing near us counts as having just arrived. */
    private const val SETTLE_TICKS = 40

    /** Closer than this when they appear, a player came by join, respawn or portal rather than walking in. */
    private const val ARRIVAL_RADIUS = 32.0
}
