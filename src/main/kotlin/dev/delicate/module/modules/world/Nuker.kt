package dev.delicate.module.modules.world

import dev.delicate.command.CommandManager
import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.ModuleManager
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.on
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.input.Keys
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.player.MiningDriver
import dev.delicate.util.player.MiningSettings
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import kotlin.math.ceil

class Nuker :
    Module(
        name = "Nuker",
        description = "Digs straight down, or clears a sphere or cube around you",
        category = Category.WORLD,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_AREA, PAGE_MINE, PAGE_SAFETY, PAGE_RENDER)

    val mode =
        enum(
            "Mode",
            listOf("Down", "Sphere", "Cube", MODE_BOX),
            0,
            "Down: only the column under your feet. Sphere and Cube: everything in range around you. " +
                "Box: a box you size in each direction from the way you faced when Nuker turned on",
        ).on(page, PAGE_AREA)

    val range = float("Range", "Shape radius. Your arm still limits this to about 4.5", 4.5f, 1f, 5f).on(page, PAGE_AREA)

    val depth = int("Depth", "How far below your feet Down mode reaches", 8, 1, 32).on(page, PAGE_AREA)

    private val boxUp = int("Up", "Box: blocks above your feet", 2, 0, 5).on(page, PAGE_AREA) { mode.current == MODE_BOX }
    private val boxDown = int("Down", "Box: blocks below your feet", 0, 0, 5).on(page, PAGE_AREA) { mode.current == MODE_BOX }
    private val boxLeft = int("Left", "Box: blocks to your left", 1, 0, 5).on(page, PAGE_AREA) { mode.current == MODE_BOX }
    private val boxRight = int("Right", "Box: blocks to your right", 1, 0, 5).on(page, PAGE_AREA) { mode.current == MODE_BOX }
    private val boxForward = int("Forward", "Box: blocks ahead of you", 3, 0, 5).on(page, PAGE_AREA) { mode.current == MODE_BOX }
    private val boxBack = int("Back", "Box: blocks behind you", 0, 0, 5).on(page, PAGE_AREA) { mode.current == MODE_BOX }

    private val listMode =
        enum(
            "Filter",
            listOf(LIST_ANY, LIST_WHITELIST, LIST_BLACKLIST),
            0,
            "Any breaks everything; Whitelist only the listed blocks; Blacklist everything but them",
        ).on(page, PAGE_AREA)
    private val blockList =
        blocks("Blocks", "The blocks the filter lists").on(page, PAGE_AREA) { listMode.current != LIST_ANY }
    private val selectKey =
        keybind("Select Key", "Press while looking at a block to add it to the list, or take it off again")
            .on(page, PAGE_AREA) { listMode.current != LIST_ANY }
    val mining = MiningSettings(this, page, PAGE_MINE, PAGE_SAFETY)

    private val suitableOnly =
        bool("Only Suitable Tools", "Skip blocks that would drop nothing with the tools in your hotbar", false).on(page, PAGE_MINE)
    private val packetMine =
        bool(
            "Packet Mine",
            "Hand each block to SpeedMine's Packet mode, which digs it in the background, instead of mining it here",
            false,
        ).on(page, PAGE_MINE)

    val render = bool("Render", "Outline the block being broken", true).on(page, PAGE_RENDER)
    val renderColor = color("Color", default = ModColor(r = 200, g = 60, b = 255, a = 140)).on(page, PAGE_RENDER)

    private val driver = MiningDriver(this)

    private var selectHeld = false

    /** Box mode's forward, fixed at switch-on: mining turns the camera, which would swing the box round. */
    private var boxFacing: Direction? = null
    private var packetWarned = false

    override fun onEnable() {
        boxFacing = null

        onEvent<TickEvent>(listener = ::onTick)

        onEvent<RenderWorldEvent> { event ->
            if (!render.value) return@onEvent
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent

            val pos = driver.target ?: return@onEvent
            val color = renderColor.value

            event.ctx.draw { BoxStyle.draw(this, AABB(pos), color.rgb, color.a / 255f) }
        }
    }

    override fun onDisable() {
        driver.stop()
    }

    override fun onReset(reason: ResetReason) {
        driver.reset()
    }

    private fun onTick(event: TickEvent) {
        val player = event.mc.player ?: return
        val world = event.mc.level ?: return

        pollSelectKey(world)

        if (packetMine.value && packetMineTick(world, player)) return

        if (mining.paused(player)) {
            driver.setTarget(null)
            driver.idle()
            return
        }

        mining.configure(driver)
        driver.rotationPriority = ROTATION_PRIORITY
        driver.slotPriority = SLOT_PRIORITY

        driver.step(world, player, mining.delay.value) { findTarget(world, player) }
    }

    /** Packet Mine: the next block goes to SpeedMine's queue. False when SpeedMine cannot take it, so mining falls back here. */
    private fun packetMineTick(
        world: Level,
        player: LocalPlayer,
    ): Boolean {
        val speedMine = ModuleManager.get<SpeedMine>()
        if (speedMine == null || !speedMine.acceptsRequests()) {
            if (!packetWarned) CommandManager.chat("§cNuker: Packet Mine needs SpeedMine on, in Packet mode; mining normally")
            packetWarned = true
            return false
        }
        packetWarned = false
        driver.stop()
        if (mining.paused(player)) return true
        val target = findTarget(world, player) ?: return true
        speedMine.request(target)
        return true
    }

    /** The select key toggles the block under the crosshair in the list. */
    private fun pollSelectKey(world: Level) {
        val down = mc.gui.screen() == null && selectKey.isDown()
        val pressed = down && !selectHeld
        selectHeld = down
        if (!pressed) return
        val hit = mc.hitResult as? BlockHitResult ?: return
        if (hit.type != HitResult.Type.BLOCK) return
        val block = world.getBlockState(hit.blockPos).block
        val id = BuiltInRegistries.BLOCK.getKey(block).toString()
        blockList.toggle(id)
        CommandManager.chat("Nuker: ${block.name.string} ${if (id in blockList) "added to" else "removed from"} the list")
    }

    private fun findTarget(
        world: Level,
        player: LocalPlayer,
    ): BlockPos? = when (mode.current) {
        "Down" -> findBelow(world, player)
        MODE_BOX -> findInBox(world, player)
        else -> findInShape(world, player)
    }

    /** Box: the nearest block in the box laid out from the way you face. */
    private fun findInBox(
        world: Level,
        player: LocalPlayer,
    ): BlockPos? {
        val facing = boxFacing ?: player.direction.also { boxFacing = it }
        val right = facing.clockWise
        val feet = player.blockPosition()
        var best: BlockPos? = null
        var bestDist = Double.MAX_VALUE
        for (f in -boxBack.value..boxForward.value) {
            for (r in -boxLeft.value..boxRight.value) {
                for (u in -boxDown.value..boxUp.value) {
                    val pos = feet.relative(facing, f).relative(right, r).above(u)
                    val distSq = pos.distToCenterSqr(player.x, player.eyeY, player.z)
                    if (distSq >= bestDist || !accepts(world, player, pos)) continue
                    best = pos
                    bestDist = distSq
                }
            }
        }
        return best
    }

    private fun findBelow(
        world: Level,
        player: LocalPlayer,
    ): BlockPos? {
        val feet = BlockPos.containing(player.x, player.y, player.z)

        for (d in 1..depth.value) {
            val pos = feet.below(d)
            if (pos.y < world.minY) return null
            if (accepts(world, player, pos)) return pos
        }

        return null
    }

    private fun findInShape(
        world: Level,
        player: LocalPlayer,
    ): BlockPos? {
        val eyeX = player.x
        val eyeY = player.eyeY
        val eyeZ = player.z

        val reach = range.value.toDouble()
        val reachSq = reach * reach
        val radius = ceil(reach).toInt()

        val origin = BlockPos.containing(eyeX, eyeY, eyeZ)
        val sphere = mode.current == "Sphere"

        var best: BlockPos? = null
        var bestDist = Double.MAX_VALUE

        for (x in -radius..radius) {
            for (y in -radius..radius) {
                for (z in -radius..radius) {
                    val pos = origin.offset(x, y, z)

                    val dx = pos.x + 0.5 - eyeX
                    val dy = pos.y + 0.5 - eyeY
                    val dz = pos.z + 0.5 - eyeZ
                    val distSq = dx * dx + dy * dy + dz * dz

                    if (distSq >= bestDist) continue
                    if (sphere && distSq > reachSq) continue
                    if (!accepts(world, player, pos)) continue

                    best = pos
                    bestDist = distSq
                }
            }
        }

        return best
    }

    private fun accepts(
        world: Level,
        player: LocalPlayer,
        pos: BlockPos,
    ): Boolean {
        val state = world.getBlockState(pos)

        if (!BlockBreaker.isBreakable(state, world, pos)) return false
        if (!player.isWithinBlockInteractionRange(pos, 0.0)) return false
        if (!mining.allows(world, pos, state)) return false
        when (listMode.current) {
            LIST_WHITELIST -> if (!blockList.has(state.block)) return false
            LIST_BLACKLIST -> if (blockList.has(state.block)) return false
        }
        if (suitableOnly.value && state.requiresCorrectToolForDrops() &&
            (0..8).none { player.inventory.getItem(it).isCorrectToolForDrops(state) }
        ) {
            return false
        }

        return true
    }

    private companion object {
        const val PAGE_AREA = "Area"
        const val PAGE_MINE = "Mine"
        const val PAGE_SAFETY = "Safety"
        const val PAGE_RENDER = "Render"

        const val MODE_BOX = "Box"
        const val LIST_ANY = "Any"
        const val LIST_WHITELIST = "Whitelist"
        const val LIST_BLACKLIST = "Blacklist"

        const val ROTATION_PRIORITY = 2
        const val SLOT_PRIORITY = 6
    }
}
