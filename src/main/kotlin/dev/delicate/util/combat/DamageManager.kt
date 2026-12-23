package dev.delicate.util.combat

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import dev.delicate.event.events.BlockUpdateEvent
import dev.delicate.event.events.ChunkLoadEvent
import dev.delicate.util.entity.FakePlayerRegistry
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.Registries
import net.minecraft.util.Mth
import net.minecraft.world.Difficulty
import net.minecraft.world.damagesource.CombatRules
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.AttributeModifier
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.Enchantment
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object DamageManager : Resettable {
    private val mc
        get() = Minecraft.getInstance()

    private const val CRYSTAL_POWER = 6f
    private const val CRYSTAL_RADIUS = CRYSTAL_POWER * 2f

    /** Blast resistance below this counts as destructible terrain. */
    private const val TERRAIN_RESISTANCE = 600f

    private const val MAX_TERRAIN_SKIPS = 8

    private const val TERRAIN_STEP = 0.05

    private const val VIRTUAL_END_EPSILON = 1.0e-6

    private const val ANCHOR_POWER = 5f
    private const val ANCHOR_RADIUS = ANCHOR_POWER * 2f

    /** Strength adds 3 attack damage a level; Weakness takes 4 away. */
    private const val STRENGTH_PER_LEVEL = 3.0
    private const val WEAKNESS_PER_LEVEL = 4.0

    /** A bed's blast is power 5, like an anchor's (BedBlock.useWithoutItem). */
    private const val BED_POWER = 5f
    private const val BED_RADIUS = BED_POWER * 2f

    /** Per-tick memo of explosion damage. */
    private class CachedDamage {
        var x = 0.0
        var y = 0.0
        var z = 0.0
        var targetId = 0
        var minX = 0.0
        var minY = 0.0
        var minZ = 0.0
        var maxY = 0.0
        var ignoreTerrain = false
        var radius = 0f
        var damage = 0f
        var exposure = 0f
        var removed = Long.MIN_VALUE

        fun matches(
            pos: Vec3,
            target: LivingEntity,
            box: AABB,
            ignoreTerrain: Boolean,
            radius: Float,
            removed: Long,
        ): Boolean = this.removed == removed &&
            x == pos.x &&
            y == pos.y &&
            z == pos.z &&
            targetId == target.id &&
            minX == box.minX &&
            minY == box.minY &&
            minZ == box.minZ &&
            maxY == box.maxY &&
            this.ignoreTerrain == ignoreTerrain &&
            this.radius == radius

        fun set(
            pos: Vec3,
            target: LivingEntity,
            box: AABB,
            ignoreTerrain: Boolean,
            radius: Float,
            damage: Float,
            exposure: Float,
            removed: Long,
        ) {
            this.exposure = exposure
            this.removed = removed
            x = pos.x
            y = pos.y
            z = pos.z
            targetId = target.id
            minX = box.minX
            minY = box.minY
            minZ = box.minZ
            maxY = box.maxY
            this.ignoreTerrain = ignoreTerrain
            this.radius = radius
            this.damage = damage
        }
    }

    private val damageCache = Long2ObjectOpenHashMap<CachedDamage>()
    private var cacheRevision = -1L
    private var tickCounter = 0L

    /** Bumped whenever the blocks a blast could see may have changed; cached results older than it are dropped. */
    var revision = 0L
        private set

    fun init() {
        BlastGrid.init()
        EventBus.on<BlockUpdateEvent> { invalidate() }
        EventBus.on<ChunkLoadEvent> { invalidate() }
    }

    fun invalidate() {
        revision++
    }

    fun tick() {
        tickCounter++
        val safety = tickCounter % SAFETY_REFRESH_TICKS == 0L
        if (safety) invalidate()
        BlastGrid.refresh(force = safety)
    }

    private fun cacheKey(
        pos: Vec3,
        target: LivingEntity,
        box: AABB,
        ignoreTerrain: Boolean,
        radius: Float,
    ): Long {
        var h = (pos.x * 16.0).toLong() and 0x1FFFFF
        h = h * 31 + ((pos.y * 16.0).toLong() and 0x1FFFFF)
        h = h * 31 + ((pos.z * 16.0).toLong() and 0x1FFFFF)
        h = h * 31 + target.id
        h = h * 31 + ((box.minX * 8.0).toLong() and 0xFFFF)
        h = h * 31 + ((box.minY * 8.0).toLong() and 0xFFFF)
        h = h * 31 + ((box.minZ * 8.0).toLong() and 0xFFFF)
        h = h * 31 + (radius * 4f).toLong()
        return if (ignoreTerrain) h * 2 + 1 else h * 2
    }

    fun calculateCrystalDamage(
        crystalPos: Vec3,
        target: LivingEntity,
        ignoreTerrain: Boolean = false,
    ): Float = crystalDamageAt(crystalPos, target, target.boundingBox, ignoreTerrain)

    fun calculateAnchorDamage(
        anchorPos: Vec3,
        target: LivingEntity,
        ignoreTerrain: Boolean = false,
    ): Float = anchorDamageAt(anchorPos, target, target.boundingBox, ignoreTerrain)

    fun crystalDamageAt(
        crystalPos: Vec3,
        target: LivingEntity,
        box: AABB,
        ignoreTerrain: Boolean = false,
        removed: BlockPos? = null,
    ): Float = explosionDamageAt(crystalPos, target, box, ignoreTerrain, CRYSTAL_RADIUS, removed)

    /** A crystal's blast on [target] before armour, resistance and protection. */
    fun crystalRawAt(
        crystalPos: Vec3,
        target: LivingEntity,
        box: AABB,
        ignoreTerrain: Boolean = false,
        removed: BlockPos? = null,
    ): Float = explosionRawAt(crystalPos, target, box, ignoreTerrain, CRYSTAL_RADIUS, removed)

    /** A crystal's blast as it would be once [removed] (the block the crystal would stand in) is mined out. */
    fun crystalDamageWithout(
        crystalPos: Vec3,
        target: LivingEntity,
        box: AABB,
        removed: BlockPos,
    ): Float = explosionDamageAt(crystalPos, target, box, false, CRYSTAL_RADIUS, removed)

    /** Whether no blast can hurt [target]. */
    private fun cannotBeHurt(target: LivingEntity): Boolean = target.isInvulnerable || (target is Player && target.abilities.invulnerable)

    /** Blocks the exposure rays pass through as if they were air. */
    private val ignored = LongOpenHashSet()

    fun setIgnoredBlocks(blocks: Collection<BlockPos>) {
        if (blocks.size == ignored.size && blocks.all { ignored.contains(it.asLong()) }) return
        ignored.clear()
        for (pos in blocks) ignored.add(pos.asLong())
        invalidate()
    }

    /** Blocks counted as solid by the exposure rays though the world does not have them yet. */
    private val virtualSolids = ArrayList<AABB>(4)

    /** Any explosion's blast on [target] before its defences. */
    fun explosionRawAt(
        center: Vec3,
        target: LivingEntity,
        box: AABB,
        power: Float,
    ): Float = explosionRawAt(center, target, box, false, power * 2f, null)

    /**
     * What [raw] damage leaves after [target]'s armour, resistance and protection, the order
     * `LivingEntity.actuallyHurt` applies them in.
     */
    fun afterDefenses(
        target: LivingEntity,
        raw: Float,
    ): Float {
        if (raw <= 0f) return 0f
        var damage = applyArmorReduction(target, raw)
        damage = applyResistanceReduction(target, damage)
        damage = applyProtection(target, damage)
        return max(damage, 0f)
    }

    /** What a [raw] hit (a swing or a spear, not a blast) leaves after [target]'s armour, resistance and Protection. */
    fun afterHitDefenses(
        target: LivingEntity,
        raw: Float,
    ): Float {
        if (raw <= 0f) return 0f
        var damage = applyArmorReduction(target, raw)
        damage = applyResistanceReduction(target, damage)
        damage = applyProtection(target, damage, blast = false)
        return max(damage, 0f)
    }

    /** A bed's blast: power 5, the same as an anchor, measured at the head block. */
    fun bedDamageAt(
        bedPos: Vec3,
        target: LivingEntity,
        ignoreTerrain: Boolean = false,
        box: AABB = target.boundingBox,
    ): Float = explosionDamageAt(bedPos, target, box, ignoreTerrain, BED_RADIUS, BlockPos.containing(bedPos))

    /** Traces the anchor's own block as air; vanilla removes it before exploding. */
    fun anchorDamageAt(
        anchorPos: Vec3,
        target: LivingEntity,
        box: AABB,
        ignoreTerrain: Boolean = false,
    ): Float = explosionDamageAt(anchorPos, target, box, ignoreTerrain, ANCHOR_RADIUS, BlockPos.containing(anchorPos))

    private fun explosionDamageAt(
        crystalPos: Vec3,
        target: LivingEntity,
        box: AABB,
        ignoreTerrain: Boolean,
        radius: Float,
        removedBlock: BlockPos? = null,
    ): Float {
        if (cannotBeHurt(target)) return 0f
        return afterDefenses(target, explosionRawAt(crystalPos, target, box, ignoreTerrain, radius, removedBlock))
    }

    /** The blast after distance, exposure and difficulty; cached per tick. */
    private fun explosionRawAt(
        crystalPos: Vec3,
        target: LivingEntity,
        box: AABB,
        ignoreTerrain: Boolean,
        radius: Float,
        removedBlock: BlockPos?,
    ): Float {
        if (cannotBeHurt(target)) return 0f
        return afterShield(target, crystalPos, cachedRaw(crystalPos, target, box, ignoreTerrain, radius, removedBlock).damage)
    }

    /** What a raised shield leaves of a blast from [center], by `LivingEntity.applyItemBlocking`: nothing, within its angle. */
    private fun afterShield(
        target: LivingEntity,
        center: Vec3,
        raw: Float,
    ): Float {
        if (raw <= 0f) return raw
        val shield = target.itemBlockingWith ?: return raw
        val blocks = shield.get(DataComponents.BLOCKS_ATTACKS) ?: return raw
        val source = (mc.level ?: return raw).damageSources().explosion(null, null)
        if (blocks.bypassedBy().map { it.contains(source.typeHolder()) }.orElse(false)) return raw
        val view = Entity.calculateViewVector(0f, target.yHeadRot)
        val toward = Vec3(center.x - target.x, 0.0, center.z - target.z).normalize()
        val angle = acos((toward.x * view.x + toward.y * view.y + toward.z * view.z).coerceIn(-1.0, 1.0))
        return raw - blocks.resolveBlockedDamage(source, raw, angle).orElse(0f)
    }

    private fun cachedRaw(
        crystalPos: Vec3,
        target: LivingEntity,
        box: AABB,
        ignoreTerrain: Boolean,
        radius: Float,
        removedBlock: BlockPos?,
    ): CachedDamage {
        if (cacheRevision != revision || damageCache.size > CACHE_LIMIT) {
            cacheRevision = revision
            damageCache.clear()
        }

        val removed = removedBlock?.asLong() ?: Long.MIN_VALUE
        val key = cacheKey(crystalPos, target, box, ignoreTerrain, radius) xor (removed * REMOVED_MIX)
        val cached = damageCache.get(key)
        if (cached != null && cached.matches(crystalPos, target, box, ignoreTerrain, radius, removed)) return cached

        val (damage, exposure) = computeRawDamage(crystalPos, box, ignoreTerrain, radius, removedBlock)
        val entry = cached ?: CachedDamage().also { damageCache.put(key, it) }
        entry.set(crystalPos, target, box, ignoreTerrain, radius, damage, exposure, removed)
        return entry
    }

    private fun computeRawDamage(
        crystalPos: Vec3,
        box: AABB,
        ignoreTerrain: Boolean,
        radius: Float,
        removedBlock: BlockPos?,
    ): Pair<Float, Float> {
        val world = mc.level ?: return 0f to 0f

        val targetPos = Vec3(box.center.x, box.minY, box.center.z)

        val distance = crystalPos.distanceTo(targetPos) / radius

        if (distance > 1.0) return 0f to 0f

        val exposure = getExposure(crystalPos, box, ignoreTerrain, removedBlock)
        val impact = (1.0 - distance) * exposure

        val damage = (
            (impact * impact + impact) / 2.0 * 7.0 * radius + 1.0
            ).toFloat()

        return applyDifficultyScaling(damage, world) to exposure
    }

    private var blastProtEntry: Holder<Enchantment>? = null
    private var protectionEntry: Holder<Enchantment>? = null
    private var enchantsResolved = false

    private fun resolveEnchantments(world: Level) {
        if (enchantsResolved) return
        enchantsResolved = true

        val _ = runCatching {
            val registry = world.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
            blastProtEntry = registry.get(Enchantments.BLAST_PROTECTION).orElse(null)
            protectionEntry = registry.get(Enchantments.PROTECTION).orElse(null)
        }
    }

    /** Treat other players' armour that shows no enchantments as crystal PvP gear. */
    @Volatile var assumeBestArmor = false

    /** Vanilla reduces by a single protection total, not by each enchantment in turn; Blast Protection only for a [blast]. */
    private fun applyProtection(
        entity: LivingEntity,
        damage: Float,
        blast: Boolean = true,
    ): Float {
        val world = mc.level ?: return damage
        resolveEnchantments(world)

        val blastProt = blastProtEntry.takeIf { blast }
        val protection = protectionEntry
        val assume = assumeBestArmor && entity !== mc.player

        var points = 0f
        for (slot in ARMOR_SLOTS) {
            val piece = entity.getItemBySlot(slot)
            if (piece.isEmpty) continue

            if (assume && !piece.isEnchanted) {
                points +=
                    when {
                        slot != EquipmentSlot.LEGS -> ASSUMED_PROTECTION_POINTS
                        blast -> ASSUMED_BLAST_POINTS
                        else -> 0f
                    }
                continue
            }

            if (blastProt != null) points += EnchantmentHelper.getItemEnchantmentLevel(blastProt, piece) * 2f
            if (protection != null) points += EnchantmentHelper.getItemEnchantmentLevel(protection, piece).toFloat()
        }

        if (points <= 0f) return damage

        return CombatRules.getDamageAfterMagicAbsorb(damage, points)
    }

    /** Protection IV: one point a level. Blast Protection IV against explosions: two a level. */
    private const val ASSUMED_PROTECTION_POINTS = 4f
    private const val ASSUMED_BLAST_POINTS = 8f

    private const val CACHE_LIMIT = 8192
    private const val REMOVED_MIX = -7046029254386353131L
    private const val SAFETY_REFRESH_TICKS = 20L

    private val ARMOR_SLOTS =
        arrayOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)

    override fun onReset(reason: ResetReason) {
        damageCache.clear()
        ignored.clear()
        virtualSolids.clear()
        cacheRevision = -1L
        revision++
        blastProtEntry = null
        protectionEntry = null
        enchantsResolved = false
    }

    private fun applyArmorReduction(entity: LivingEntity, damage: Float): Float {
        val armor = entity.armorValue.toFloat()
        val toughness = entity.getAttributeValue(Attributes.ARMOR_TOUGHNESS).toFloat()

        val reduction = max(
            armor / 5f,
            armor - damage / (2f + toughness / 4f),
        )

        return damage * (1f - reduction.coerceAtMost(20f) / 25f)
    }

    private fun applyResistanceReduction(entity: LivingEntity, damage: Float): Float {
        if (!entity.hasEffect(MobEffects.RESISTANCE)) return damage

        val amplifier = entity.getEffect(MobEffects.RESISTANCE)?.amplifier ?: 0
        val multiplier = 1f - ((amplifier + 1) * 0.2f)
        return damage * multiplier
    }

    /** Peaceful spares players, but with a FakePlayer out it scales as Normal, so the dummy can still be hurt. */
    private fun applyDifficultyScaling(damage: Float, world: Level): Float = when (world.difficulty) {
        Difficulty.PEACEFUL -> if (FakePlayerRegistry.isEmpty) 0f else damage
        Difficulty.EASY -> min(damage / 2f + 1f, damage)
        Difficulty.HARD -> damage * 1.5f
        else -> damage
    }

    fun getExposure(
        source: Vec3,
        box: AABB,
        ignoreTerrain: Boolean = false,
        removedBlock: BlockPos? = null,
    ): Float {
        val sizeX = 1.0 / ((box.maxX - box.minX) * 2.0 + 1.0)
        val sizeY = 1.0 / ((box.maxY - box.minY) * 2.0 + 1.0)
        val sizeZ = 1.0 / ((box.maxZ - box.minZ) * 2.0 + 1.0)

        if (sizeX < 0.0 || sizeY < 0.0 || sizeZ < 0.0) return 0f

        val offsetX = (1.0 - Math.floor(1.0 / sizeX) * sizeX) / 2.0
        val offsetZ = (1.0 - Math.floor(1.0 / sizeZ) * sizeZ) / 2.0

        var hits = 0
        var total = 0

        var x = 0.0
        while (x <= 1.0) {
            var y = 0.0
            while (y <= 1.0) {
                var z = 0.0
                while (z <= 1.0) {
                    val sample = Vec3(
                        Mth.lerp(x, box.minX, box.maxX) + offsetX,
                        Mth.lerp(y, box.minY, box.maxY),
                        Mth.lerp(z, box.minZ, box.maxZ) + offsetZ,
                    )

                    if (unobstructed(sample, source, ignoreTerrain, removedBlock)) hits++
                    total++

                    z += sizeZ
                }
                y += sizeY
            }
            x += sizeX
        }

        if (total == 0) return 0f
        return hits.toFloat() / total.toFloat()
    }

    /** One exposure ray as `ServerExplosion.getSeenPercent` casts it. */
    private fun unobstructed(
        from: Vec3,
        to: Vec3,
        ignoreTerrain: Boolean,
        removedBlock: BlockPos?,
    ): Boolean {
        val world = mc.level ?: return false
        val player = mc.player ?: return false

        for (i in virtualSolids.indices) {
            val hit = virtualSolids[i].clip(from, to)
            if (hit.isPresent && hit.get().distanceToSqr(to) > VIRTUAL_END_EPSILON) return false
        }

        val removed = removedBlock?.asLong() ?: Long.MIN_VALUE
        when (BlastGrid.trace(from.x, from.y, from.z, to.x, to.y, to.z, ignoreTerrain, removed, ignored)) {
            BlastGrid.CLEAR -> return true
            BlastGrid.BLOCKED -> return false
        }

        var start = from
        repeat(MAX_TERRAIN_SKIPS) {
            val result = world.clip(ClipContext(start, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
            if (result.type == HitResult.Type.MISS) return true

            // The mined-out block is air for this ray, but whatever lies past it still counts.
            if (result.blockPos != removedBlock && !ignored.contains(result.blockPos.asLong())) {
                if (!ignoreTerrain) return false
                val state = world.getBlockState(result.blockPos)
                if (state.block.explosionResistance >= TERRAIN_RESISTANCE) return false
            }

            // Carry on from where the ray leaves the skipped block, even when it started inside it.
            val direction = to.subtract(start)
            val length = direction.length()
            if (length < 1.0e-6) return true
            val exit = AABB(result.blockPos).clip(to, start).orElse(null) ?: return true
            start = exit.add(direction.scale(TERRAIN_STEP / length))
        }

        return false
    }

    /** A melee hit of [raw] after the target's armour and resistance. */
    fun meleeDamage(
        target: LivingEntity,
        raw: Float,
    ): Float = applyResistanceReduction(target, applyArmorReduction(target, raw))

    /**
     * What a swing with [stack] deals before defences, counting Strength, Weakness and the stack's flat bonus. Above
     * zero means a punch breaks an end crystal.
     */
    fun attackDamage(
        player: LivingEntity,
        stack: ItemStack,
    ): Double {
        var damage = player.getAttributeBaseValue(Attributes.ATTACK_DAMAGE)
        player.getEffect(MobEffects.STRENGTH)?.let { damage += STRENGTH_PER_LEVEL * (it.amplifier + 1) }
        player.getEffect(MobEffects.WEAKNESS)?.let { damage -= WEAKNESS_PER_LEVEL * (it.amplifier + 1) }
        if (!stack.isEmpty) {
            stack.forEachModifier(EquipmentSlot.MAINHAND) { attribute, modifier ->
                if (attribute.value() == Attributes.ATTACK_DAMAGE.value() && modifier.operation() == AttributeModifier.Operation.ADD_VALUE) {
                    damage += modifier.amount()
                }
            }
        }
        return damage.coerceAtLeast(0.0)
    }

    /**
     * An anchor's blast on [target] as if a solid block stood at [shield], for choosing where a shield cuts it most.
     * Never cached.
     */
    fun anchorDamageWithShield(
        anchorPos: Vec3,
        target: LivingEntity,
        shield: BlockPos,
    ): Float {
        if (cannotBeHurt(target)) return 0f
        virtualSolids.add(AABB(shield))
        try {
            val raw = computeRawDamage(anchorPos, target.boundingBox, false, ANCHOR_RADIUS, BlockPos.containing(anchorPos)).first
            return afterDefenses(target, afterShield(target, anchorPos, raw))
        } finally {
            virtualSolids.removeAt(virtualSolids.size - 1)
        }
    }

    /**
     * Runs [action] with [pos] counted as a solid block in every exposure, as a block about to be placed there will be.
     */
    fun <T> withVirtualSolid(
        pos: BlockPos,
        action: () -> T,
    ): T {
        virtualSolids.add(AABB(pos))
        try {
            return action()
        } finally {
            virtualSolids.removeAt(virtualSolids.size - 1)
        }
    }

    fun willKill(entity: LivingEntity, damage: Float): Boolean = (entity.health + entity.absorptionAmount) <= damage

    fun isSafe(selfDamage: Float, maxSelf: Float): Boolean = selfDamage <= maxSelf

    fun canPlaceCrystal(world: Level, pos: BlockPos): Boolean {
        val state = world.getBlockState(pos)

        if (!isCrystalBase(state)) return false
        if (!world.isEmptyBlock(pos.above())) return false

        val above = pos.above()
        return world.getEntities(null, AABB(above).expandTowards(0.0, 1.0, 0.0)).none()
    }

    private fun isCrystalBase(state: BlockState): Boolean = state.`is`(Blocks.OBSIDIAN) || state.`is`(Blocks.BEDROCK)
}
