package dev.delicate.module.modules.world

import dev.delicate.event.ResetReason
import dev.delicate.event.events.MovementInputEvent
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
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
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB

class AutoTunnel :
    Module(
        name = "AutoTunnel",
        description = "Mines a fixed corridor in the direction you were facing",
        category = Category.WORLD,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_TUNNEL, PAGE_MINE, PAGE_SAFETY, PAGE_RENDER)

    val width = int("Width", "Corridor width in blocks", 1, 1, 5).on(page, PAGE_TUNNEL)
    val height = int("Height", "Corridor height in blocks, measured from your feet", 2, 1, 5).on(page, PAGE_TUNNEL)
    val depth = int("Depth", "How far ahead to clear", 2, 1, 6).on(page, PAGE_TUNNEL)

    val offset = int("Offset", "Shift the corridor up or down relative to your feet", 0, -2, 2).on(page, PAGE_TUNNEL)

    val walk = bool("Walk", "Push forward once the layer in front of you is clear", false).on(page, PAGE_TUNNEL)

    val mining = MiningSettings(this, page, PAGE_MINE, PAGE_SAFETY)

    val render = bool("Render", "Draw the corridor and the block being broken", true).on(page, PAGE_RENDER)
    val corridorColor = color("Corridor", default = ModColor(r = 120, g = 200, b = 255, a = 60)).on(page, PAGE_RENDER)
    val targetColor = color("Target", default = ModColor(r = 200, g = 60, b = 255, a = 140)).on(page, PAGE_RENDER)

    private val driver = MiningDriver(this)

    private var heading = Direction.NORTH

    private var headingLocked = false

    private var frontClear = false

    override fun onEnable() {
        headingLocked = false
        frontClear = false

        onEvent<TickEvent>(listener = ::onTick)

        onEvent<MovementInputEvent> { event ->
            if (walk.value && frontClear) event.forward = 1f
        }

        onEvent<RenderWorldEvent> { event ->
            if (!render.value || !headingLocked) return@onEvent
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent

            val player = mc.player ?: return@onEvent
            val pos = driver.target

            event.ctx.draw {
                BoxStyle.draw(this, corridorBox(player), corridorColor.value.rgb, corridorColor.value.a / 255f)
                if (pos != null) BoxStyle.draw(this, AABB(pos), targetColor.value.rgb, targetColor.value.a / 255f)
            }
        }
    }

    override fun onDisable() {
        driver.stop()
        frontClear = false
    }

    override fun onReset(reason: ResetReason) {
        driver.reset()
        frontClear = false

        headingLocked = false
    }

    private fun onTick(event: TickEvent) {
        val player = event.mc.player ?: return
        val world = event.mc.level ?: return

        if (!headingLocked) {
            heading = player.direction
            headingLocked = true
        }

        if (mining.paused(player)) {
            driver.setTarget(null)
            driver.idle()
            frontClear = false
            return
        }

        mining.configure(driver)
        driver.rotationPriority = ROTATION_PRIORITY
        driver.slotPriority = SLOT_PRIORITY

        driver.step(world, player, mining.delay.value) { findTarget(world, player) }
    }

    private fun findTarget(
        world: Level,
        player: LocalPlayer,
    ): BlockPos? {
        val feet = BlockPos.containing(player.x, player.y, player.z)
        val right = heading.getClockWise()

        val leftColumns = (width.value - 1) / 2

        var found: BlockPos? = null
        var firstLayerBlocked = false

        for (d in 1..depth.value) {
            for (h in 0 until height.value) {
                for (w in 0 until width.value) {
                    val pos =
                        feet
                            .relative(heading, d)
                            .relative(right, w - leftColumns)
                            .above(h + offset.value)

                    if (!accepts(world, player, pos)) continue

                    if (d == 1) firstLayerBlocked = true
                    if (found == null) found = pos
                }
            }

            if (d == 1 && found != null) break
        }

        frontClear = !firstLayerBlocked
        return found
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

        return true
    }

    private fun corridorBox(player: LocalPlayer): AABB {
        val feet = BlockPos.containing(player.x, player.y, player.z)
        val right = heading.getClockWise()
        val leftColumns = (width.value - 1) / 2

        val near = feet.relative(heading, 1).relative(right, -leftColumns).above(offset.value)
        val far =
            feet
                .relative(heading, depth.value)
                .relative(right, width.value - 1 - leftColumns)
                .above(height.value - 1 + offset.value)

        return AABB.encapsulatingFullBlocks(near, far)
    }

    private companion object {
        const val PAGE_TUNNEL = "Tunnel"
        const val PAGE_MINE = "Mine"
        const val PAGE_SAFETY = "Safety"
        const val PAGE_RENDER = "Render"

        const val ROTATION_PRIORITY = 2
        const val SLOT_PRIORITY = 6
    }
}
