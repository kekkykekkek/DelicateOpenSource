package dev.delicate.module.modules.world

import dev.delicate.event.ResetReason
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
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB

class Excavator :
    Module(
        name = "Excavator",
        description = "Clears the space around you: a room-shaped volume that follows your feet",
        category = Category.WORLD,
        key = Keys.UNKNOWN,
    ) {
    val page = pages(PAGE_AREA, PAGE_MINE, PAGE_SAFETY, PAGE_RENDER)

    val shape = enum("Shape", listOf("Round", "Box"), 0, "Round keeps the corners; Box takes them too").on(page, PAGE_AREA)

    val radius = int("Radius", "Blocks out from you, horizontally", 3, 1, 5).on(page, PAGE_AREA)
    val above = int("Above", "Layers to clear above your feet", 2, 0, 6).on(page, PAGE_AREA)
    val below = int("Below", "Layers to clear below your feet", 0, 0, 6).on(page, PAGE_AREA)

    val order =
        enum(
            "Order",
            listOf("Top Down", "Nearest", "Bottom Up"),
            0,
            "Top Down keeps sand and gravel from dropping into what you have already cleared",
        ).on(page, PAGE_AREA)

    val keepFloor = bool("Keep Floor", "Never break the block you are standing on", true).on(page, PAGE_SAFETY)

    val mining = MiningSettings(this, page, PAGE_MINE, PAGE_SAFETY)

    val render = bool("Render", "Draw the volume and the block being broken", true).on(page, PAGE_RENDER)
    val areaColor = color("Area", default = ModColor(r = 120, g = 200, b = 255, a = 60)).on(page, PAGE_RENDER)
    val targetColor = color("Target", default = ModColor(r = 200, g = 60, b = 255, a = 140)).on(page, PAGE_RENDER)

    private val driver = MiningDriver(this)

    override fun onEnable() {
        onEvent<TickEvent>(listener = ::onTick)

        onEvent<RenderWorldEvent> { event ->
            if (!render.value) return@onEvent
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent

            val player = mc.player ?: return@onEvent
            val area = areaBox(player)
            val pos = driver.target

            event.ctx.draw {
                BoxStyle.draw(this, area, areaColor.value.rgb, areaColor.value.a / 255f)
                if (pos != null) BoxStyle.draw(this, AABB(pos), targetColor.value.rgb, targetColor.value.a / 255f)
            }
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

    private fun findTarget(
        world: Level,
        player: LocalPlayer,
    ): BlockPos? {
        val feet = BlockPos.containing(player.x, player.y, player.z)
        val floor = feet.below()

        val r = radius.value
        val rSq = (r + 0.5) * (r + 0.5)
        val round = shape.current == "Round"

        val orderMode = order.current
        val topDown = orderMode == "Top Down"
        val bottomUp = orderMode == "Bottom Up"

        var best: BlockPos? = null
        var bestY = if (topDown) Int.MIN_VALUE else Int.MAX_VALUE
        var bestDist = Double.MAX_VALUE

        val layers: IntProgression =
            if (topDown) above.value downTo -below.value else -below.value..above.value

        for (y in layers) {
            val layerY = feet.y + y

            if (topDown && best != null) break
            if (bottomUp && best != null && layerY > bestY) break

            for (x in -r..r) {
                for (z in -r..r) {
                    if (round && (x * x + z * z) > rSq) continue

                    val pos = BlockPos(feet.x + x, layerY, feet.z + z)

                    if (keepFloor.value && pos == floor) continue

                    val dx = pos.x + 0.5 - player.x
                    val dy = pos.y + 0.5 - player.eyeY
                    val dz = pos.z + 0.5 - player.z
                    val distSq = dx * dx + dy * dy + dz * dz

                    val betterByOrder =
                        when {
                            topDown -> layerY > bestY || (layerY == bestY && distSq < bestDist)
                            bottomUp -> layerY < bestY || (layerY == bestY && distSq < bestDist)
                            else -> distSq < bestDist
                        }

                    if (!betterByOrder) continue
                    if (!accepts(world, player, pos)) continue

                    best = pos
                    bestY = layerY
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

        return true
    }

    private fun areaBox(player: LocalPlayer): AABB {
        val feet = BlockPos.containing(player.x, player.y, player.z)
        val r = radius.value

        return AABB(
            (feet.x - r).toDouble(),
            (feet.y - below.value).toDouble(),
            (feet.z - r).toDouble(),
            (feet.x + r + 1).toDouble(),
            (feet.y + above.value + 1).toDouble(),
            (feet.z + r + 1).toDouble(),
        )
    }

    private companion object {
        const val PAGE_AREA = "Area"
        const val PAGE_MINE = "Mine"
        const val PAGE_SAFETY = "Safety"
        const val PAGE_RENDER = "Render"

        const val ROTATION_PRIORITY = 2
        const val SLOT_PRIORITY = 6
    }
}
