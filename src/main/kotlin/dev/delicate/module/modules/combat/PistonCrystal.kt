package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.world.SpeedMine
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.DamageManager
import dev.delicate.util.combat.Holes
import dev.delicate.util.combat.NetworkModel
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.combat.crystal.CrystalGeometry
import dev.delicate.util.combat.crystal.CrystalTracker
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PistonAim
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.rotation.RotationUtil
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.ExperienceOrb
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.piston.PistonBaseBlock
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext
import kotlin.math.abs
import kotlin.math.max

/**
 * Pushes a crystal into the block a holed enemy's head is in, past their surround. The order is fixed because a
 * crystal's 2-wide box blocks the cells around it: the piston first, then the crystal, then the power behind or under
 * the piston.
 */
class PistonCrystal :
    Module(
        name = "PistonCrystal",
        description = "Pushes a crystal into a holed enemy's head space with a piston and hits it there, for many times the damage of one beside them",
        category = Category.COMBAT,
    ) {
    private val page = pages(PAGE_TARGET, PAGE_PLACE, PAGE_RENDER)

    private val range = float("Range", "How far a target may be", 5f, 2f, 7f).on(page, PAGE_TARGET)
    private val onlyHoled = bool("Only Holed", "Only go for a target standing in a hole", true).on(page, PAGE_TARGET)
    private val mineCover =
        bool(
            "Mine Cover",
            "When a target has shut themselves in, have SpeedMine dig out the one block in the way, then push the crystal through " +
                "the gap. Needs SpeedMine on in Packet mode",
            true,
        ).on(page, PAGE_TARGET)
    private val ignoreNaked = bool("Ignore Nakeds", "Skip players wearing no armour", true).on(page, PAGE_TARGET)
    private val fakePlayers = bool("Fake Players", "Also go for practice dummies", false).on(page, PAGE_TARGET)
    private val minDamage = float("Min Damage", "The least the pushed crystal has to deal them", 8f, 0f, 36f).on(page, PAGE_TARGET)
    private val maxSelf =
        float(
            "Max Self",
            "The most it may deal you. The piston only faces them from the far side, so you stand close to the blast",
            12f,
            0f,
            36f,
        ).on(page, PAGE_TARGET)

    private val support =
        bool("Support", "Put obsidian under the piston and the power when there is nothing to place them against", true)
            .on(page, PAGE_PLACE)
    private val rotate =
        bool(
            "Rotate",
            "Aim at each block clicked and the crystal hit. Off sends no look at all: clicks go out on the look the server already " +
                "holds, and as a piston faces by that look, one only goes down once your own look points along the push",
            true,
        ).on(page, PAGE_PLACE)
    private val freeLook =
        bool(
            "Free Look",
            "Turn along the push even when that look misses the block clicked, which reaches every side from anywhere. " +
                "Servers that check clicks, such as Grim, refuse it",
            false,
        ).on(page, PAGE_PLACE)
    private val delay = int("Delay", "Milliseconds between placements", 0, 0, 500).on(page, PAGE_PLACE)
    private val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 180f, 20f, 180f).on(page, PAGE_PLACE) { rotate.value }
    private val raytrace =
        bool("Raytrace", "Only click points the eye sees with nothing in the way, for servers that check it", false)
            .on(page, PAGE_PLACE)

    private val render = bool("Render", "Draw the piston and where its power goes", true).on(page, PAGE_RENDER)
    private val renderColor =
        color("Render Color", default = ModColor(255, 90, 60, 160)).on(page, PAGE_RENDER) { render.value }

    private val timer = Timer()
    private var target: LivingEntity? = null

    /** The line being worked: kept while it holds, so a half-built round is finished, not restarted. */
    private var side: Direction? = null
    private var rise = 0

    /** The block SpeedMine is digging out of [side]'s line for us. */
    private var digging: BlockPos? = null

    /**
     * When the last crystal click, power click and hit went out. The client draws a block at once but a crystal only
     * once the server spawns it, so the next click waits for that.
     */
    private var crystalAt = 0L
    private var clickTick = -1
    private var poweredAt = 0L
    private var hitAt = 0L

    private val cells = ArrayList<BlockPos>(2)

    override val info: String? get() = target?.name?.string

    override fun onEnable() {
        timer.reset()

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            tick(player, level)
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || !render.value || cells.isEmpty()) return@onEvent
            val rgb = renderColor.value.rgb
            val alpha = renderColor.value.a / 255f
            event.ctx.draw { for (pos in cells) BoxStyle.draw(this, AABB(pos), rgb, alpha) }
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        CombatCoordinator.release(this)
        RotationManager.withdraw(this)
        ActionScheduler.cancel(this)
        target = null
        side = null
        digging = null
        cells.clear()
    }

    private fun tick(
        player: LocalPlayer,
        level: Level,
    ) {
        val found =
            TargetManager.queryShared(
                TargetManager.Filter(range = range.value, fakePlayers = fakePlayers.value, ignoreNaked = ignoreNaked.value),
                target,
            )
        if (found == null) {
            release()
            return
        }
        if (found !== target) {
            side = null
            digging = null
        }
        target = found

        val holed = Holes.isHole(level, found.blockPosition())
        val kit = if (holed || (!onlyHoled.value && found.onGround())) kit(player) else null
        val plan = kit?.let { plan(level, player, found, it) }
        val cover = if (kit != null && (plan == null || plan.slow)) cover(level, player, found, kit, plan) else null
        if (cover != null) return dig(cover)
        digging = null
        if (plan == null) {
            release()
            target = found
            return
        }
        side = plan.side
        rise = plan.rise

        cells.clear()
        cells.add(plan.piston)
        (plan.power ?: plan.powerClick?.pos)?.let { cells.add(it) }
        CombatCoordinator.reserve(this, cells)
        CombatCoordinator.holdCrystals(this)

        if (!ActionScheduler.hasPending(this)) step(player, level, plan)
    }

    /** What the hotbar holds for a round, by slot, -1 for none. */
    private class Kit(
        val piston: Int,
        val power: Int,
        val crystal: Int,
        val obsidian: Int,
        val crystalInOffhand: Boolean,
    ) {
        val hasCrystal: Boolean get() = crystal >= 0 || crystalInOffhand
    }

    private fun kit(player: LocalPlayer) = Kit(
        piston = InventoryManager.findHotbarSlot(Items.PISTON, Items.STICKY_PISTON),
        power = InventoryManager.findHotbarSlot(Items.REDSTONE_BLOCK),
        crystal = InventoryManager.findHotbarSlot(Items.END_CRYSTAL),
        obsidian = if (support.value) InventoryManager.findHotbarSlot(Items.OBSIDIAN) else -1,
        crystalInOffhand = player.offhandItem.`is`(Items.END_CRYSTAL),
    )

    private class Plan(
        val side: Direction,
        val rise: Int,
        /** The block the crystal is placed on. */
        val base: BlockPos,
        /** The cell the crystal starts in. */
        val spot: BlockPos,
        val piston: BlockPos,
        /** Null while a piston stands at [piston]. */
        val aim: PistonAim.Aim?,
        /** Obsidian the next step still needs placed first. */
        val footing: PlacementTarget?,
        /** A redstone block touching the piston. */
        val power: BlockPos?,
        val powerClick: PlacementTarget?,
        val crystal: EndCrystal?,
        val damage: Float,
        val kit: Kit,
        /** A drop lies where the crystal goes: the piston fires empty first, which pushes it on into the target's cell. */
        val sweep: Boolean,
    ) {
        /** All the line can do is wait for SpeedMine to dig the last round's power out of the way. */
        val waitsOnMining: Boolean get() = crystal == null && power != null

        /** A dig or an empty push has to come before the round. */
        val slow: Boolean get() = waitsOnMining || sweep
    }

    /**
     * The line to work: the one already started, else the hardest hitting. Lines that must first wait for a dig or a
     * drop come after any that are ready now.
     */
    private fun plan(
        level: Level,
        player: LocalPlayer,
        target: LivingEntity,
        kit: Kit,
    ): Plan? {
        val current = side?.let { sidePlan(level, player, target, kit, rise, it) }
        if (current != null && !current.slow) return current

        var best: Plan? = null
        var waiting: Plan? = null
        for (up in 0..MAX_RISE) {
            for (direction in Direction.Plane.HORIZONTAL) {
                val plan = sidePlan(level, player, target, kit, up, direction) ?: continue
                if (plan.slow) {
                    if (waiting == null || plan.damage > waiting.damage) waiting = plan
                } else if (best == null || plan.damage > best.damage) {
                    best = plan
                }
            }
        }
        return best ?: current ?: waiting
    }

    /** The round from [direction], with the crystal pushed in [rise] blocks over the target's head height. */
    private fun sidePlan(
        level: Level,
        player: LocalPlayer,
        target: LivingEntity,
        kit: Kit,
        rise: Int,
        direction: Direction,
    ): Plan? {
        val floor = target.blockPosition().above(rise)
        val base = floor.relative(direction)
        val spot = base.above()
        val end = floor.above()
        val piston = spot.relative(direction)

        if (!CrystalGeometry.isBaseBlock(level, base.x, base.y, base.z)) return null
        if (!level.getBlockState(end).getCollisionShape(level, end).isEmpty) return null
        if (!player.isWithinBlockInteractionRange(base, 0.0)) return null
        if (AntiCheatConfig.strictDirection && !BlockPlacer.isFaceVisible(level, player, base, Direction.UP)) return null
        if (!player.isWithinEntityInteractionRange(CrystalGeometry.crystalEntityBox(floor.x, floor.y, floor.z), 0.0)) return null

        val blast = Vec3(end.x + 0.5, end.y.toDouble(), end.z + 0.5)
        val damage = DamageManager.crystalDamageAt(blast, target, target.boundingBox)
        val self = DamageManager.crystalDamageAt(blast, player, player.boundingBox)
        if (damage < minDamage.value || self > maxSelf.value || self >= player.health + player.absorptionAmount) return null

        val crystal = crystalOn(level, spot, direction)
        val power = powerBeside(level, piston, spot)
        val mines = ModuleManager.get<SpeedMine>()?.acceptsRequests() == true
        // Left over from the last round, it would fire the next piston with nothing in front of it.
        if (crystal == null && power != null && !mines) return null
        if (crystal == null && !kit.hasCrystal) return null
        // A dropped item where the crystal goes blocks it, so the piston fires empty to push the item on, and SpeedMine
        // then removes that power.
        val sweep = crystal == null && !spotClear(level, base)
        if (sweep && (!mines || !onlyDrops(level, base))) return null
        if (power == null && kit.power < 0) return null

        val state = level.getBlockState(piston)
        val built = state.block is PistonBaseBlock
        // The client guesses the facing from the camera; only the server's answer counts.
        if (built && !BlockPlacer.awaitingServer(piston) && state.getValue(BlockStateProperties.FACING) != direction.opposite) return null

        var aim: PistonAim.Aim? = null
        var footing: PlacementTarget? = null
        if (!built && !state.`is`(Blocks.MOVING_PISTON) && crystal == null) {
            if (kit.piston < 0 || !level.getBlockState(spot).isAir) return null
            if (!BlockPlacer.canOccupy(level, piston) || !level.isUnobstructed(Blocks.PISTON.defaultBlockState(), piston, CollisionContext.empty())) return null
            aim = pistonAim(level, player, piston, direction)
            if (aim == null) footing = pistonFooting(level, player, piston, direction, kit) ?: return null
        }

        val powerClick = if (power != null) null else powerClick(level, player, piston, direction, footing)
        val powerFooting = if (power != null || powerClick != null) null else powerFooting(level, player, piston, direction, kit) ?: return null
        val footed = footing ?: powerFooting.takeIf { built }
        return Plan(direction, rise, base, spot, piston, aim, footed, power, powerClick, crystal, damage, kit, sweep)
    }

    /**
     * How to place the piston at [piston] facing back along [direction], treating [excluded] as mined. With Rotate off
     * only the look the server already holds will do.
     */
    private fun pistonAim(
        level: Level,
        player: LocalPlayer,
        piston: BlockPos,
        direction: Direction,
        excluded: BlockPos? = null,
    ): PistonAim.Aim? {
        if (!rotate.value) return PistonAim.fromHeldLook(level, player, piston, direction, !freeLook.value, raytrace.value, excluded = excluded)
        if (!freeLook.value) return PistonAim.find(level, player, piston, direction, raytrace.value, excluded = excluded)
        return BlockPlacer.resolve(level, player, piston)?.let { PistonAim.Aim(it, direction.toYRot(), 0f, 1f) }
    }

    /** Obsidian under the piston, when the click on it will still turn the piston the right way. */
    private fun pistonFooting(
        level: Level,
        player: LocalPlayer,
        piston: BlockPos,
        direction: Direction,
        kit: Kit,
        excluded: BlockPos? = null,
    ): PlacementTarget? {
        if (kit.obsidian < 0) return null
        val below = piston.below()
        val faces =
            when {
                !rotate.value ->
                    PistonAim.fromHeldLook(level, player, piston, direction, !freeLook.value, raytrace.value, below, excluded) != null

                freeLook.value -> true

                else -> PistonAim.find(level, player, piston, direction, raytrace.value, below, excluded) != null
            }
        if (!faces) return null
        return BlockPlacer.resolve(level, player, below)
    }

    /** Where the redstone block goes: the only cells beside the piston a crystal in front of it leaves open. */
    private fun powerClick(
        level: Level,
        player: LocalPlayer,
        piston: BlockPos,
        direction: Direction,
        footing: PlacementTarget?,
    ): PlacementTarget? {
        for (cell in arrayOf(piston.below(), piston.relative(direction))) {
            if (cell == footing?.pos) continue
            BlockPlacer.resolve(level, player, cell)?.let { return it }
        }
        return null
    }

    /** Obsidian under the cell behind the piston, for the redstone block to go on. */
    private fun powerFooting(
        level: Level,
        player: LocalPlayer,
        piston: BlockPos,
        direction: Direction,
        kit: Kit,
    ): PlacementTarget? {
        if (kit.obsidian < 0) return null
        val below = piston.relative(direction).below()
        if (!player.isWithinBlockInteractionRange(below, 0.0)) return null
        if (AntiCheatConfig.strictDirection && !BlockPlacer.isFaceVisible(level, player, below, Direction.UP)) return null
        return BlockPlacer.resolve(level, player, below)
    }

    /** Whether no entity stops a crystal going on [base]: vanilla refuses one over so much as a dropped item. */
    private fun spotClear(
        level: Level,
        base: BlockPos,
    ): Boolean = level.getEntities(null, CrystalGeometry.placementBox(base.x, base.y, base.z)).isEmpty()

    /** Whether all that stops a crystal going on [base] is drops, which a piston pushes along as it would the crystal. */
    private fun onlyDrops(
        level: Level,
        base: BlockPos,
    ): Boolean = level.getEntities(null, CrystalGeometry.placementBox(base.x, base.y, base.z)).all { it is ItemEntity || it is ExperienceOrb }

    private fun powerBeside(
        level: Level,
        piston: BlockPos,
        front: BlockPos,
    ): BlockPos? {
        for (direction in Direction.entries) {
            val next = piston.relative(direction)
            if (next != front && level.getBlockState(next).`is`(Blocks.REDSTONE_BLOCK)) return next
        }
        return null
    }

    /** The crystal on the line from [spot] to the target, however far along it. */
    private fun crystalOn(
        level: Level,
        spot: BlockPos,
        direction: Direction,
    ): EndCrystal? {
        val line = AABB(spot).minmax(AABB(spot.relative(direction.opposite)))
        return level.getEntitiesOfClass(EndCrystal::class.java, line) { it.isAlive && pushed(spot, direction, it) >= 0.0 }.firstOrNull()
    }

    /** How far [crystal] has come from [spot] toward the target, or negative when it is not on that line. */
    private fun pushed(
        spot: BlockPos,
        direction: Direction,
        crystal: EndCrystal,
    ): Double {
        val dx = crystal.x - (spot.x + 0.5)
        val dz = crystal.z - (spot.z + 0.5)
        val along = -(dx * direction.stepX + dz * direction.stepZ)
        val across = abs(dx * direction.stepZ) + abs(dz * direction.stepX)
        val onLine = across <= LINE_SLACK && abs(crystal.y - spot.y) <= LINE_SLACK && along >= -LINE_SLACK && along <= MAX_PUSH
        return if (onLine) max(along, 0.0) else -1.0
    }

    /** A block of a target's own cover that, dug out, opens [side]'s line at [rise]. */
    private class Cover(
        val side: Direction,
        val rise: Int,
        val block: BlockPos,
        val piston: BlockPos,
        val damage: Float,
    )

    /**
     * What to dig when no line is open: the current block while it stands, else the one opening the hardest hitting
     * line. A line [waiting] on its own leftover power goes first, as that digs fast.
     */
    private fun cover(
        level: Level,
        player: LocalPlayer,
        target: LivingEntity,
        kit: Kit,
        waiting: Plan?,
    ): Cover? {
        if (!mineCover.value || ModuleManager.get<SpeedMine>()?.acceptsRequests() != true) return null
        val dug = digging
        val held = side?.takeIf { dug != null }?.let { coverPlan(level, player, target, kit, rise, it) }
        if (held != null && held.block == dug) return held
        if (waiting != null) return null

        var best: Cover? = null
        for (up in 0..MAX_RISE) {
            for (direction in Direction.Plane.HORIZONTAL) {
                val cover = coverPlan(level, player, target, kit, up, direction) ?: continue
                if (best == null || cover.damage > best.damage) best = cover
            }
        }
        return best
    }

    /**
     * The one block closing the round from [direction] at [rise], when it would otherwise go. Checked as [sidePlan]
     * will once it is gone, so a dig never opens a useless line.
     */
    private fun coverPlan(
        level: Level,
        player: LocalPlayer,
        target: LivingEntity,
        kit: Kit,
        rise: Int,
        direction: Direction,
    ): Cover? {
        if (kit.piston < 0 || kit.power < 0 || !kit.hasCrystal) return null
        val floor = target.blockPosition().above(rise)
        val base = floor.relative(direction)
        val spot = base.above()
        val end = floor.above()
        val piston = spot.relative(direction)

        val spotShut = !level.getBlockState(spot).isAir
        val endShut = !level.getBlockState(end).getCollisionShape(level, end).isEmpty
        // Open already, which is the round's own business, or shut twice over.
        if (spotShut == endShut) return null
        val block = if (spotShut) spot else end
        val state = level.getBlockState(block)
        // Bedrock never breaks, and a piston part is a round of ours under way.
        if (block == target.blockPosition().below() || !BlockBreaker.isBreakable(state, level, block)) return null
        if (state.block is PistonBaseBlock || state.`is`(Blocks.PISTON_HEAD) || state.`is`(Blocks.MOVING_PISTON)) return null
        if (!player.isWithinBlockInteractionRange(block, 0.0)) return null

        if (!CrystalGeometry.isBaseBlock(level, base.x, base.y, base.z)) return null
        if (!player.isWithinBlockInteractionRange(base, 0.0)) return null
        if (AntiCheatConfig.strictDirection && !BlockPlacer.isFaceVisible(level, player, base, Direction.UP)) return null
        if (!player.isWithinEntityInteractionRange(CrystalGeometry.crystalEntityBox(floor.x, floor.y, floor.z), 0.0)) return null
        if (!BlockPlacer.canOccupy(level, piston) || !level.isUnobstructed(Blocks.PISTON.defaultBlockState(), piston, CollisionContext.empty())) return null

        val blast = Vec3(end.x + 0.5, end.y.toDouble(), end.z + 0.5)
        val damage = DamageManager.crystalDamageAt(blast, target, target.boundingBox, removed = block)
        val self = DamageManager.crystalDamageAt(blast, player, player.boundingBox, removed = block)
        if (damage < minDamage.value || self > maxSelf.value || self >= player.health + player.absorptionAmount) return null

        if (pistonAim(level, player, piston, direction, block) == null && pistonFooting(level, player, piston, direction, kit, block) == null) return null
        if (powerClick(level, player, piston, direction, null) == null && powerFooting(level, player, piston, direction, kit) == null) return null
        return Cover(direction, rise, block.immutable(), piston, damage)
    }

    /** Has SpeedMine dig [cover] out, holding its line meanwhile so the round goes in through the gap it leaves. */
    private fun dig(cover: Cover) {
        side = cover.side
        rise = cover.rise
        digging = cover.block
        cells.clear()
        cells.add(cover.piston)
        cells.add(cover.block)
        // Kept from AutoTrap and the like, which would fill the gap again, and from crystals going off by the line.
        CombatCoordinator.reserve(this, cells)
        CombatCoordinator.holdCrystals(this)
        // Under stricter checks SpeedMine will not dig without the look.
        RotationManager.withdraw(this)
        ModuleManager.get<SpeedMine>()?.request(cover.block)
    }

    /** One step of the round, read from the world each tick so a refused click or a lost crystal is simply tried again. */
    private fun step(
        player: LocalPlayer,
        level: Level,
        plan: Plan,
    ) {
        val now = System.currentTimeMillis()
        val rtt = NetworkModel.rttMs().toLong()
        val crystal = plan.crystal
        val state = level.getBlockState(plan.piston)
        val built = state.block is PistonBaseBlock
        val stalled = plan.power != null && now - poweredAt > rtt + PUSH_WAIT_MS

        when {
            // In place, in the piston's way, or the push never came.
            crystal != null && (!built || stalled || pushed(plan.spot, plan.side, crystal) >= PUSHED) -> hit(player, crystal, now, rtt)

            // On its way: be looking at it when it gets there.
            crystal != null && plan.power != null -> aim(player, crystal.boundingBox.center)

            // Hands the look over too: under stricter checks SpeedMine will not dig without it.
            crystal == null && plan.power != null -> {
                RotationManager.withdraw(this)
                ModuleManager.get<SpeedMine>()?.request(plan.power)
            }

            // The server has yet to say how the piston came out, or it is moving back.
            BlockPlacer.awaitingServer(plan.piston) || state.`is`(Blocks.MOVING_PISTON) -> return

            built && state.getValue(BlockStateProperties.EXTENDED) -> return

            !timer.passed(delay.value.toLong()) || player.tickCount == clickTick || now - crystalAt < rtt + CLICK_WAIT_MS -> return

            plan.footing != null -> place(plan.footing, plan.kit.obsidian)

            !built -> placePiston(player, plan)

            crystal == null && !plan.sweep -> placeCrystal(player, plan)

            else -> placePower(plan)
        }
    }

    private fun clicked() {
        timer.reset()
        clickTick = mc.player?.tickCount ?: -1
    }

    private fun place(
        target: PlacementTarget,
        slot: Int?,
        hand: InteractionHand = InteractionHand.MAIN_HAND,
        then: () -> Unit = {},
    ) {
        if (!rotate.value) {
            BlockPlacer.placeNow(this, target, hand, look = false, silentSlot = slot, silent = true) {
                clicked()
                then()
            }
            return
        }
        BlockPlacer.submit(
            owner = this,
            target = target,
            hand = hand,
            mode = PlaceMode.STRICT,
            priority = ROTATION_PRIORITY,
            speed = rotationSpeed.value,
            silentSlot = slot,
            onPlaced = {
                clicked()
                then()
            },
            silent = true,
        )
    }

    private fun placePiston(
        player: LocalPlayer,
        plan: Plan,
    ) {
        val aim = plan.aim ?: return
        if (rotate.value) RotationManager.submit(this, aim.yaw, aim.pitch, ROTATION_PRIORITY, rotationSpeed.value, silent = true)

        // The server places by the look it holds, so wait until that look points along the push.
        val held = RotationManager.heldLook() ?: return
        if (PistonAim.lead(held.x, held.y, plan.side) <= 0f || !PistonAim.settled()) return
        if (!freeLook.value && !Interactions.heldLookMeets(player, AABB(aim.target.support), player.blockInteractionRange())) return

        // The head goes into the crystal's spot, which SpeedMine still watches after digging a cover out of it, to break it again.
        ModuleManager.get<SpeedMine>()?.leave(plan.spot)
        BlockPlacer.placeNow(this, aim.target, look = false, silentSlot = plan.kit.piston, silent = true, onPlaced = ::clicked)
    }

    private fun placeCrystal(
        player: LocalPlayer,
        plan: Plan,
    ) {
        val base = plan.base
        val click = PlacementTarget(plan.spot, base, Direction.UP, CrystalGeometry.topFacePoint(player, base.x, base.y, base.z))
        val offhand = plan.kit.crystalInOffhand
        place(click, plan.kit.crystal.takeIf { !offhand }, if (offhand) InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND) {
            crystalAt = System.currentTimeMillis()
        }
    }

    private fun placePower(plan: Plan) {
        val click = plan.powerClick ?: return
        // SpeedMine still watches this cell for a refill and would break our power before the piston moves.
        ModuleManager.get<SpeedMine>()?.leave(click.pos)
        place(click, plan.kit.power) { poweredAt = System.currentTimeMillis() }
    }

    private fun hit(
        player: LocalPlayer,
        crystal: EndCrystal,
        now: Long,
        rtt: Long,
    ) {
        if (now - hitAt < rtt + TICK_MS) return
        aim(player, crystal.boundingBox.center)
        if (!player.isWithinEntityInteractionRange(crystal, 0.0) || !Interactions.canHit(player, crystal)) return
        if (!Interactions.attack(player, crystal)) return
        hitAt = now
        CrystalTracker.noteAttack(crystal)
    }

    private fun aim(
        player: LocalPlayer,
        point: Vec3,
    ) {
        if (!rotate.value) return
        val (yaw, pitch) = RotationUtil.rotationsTo(Vec3(player.x, player.eyeY, player.z), point)
        RotationManager.submit(this, yaw, pitch, ROTATION_PRIORITY, rotationSpeed.value, silent = true)
    }

    private companion object {
        const val PAGE_TARGET = "Target"
        const val PAGE_PLACE = "Place"
        const val PAGE_RENDER = "Render"

        const val ROTATION_PRIORITY = CombatPriority.TRAP

        /** One rise lifts the line over walls at head height, onto their tops and over the target's head. */
        const val MAX_RISE = 1

        /** A wall past the target stops a crystal half way, and half way deals all but a sliver of the full push. */
        const val PUSHED = 0.45

        /** A piston moves things just over a block; this stays clear of the next line along. */
        const val MAX_PUSH = 1.5
        const val LINE_SLACK = 0.1

        /** The two ticks a crystal click takes to come back from a server with no ping. */
        const val CLICK_WAIT_MS = 100L
        const val PUSH_WAIT_MS = 500L
        const val TICK_MS = 50L
    }
}
