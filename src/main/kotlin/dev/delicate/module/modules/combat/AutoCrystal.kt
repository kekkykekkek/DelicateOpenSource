package dev.delicate.module.modules.combat

import dev.delicate.event.EventBus
import dev.delicate.event.ResetReason
import dev.delicate.event.events.EntitySpawnEvent
import dev.delicate.event.events.PacketReceiveEvent
import dev.delicate.event.events.PacketSendEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderHudEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.player.AutoXP
import dev.delicate.module.modules.world.SpeedMine
import dev.delicate.render.RenderPhase
import dev.delicate.util.ServerStats
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.anticheat.NcpModel
import dev.delicate.util.anticheat.PacketLedger
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.CombatManager
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.combat.crystal.CrystalCev
import dev.delicate.util.combat.crystal.CrystalGeometry
import dev.delicate.util.combat.crystal.CrystalHighlights
import dev.delicate.util.combat.crystal.CrystalScoring
import dev.delicate.util.combat.crystal.CrystalScoring.Companion.HIT_MEMORY
import dev.delicate.util.combat.crystal.CrystalScoring.Companion.TICKS_PER_SECOND
import dev.delicate.util.combat.crystal.CrystalSettings
import dev.delicate.util.combat.crystal.CrystalSettings.Companion.SILENT_ALTERNATIVE
import dev.delicate.util.combat.crystal.CrystalSettings.Companion.SWAP_NORMAL
import dev.delicate.util.combat.crystal.CrystalSettings.Companion.SWAP_SILENT
import dev.delicate.util.combat.crystal.CrystalSpots
import dev.delicate.util.combat.crystal.CrystalSpots.Spot
import dev.delicate.util.combat.crystal.CrystalSpots.SpotKind
import dev.delicate.util.combat.crystal.CrystalSuicide
import dev.delicate.util.combat.crystal.CrystalTracker
import dev.delicate.util.combat.crystal.FloorDig
import dev.delicate.util.entity.FakePlayerRegistry
import dev.delicate.util.input.Keys
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.max

