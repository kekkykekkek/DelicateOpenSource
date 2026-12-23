package dev.delicate.module.modules.combat

import dev.delicate.event.ResetReason
import dev.delicate.event.events.PreTickEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.misc.VisualRange
import dev.delicate.module.modules.world.AirPlace
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.ActionScheduler
import dev.delicate.util.Timer
import dev.delicate.util.combat.CombatCoordinator
import dev.delicate.util.combat.CombatPriority
import dev.delicate.util.combat.Holes
import dev.delicate.util.combat.TargetManager
import dev.delicate.util.entity.EntityTracker
import dev.delicate.util.entity.MotionPrediction
import dev.delicate.util.input.Keys
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.rotation.RotationManager
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/** Walls somebody else in. */
class AutoTrap :
    Module(
        name = "AutoTrap",
        description = "Traps a target in obsidian, head first",
        category = Category.COMBAT,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_TRAP, PAGE_PLACE, PAGE_TARGETS, PAGE_MISC)

    val shape = enum("Shape", SHAPES, SHAPE_HEAD, "Cap and head ring, or a full box including the feet").on(page, PAGE_TRAP)
    val cap = bool("Cap", "Place the block above their head first", true).on(page, PAGE_TRAP)
    val range = float("Range", "How far a target may be", 4.5f, 2f, 6f).on(page, PAGE_TRAP)
    private val crawlTrap =
        bool(
            "Crawl Trap",
            "A crawling target is boxed in at the height they crawl, lid first: with the lid down they cannot stand up",
            true,
        ).on(page, PAGE_TRAP)
    private val predict = bool("Predict", "Trap where the target is about to be rather than where they stand", false).on(page, PAGE_TRAP)
    private val predictTicks = int("Predict Ticks", "How many ticks ahead", 2, 1, 6).on(page, PAGE_TRAP) { predict.value }
    private val below = bool("Below", "Also fill the block under them, so they cannot dig down and out", false).on(page, PAGE_TRAP)
    private val antiStep =
        bool("Anti Step", "Also place the block over the cap, so mining the cap alone does not let them jump out", false).on(page, PAGE_TRAP)

    val mode = enum("Mode", MODES, 0, "Strict waits for the turn, Packet does not").on(page, PAGE_PLACE)
    val delay = int("Delay", "Milliseconds between placements", 80, 0, 1000).on(page, PAGE_PLACE)
    val rotationSpeed = float("Rotate Speed", "Degrees per tick while aiming", 175f, 20f, 180f).on(page, PAGE_PLACE)

    val onlyGrounded = bool("Only Grounded", "Skip targets that are flying or falling, unless AirPlace is on", true).on(page, PAGE_TARGETS)
    val disableWhenDone = bool("Disable When Done", "Turn off once the box is closed", false).on(page, PAGE_TARGETS)

    private val onlyHoled =
        bool("Only Holed", "Only trap a target standing in a hole, who cannot just walk out of it", false).on(page, PAGE_TARGETS)
    private val priority = enum("Priority", listOf("Distance", "Health"), 0, "Which target to trap when several are in range").on(page, PAGE_TARGETS)
    private val ignoreNaked = bool("Ignore Naked", "Leave players wearing no armour alone", false).on(page, PAGE_TARGETS)
    private val ignoreCrawl = bool("Ignore Crawl", "Leave a crawling target alone", false).on(page, PAGE_TARGETS)
    private val onlyPhased =
        bool("Only Phased", "Only trap a target standing inside a block, phased in or burrowed, who cannot step out of it", false).on(page, PAGE_TARGETS)
    private val logouts =
        bool(
            "Logouts",
            "With no one else to trap, box in a spot where an enemy logged out, as VisualRange marked it, so they log " +
                "back in trapped. Needs VisualRange on with Logout Spots",
            false,
        ).on(page, PAGE_TARGETS)
    private val enderChest = bool("Ender Chest", "Use ender chests when you run out of obsidian", true).on(page, PAGE_MISC)
    private val render = bool("Render", "Draw the blocks the trap still needs", true).on(page, PAGE_MISC)
    private val renderColor = color("Render Color", default = ModColor(255, 90, 90, 160)).on(page, PAGE_MISC) { render.value }

    private val autoDisable = disableTriggers { page.current == PAGE_TARGETS }

    private val timer = Timer()
    private val missing = ArrayList<BlockPos>(11)
    private val prediction = MotionPrediction()
    private val candidates = ArrayList<LivingEntity>()
    private val logoutSpots = ArrayList<Vec3>()

    override fun onEnable() {
        timer.reset()
        autoDisable.arm()

        onEvent<PreTickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val world = event.mc.level ?: return@onEvent
            if (autoDisable.check(player) != null) {
                disable()
                return@onEvent
            }
            tick(player, world)
        }

        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.END_MAIN || !render.value || missing.isEmpty()) return@onEvent
            val rgb = renderColor.value.rgb
            val alpha = renderColor.value.a / 255f
            event.ctx.draw { for (pos in missing) BoxStyle.draw(this, AABB(pos), rgb, alpha) }
        }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        CombatCoordinator.release(this)
        RotationManager.withdraw(this)
        ActionScheduler.cancel(this)
        // The block a mid-air click was waiting on in the server's hand goes back with it.
        InventoryManager.releaseServerSlot(this)
        missing.clear()
    }

    private fun tick(
        player: LocalPlayer,
        world: Level,
    ) {
        val target = pickTarget(world)
        val logout = if (target == null && logouts.value) nearestLogout(player) else null
        if (target == null && logout == null) {
            release()
            return
        }

        if (target != null && onlyGrounded.value && !target.onGround() && ModuleManager.get<AirPlace>()?.available() != true) {
            release()
            return
        }

        val feet = if (target != null) feetOf(target) else BlockPos.containing(logout!!)
        if (onlyHoled.value && !Holes.isHole(world, feet)) {
            release()
            return
        }

        // Crawling, their whole body is in the feet cell: that cell is the one to box, and the lid is what pins them.
        val crawling = target != null && crawlTrap.value && crawls(target)
        collectMissing(world, player, feet, crawling)

        if (missing.isEmpty()) {
            release()
            if (disableWhenDone.value) disable()
            return
        }

        val slot =
            InventoryManager.findHotbarSlot(Items.OBSIDIAN).takeIf { it >= 0 }
                ?: if (enderChest.value) InventoryManager.findHotbarSlot(Items.ENDER_CHEST) else -1
        if (slot < 0) {
            release()
            return
        }

        if (!timer.passed(delay.value.toLong())) return

        place(world, player, slot)
    }

    /** The shared target when it suits this module's filters, else the best one in range that does. */
    private fun pickTarget(world: Level): LivingEntity? {
        val filter =
            TargetManager.Filter(
                range = range.value + REACH_SLACK,
                players = true,
                fakePlayers = true,
                sort = if (priority.value == 1) TargetManager.Sort.HEALTH else TargetManager.Sort.DISTANCE,
                ignoreNaked = ignoreNaked.value,
            )
        val shared = TargetManager.queryShared(filter) ?: return null
        if (suits(world, shared)) return shared
        val player = mc.player ?: return null
        TargetManager.queryAll(filter, candidates)
        candidates.removeIf { !suits(world, it) }
        return if (priority.value == 1) {
            candidates.minByOrNull { it.health + it.absorptionAmount }
        } else {
            candidates.minByOrNull { player.distanceToSqr(it) }
        }
    }

    private fun suits(
        world: Level,
        target: LivingEntity,
    ): Boolean {
        if (ignoreCrawl.value && crawls(target)) return false
        return !onlyPhased.value || phased(world, target)
    }

    /** Low enough to be crawling, on dry land and not gliding. */
    private fun crawls(target: LivingEntity): Boolean = target.bbHeight < CRAWL_HEIGHT && !target.isInWater && !target.isFallFlying

    /** Standing inside a block: one is in the way just above their feet. */
    private fun phased(
        world: Level,
        target: LivingEntity,
    ): Boolean {
        val box = target.boundingBox
        val probe = AABB(box.minX, target.y + PHASE_PROBE, box.minZ, box.maxX, target.y + PHASE_PROBE * 2, box.maxZ)
        return world.getBlockCollisions(target, probe).iterator().hasNext()
    }

    /** The nearest marked logout spot in reach, with no one standing in it. */
    private fun nearestLogout(player: LocalPlayer): Vec3? {
        ModuleManager.get<VisualRange>()?.enemyLogouts(logoutSpots) ?: return null
        val reach = range.value + REACH_SLACK
        return logoutSpots
            .filter { it.distanceToSqr(player.position()) <= reach * reach }
            .minByOrNull { it.distanceToSqr(player.position()) }
    }

    private fun feetOf(target: LivingEntity): BlockPos {
        if (!predict.value) return target.blockPosition()
        EntityTracker.predictInto(target, predictTicks.value, prediction)
        return BlockPos.containing(prediction.x, prediction.y, prediction.z)
    }

    /** The blocks the trap is still missing, cap first and then the ring nearest to you. */
    private fun collectMissing(
        world: Level,
        player: LocalPlayer,
        feet: BlockPos,
        crawling: Boolean,
    ) {
        missing.clear()

        val head = if (crawling) feet else feet.above()

        if (cap.value || crawling) add(world, player, head.above())

        val ring = listOf(head.north(), head.south(), head.east(), head.west())
        ring
            .sortedBy { it.distToCenterSqr(player.x, player.y, player.z) }
            .forEach { add(world, player, it) }

        if (shape.value == SHAPE_FULL && !crawling) {
            listOf(feet.north(), feet.south(), feet.east(), feet.west())
                .sortedBy { it.distToCenterSqr(player.x, player.y, player.z) }
                .forEach { add(world, player, it) }
        }

        if (below.value) add(world, player, feet.below())
        if (antiStep.value) add(world, player, head.above(2))
    }

    private fun add(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ) {
        if (!BlockPlacer.canOccupy(world, pos)) return
        if (!player.isWithinBlockInteractionRange(pos, 0.0)) return
        if (CombatCoordinator.isCrystalSpace(pos)) return
        missing.add(pos)
    }

    private fun place(
        world: Level,
        player: LocalPlayer,
        slot: Int,
    ) {
        // Keep crystals out of the blocks this is about to fill.
        CombatCoordinator.reserve(this, missing)
        val air = ModuleManager.get<AirPlace>() ?: return
        for (pos in missing) {
            val target = air.clickFor(world, player, pos) ?: continue

            if (mode.value == MODE_PACKET) {
                InventoryManager.swap(slot) {
                    BlockPlacer.submit(
                        owner = this,
                        target = target,
                        hand = InteractionHand.MAIN_HAND,
                        mode = PlaceMode.PACKET,
                        priority = ROTATION_PRIORITY,
                        onPlaced = { air.sent(world, player, target) },
                    )
                    BlockPlacer.restoreLook()
                }
                timer.reset()
                return
            }

            if (ActionScheduler.hasPending(this)) return

            BlockPlacer.submit(
                owner = this,
                target = target,
                hand = InteractionHand.MAIN_HAND,
                mode = PlaceMode.STRICT,
                priority = ROTATION_PRIORITY,
                speed = rotationSpeed.value,
                silentSlot = slot,
                onPlaced = {
                    timer.reset()
                    air.sent(world, player, target)
                },
            )
            return
        }
    }

    private companion object {
        const val PAGE_TRAP = "Trap"
        const val PAGE_PLACE = "Place"
        const val PAGE_TARGETS = "Targets"
        const val PAGE_MISC = "Misc"

        val SHAPES = listOf("Head", "Full")
        const val SHAPE_HEAD = 0
        const val SHAPE_FULL = 1

        val MODES = listOf("Strict", "Packet")
        const val MODE_PACKET = 1

        const val ROTATION_PRIORITY = CombatPriority.TRAP

        /** Shorter than this, a player is crawling or swimming. */
        const val CRAWL_HEIGHT = 1.0f

        /** Targets drift; a little slack stops the trap dropping them between ticks. */
        const val REACH_SLACK = 1.5f

        /** How far above their feet Only Phased looks for a block they stand in. */
        const val PHASE_PROBE = 0.1
    }
}
