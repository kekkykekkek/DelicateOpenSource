package dev.delicate.module.modules.world

import dev.delicate.event.ResetReason
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.on
import dev.delicate.util.ActionScheduler
import dev.delicate.util.ServerStats
import dev.delicate.util.input.Keys
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.player.BlockPlacer
import dev.delicate.util.player.InventoryManager
import dev.delicate.util.player.MiningDriver
import dev.delicate.util.player.PlaceMode
import dev.delicate.util.rotation.RotationManager
import dev.delicate.util.world.highway.HighwayBow
import dev.delicate.util.world.highway.HighwayCourse
import dev.delicate.util.world.highway.HighwaySettings
import dev.delicate.util.world.highway.HighwayStock
import dev.delicate.util.world.highway.HighwaySupply
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.tags.ItemTags
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.inventory.ShulkerBoxMenu
import net.minecraft.world.level.Level
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class HighwayBuilder :
    Module(
        name = "HighwayBuilder",
        description = "Digs, floors and repairs a highway along a locked axis",
        category = Category.WORLD,
        key = Keys.UNKNOWN,
    ) {
    val cfg = HighwaySettings(this)

    private val driver = MiningDriver(this)
    private val course = HighwayCourse(cfg)
    private val stock = HighwayStock(cfg)
    private val bow = HighwayBow(this, cfg, course, driver, ROTATION_PRIORITY, SLOT_PRIORITY, ::announce)
    private val supply =
        HighwaySupply(this, cfg, course, stock, driver, ROTATION_PRIORITY, ::announce) { dx, dz ->
            walkX = dx
            walkZ = dz
            walking = cfg.walk.value
        }

    private var cursor = 1
    private var placed = 0
    private var broken = 0
    private var halted = false

    private var reachBlocked = false

    private var stallTicks = 0
    private var placeCooldown = 0
    private var refillWait = 0
    private var lastStatus = 0L

    private var walkX = 0.0
    private var walkZ = 0.0
    private var walking = false

    private var mining: BlockPos? = null

    private val pending = ArrayList<BlockPos>(32)
    private val volume = ArrayList<BlockPos>(64)
    private val scratch = ArrayList<BlockPos>(16)
    private val placedThisTick = HashSet<BlockPos>(16)

    override fun onEnable() {
        val player = mc.player

        if (player == null) {
            disable()
            return
        }

        if (!player.onGround()) {
            announce("Stand on the floor you want to build from before enabling.")
            disable()
            return
        }

        course.begin(player)

        cursor = 1
        placed = 0
        broken = 0
        halted = false
        reachBlocked = false
        stallTicks = 0
        placeCooldown = 0
        refillWait = 0
        walking = false
        mining = null
        lastStatus = System.currentTimeMillis()
        supply.reset()
        bow.reset()

        driver.reset()
        driver.rotationPriority = ROTATION_PRIORITY
        driver.slotPriority = SLOT_PRIORITY
        driver.stableFace = true

        announce("Building ${course.axis.serializedName} from ${course.originX}, ${course.floorY + 1}, ${course.originZ}.")

        onEvent<TickEvent> { event -> onTick(event) }
        onEvent<MovementInputEvent> { event -> onInput(event) }
    }

    override fun onDisable() = release()

    override fun onReset(reason: ResetReason) = release()

    private fun release() {
        bow.stopDrawing()
        if (mc.player?.containerMenu is ShulkerBoxMenu) mc.player?.closeContainer()
        supply.drop()
        driver.toolFilter = { true }
        driver.stop()
        RotationManager.withdraw(this)
        InventoryManager.releaseSlot(this)
        ActionScheduler.cancel(this)
        walking = false
        mining = null
        pending.clear()
        volume.clear()
        scratch.clear()
        placedThisTick.clear()
    }

    private fun onTick(event: TickEvent) {
        val player = event.mc.player ?: return
        val world = event.mc.level ?: return

        walking = false
        bow.hold = false
        if (placeCooldown > 0) placeCooldown--
        bow.tickCooldown()
        supply.tickCooldown()

        if (halted) return

        if (cfg.pauseOnLag.value && ServerStats.hasData && ServerStats.secondsSinceLastTick > LAG_SECONDS) {
            driver.idle()
            return
        }

        // Our own bow draw is a use too; pausing on it would hold the shot forever.
        if (cfg.pauseOnUse.value && player.isUsingItem && !bow.drawing) {
            driver.idle()
            return
        }

        driver.rotationSpeed = cfg.rotationSpeed.value
        driver.autoTool = cfg.autoTool.value
        driver.swing = cfg.swing.value
        driver.noCooldown = cfg.noCooldown.value

        creditBrokenBlock(world)
        driver.toolFilter = { stock.usableTool(it, silkTouchOk = true) }

        if (!supply.busy) supply.start(world, player)
        if (supply.busy) {
            supply.tick(world, player)
            return
        }

        if (!ensureMaterials(player)) return
        if (!ensureTools(player)) return
        if (cfg.shootCrystals.value && bow.handle(world, player)) return

        reportStatus(player)

        advanceWork(world, player)
        updateWalk(world, player)
    }

    private fun advanceWork(
        world: Level,
        player: LocalPlayer,
    ) {
        reachBlocked = false

        var skips = 0
        while (skips < cfg.columnsPerTick.value) {
            if (cursor - course.playerColumn(player) > cfg.lookahead.value) return

            if (workColumn(world, player, cursor)) {
                detectStall()
                return
            }

            cursor++
            skips++
            stallTicks = 0
        }
    }

    private fun workColumn(
        world: Level,
        player: LocalPlayer,
        d: Int,
    ): Boolean {
        if (collectSeal(world, d)) return placeCollected(world, player, stock.buildingSlot(player, preferObsidian = false))

        collectMining(world, player, d)
        collectAboveRailings(world, d)
        if (driveMining(world, player, d, volume)) return true

        if (collectFloor(world, d)) return placeCollected(world, player, stock.floorSlot(player))

        if (collectRailings(world, d)) return placeCollected(world, player, stock.buildingSlot(player))

        driver.stop()
        return false
    }

    private fun collectSeal(
        world: Level,
        d: Int,
    ): Boolean {
        pending.clear()
        if (!cfg.sealLiquids.value) return false

        volume.clear()
        course.floorCells(d, volume)
        course.clearCells(d, volume)

        for (pos in volume) {
            for (face in Direction.entries) {
                val neighbour = pos.relative(face)
                if (course.insideColumn(d, neighbour)) continue
                if (world.getFluidState(neighbour).isEmpty) continue
                if (!BlockPlacer.canOccupy(world, neighbour)) continue
                if (pending.contains(neighbour)) continue

                pending.add(neighbour)
            }
        }

        return pending.isNotEmpty()
    }

    private fun collectFloor(
        world: Level,
        d: Int,
    ): Boolean {
        pending.clear()
        if (!cfg.buildFloor.value) return false

        course.floorCells(d, pending)
        pending.retainAll { BlockPlacer.canOccupy(world, it) }

        return pending.isNotEmpty()
    }

    private fun collectMining(
        world: Level,
        player: LocalPlayer,
        d: Int,
    ) {
        volume.clear()
        course.clearCells(d, volume)
        volume.retainAll { !world.getBlockState(it).isAir }

        val wanted = stock.wantedFloorBlock(player) ?: return

        val standingOn = player.blockPosition().below()

        scratch.clear()
        course.floorCells(d, scratch)

        for (pos in scratch) {
            val state = world.getBlockState(pos)
            if (state.isAir || state.block === wanted || pos == standingOn) continue

            volume.add(pos)
        }
    }

    /** Above each railing, from one block over it to the corridor height. */
    private fun collectAboveRailings(
        world: Level,
        d: Int,
    ) {
        if (!cfg.railings.value || !cfg.mineAboveRailings.value) return
        val base = course.columnBase(d)
        for (lane in course.railingLanes()) {
            for (y in 2..cfg.height.value) {
                val pos = base.relative(course.side, lane).above(y)
                if (!world.getBlockState(pos).isAir) volume.add(pos)
            }
        }
    }

    private fun collectRailings(
        world: Level,
        d: Int,
    ): Boolean {
        pending.clear()
        if (!cfg.railings.value) return false
        val base = course.columnBase(d)
        for (lane in course.railingLanes()) {
            val pos = base.relative(course.side, lane).above()
            if (BlockPlacer.canOccupy(world, pos)) pending.add(pos)
        }
        return pending.isNotEmpty()
    }

    private fun driveMining(
        world: Level,
        player: LocalPlayer,
        d: Int,
        cells: List<BlockPos>,
    ): Boolean {
        val current = driver.target
        if (current != null &&
            course.insideColumn(d, current) &&
            cells.contains(current) &&
            driver.hasTarget(world, player)
        ) {
            driver.tick(world, player)
            return true
        }

        var anySolid = false
        var target: BlockPos? = null

        for (pos in cells) {
            if (!BlockBreaker.isBreakable(world.getBlockState(pos), world, pos)) continue

            anySolid = true

            if (BlockBreaker.canBreak(world, player, pos)) {
                target = pos
                break
            }
        }

        if (target == null) {
            if (anySolid) reachBlocked = true else driver.stop()
            return anySolid
        }

        if (cfg.debug.value && driver.target != target) {
            val name = world.getBlockState(target).block.name.string
            announce("Breaking $name at ${target.x}, ${target.y}, ${target.z}")
        }

        driver.setTarget(target)
        mining = target
        driver.tick(world, player)
        return true
    }

    private fun placeCollected(
        world: Level,
        player: LocalPlayer,
        slot: Int?,
    ): Boolean {
        driver.stop()

        if (placeCooldown > 0) return true
        if (slot == null) return true

        if (cfg.placeMode.value == 0) {
            placeStrict(world, player, slot)
        } else {
            placeBurst(world, player, slot)
        }

        return true
    }

    private fun placeStrict(
        world: Level,
        player: LocalPlayer,
        slot: Int,
    ) {
        for (pos in pending) {
            if (!player.isWithinBlockInteractionRange(pos, 0.0)) {
                reachBlocked = true
                continue
            }

            val target = BlockPlacer.resolveOrSupport(world, player, pos) ?: continue

            BlockPlacer.submit(
                owner = this,
                target = target,
                hand = InteractionHand.MAIN_HAND,
                mode = PlaceMode.STRICT,
                priority = ROTATION_PRIORITY,
                speed = cfg.rotationSpeed.value,
                silentSlot = slot,
            )

            placed++
            placeCooldown = cfg.placeDelay.value
            noteProgress()
            return
        }
    }

    private fun placeBurst(
        world: Level,
        player: LocalPlayer,
        slot: Int,
    ) {
        placedThisTick.clear()
        var count = 0
        val limit = cfg.blocksPerTick.value

        InventoryManager.swap(slot) {
            for (pos in pending) {
                if (count >= limit) break

                if (!player.isWithinBlockInteractionRange(pos, 0.0)) {
                    reachBlocked = true
                    continue
                }

                val target = BlockPlacer.resolveOrSupport(world, player, pos, placedThisTick) ?: continue

                BlockPlacer.submit(
                    owner = this,
                    target = target,
                    hand = InteractionHand.MAIN_HAND,
                    mode = PlaceMode.PACKET,
                    priority = ROTATION_PRIORITY,
                )

                placedThisTick.add(target.pos)
                count++
            }

            if (count > 0) BlockPlacer.restoreLook()
        }

        placed += count
        if (count > 0) {
            placeCooldown = cfg.placeDelay.value
            noteProgress()
        }
    }

    private fun creditBrokenBlock(world: Level) {
        val pos = mining ?: return
        if (!world.getBlockState(pos).isAir) return

        broken++
        mining = null
        noteProgress()
    }

    private fun noteProgress() {
        stallTicks = 0
    }

    private fun detectStall() {
        stallTicks++
        if (stallTicks < STALL_LIMIT) return

        val stuck = driver.target
        val what =
            if (stuck == null) {
                "nothing targeted"
            } else {
                "${mc.level?.getBlockState(stuck)?.block?.name?.string ?: "?"} at ${stuck.x}, ${stuck.y}, ${stuck.z}"
            }

        announce("Column $cursor made no progress for ${STALL_LIMIT / 20}s ($what), skipping it.")

        driver.stop()
        cursor++
        stallTicks = 0
    }

    private fun updateWalk(
        world: Level,
        player: LocalPlayer,
    ) {
        if (!cfg.walk.value || bow.hold) return
        if (!player.onGround()) return

        val gap = if (reachBlocked) 0 else cfg.followGap.value
        if (course.playerColumn(player) >= cursor - gap) return

        if (!floorAheadIsSafe(world, player)) return

        val correction = (-course.lateral(player.x, player.z)).coerceIn(-1.0, 1.0)

        walkX = course.axis.stepX + course.side.stepX * correction
        walkZ = course.axis.stepZ + course.side.stepZ * correction
        walking = true
    }

    private fun floorAheadIsSafe(
        world: Level,
        player: LocalPlayer,
    ): Boolean {
        val next = course.playerColumn(player) + 1

        val lane = Mth.clamp(course.lateral(player.x, player.z).roundToInt(), course.lateralMin(), course.lateralMax())
        return !world.getBlockState(course.columnBase(next).relative(course.side, lane)).isAir
    }

    private fun onInput(event: MovementInputEvent) {
        val player = mc.player ?: return

        if (halted || !cfg.walk.value) return

        event.sprint = false

        if (!walking) {
            event.forward = 0f
            event.sideways = 0f
            event.jump = false
            event.sneak = false
            return
        }

        val length = sqrt(walkX * walkX + walkZ * walkZ)
        if (length < 1.0e-4) return

        val ux = walkX / length
        val uz = walkZ / length

        val yaw = Math.toRadians(player.yRot.toDouble())
        val sinYaw = sin(yaw)
        val cosYaw = cos(yaw)

        event.forward = (uz * cosYaw - ux * sinYaw).toFloat()
        event.sideways = (ux * cosYaw + uz * sinYaw).toFloat()
        event.jump = false
        event.sneak = false
    }

    private fun ensureMaterials(player: LocalPlayer): Boolean {
        if (!cfg.buildFloor.value && !cfg.sealLiquids.value) return true

        if (stock.buildingSlot(player) == null && cfg.refillHotbar.value) {
            if (stock.pullBlocksIntoHotbar(player) == HighwayStock.Refill.WAITING && refillWait < REFILL_WAIT_LIMIT) {
                refillWait++
                driver.idle()
                return false
            }
        }
        refillWait = 0

        val total = stock.countBlocks(player)
        if (total > cfg.minBlocks.value && stock.buildingSlot(player) != null) return true

        if (total > cfg.minBlocks.value) {
            halt("$total blocks left but none in the hotbar, stopping at column $cursor.")
        } else {
            halt("Out of building blocks ($total left), stopping at column $cursor.")
        }

        reportShulker(player)
        return false
    }

    private fun halt(message: String) {
        halted = true
        driver.stop()
        bow.stopDrawing()
        announce(message)
        if (cfg.haltAction.current == HighwaySettings.HALT_DISCONNECT) {
            mc.connection?.connection?.disconnect(Component.literal("[HighwayBuilder] $message"))
        }
    }

    /** With Save Tools on, a pickaxe still fit to use; carrying only worn-out ones stops the build. */
    private fun ensureTools(player: LocalPlayer): Boolean {
        if (cfg.saveTools.value <= 0) return true
        val inventory = player.inventory
        var anyPickaxe = false
        for (i in 0 until HighwayStock.MAIN_INVENTORY) {
            val stack = inventory.getItem(i)
            if (!stack.`is`(ItemTags.PICKAXES)) continue
            anyPickaxe = true
            if (stock.usableTool(stack, silkTouchOk = true)) return true
        }
        if (!anyPickaxe) return true
        halt("Every pickaxe is below ${cfg.saveTools.value}% durability, stopping at column $cursor.")
        return false
    }

    private fun reportShulker(player: LocalPlayer) {
        val inventory = player.inventory

        for (i in 0 until inventory.containerSize) {
            if (!inventory.getItem(i).`is`(ItemTags.SHULKER_BOXES)) continue

            announce("A shulker in slot ${i + 1} may still hold blocks, open it to refill.")
            return
        }
    }

    private fun reportStatus(player: LocalPlayer) {
        if (cfg.statusEvery.value <= 0) return

        val now = System.currentTimeMillis()
        if (now - lastStatus < cfg.statusEvery.value * 1000L) return
        lastStatus = now

        announce(
            "Column $cursor (${course.along(player.x, player.z).roundToInt()} blocks) " +
                "placed $placed, broke $broken, ${stock.countBlocks(player)} blocks left.",
        )
    }

    private fun announce(message: String) {
        mc.player?.displayClientMessage(Component.literal("[HighwayBuilder] $message"), false)
    }

    private companion object {
        const val LAG_SECONDS = 1.5f

        const val STALL_LIMIT = 600

        /** Ticks a hotbar refill may wait for its quiet tick before the build halts anyway. */
        const val REFILL_WAIT_LIMIT = 40

        const val ROTATION_PRIORITY = 2
        const val SLOT_PRIORITY = 6
    }
}