class AutoCrystal :
    Module(
        name = "AutoCrystal",
        description = "Crystal aura: best-damage placing, instant and sequential breaking, face place, base place",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    val cfg = CrystalSettings(this)

    private var currentTarget: LivingEntity? = null
    private var bestSpot: Spot? = null
    private var bestDamage = 0f

    private val highlights = CrystalHighlights()
    private val digging = ArrayList<BlockPos>()
    private val nearlyMined = ArrayList<BlockPos>()

    /** Blocks our STOP has already broken on the server: air to anything sent now, while we still see them. */
    private val stopped = ArrayList<BlockPos>()
    private val stoppedKeys = LongOpenHashSet()

    /** Blocks about to go, nearly mined or stopped: no base for a crystal, which would be left with nothing to stand on. */
    private val minedKeys = LongOpenHashSet()
    private val placeIgnored = ArrayList<BlockPos>()
    private val spawnTimes = ArrayDeque<Long>()

    /** When each of our crystals still on its way went out: only these can hold the ids past the newest one seen. */
    private val placedAt = ArrayDeque<Long>()
    private val hitTimes = HashMap<Int, Long>()
    private val crystalSpawns = HashMap<Int, Long>()
    private val scoring = CrystalScoring(cfg)
    private val spots = CrystalSpots(cfg, scoring, minedKeys, stoppedKeys, hitTimes)
    private val floorDig = FloorDig(cfg)
    private var lastWorld: Level? = null
    private val cev = CrystalCev(cfg, scoring)
    private var cevPlan: CrystalCev.Plan? = null

    /** When the last Cev crystal went out: it takes a round trip to show up, and a second click before then is refused. */
    private var cevCrystalAt = 0L

    /** The base of the crystal hit this tick: without Sequential, only it is placed on again in the same tick. */
    private var brokenBase: BlockPos? = null
    private var lastSequential = 0L
    private var sequentialTick = Int.MIN_VALUE

    private var lastPlace = 0L
    private var lastBreak = 0L
    private var lastBase = 0L

    /** The base spot Base Place wanted last, and when: a new one waits a tick before its obsidian goes down. */
    private var baseWanted: BlockPos? = null
    private var baseWantedTick = 0
    private var lastSwap = 0L
    private var lastSlotChange = 0L
    private var lastSlot = -1
    private var lastHitId = -1
    private var hitAttempts = 0
    private var hitStreakStart = 0L
    private var resyncUntil = 0L
    private var lastBrokenBlock: BlockPos? = null
    private var newestEntityId = -1
    private var swappedFrom = -1
    private var skipTick = Int.MIN_VALUE
    private var yielding = false

    val hudTarget: LivingEntity? get() = currentTarget

    /** A crystal to place now: SpearGun steps aside for it on foot. */
    fun hasShot(): Boolean = enabled && !yielding && (bestSpot != null || cevPlan != null)
    val hudDamage: Float get() = bestDamage

    /**
     * Whether Cev Break has [target], in a hole with no side to city. The hole decides it rather than this tick's
     * damage, which drops out briefly as each dig ends.
     */
    fun cevHolds(target: LivingEntity): Boolean {
        if (!enabled || yielding || !cfg.cev.value || !cfg.place.value || target !in scoring.targets) return false
        if (ModuleManager.get<SpeedMine>()?.acceptsRequests() != true) return false
        return mc.level?.let { cev.holds(it, target) } == true
    }

    /** Our own crystals seen spawning in the last second. */
    fun placesPerSecond(): Int = spawnTimes.size

    override val info: String?
        get() {
            val target = currentTarget ?: return null
            return "%s, %.1f, %d".format(target.name.string, bestDamage, spawnTimes.size)
        }

    override fun onEnable() {
        resetState()

        onEvent<PreTickEvent>(EventBus.Priority.LOW) { tick() }

        onEvent<EntitySpawnEvent> { event ->
            val entity = event.entity
            if (!FakePlayerRegistry.isFake(entity) && entity.id > newestEntityId) newestEntityId = entity.id
            if (entity is EndCrystal) onCrystalSpawn(entity)
        }

        onEvent<PacketReceiveEvent> { event ->
            if (event.packet is ClientboundPlayerCombatKillPacket) cfg.forceSuicide.value = false
        }

        // Anyone's START moves the server's one dig: Dig Floor's starts over.
        onEvent<PacketSendEvent> { event ->
            val packet = event.packet as? ServerboundPlayerActionPacket ?: return@onEvent
            if (packet.action == ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK) floorDig.onStart(packet.pos)
        }

        onEvent<RenderHudEvent> { event ->
            if (cfg.draw.value && cfg.showDamage.value) highlights.drawDamage(event, cfg.textScale.value, cfg.textColor.value, cfg.fade.value, cfg.fadeTime.value)
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN) return@onEvent
            if (cfg.drawPath.value && cfg.extrapolation.value) highlights.drawPath(event, currentTarget, cfg.extraTicks.value, cfg.outlineColor.value, cfg.lineWidth.value)
            if (cfg.draw.value) highlights.drawBoxes(event, cfg.fillColor.value, cfg.outlineColor.value, cfg.lineWidth.value, cfg.fade.value, cfg.fadeTime.value)
        }
    }

    override fun onDisable() {
        mc.player?.let {
            floorDig.stop(it)
            swapBackNow(it)
        }
        DamageManager.setIgnoredBlocks(emptyList())
        resetState()
    }

    /** A new world, respawn or disconnect: Dig Floor's block, its dig and the tool held for it go with the rest of the old state. */
    override fun onReset(reason: ResetReason) = resetState()

    private fun resetState() {
        floorDig.reset()
        currentTarget = null
        bestSpot = null
        bestDamage = 0f
        cevPlan = null
        highlights.clear()
        spawnTimes.clear()
        placedAt.clear()
        hitTimes.clear()
        crystalSpawns.clear()
        nearlyMined.clear()
        stopped.clear()
        stoppedKeys.clear()
        minedKeys.clear()
        placeIgnored.clear()
        scoring.reset()
        yielding = false
        brokenBase = null
        baseWanted = null
        sequentialTick = Int.MIN_VALUE
        lastHitId = -1
        hitAttempts = 0
        resyncUntil = 0L
        skipTick = Int.MIN_VALUE
        lastBrokenBlock = null
    }

    private fun tick() {
        val player = mc.player ?: return
        val world = mc.level ?: return
        val now = System.currentTimeMillis()
        // A new world is seen here a tick before the reset comes: nothing aimed at the old one may act in it.
        if (world !== lastWorld) {
            if (lastWorld != null) resetState()
            lastWorld = world
        }

        if (player.inventory.selectedSlot != lastSlot) {
            lastSlot = player.inventory.selectedSlot
            lastSlotChange = now
        }
        pruneSpawnTimes(now)
        brokenBase = null
        if (cfg.forceSuicide.value && cfg.noArmor.value) CrystalSuicide.dropArmor(player)

        scoring.collectTargets(player)
        if (currentTarget?.let { scoring.invalid(player, it) } != false) currentTarget = scoring.targets.minByOrNull { player.distanceToSqr(it) }

        if (paused(player)) {
            bestSpot = null
            floorDig.stop(player)
            standDown(player)
            return
        }

        applyMineIgnore()
        val target = currentTarget
        if (target == null) {
            bestSpot = null
            bestDamage = 0f
            floorDig.stop(player)
            standDown(player)
            return
        }

        scoring.itemBlocked = obsidianStackOn(world, target) || spots.dropInGap(world, target)
        spots.gatherBlockers(player, world)
        bestSpot = if (cfg.place.value) spots.search(player, world, bestSpot) else null
        bestDamage = bestSpot?.damage ?: 0f
        bestSpot?.let { currentTarget = it.target }
        // Dig Floor: on plain ground the only bases are by their legs; a floor block mined out beside them takes one at their feet.
        if (cfg.place.value) floorDig.tick(player, world, target, bestSpot) { spots.evaluate(player, world, it, true) } else floorDig.stop(player)
        cevPlan =
            if (cfg.cev.value && cfg.place.value && ModuleManager.get<SpeedMine>()?.acceptsRequests() == true) {
                cev.plan(player, world)?.takeIf { it.damage >= bestDamage }
            } else {
                null
            }
        cevPlan?.let {
            currentTarget = it.target
            bestDamage = it.damage
        }
        CombatManager.update(currentTarget)

        yielding = anchorAuraBetter()
        if (yielding) {
            floorDig.stop(player)
            standDown(player)
            return
        }

        scoreForBreaking()
        val broke = cfg.breakCrystals.value && breakPass(player, world, now)
        scoreForPlacing()
        if (cfg.place.value && !(broke && AntiCheatConfig.singleActionPerTick)) {
            val plan = cevPlan
            if (plan == null || !cevPass(player, world, plan, now)) placePass(player, world, now, afterBreak = broke)
        }
        if (bestSpot == null && cevPlan == null && !broke) standDown(player)
    }

    private fun standDown(player: LocalPlayer) {
        RotationManager.withdraw(this)
        swapBackNow(player)
    }

    /** AnchorAura goes first while its best hit beats ours. */
    private fun anchorAuraBetter(): Boolean {
        if (cfg.forceSuicide.value || bestSpot == null) return false
        val anchors = ModuleManager.get<AnchorAura>() ?: return false
        return anchors.enabled && anchors.bestDamage > bestDamage
    }

    /** A stack of 8 or more obsidian lying on the target's upper body, which keeps our crystals off them. */
    private fun obsidianStackOn(
        world: Level,
        target: LivingEntity,
    ): Boolean {
        if (target === mc.player) return false
        val box = target.boundingBox
        val upper = AABB(box.minX - ITEM_BLOCK_REACH, box.center.y, box.minZ - ITEM_BLOCK_REACH, box.maxX + ITEM_BLOCK_REACH, box.maxY, box.maxZ + ITEM_BLOCK_REACH)
        return world.getEntitiesOfClass(ItemEntity::class.java, upper) { it.isAlive && it.item.`is`(Items.OBSIDIAN) && it.item.count >= ITEM_BLOCK_COUNT }.isNotEmpty()
    }

    private fun paused(player: LocalPlayer): Boolean {
        if (player.isSleeping) return true
        if (cfg.pauseEating.value && player.isUsingItem && ModuleManager.get<SpearGun>()?.handsOver(player) != true) return true
        if (cfg.pauseMending.value && ModuleManager.get<AutoXP>()?.mending == true) return true
        // PistonCrystal is mid-round: a hit would waste its crystal, and a blast of ours takes its piston.
        if (CombatCoordinator.crystalsHeld()) return true
        if (cfg.pauseMining.value && (mc.gameMode?.isDestroying == true || miningElsewhere())) return true
        if (cfg.forceSuicide.value) return false
        return cfg.pauseHealth.value > 0f && player.health + player.absorptionAmount < cfg.pauseHealth.value
    }

    /** A dig on a target's walls opens the gap these crystals go into, whoever is digging, so only one away from them pauses. */
    private fun miningElsewhere(): Boolean {
        CombatCoordinator.ownDigs(digging)
        return digging.any { pos -> scoring.targets.none { it.boundingBox.inflate(WALL_REACH).intersects(AABB(pos)) } }
    }

    private fun pruneSpawnTimes(now: Long) {
        while (spawnTimes.isNotEmpty() && now - spawnTimes.first() > 1000L) spawnTimes.removeFirst()
        if (hitTimes.size > HIT_MEMORY) hitTimes.entries.removeIf { now - it.value > 2000L }
        if (crystalSpawns.size > HIT_MEMORY) crystalSpawns.entries.removeIf { now - it.value > 2000L }
    }

    private fun applyMineIgnore() {
        if (cfg.mineIgnore.value) CombatCoordinator.breakingSoon(MINE_THRESHOLD, nearlyMined) else nearlyMined.clear()
        CombatCoordinator.stopped(stopped)
        scoring.mineActive = nearlyMined.isNotEmpty()
        stoppedKeys.clear()
        minedKeys.clear()
        placeIgnored.clear()
        for (pos in stopped) stoppedKeys.add(pos.asLong())
        for (pos in nearlyMined) minedKeys.add(pos.asLong())
        minedKeys.addAll(stoppedKeys)
        placeIgnored.addAll(nearlyMined)
        for (pos in stopped) if (pos !in nearlyMined) placeIgnored.add(pos)
        scoreForPlacing()
    }

    /** Placements are scored for when the crystal goes off, so a block about to be mined out already counts as gone. */
    private fun scoreForPlacing() = DamageManager.setIgnoredBlocks(placeIgnored)

    /** A hit is scored for now: a nearly mined block still shields them until its STOP has gone out ahead of the hit. */
    private fun scoreForBreaking() = DamageManager.setIgnoredBlocks(stopped)

    /**
     * Where to look for a hit: inside the crystal, and on the next placement if one look covers both. A crystal whose
     * middle is past reach is aimed at its nearest point.
     */
    private fun breakAim(
        player: LocalPlayer,
        world: Level,
        crystal: EndCrystal,
    ): Vec3 {
        val eye = player.eyePosition
        val box = crystal.boundingBox
        val reach = spots.hitReach(player)
        for (pos in listOfNotNull(bestSpot?.pos, crystal.blockPosition().below())) {
            val click = spots.aimPoint(player, world, pos) ?: continue
            val entry = box.clip(eye, click.hit).orElse(null) ?: continue
            if (entry.distanceTo(eye) <= reach) return click.hit
        }
        val entry = box.clip(eye, box.center).orElse(null) ?: return box.center
        return if (entry.distanceTo(eye) <= reach) box.center else CrystalGeometry.nearestAim(box, eye)
    }

    private fun nowMs(): Long = System.currentTimeMillis()

    private fun holdingOff(
        player: LocalPlayer,
        now: Long,
    ): Boolean {
        if (now - lastSlotChange < cfg.swapPenalty.value * TICK_MS) return true
        if (now < resyncUntil) return true
        return cfg.strictTiming.value && player.tickCount == skipTick
    }

    private fun crystalOk(
        player: LocalPlayer,
        crystal: EndCrystal,
    ): Boolean {
        if (crystal.isRemoved || !crystal.isAlive) return false
        if (crystal.tickCount < cfg.ticksExisted.value && !scoring.mineActive) return false
        if (AntiCheatConfig.ncp && !NcpModel.canAttack(player, crystal, look = false)) return false
        return spots.inBreakRange(player, crystal.level(), crystal)
    }

    private class BreakEval(
        val damage: Float,
        val self: Float,
        val lethal: Boolean,
    )

    private fun evaluateBreak(
        player: LocalPlayer,
        pos: Vec3,
    ): BreakEval? {
        if (scoring.killsFriend(pos)) return null
        var best: LivingEntity? = null
        var bestHit = 0f
        for (target in scoring.targets) {
            val damage = scoring.damageTo(pos, target, scoring.boxOf(target))
            if (damage > bestHit) {
                best = target
                bestHit = damage
            }
        }
        val target = best ?: return null
        val self = scoring.selfDamage(player, pos, player.boundingBox)
        val lethal = bestHit >= scoring.healthOf(target)
        if (cfg.balance.value && bestHit <= self && !cfg.forceSuicide.value && !lethal) return null
        if (scoring.rejects(player, self, bestHit, target, placing = false)) return null
        return BreakEval(bestHit, self, lethal)
    }

    private fun breakPass(
        player: LocalPlayer,
        world: Level,
        now: Long,
    ): Boolean {
        if (now - lastBreak < cfg.hitDelay.value || holdingOff(player, now)) return false
        // Await: after a sequential placement the instant break has the next crystal, so the tick break holds back a ping.
        if (cfg.await.value && cfg.instant.value != MODE_NONE && !scoring.mineActive && now - lastSequential < max(NetworkModel.rttMs().toLong(), MIN_AWAIT)) return false

        var chosen: EndCrystal? = null
        var chosenDamage = -1f
        var placedCrystal: EndCrystal? = null
        val placed = if (scoring.mineActive) null else lastPlacedBase()
        for (crystal in world.getEntitiesOfClass(EndCrystal::class.java, player.boundingBox.inflate(spots.breakSearchRange(player) + 1.0))) {
            if (!crystalOk(player, crystal) || awaitingRemoval(crystal, now)) continue
            val eval = evaluateBreak(player, crystal.position()) ?: continue
            if (placed != null && placedCrystal == null && crystal.boundingBox.intersects(AABB(placed.above()).expandTowards(0.0, 1.0, 0.0))) placedCrystal = crystal
            if (eval.damage > chosenDamage) {
                chosen = crystal
                chosenDamage = eval.damage
            }
        }
        // The crystal on our own newest placement goes first, even over a higher-damage one.
        val crystal = placedCrystal ?: chosen ?: return false
        return hit(player, crystal, now)
    }

    private fun lastPlacedBase(): BlockPos? = highlights.lastPos

    /** Hit less than a round trip ago: the server already has it, so another hit only spends the tick's look. */
    private fun awaitingRemoval(
        crystal: EndCrystal,
        now: Long,
    ): Boolean {
        val hitAt = hitTimes[crystal.id] ?: return false
        return now - hitAt < NetworkModel.rttMs().toLong() + TICK_MS
    }

    private fun hit(
        player: LocalPlayer,
        crystal: EndCrystal,
        now: Long,
    ): Boolean {
        // Under experimental checks a click this tick rules out a hit, and a defending block goes before the hit.
        if (!PacketLedger.mayHit(crystal.id) || yieldsToDefence()) return false
        // The same crystal surviving several hits means the server disagrees with us; back off and let it resync.
        val repeated = crystal.id == lastHitId && now - hitStreakStart < RESYNC_WINDOW
        if (repeated && hitAttempts >= RESYNC_HITS && cfg.resync.value) {
            resyncUntil = now + RESYNC_PAUSE
            hitAttempts = 0
            return false
        }

        if (cfg.rotate.value && cfg.breakRotate.value) {
            aim(player, mc.level?.let { breakAim(player, it, crystal) } ?: crystal.boundingBox.center)
            if (AntiCheatConfig.raytraceAttacks && !Interactions.canHit(player, crystal)) return false
        }
        if (!player.isWithinEntityInteractionRange(crystal, 0.0)) return false

        val sent = withWeapon(player) { Interactions.attack(player, crystal) }
        if (!sent) return false

        if (repeated) {
            hitAttempts++
        } else {
            hitAttempts = 1
            hitStreakStart = now
        }
        lastHitId = crystal.id
        lastBreak = now
        hitTimes[crystal.id] = now
        CrystalTracker.noteAttack(crystal)
        lastBrokenBlock = crystal.blockPosition().below()
        brokenBase = lastBrokenBlock
        hitFactorFollowUp(player, crystal, now)
        return true
    }

    /** Under experimental checks a tick holds one action, and a block that keeps the player alive (Surround, SelfTrap) goes first. */
    private fun yieldsToDefence(): Boolean = AntiCheatConfig.singleActionPerTick && CombatCoordinator.defending()

    private fun withWeapon(
        player: LocalPlayer,
        action: () -> Boolean,
    ): Boolean {
        if (cfg.weakness.value == MODE_NONE || !player.hasEffect(MobEffects.WEAKNESS)) return action()
        if (attackDamage(player, player.mainHandItem) > 0.0) return action()
        val slot = weaponSlot(player)
        if (slot < 0 || InventoryManager.blocked(slot)) return false
        var result = false
        if (cfg.weakness.value == WEAKNESS_SILENT) {
            InventoryManager.withServerSlot(slot) { result = action() }
        } else {
            InventoryManager.withSlot(slot) { result = action() }
        }
        return result
    }

    private fun weaponSlot(player: LocalPlayer): Int {
        var best = -1
        var bestDamage = 0.0
        for (slot in 0..8) {
            val damage = attackDamage(player, player.inventory.getItem(slot))
            if (damage > bestDamage) {
                bestDamage = damage
                best = slot
            }
        }
        return best
    }

    private fun attackDamage(
        player: LocalPlayer,
        stack: ItemStack,
    ): Double = DamageManager.attackDamage(player, stack)

    private fun hitFactorFollowUp(
        player: LocalPlayer,
        crystal: EndCrystal,
        now: Long,
    ) {
        if (cfg.hitFactor.value <= 1 || AntiCheatConfig.singleActionPerTick || crystal.id != newestEntityId) return
        val level = mc.level ?: return
        val window = NetworkModel.rttMs().toLong() + TICK_MS
        while (placedAt.isNotEmpty() && now - placedAt.first() > window) placedAt.removeFirst()
        // Entity ids are sequential, so the next crystals' ids are attacked before they spawn. Limited to one id per
        // crystal already sent: the server kicks for hitting an item, orb or arrow, which this hit may drop.
        for (step in 1..minOf(cfg.hitFactor.value - 1, placedAt.size)) {
            if (!PacketLedger.canSend(PacketLedger.Category.ATTACK)) return
            val id = crystal.id + step
            val known = level.getEntity(id)
            if (known != null && known !is EndCrystal) return
            player.connection.send(ServerboundAttackPacket(id))
        }
    }

    private fun onCrystalSpawn(crystal: EndCrystal) {
        val player = mc.player ?: return
        val world = mc.level ?: return
        val now = nowMs()
        crystalSpawns[crystal.id] = now
        placedAt.removeFirstOrNull()

        val spot = bestSpot
        if (spot != null && crystal.position().distanceToSqr(Vec3(spot.pos.x + 0.5, spot.pos.y + 1.0, spot.pos.z + 0.5)) <= SPAWN_MATCH_SQ) {
            spawnTimes.addLast(now)
        }

        // While a mined block is about to go, Await leaves the breaking to the tick.
        if (cfg.instant.value == MODE_NONE || (scoring.mineActive && cfg.await.value)) return
        // Grim's pong follows the spawn in the same batch, so the hit waits the moment it takes to go out.
        if (PacketLedger.betweenTicksClear) instantBreak(crystal) else PacketLedger.afterPong { instantBreak(crystal) }
    }

    private fun instantBreak(crystal: EndCrystal) {
        val player = mc.player ?: return
        val world = mc.level ?: return
        val now = nowMs()

        if (crystal.isRemoved || !cfg.breakCrystals.value || currentTarget == null) return
        if (paused(player) || yielding || holdingOff(player, now)) return
        if (crystal.tickCount < cfg.ticksExisted.value && !scoring.mineActive) return
        if (!spots.inBreakRange(player, world, crystal)) return
        scoreForBreaking()
        val eval = evaluateBreak(player, crystal.position())
        scoreForPlacing()
        eval ?: return
        if (cfg.instant.value == MODE_STRICT && lastBrokenBlock == crystal.blockPosition().below()) return
        if (eval.damage <= 0f) return

        if (!hit(player, crystal, now)) return

        // Under experimental checks the hit has the tick, so the placement waits for the next one.
        if (cfg.sequential.value != MODE_NONE && cfg.place.value && PacketLedger.mayPlace() && sequentialAllowed(player)) {
            sequentialTick = player.tickCount
            lastSequential = now
            placePass(player, world, now, afterBreak = true)
        }
    }

    /** Strict allows one sequential placement a tick; under the 2b2t limiter a swap for one waits for 8 health. */
    private fun sequentialAllowed(player: LocalPlayer): Boolean {
        if (cfg.sequential.value == MODE_STRICT && sequentialTick == player.tickCount) return false
        return !AntiCheatConfig.limiter || crystalHolding(player) || scoring.healthOf(player) >= SEQUENTIAL_MIN_HEALTH
    }

    /** Inhibit: a crystal we hit is no longer drawn once a ping has passed since it showed, while the server takes it away. */
    fun hides(entity: Entity): Boolean {
        if (!enabled || !cfg.inhibit.value || entity !is EndCrystal || entity.tickCount >= INHIBIT_TICKS) return false
        if (!hitTimes.containsKey(entity.id)) return false
        val shown = crystalSpawns[entity.id] ?: return false
        return nowMs() - shown > max(NetworkModel.rttMs().toLong(), MIN_INHIBIT)
    }

    private fun crystalHolding(player: LocalPlayer): Boolean = player.offhandItem.`is`(Items.END_CRYSTAL) || player.mainHandItem.`is`(Items.END_CRYSTAL)

    private fun placePass(
        player: LocalPlayer,
        world: Level,
        now: Long,
        afterBreak: Boolean = false,
    ) {
        if (now - lastPlace < cfg.placeDelay.value || holdingOff(player, now)) return
        // The base block and the dig on fire are clicks too.
        if (!PacketLedger.mayPlace() || yieldsToDefence()) return
        val spot = placeTarget(player, world, afterBreak) ?: return
        val pos = spot.pos
        // Having broken a crystal this tick, only its base is placed on again, unless Sequential is on.
        val broken = brokenBase
        if (broken != null && broken != pos && cfg.sequential.value == MODE_NONE) return

        val paced = cfg.damageSync.value || scoring.itemBlocked || scoring.quivering(spot.target)
        if (paced && spot.damage < cfg.minPlaceDamage.value && spot.damage < DAMAGE_SYNC_LIMIT && now - lastPlace < syncMs()) return

        val check = spots.evaluate(player, world, pos, spot.kind == SpotKind.OBSIDIAN, recheck = true) ?: return
        if (check.kind == SpotKind.OBSIDIAN || !CrystalGeometry.isBaseBlock(world, pos.x, pos.y, pos.z)) {
            if (cfg.basePlace.value) placeBase(player, world, pos, now)
            return
        }

        if (!world.getBlockState(pos.above()).isAir && !stoppedKeys.contains(pos.above().asLong())) {
            if (CrystalGeometry.isFire(world, pos.above()) && !CombatCoordinator.ownDigActive() && mc.gameMode?.isDestroying != true &&
                player.isWithinBlockInteractionRange(pos.above(), 0.0) && PacketLedger.canSend(PacketLedger.Category.ACTION)
            ) {
                mc.gameMode?.startDestroyBlock(pos.above(), Direction.UP)
                Interactions.swingAttack(player)
            }
            return
        }
        if (spots.standingCrystal(world, pos)) return
        if (cfg.limit.value && !spots.spotClear(world, player, pos)) return

        // A base out of sight (Place Wall Range) is clicked on a face the eye is outside of, as Grim's PositionPlace
        // requires.
        val click = spots.aimPoint(player, world, pos) ?: CrystalGeometry.hiddenClick(player.eyePosition, pos)
        if (cfg.rotate.value && cfg.placeRotate.value) {
            // A break earlier in the tick owns the look; the placement goes out on the look already held.
            if (!afterBreak) aim(player, click.hit)
            if (AntiCheatConfig.aimedPlacements && !Interactions.heldLookMeets(player, AABB(pos), player.blockInteractionRange())) return
        }
        if (!player.isWithinBlockInteractionRange(pos, 0.0)) return
        if (!PacketLedger.canSend(PacketLedger.Category.INTERACT)) return

        val ran = holdCrystal(player, now) { hand -> useCrystal(player, hand, BlockHitResult(click.hit, click.face, pos, false)) } ?: return
        if (ran) {
            lastPlace = now
            placedAt.addLast(now)
            highlights.add(pos, now, bestDamage)
        }
    }

    /** The best spot, or, right after a hit whose held look cannot reach it, the base just broken: something keeps standing there. */
    private fun placeTarget(
        player: LocalPlayer,
        world: Level,
        afterBreak: Boolean,
    ): Spot? {
        val spot = bestSpot ?: return null
        val broken = brokenBase
        if (!afterBreak || broken == null || broken == spot.pos || !cfg.rotate.value || !cfg.placeRotate.value || !AntiCheatConfig.aimedPlacements) return spot
        if (Interactions.heldLookMeets(player, AABB(spot.pos), player.blockInteractionRange())) return spot
        // A crystal back on the broken base would stand in the better spot's space again and keep it out for good: aim there instead.
        if (CrystalGeometry.crystalEntityBox(broken.x, broken.y, broken.z).intersects(CrystalGeometry.placementBox(spot.pos.x, spot.pos.y, spot.pos.z))) return null
        if (!spots.stillPlaceable(world, broken, false)) return null
        return spots.evaluate(player, world, broken, false)
    }

    private fun useCrystal(
        player: LocalPlayer,
        hand: InteractionHand,
        hit: BlockHitResult,
    ) {
        mc.gameMode?.useItemOn(player, hand, hit)
        Interactions.swingUse(player, hand)
    }

    private fun holdCrystal(
        player: LocalPlayer,
        now: Long,
        action: (InteractionHand) -> Unit,
    ): Boolean? {
        // A hit or another click already this tick, the instant break's on a crystal as it spawned included.
        if (!PacketLedger.mayPlace() || yieldsToDefence()) return null
        if (player.offhandItem.`is`(Items.END_CRYSTAL)) {
            action(InteractionHand.OFF_HAND)
            return true
        }
        if (player.mainHandItem.`is`(Items.END_CRYSTAL)) {
            action(InteractionHand.MAIN_HAND)
            return true
        }
        if (cfg.autoSwap.value == MODE_NONE) return null
        if (cfg.autoSwap.value == SWAP_SILENT && cfg.silent.value == SILENT_ALTERNATIVE) alternative(player, action)?.let { return it }
        val slot = InventoryManager.findHotbarSlot(Items.END_CRYSTAL)
        if (slot < 0 || InventoryManager.blocked(slot)) return null

        if (cfg.autoSwap.value == SWAP_SILENT) {
            var ran = false
            InventoryManager.withServerSlot(slot) {
                action(InteractionHand.MAIN_HAND)
                ran = true
            }
            if (cfg.strictTiming.value) skipTick = player.tickCount + 1
            return ran
        }

        if (now - lastSwap < cfg.swapDelay.value * TICK_MS) return false
        val from = player.inventory.selectedSlot
        if (!InventoryManager.select(slot)) return false
        if (swappedFrom < 0 && from != slot) swappedFrom = from
        lastSwap = now
        if (cfg.strictTiming.value) skipTick = player.tickCount + 1
        action(InteractionHand.MAIN_HAND)
        return true
    }

    /** Alternative: the crystals are clicked into the hand from wherever they are, used, and clicked back. Null when no click can go out now. */
    private fun alternative(
        player: LocalPlayer,
        action: (InteractionHand) -> Unit,
    ): Boolean? {
        val menuSlot = InventoryManager.findInventorySlot(Items.END_CRYSTAL) ?: return null
        if (player.containerMenu !== player.inventoryMenu || !player.containerMenu.carried.isEmpty) return null
        if (!InventoryManager.readyToClick(player, InventoryManager.ClickPolicy.of(cfg.clickPolicy.current))) return null
        val gameMode = mc.gameMode ?: return null
        val menu = player.inventoryMenu.containerId
        val held = player.inventory.selectedSlot
        gameMode.handleContainerInput(menu, menuSlot, held, ContainerInput.SWAP, player)
        action(InteractionHand.MAIN_HAND)
        gameMode.handleContainerInput(menu, menuSlot, held, ContainerInput.SWAP, player)
        if (cfg.strictTiming.value) skipTick = player.tickCount + 1
        return true
    }

    /** Damage Sync's wait, stretched when the server runs slow. */
    private fun syncMs(): Long {
        val tps = if (ServerStats.hasData) ServerStats.tps.coerceIn(1f, TICKS_PER_SECOND) else TICKS_PER_SECOND
        return (DAMAGE_SYNC_MS * TICKS_PER_SECOND / tps).toLong()
    }

    private fun swapBackNow(player: LocalPlayer) {
        val from = swappedFrom
        if (from !in 0..8) return
        if (!cfg.swapBack.value || cfg.autoSwap.value != SWAP_NORMAL || !player.mainHandItem.`is`(Items.END_CRYSTAL)) {
            swappedFrom = -1
            return
        }
        if (InventoryManager.select(from)) swappedFrom = -1
    }

    private fun placeBase(
        player: LocalPlayer,
        world: Level,
        pos: BlockPos,
        now: Long,
    ) {
        if (now - lastBase < BASE_DELAY) return
        // A floor block is being mined out for the base (Dig Floor, or AutoCity's Terrain), which beats any spot by their legs: wait.
        if (CombatCoordinator.openingPending()) return
        // Terrain may pick its block later in the same tick, so a new spot by their legs waits a tick for it. A base
        // below their feet goes in at once, before the dug block's item rises into it.
        val opening = currentTarget?.let { pos.y < BlockPos.containing(it.x, it.y, it.z).y } == true
        if (!opening && !cfg.digFloor.value && ModuleManager.get<AutoCity>()?.opensFloor() == true) {
            val settled = pos == baseWanted && player.tickCount - baseWantedTick <= 1
            baseWanted = pos.immutable()
            baseWantedTick = player.tickCount
            if (!settled) return
        }
        val obsidian = InventoryManager.findHotbarSlot(Items.OBSIDIAN)
        if (obsidian < 0) return
        val target = BlockPlacer.resolve(world, player, pos) ?: if (cfg.air.value) BlockPlacer.resolveAir(world, player, pos, BlockPlacer.defaultAirClick()) else null
        target ?: return
        lastBase = now
        BlockPlacer.submit(
            owner = this,
            target = target,
            hand = InteractionHand.MAIN_HAND,
            mode = PlaceMode.STRICT,
            priority = CombatPriority.CRYSTAL + 1,
            silentSlot = obsidian,
            silent = cfg.autoSwap.value == SWAP_SILENT,
            serverSlot = baseOnServer(),
        )
    }

    /** The obsidian under a crystal swaps the way the crystals do: visibly only under Normal, which shows its swaps on purpose. */
    private fun baseOnServer(): Boolean = cfg.autoSwap.value != SWAP_NORMAL

    /**
     * Cev Break's step this tick: obsidian over their head, a crystal on it, then SpeedMine; the break pass hits the
     * crystal once the STOP is out. True when it placed something or holds the tick.
     */
    private fun cevPass(
        player: LocalPlayer,
        world: Level,
        plan: CrystalCev.Plan,
        now: Long,
    ): Boolean {
        val head = plan.head
        // Our STOP is out and the block is going: wait for its air.
        if (stoppedKeys.contains(head.asLong())) return false
        if (!CrystalGeometry.isBaseBlock(world, head.x, head.y, head.z)) {
            // This round's crystal still stands over the gap. Obsidian now would take the look from its hit, and
            // SpeedMine would only mine it again.
            if (spots.standingCrystal(world, head) && now - cevCrystalAt < CEV_HIT_WAIT) return true
            return cevBase(player, world, plan, now)
        }
        if (spots.standingCrystal(world, head)) {
            ModuleManager.get<SpeedMine>()?.request(head)
            return false
        }
        if (now - lastPlace < cfg.placeDelay.value || holdingOff(player, now)) return false
        // Ours is on its way: nothing else is placed there meanwhile.
        if (now - cevCrystalAt < NetworkModel.rttMs() + CEV_CRYSTAL_WAIT) return true
        return cevCrystal(player, world, plan, now)
    }

    /** The obsidian over their head, or first a block to place it against; the crystal follows it in the same tick. True when placed. */
    private fun cevBase(
        player: LocalPlayer,
        world: Level,
        plan: CrystalCev.Plan,
        now: Long,
    ): Boolean {
        if (now - lastBase < CEV_BASE_DELAY) return false
        val obsidian = InventoryManager.findHotbarSlot(Items.OBSIDIAN)
        if (obsidian < 0) return false
        val head = plan.head
        val direct = BlockPlacer.resolve(world, player, head) ?: if (cfg.air.value) BlockPlacer.resolveAir(world, player, head, BlockPlacer.defaultAirClick()) else null
        val target = direct ?: cevSupport(world, player, head) ?: return false
        lastBase = now
        BlockPlacer.submit(
            owner = this,
            target = target,
            hand = InteractionHand.MAIN_HAND,
            mode = PlaceMode.STRICT,
            priority = CombatPriority.CRYSTAL + 1,
            silentSlot = obsidian,
            onPlaced = if (direct != null) ({ mc.level?.let { cevCrystal(player, it, plan, System.currentTimeMillis()) } }) else null,
            silent = cfg.autoSwap.value == SWAP_SILENT,
            serverSlot = baseOnServer(),
        )
        return true
    }

    /**
     * A placeable block beside [head], or one below that, as support when nothing surrounds it. Only sides whose face
     * toward [head] the eye will see.
     */
    private fun cevSupport(
        world: Level,
        player: LocalPlayer,
        head: BlockPos,
    ): PlacementTarget? {
        val sides =
            Direction.Plane.HORIZONTAL
                .filter { !AntiCheatConfig.strictDirection || BlockPlacer.isFaceVisible(world, player, head.relative(it), it.opposite) }
                .map { head.relative(it) }
                .sortedBy { player.eyePosition.distanceToSqr(Vec3.atCenterOf(it)) }
        for (side in sides) BlockPlacer.resolve(world, player, side)?.let { return it }
        for (side in sides) BlockPlacer.resolve(world, player, side.below())?.let { return it }
        return null
    }

    /** A crystal on the obsidian over their head, there before the block goes. True when it went out. */
    private fun cevCrystal(
        player: LocalPlayer,
        world: Level,
        plan: CrystalCev.Plan,
        now: Long,
    ): Boolean {
        val head = plan.head
        if (!CrystalGeometry.isBaseBlock(world, head.x, head.y, head.z) || spots.standingCrystal(world, head)) return false
        if (cfg.limit.value && !spots.spotClear(world, player, head)) return false
        val click = spots.aimPoint(player, world, head) ?: return false
        if (cfg.rotate.value && cfg.placeRotate.value) {
            aim(player, click.hit)
            if (AntiCheatConfig.aimedPlacements && !Interactions.heldLookMeets(player, AABB(head), player.blockInteractionRange())) return false
        }
        if (!player.isWithinBlockInteractionRange(head, 0.0) || !PacketLedger.canSend(PacketLedger.Category.INTERACT)) return false
        val ran = holdCrystal(player, now) { hand -> useCrystal(player, hand, BlockHitResult(click.hit, click.face, head, false)) } ?: return false
        if (ran) {
            lastPlace = now
            placedAt.addLast(now)
            cevCrystalAt = now
            highlights.add(head, now, plan.damage)
        }
        return ran
    }

    private fun aim(
        player: LocalPlayer,
        point: Vec3,
    ) {
        val (yaw, pitch) = RotationUtil.rotationsTo(Vec3(player.x, player.eyeY, player.z), point)
        RotationManager.submit(this, yaw, pitch, CombatPriority.CRYSTAL, silent = true)
    }

    private companion object {
        /** How far past a target a block still counts as their wall: the ring, the burrow and the block over their head. */
        const val WALL_REACH = 1.0

        const val MODE_NONE = 0
        const val MODE_STRICT = 2
        const val WEAKNESS_SILENT = 2

        const val TICK_MS = 50L

        const val MINE_THRESHOLD = 0.8f
        const val DAMAGE_SYNC_LIMIT = 5f
        const val DAMAGE_SYNC_MS = 500L
        const val SEQUENTIAL_MIN_HEALTH = 8f

        const val ITEM_BLOCK_COUNT = 8
        const val ITEM_BLOCK_REACH = 0.5
        const val INHIBIT_TICKS = 10

        const val MIN_INHIBIT = 50L
        const val MIN_AWAIT = 50L
        const val RESYNC_HITS = 5
        const val RESYNC_WINDOW = 500L
        const val RESYNC_PAUSE = 500L
        const val BASE_DELAY = 400L
        const val CEV_BASE_DELAY = 150L
        const val CEV_CRYSTAL_WAIT = 150L

        /** How long a Cev crystal left standing over the open gap waits for its hit before the round starts over. */
        const val CEV_HIT_WAIT = 1000L
        const val SPAWN_MATCH_SQ = 4.0
    }
}
