package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.BlockBreakingEvent
import dev.delicate.event.events.BlockUpdateEvent
import dev.delicate.event.events.EntitySpawnEvent
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.world.SpeedMine
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.alias
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.ActionScheduler
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.Holes
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.combat.crystal.CrystalTracker
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MovementFix
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.BlockItem
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class Surround :
    Module(
        name = "Surround",
        description = "Places obsidian around your feet and keeps every block in, until you leave the block you turned it on in",
        category = Category.COMBAT,
    ) {
    val page = pages(PAGE_SHAPE, PAGE_PLACE, PAGE_OPTIONS)

    private val floor = bool("Floor", "Also place the block underneath you", true).on(page, PAGE_SHAPE)

    private val coverage =
        enum(
            "Coverage",
            listOf("Basic", "Diagonals", "Full", "Sealed"),
            0,
            "Basic: 4 cardinals. Diagonals: + the 4 corners. Full: + the whole ring at head height. Sealed: + the block above you",
        ).on(page, PAGE_SHAPE)

    private val headBlock =
        bool(
            "Head Block",
            "Also keep the block over your head filled, whatever the Coverage: no anchor or crystal can go on top of you. " +
                "Turn on Air Place for it to go in with nothing beside it",
            false,
        ).on(page, PAGE_SHAPE)

    private val extend =
        bool(
            "Extend",
            "When a player stands in a cell of your ring, ring their cell in as well, so no crystal can stand " +
                "beside the gap they leave",
            false,
        ).on(page, PAGE_SHAPE)

    private val smartFace =
        bool(
            "Smart Face",
            "Add the ring at head height once more than three crystals have gone on top of your surround since you " +
                "turned it on: the fight has moved to your face",
            false,
        ).on(page, PAGE_SHAPE)

    private val blockIgnore =
        enum(
            "Block Ignore",
            listOf(IGNORE_NONE, IGNORE_MINING, IGNORE_ENEMY, IGNORE_BOTH),
            0,
            "Leave out ring blocks that help someone else. Mining: the one your SpeedMine is set to break again. Enemy: " +
                "one that also walls in an enemy standing next to you",
        ).on(page, PAGE_SHAPE)

    private val silent =
        bool(
            "Silent",
            "Swap slots by packet only, leaving your visible hand unchanged",
            true,
        ).on(page, PAGE_PLACE)

    private val mode =
        enum(
            "Mode",
            listOf("Packet", "Strict", "None"),
            0,
            "Packet: a look packet before each placement, several per tick. Strict: rotation queue, one per tick. None: no rotation",
        ).on(page, PAGE_PLACE)

    private val instant =
        bool(
            "Instant",
            "Refill a gap the moment the server says its block broke, and pop a crystal the moment it lands in one, " +
                "instead of waiting for the next tick. Grim's Post check flags actions sent between ticks",
            false,
        ).on(page, PAGE_PLACE)

    private val airPlace =
        bool(
            "Air Place",
            "Put a block with nothing to place against straight into the air, on servers that allow it (2b2t), instead of " +
                "building up to it first. Mostly for the head block",
            false,
        ).on(page, PAGE_PLACE)

    private val blocksPerTick = int("Blocks", "Placements per tick in Packet/None mode", 12, 1, 24).on(page, PAGE_PLACE)
    private val delay = int("Delay", "Ticks between placement bursts", 0, 0, 20).on(page, PAGE_PLACE)
    private val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming in Strict mode", 180f, 5f, 180f).alias("RotateSpeed").on(page, PAGE_PLACE)

    private val center = bool("Center", "Ease onto the centre of your block", true).on(page, PAGE_OPTIONS)
    private val useEnderChest = bool("Ender Chest", "Accept ender chests as well as obsidian", true).on(page, PAGE_OPTIONS)

    private val dynamic =
        bool(
            "Dynamic",
            "Standing across two or four blocks, surround all of them instead of pulling you to one. Turns Center off while you straddle",
            false,
        ).on(page, PAGE_OPTIONS)
    private val onlyOnGround = bool("Only On Ground", "Wait until you land before placing", true).on(page, PAGE_OPTIONS)

    /**
     * When Surround stops. Until then every block of the ring is kept filled. With it off, Surround follows you and
     * rings wherever you stand.
     */
    private val autoDisable = disableTriggers(enabledByDefault = true) { page.current == PAGE_OPTIONS }
    private val antiCity =
        bool(
            "Anti City",
            "When someone starts mining a block of your ring, block the space above it. A crystal needs that " +
                "space to stand in once the block breaks, so the city is useless",
            true,
        ).on(page, PAGE_OPTIONS)

    private val attackCrystals =
        bool(
            "Attack",
            "Pop a crystal standing in a gap of your ring: it blocks the block from going in, and it is " +
                "usually there to hit you",
            true,
        ).on(page, PAGE_OPTIONS)

    private val render = bool("Render", "Highlight each block as it goes in", true).on(page, PAGE_OPTIONS)
    private val renderColor = color("Render Color", default = ModColor(189, 153, 255, 140)).on(page, PAGE_OPTIONS) { render.value }

    private val missing = ArrayList<BlockPos>(12)

    /** Every cell of the ring as last built, filled or not: a break in one of these is ours to refill. */
    private val ring = HashSet<BlockPos>(32)

    private class Placed(
        val pos: BlockPos,
        val time: Long,
    )

    private val placements = ArrayDeque<Placed>()

    /** Ring gaps and blocks being mined out of it: what AutoCrystal must leave clear. */
    private val claimed = ArrayList<BlockPos>(16)

    private var threatX = 0.0
    private var threatZ = 0.0

    /** Closest to the threat first — that is the side a crystal arrives from. */
    private val byThreat =
        Comparator<BlockPos> { a, b ->
            val ax = a.x + 0.5 - threatX
            val az = a.z + 0.5 - threatZ
            val bx = b.x + 0.5 - threatX
            val bz = b.z + 0.5 - threatZ
            (ax * ax + az * az).compareTo(bx * bx + bz * bz)
        }

    private var tickCounter = 0
    private var idleTicks = 0

    /** Ring blocks someone else is mining, and when they were last seen being mined. */
    private val beingMined = HashMap<BlockPos, Long>()

    private val feet = ArrayList<BlockPos>(4)

    /** Ring cells another player stands in, for Extend. */
    private val occupied = ArrayList<BlockPos>(4)

    /** Crystals that have gone on top of the feet ring since Surround came on, for Smart Face. */
    private var faceHits = 0

    /** Cells Block Ignore keeps out of the ring this tick. */
    private val ignored = HashSet<BlockPos>(8)

    private val placedThisTick = HashSet<BlockPos>(8)

    /** Where Center walks you this tick, or null. */
    private var centreGoal: Vec3? = null

    override fun onEnable() {
        centreGoal = null
        tickCounter = 0
        idleTicks = 0
        missing.clear()
        ring.clear()
        placedThisTick.clear()
        faceHits = 0
        autoDisable.arm()

        beingMined.clear()
        onEvent<BlockBreakingEvent> { event ->
            if (event.entityId == mc.player?.id) return@onEvent
            val pos = event.pos.immutable()
            if (event.stage in 0..9) beingMined[pos] = System.currentTimeMillis() else beingMined.remove(pos)
        }

        onEvent<PreTickEvent>(listener = ::onTick)
        onEvent<MovementInputEvent>(listener = ::steerToCentre)

        // Instant: a ring block the server reports broken goes back in before the tick that follows.
        onEvent<BlockUpdateEvent> { event ->
            if (!instant.value || event.pos !in ring || !event.state.canBeReplaced()) return@onEvent
            refillNow()
        }

        onEvent<EntitySpawnEvent> { event ->
            val crystal = event.entity as? EndCrystal ?: return@onEvent
            if (smartFace.value && onFeetRing(crystal.blockPosition().below())) faceHits++
            if (!instant.value || !attackCrystals.value) return@onEvent
            val box = crystal.boundingBox
            if (ring.none { box.intersects(AABB(it)) }) return@onEvent
            refillNow()
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || !render.value) return@onEvent
            val now = System.currentTimeMillis()
            while (placements.isNotEmpty() && now - placements.first().time > HIGHLIGHT_MS) placements.removeFirst()
            if (placements.isEmpty()) return@onEvent
            val colour = renderColor.value
            val rgb = colour.rgb
            val alpha = colour.a / 255f
            event.ctx.draw {
                for (entry in placements) {
                    val fade = 1f - (now - entry.time).toFloat() / HIGHLIGHT_MS
                    BoxStyle.draw(this, AABB(entry.pos), rgb, alpha * fade)
                }
            }
        }
    }

    private fun highlight(pos: BlockPos) {
        if (!render.value) return
        if (placements.size >= MAX_HIGHLIGHTS) placements.removeFirst()
        placements.addLast(Placed(pos.immutable(), System.currentTimeMillis()))
    }

    /**
     * Instant: rebuilds and fills the ring between ticks. Crystals in the gaps are hit first, each under its own look
     * packet, then the blocks go in and the old look is restored.
     */
    private fun refillNow() {
        val player = mc.player ?: return
        val world = mc.level ?: return
        if (player.isDeadOrDying || (onlyOnGround.value && !player.onGround())) return
        val slot = findBlockSlot(player) ?: return

        collectFeet(player, ringBase(player))
        collectMissing(world, player)
        if (missing.isEmpty()) return
        orderByThreat(player)

        val look = mode.current != "None"
        val held = RotationManager.heldLook()
        var looked = false

        if (attackCrystals.value) {
            for (pos in missing) {
                for (crystal in world.getEntitiesOfClass(EndCrystal::class.java, AABB(pos)) { it.isAlive }) {
                    if (!CrystalTracker.attackable(crystal.id) || !player.isWithinEntityInteractionRange(crystal, 0.0)) continue
                    if (look) {
                        val (yaw, pitch) = RotationUtil.rotationsTo(Vec3(player.x, player.eyeY, player.z), crystal.boundingBox.center)
                        BlockPlacer.sendLook(player, yaw, pitch)
                        looked = true
                    }
                    if (Interactions.attack(player, crystal)) CrystalTracker.noteAttack(crystal)
                }
            }
        }

        placedThisTick.clear()
        var placed = 0
        withBlock(slot) {
            for (pos in missing) {
                if (placed >= blocksPerTick.value) break
                val target = targetFor(world, player, pos, placedThisTick) ?: continue
                BlockPlacer.placeNow(this, target, look = look, silentSlot = slot, serverSlot = silent.value) { highlight(target.pos) }
                placedThisTick.add(target.pos)
                placed++
                if (look) looked = true
            }
        }

        // The next movement packet may carry no rotation at all, so the server would keep the last click's look.
        if (looked && held != null) BlockPlacer.sendLook(player, held.x, held.y)
        if (placed > 0) idleTicks = 0
    }

    private fun onTick(event: PreTickEvent) {
        val player = event.mc.player ?: return
        val world = event.mc.level ?: return

        if (autoDisable.check(player) != null) {
            toggle()
            return
        }
        val base = ringBase(player)
        if (player.isDeadOrDying) return
        if (onlyOnGround.value && !player.onGround()) return

        collectFeet(player, base)
        centreGoal = if (center.value && feet.size == 1) Vec3(base.x + 0.5, base.y.toDouble(), base.z + 0.5) else null

        collectMissing(world, player)
        claimRing(world)

        // Complete for now: stay on, so the next block that breaks goes straight back in.
        if (missing.isEmpty()) {
            RotationManager.withdraw(this)
            InventoryManager.releaseSlot(this)
            return
        }

        if (findBlockSlot(player) != null && idleTicks < STALL_TICKS && canFillAny(world, player)) CombatCoordinator.defend(this)

        if (attackCrystals.value) {
            when (popBlockingCrystal(player)) {
                Pop.AIMING -> return

                // The server takes the hit before the click, so the gap can be filled in the same tick.
                Pop.POPPED -> if (mode.current == "Strict" || AntiCheatConfig.singleActionPerTick) return

                Pop.NONE -> Unit
            }
        }

        if (tickCounter < delay.value) {
            tickCounter++
            return
        }
        tickCounter = 0

        val slot = findBlockSlot(player)
        if (slot == null) {
            RotationManager.withdraw(this)
            InventoryManager.releaseSlot(this)
            return
        }

        orderByThreat(player)
        placedThisTick.clear()

        when (mode.current) {
            "Strict" -> placeStrict(world, player, slot)
            "None" -> placeBurst(world, player, slot, PlaceMode.NONE)
            else -> placeBurst(world, player, slot, PlaceMode.PACKET)
        }
    }

    /** Claims the ring's gaps, and any ring block someone is mining, so no crystal is put where a block has to go. */
    private fun claimRing(world: Level) {
        claimed.clear()
        claimed.addAll(missing)
        for (base in feet) {
            for (side in SIDES) {
                val ringBlock = base.offset(side.x, 0, side.z)
                if (ringBlock in beingMined) claimed.add(ringBlock)
            }
        }
        CombatCoordinator.reserve(this, claimed)
    }

    private enum class Pop { NONE, AIMING, POPPED }

    /** Pops the crystal standing in a gap we need to fill, or aims at it until the hit can land. */
    private fun popBlockingCrystal(player: LocalPlayer): Pop {
        for (pos in missing) {
            val crystal = crystalIn(pos) ?: continue
            if (!CrystalTracker.attackable(crystal.id) || !player.isWithinEntityInteractionRange(crystal, 0.0)) continue
            val aim = crystal.boundingBox.center
            val (yaw, pitch) = RotationUtil.rotationsTo(Vec3(player.x, player.eyeY, player.z), aim)
            RotationManager.submit(this, yaw, pitch, ROTATION_PRIORITY, rotationSpeed.value)
            if (!Interactions.canHit(player, crystal) || !Interactions.attack(player, crystal)) return Pop.AIMING
            CrystalTracker.noteAttack(crystal)
            return Pop.POPPED
        }
        return Pop.NONE
    }

    private fun canFillAny(
        world: Level,
        player: LocalPlayer,
    ): Boolean = missing.any { pos ->
        targetFor(world, player, pos) != null ||
            (attackCrystals.value && crystalIn(pos) != null)
    }

    private fun crystalIn(pos: BlockPos): EndCrystal? {
        val box = AABB(pos)
        return CrystalTracker.live.firstOrNull { it.isAlive && it.boundingBox.intersects(box) }
    }

    private fun placeStrict(
        world: Level,
        player: LocalPlayer,
        slot: Int,
    ) {
        if (ActionScheduler.hasPending(this)) return

        if (silent.value) {
            InventoryManager.releaseSlot(this)
        } else {
            InventoryManager.requestSlot(this, slot, SLOT_PRIORITY)
        }

        for (pos in missing) {
            val target = targetFor(world, player, pos) ?: continue

            BlockPlacer.submit(
                owner = this,
                target = target,
                hand = InteractionHand.MAIN_HAND,
                mode = PlaceMode.STRICT,
                priority = ROTATION_PRIORITY,
                speed = rotationSpeed.value,
                silentSlot = if (silent.value) slot else null,
                serverSlot = silent.value,
                onPlaced = { highlight(target.pos) },
            )

            idleTicks = 0
            return
        }

        stalled()
    }

    private fun placeBurst(
        world: Level,
        player: LocalPlayer,
        slot: Int,
        placeMode: PlaceMode,
    ) {
        InventoryManager.releaseSlot(this)
        RotationManager.withdraw(this)

        var placed = 0
        val limit = blocksPerTick.value

        val burst = {
            for (pos in missing) {
                if (placed >= limit) break

                val target = targetFor(world, player, pos, placedThisTick) ?: continue

                BlockPlacer.submit(
                    owner = this,
                    target = target,
                    hand = InteractionHand.MAIN_HAND,
                    mode = placeMode,
                    priority = ROTATION_PRIORITY,
                    speed = rotationSpeed.value,
                    silentSlot = slot,
                    serverSlot = silent.value,
                    onPlaced = { highlight(target.pos) },
                )

                placedThisTick.add(target.pos)
                placed++
            }

            if (placed > 0 && placeMode == PlaceMode.PACKET) BlockPlacer.restoreLook()
        }

        withBlock(slot, burst)

        if (placed > 0) idleTicks = 0 else stalled()
    }

    /** The click for [pos]: against a block beside it, else in mid-air with Air Place on, else built up to past the cells in [skip]. */
    private fun targetFor(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
        skip: Set<BlockPos> = emptySet(),
    ): PlacementTarget? {
        if (airPlace.value && pos !in skip) {
            BlockPlacer.resolve(world, player, pos)?.let { return it }
            BlockPlacer.resolveAir(world, player, pos, BlockPlacer.defaultAirClick())?.let { return it }
        }
        return BlockPlacer.resolveOrSupport(world, player, pos, skip)
    }

    /** Runs [action] with the block in hand: on the server only while Silent is on, so the hotbar on screen never moves. */
    private fun withBlock(
        slot: Int,
        action: () -> Unit,
    ): Boolean = if (silent.value) InventoryManager.withServerSlot(slot, action) else InventoryManager.withSlot(slot, action)

    /** Nothing placeable for a while: let the rotation and the hotbar go, but stay on for the next gap. */
    private fun stalled() {
        idleTicks++
        if (idleTicks < STALL_TICKS) return

        RotationManager.withdraw(this)
        InventoryManager.releaseSlot(this)
    }

    /**
     * The block the ring goes around: where Surround was turned on while it disables on leaving, so a nudge doesn't
     * move the ring; otherwise wherever you stand.
     */
    private fun ringBase(player: LocalPlayer): BlockPos {
        val here = BlockPos.containing(player.x, player.y, player.z)
        if (!autoDisable.keepsSpot) return here
        return autoDisable.anchor ?: here
    }

    /** The blocks the player's feet stand in: one, or up to four with Dynamic on. */
    private fun collectFeet(
        player: LocalPlayer,
        base: BlockPos,
    ) {
        feet.clear()
        if (!dynamic.value) {
            feet.add(base)
            return
        }
        val box = player.boundingBox
        val y = base.y
        for (x in floorInt(box.minX + FEET_INSET)..floorInt(box.maxX - FEET_INSET)) {
            for (z in floorInt(box.minZ + FEET_INSET)..floorInt(box.maxZ - FEET_INSET)) {
                feet.add(BlockPos(x, y, z))
            }
        }
    }

    private fun floorInt(v: Double) = kotlin.math.floor(v).toInt()

    private fun collectMissing(
        world: Level,
        player: LocalPlayer,
    ) {
        missing.clear()
        ring.clear()
        collectIgnored(world, player)

        val level = coverage.current
        val diagonals = level != "Basic"
        val head = level == "Full" || level == "Sealed" || (smartFace.value && faceHits > SMART_FACE_HITS)

        if (antiCity.value) {
            val now = System.currentTimeMillis()
            beingMined.entries.removeIf { now - it.value > CITY_MEMORY_MS }
            // First, so the counter goes out before the rest of the ring's repairs.
            for (base in feet) {
                for (side in SIDES) {
                    val ringBlock = base.offset(side.x, 0, side.z)
                    if (ringBlock in beingMined) addIfNeeded(world, player, ringBlock.above())
                }
            }
        }

        for (base in feet) {
            for (side in SIDES) addIfNeeded(world, player, base.offset(side.x, 0, side.z))
            if (floor.value) addIfNeeded(world, player, base.below())
            if (diagonals) for (corner in CORNERS) addIfNeeded(world, player, base.offset(corner.x, 0, corner.z))
            if (head) {
                val up = base.above()
                for (side in SIDES) addIfNeeded(world, player, up.offset(side.x, 0, side.z))
                for (corner in CORNERS) addIfNeeded(world, player, up.offset(corner.x, 0, corner.z))
            }
            if (level == "Sealed" || headBlock.value) addIfNeeded(world, player, base.above(2))
        }

        if (extend.value) extendAroundPlayers(world, player)
    }

    private fun addIfNeeded(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        // With several feet blocks, a neighbour of one can be another one, or already listed.
        if (pos in feet || pos in missing || pos in ignored) return
        ring.add(pos)
        if (!BlockPlacer.canOccupy(world, pos)) return
        if (!player.isWithinBlockInteractionRange(pos, 0.0)) return
        missing.add(pos)
    }

    /** Whether [pos] is a cell of the feet-level ring: a crystal standing on it is level with your face. */
    private fun onFeetRing(pos: BlockPos): Boolean = feet.any { base -> SIDES.any { side -> pos == base.offset(side.x, 0, side.z) } }

    /**
     * Block Ignore. Mining: the block SpeedMine waits to break again, which a refill would hand back. Enemy: a cell
     * around an unburrowed enemy close by, as it shields them too.
     */
    private fun collectIgnored(
        world: Level,
        player: LocalPlayer,
    ) {
        ignored.clear()
        val mode = blockIgnore.current
        if (mode == IGNORE_MINING || mode == IGNORE_BOTH) ModuleManager.get<SpeedMine>()?.rebreakSpot()?.let { ignored.add(it) }
        if (mode != IGNORE_ENEMY && mode != IGNORE_BOTH) return
        for (other in world.players()) {
            if (other === player || !other.isAlive || FriendManager.isFriend(other.uuid)) continue
            if (other.distanceTo(player) > ENEMY_REACH) continue
            val cell = other.blockPosition()
            if (Holes.isSolid(world, cell)) continue
            for (side in SIDES) ignored.add(cell.offset(side.x, 0, side.z))
        }
    }

    /** Extend: a feet-level ring cell another player stands in gets its own sides and floor filled. */
    private fun extendAroundPlayers(
        world: Level,
        player: LocalPlayer,
    ) {
        occupied.clear()
        for (base in feet) {
            for (side in SIDES) {
                val cell = base.offset(side.x, 0, side.z)
                val box = AABB(cell)
                val taken = world.getEntitiesOfClass(Player::class.java, box) { it !== player && it.isAlive && it.boundingBox.intersects(box) }
                if (taken.isNotEmpty()) occupied.add(cell)
            }
        }
        for (cell in occupied) {
            for (side in SIDES) addIfNeeded(world, player, cell.offset(side.x, 0, side.z))
            if (floor.value) addIfNeeded(world, player, cell.below())
        }
    }

    private fun orderByThreat(player: LocalPlayer) {
        val threat = TargetManager.query(TargetManager.Filter(range = THREAT_RANGE, players = true))

        if (threat != null) {
            threatX = threat.x
            threatZ = threat.z
        } else {
            threatX = player.x
            threatZ = player.z
        }

        missing.sortWith(byThreat)
    }

    /** Walks onto the block centre with the movement keys; Grim simulates set velocity and flags it. */
    private fun steerToCentre(event: MovementInputEvent) {
        val goal = centreGoal ?: return
        val player = mc.player ?: return
        // Never fight the player's own keys.
        if (!player.onGround() || event.hasInput || event.jump) return

        val dx = goal.x - player.x
        val dz = goal.z - player.z
        val distance = sqrt(dx * dx + dz * dz)
        // Momentum carries on after the keys are let go, so stop short by about a tick and a half of it.
        if (distance <= CENTRE_EPSILON + player.deltaMovement.horizontalDistance() * 1.5) return

        val cameraYaw = RotationManager.cameraYaw(player)
        val yaw = Math.toRadians(cameraYaw.toDouble())
        val s = sin(yaw)
        val c = cos(yaw)
        val keys = MovementFix.remap(((dx * c + dz * s) / distance).toFloat(), ((dz * c - dx * s) / distance).toFloat(), cameraYaw, cameraYaw) ?: return
        val vector = Vec2(keys.strafe.toFloat(), keys.forward.toFloat()).normalized()
        event.sideways = vector.x
        event.forward = vector.y
        event.sprint = false
    }

    private fun findBlockSlot(player: LocalPlayer): Int? {
        val inventory = player.inventory

        for (i in 0..8) {
            val item = inventory.getItem(i).item as? BlockItem ?: continue
            if (item.block == Blocks.OBSIDIAN) return i
            if (useEnderChest.value && item.block == Blocks.ENDER_CHEST) return i
        }

        return null
    }

    override fun onDisable() {
        centreGoal = null
        missing.clear()
        ring.clear()
        occupied.clear()
        ignored.clear()
        faceHits = 0
        placements.clear()
        placedThisTick.clear()
        tickCounter = 0
        idleTicks = 0
        RotationManager.withdraw(this)
        InventoryManager.releaseSlot(this)
        ActionScheduler.cancel(this)
        CombatCoordinator.release(this)
    }

    override fun onReset(reason: ResetReason) = onDisable()

    private companion object {
        const val PAGE_SHAPE = "Shape"
        const val PAGE_PLACE = "Place"
        const val PAGE_OPTIONS = "Options"

        // Above AutoCrystal (20) and AutoCity: a gap in the ring is the thing that gets you killed.
        const val ROTATION_PRIORITY = CombatPriority.SURROUND
        const val SLOT_PRIORITY = 60

        const val THREAT_RANGE = 12f

        /** Smart Face adds the head ring after more than this many crystals on top of the feet ring. */
        const val SMART_FACE_HITS = 3

        /** How close an enemy is for Block Ignore to leave their walls alone. */
        const val ENEMY_REACH = 4f

        const val IGNORE_NONE = "None"
        const val IGNORE_MINING = "Mining"
        const val IGNORE_ENEMY = "Enemy"
        const val IGNORE_BOTH = "Both"

        const val STALL_TICKS = 40

        /** A mined ring block is remembered this long after its last progress update. */
        const val CITY_MEMORY_MS = 3000L

        const val HIGHLIGHT_MS = 450L
        const val MAX_HIGHLIGHTS = 32

        const val CENTRE_EPSILON = 0.08

        /** Keeps a box sitting exactly on a block edge from counting the next block too. */
        const val FEET_INSET = 1.0E-3

        val SIDES = listOf(BlockPos(1, 0, 0), BlockPos(-1, 0, 0), BlockPos(0, 0, 1), BlockPos(0, 0, -1))
        val CORNERS = listOf(BlockPos(1, 0, 1), BlockPos(1, 0, -1), BlockPos(-1, 0, 1), BlockPos(-1, 0, -1))
    }
}
