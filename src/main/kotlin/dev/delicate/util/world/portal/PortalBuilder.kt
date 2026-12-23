package dev.delicate.util.world.portal

import dev.delicate.util.ActionScheduler
import dev.delicate.util.anticheat.AntiCheatConfig
import dev.delicate.util.player.AirClick
import dev.delicate.util.player.AirTrial
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.Interactions
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.player.PlacementTarget
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.world.portal.PortalHotbar.Companion.OFFHAND
import dev.delicate.util.world.portal.PortalSettings.Companion.AIR_DIRECT
import dev.delicate.util.world.portal.PortalSettings.Companion.MODE_PACKET
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import kotlin.math.ceil

/** Clears the spot and lays the frame, scaffolding or climbing to reach a block it can't click from where you stand. */
class PortalBuilder(
    private val owner: Any,
    private val cfg: PortalSettings,
    private val host: PortalHost,
    private val hotbar: PortalHotbar,
    private val airTrial: AirTrial,
    private val rotationPriority: Int,
) {
    private val job: PortalJob get() = host.job

    /** Digs out the next thing in the way. True while it's busy with that. */
    fun clearWay(
        level: Level,
        player: LocalPlayer,
        plan: PortalPlan,
    ): Boolean {
        job.obstacles.clear()
        for (pos in plan.frame) {
            val state = level.getBlockState(pos)
            if (!state.`is`(Blocks.OBSIDIAN) && !state.canBeReplaced()) job.obstacles.add(pos)
        }
        for (pos in plan.interior) {
            if (!PortalSite.isOpen(level.getBlockState(pos))) job.obstacles.add(pos)
        }

        if (job.obstacles.isEmpty()) {
            host.stopDigging()
            return false
        }

        if (!cfg.clear.value) {
            host.stopDigging()
            host.waitFor("Something is in the way of the portal. Turn on Clear or move it.")
            return false
        }

        var best: BlockPos? = null
        var underfoot = false
        var outOfReach = false
        var solid = false
        val eye = player.eyePosition

        for (pos in job.obstacles) {
            val state = level.getBlockState(pos)

            if (!player.isWithinBlockInteractionRange(pos, 0.0)) {
                outOfReach = true
                continue
            }

            if (!BlockBreaker.isBreakable(state, level, pos)) {
                // Liquid can't be dug: fill it with a throwaway block, then dig that.
                if (state.canBeReplaced() && !state.fluidState.isEmpty) {
                    if (fill(level, player, pos)) return true
                } else {
                    solid = true
                }
                continue
            }

            if (PortalSite.standingOn(player, pos)) {
                underfoot = true
                continue
            }

            val current = best
            if (current == null ||
                pos.y > current.y ||
                (pos.y == current.y && pos.distToCenterSqr(eye) < current.distToCenterSqr(eye))
            ) {
                best = pos
            }
        }

        val target = best
        if (target != null) {
            job.stage = "Digging"
            host.mine(level, player, target)
            return true
        }

        host.stopDigging()
        when {
            underfoot -> host.waitFor("Step off the block that has to be dug out.")
            solid -> host.waitFor("Something it can't dig is in the way of the portal.")
            outOfReach -> host.waitFor("Move closer, something in the way is out of reach.")
        }
        return false
    }

    /** Puts a throwaway block into liquid inside the frame so the spot can be dug clear. */
    private fun fill(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        // Nothing to click against: leave any dig in progress alone.
        val target = targetFor(level, player, pos) ?: return false

        host.stopDigging()
        if (job.placeCooldown > 0 || ActionScheduler.hasPending(owner)) return true

        val slot = hotbar.throwawaySlot(level, player) ?: return true

        job.stage = "Draining"
        host.place(target, slot, remember = false)
        return true
    }

    /** Lays obsidian, or whatever lets the next obsidian go down. True until the frame is whole. */
    fun build(
        level: Level,
        player: LocalPlayer,
        plan: PortalPlan,
    ): Boolean {
        job.missing.clear()
        for (pos in plan.frame) {
            val state = level.getBlockState(pos)
            if (state.`is`(Blocks.OBSIDIAN)) {
                job.attempts.remove(pos)
            } else if (state.canBeReplaced()) {
                job.missing.add(pos)
            }
        }
        if (job.missing.isEmpty()) return false

        host.stopDigging()
        job.stage = "Building ${plan.frame.size - job.missing.size}/${plan.frame.size}"

        val refused = job.missing.firstOrNull { (job.attempts[it] ?: 0) >= MAX_ATTEMPTS }
        if (refused != null) {
            host.stop("The server keeps taking back the block at ${refused.x}, ${refused.y}, ${refused.z}. The area may be protected.")
            return true
        }

        // One placement in flight at a time: a second would replace it before it lands.
        if (job.placeCooldown > 0 || ActionScheduler.hasPending(owner)) return true

        val slot = hotbar.obsidianSlot(player) ?: return true

        val eye = player.eyePosition
        job.missing.sortWith(compareBy<BlockPos> { it.y }.thenBy { it.distToCenterSqr(eye) })

        if (placeFrame(level, player, slot)) return true

        // A block in mid-air is on trial: hear back from the server before trying another or building a way up.
        if (airTrial.onTrial()) return true

        unblock(level, player, plan)
        return true
    }

    private fun placeFrame(
        level: Level,
        player: LocalPlayer,
        slot: Int,
    ): Boolean {
        if (cfg.placeMode.current != MODE_PACKET) {
            val target = nextTarget(level, player, emptySet()) ?: return false
            host.place(target, slot, remember = false)
            return true
        }

        var count = 0
        val sent = HashSet<BlockPos>()
        val burst = {
            while (count < cfg.blocksPerTick.value) {
                val target = nextTarget(level, player, sent) ?: break
                host.place(target, slot.takeIf { it == OFFHAND }, remember = false, mode = PlaceMode.PACKET)
                sent.add(target.pos)
                count++

                // A server that hasn't answered yet gets its mid-air block on its own.
                if (target.air != null && !airTrial.answered(target.air)) break
            }

            if (count > 0) BlockPlacer.restoreLook()
        }

        // The offhand needs no swap; a hotbar slot is held for the whole burst.
        val swapped = if (slot == OFFHAND) burst().let { true } else InventoryManager.swapUnlessHeld(slot, burst)

        // A held slot kept the obsidian out of hand this tick; try again next tick.
        return !swapped || count > 0
    }

    /**
     * The next frame block to place, skipping [sent]: any that can go against a block beside it first, and only then
     * one into mid-air.
     */
    private fun nextTarget(
        level: Level,
        player: LocalPlayer,
        sent: Set<BlockPos>,
    ): PlacementTarget? {
        for (pos in job.missing) {
            if (pos !in sent) supportedTarget(level, player, pos)?.let { return it }
        }
        for (pos in job.missing) {
            if (pos !in sent) airTarget(level, player, pos)?.let { return it }
        }
        return null
    }

    /** A click against a block beside [pos], else one into mid-air when Air Place allows it. */
    private fun targetFor(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): PlacementTarget? = supportedTarget(level, player, pos) ?: airTarget(level, player, pos)

    private fun supportedTarget(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): PlacementTarget? {
        if (!player.isWithinBlockInteractionRange(pos, 0.0)) return null
        return BlockPlacer.resolve(level, player, pos, requireLineOfSight = cfg.raytrace.value)?.takeIf { PortalReach.withinReach(player, it.hit) }
    }

    private fun airTarget(
        level: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): PlacementTarget? {
        val click = airClick() ?: return null
        if (!airTrial.mayClick(pos, click, player)) return null
        return BlockPlacer.resolveAir(level, player, pos, click, cfg.raytrace.value)?.takeIf { PortalReach.withinReach(player, it.hit) }
    }

    /** How to click into mid-air, or null when Air Place is off or this server has refused that way. */
    fun airClick(): AirClick? = airTrial.click(cfg.airPlace.value, cfg.airMode.current == AIR_DIRECT)

    /** The server keeps emptying [pos]: the area may be protected. */
    private fun refused(pos: BlockPos): Boolean = (job.attempts[pos] ?: 0) >= MAX_ATTEMPTS

    /** Nothing could be placed: work out why, and fix what can be fixed. */
    private fun unblock(
        level: Level,
        player: LocalPlayer,
        plan: PortalPlan,
    ) {
        var needsHeight = false
        var lowestNeed = Int.MAX_VALUE
        var stranded: BlockPos? = null
        var floating = false
        var crowded = false
        var outOfReach = 0

        for (pos in job.missing) {
            if (!player.isWithinBlockInteractionRange(pos, 0.0)) {
                outOfReach++
                continue
            }

            if (!BlockPlacer.canOccupy(level, pos)) {
                crowded = true
                continue
            }

            // A face to click, but aiming at it would reach past arm's length.
            val click = airClick()
            if (BlockPlacer.resolve(level, player, pos, requireLineOfSight = cfg.raytrace.value) != null ||
                (click != null && BlockPlacer.resolveAir(level, player, pos, click, cfg.raytrace.value) != null)
            ) {
                outOfReach++
                continue
            }

            if (PortalReach.eyeHeightFor(level, player, pos) != null) {
                needsHeight = true
                lowestNeed = minOf(lowestNeed, pos.y)
                continue
            }

            // Nothing to click: no block beside it at all, or only faces turned away from you.
            if (stranded == null) {
                stranded = pos
                floating = !PortalSite.hasSupport(level, pos)
            }
        }

        // Climbing leaves nothing in front of the doorway, so it comes before scaffolding, except for a block lower
        // down that gets its support while still in reach from the ground.
        val climbable = canClimb(player, plan)
        val lowFirst = stranded != null && stranded.y < lowestNeed
        if (needsHeight && climbable && !lowFirst) {
            climbStep(level, player, plan)
            return
        }

        var heightDepth = Int.MAX_VALUE
        if (stranded != null && cfg.scaffold.value) {
            val spot = PortalReach.scaffoldSpot(level, player, plan, stranded, cfg.raytrace.value, ::refused) { depth -> heightDepth = minOf(heightDepth, depth) }

            // A spot a climb would reach sits nearer the frame than one found further out.
            if (spot != null && !(climbable && heightDepth < spot.depth)) {
                val slot = hotbar.throwawaySlot(level, player) ?: return
                job.stage = "Scaffolding"
                host.place(spot.target, slot, remember = true)
                return
            }
        }

        if (needsHeight || heightDepth != Int.MAX_VALUE) {
            // Climbs, or says why it can't.
            climbToward(level, player, plan)
            return
        }

        host.waitFor(
            when {
                crowded -> "Something is standing where the frame goes."
                stranded != null && !cfg.scaffold.value && floating -> "A frame block would float. Turn on Scaffold, or build against something."
                stranded != null && !cfg.scaffold.value -> "Move so you can see where the next block goes, or turn on Scaffold."
                stranded != null -> "There's nothing to build the frame against."
                outOfReach > 0 -> "Move closer, $outOfReach frame ${if (outOfReach == 1) "block is" else "blocks are"} out of reach."
                else -> "Waiting for the frame."
            },
        )
    }

    /** Whether stacking blocks under you is allowed and gets high enough for the whole frame. */
    private fun canClimb(
        player: LocalPlayer,
        plan: PortalPlan,
    ): Boolean = cfg.climb.value && AntiCheatConfig.strictDirection && job.tower.size + stepsLeft(player, plan) <= cfg.maxClimb.value

    /** Blocks still to climb before the top corners can go down. Checked whole, so it never strands you halfway. */
    private fun stepsLeft(
        player: LocalPlayer,
        plan: PortalPlan,
    ): Int = ceil(plan.topSupport - player.eyeY).toInt().coerceAtLeast(1)

    private fun climbToward(
        level: Level,
        player: LocalPlayer,
        plan: PortalPlan,
    ) {
        if (!cfg.climb.value) {
            host.waitFor("The next block is above your eyes, where the AntiCheat profile won't click. Turn on Climb or stand higher.")
            return
        }

        if (!canClimb(player, plan)) {
            host.waitFor("It would have to climb more than ${cfg.maxClimb.value} blocks. Raise Max Climb, build it smaller, or stand higher.")
            return
        }

        climbStep(level, player, plan)
    }

    /** One block higher: look down, jump, and put a throwaway block where your feet were. */
    fun climbStep(
        level: Level,
        player: LocalPlayer,
        plan: PortalPlan,
    ) {
        job.stage = "Climbing"
        host.stopDigging()

        val feet = player.blockPosition()
        var cell = job.climbCell

        if (cell != null && (cell.x != feet.x || cell.z != feet.z)) {
            // Moved off the column: start the step again from wherever you are.
            cell = null
            job.climbCell = null
        }

        if (cell == null) {
            if (!player.onGround()) {
                host.waitFor("Stand on solid ground so it can climb.")
                return
            }

            if (!level.getBlockState(feet).canBeReplaced()) {
                host.waitFor("Stand on a full block so it can climb.")
                return
            }

            val head = feet.above(2)
            if (!level.getBlockState(head).getCollisionShape(level, head).isEmpty) {
                host.waitFor("There's no room above you to climb.")
                return
            }

            if (plan.isFrame(feet) || plan.isInterior(feet)) return

            cell = feet
            job.climbCell = feet
            job.climbJumps = 0
        }

        job.holdStill = true

        // The block is in. Once you've landed on it, the step is done.
        if (!level.getBlockState(cell).canBeReplaced()) {
            if (player.onGround()) job.climbCell = null
            return
        }

        if (refused(cell)) {
            host.stop("The server keeps taking back the block under you, so it can't climb.")
            return
        }

        val slot = hotbar.throwawaySlot(level, player) ?: return
        val step = cell

        // Risen clear of the cell: put the block in.
        if (job.placeCooldown == 0 && !ActionScheduler.hasPending(owner)) {
            val target = BlockPlacer.resolve(level, player, step)
            if (target != null) {
                host.place(target, slot, remember = true) { job.tower.add(step) }
                return
            }
        }

        // Look straight down first and jump once the server has that look, so the block goes in at the top of the jump.
        RotationManager.submit(owner, player.yRot, 90f, rotationPriority, cfg.rotationSpeed.value)
        if (!player.onGround()) return

        if (job.climbJumps >= MAX_CLIMB_JUMPS) {
            host.windDown("It couldn't get a block under you while jumping, so it stopped climbing.")
            return
        }

        if (Interactions.heldLookMeets(player, AABB(step.below()), player.blockInteractionRange())) {
            job.jumpNow = true
            job.climbJumps++
        }
    }

    companion object {
        /** Placements into one cell before the server counts as refusing it. */
        private const val MAX_ATTEMPTS = 6

        /** Jumps one climb step may take before it gives up. */
        private const val MAX_CLIMB_JUMPS = 5
    }
}
