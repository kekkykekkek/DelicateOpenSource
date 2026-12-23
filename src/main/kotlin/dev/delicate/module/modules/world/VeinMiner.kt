package dev.delicate.module.modules.world

import dev.delicate.event.ResetReason
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.player.BlockBreaker
import dev.delicate.util.player.MiningDriver
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/** Breaks the rest of a vein after you break one block of it. */
class VeinMiner :
    Module(
        name = "VeinMiner",
        description = "Mines the rest of an ore vein or tree once you break one block of it and let go",
        category = Category.WORLD,
    ) {
    private val blocks =
        text(
            "Blocks",
            "Block ids that start a vein, separated by commas. Deepslate ores join the vein of their plain kind",
            "coal_ore,iron_ore,copper_ore,gold_ore,redstone_ore,lapis_ore,diamond_ore,emerald_ore,nether_quartz_ore,nether_gold_ore,ancient_debris",
            1024,
        )
    private val limit = int("Limit", "Most blocks taken from one vein", 32, 1, 128)
    private val diagonals = bool("Diagonals", "Blocks touching only at an edge or corner belong to the vein too", true)
    private val rotationSpeed = float("Rotate Speed", "Degrees per tick the head turns", 180f, 20f, 180f)
    private val autoTool = bool("Auto Tool", "Switch to the fastest tool for each block", true)
    private val render = bool("Render", "Outline the blocks still to go", true)
    private val color = color("Color", default = ModColor(255, 200, 60, 120))

    private val driver = MiningDriver(this)
    private val queue = ArrayDeque<BlockPos>()
    private var parsedFrom: String? = null
    private var listed: Set<String> = emptySet()

    override fun onEnable() {
        queue.clear()

        onEvent<TickEvent> { event ->
            val player = event.mc.player ?: return@onEvent
            val level = event.mc.level ?: return@onEvent
            // Your own held click would dig alongside the driver: the vein waits for the button.
            if (event.mc.options.keyAttack.isDown || player.isUsingItem) {
                driver.setTarget(null)
                driver.idle()
                return@onEvent
            }

            driver.rotationSpeed = rotationSpeed.value
            driver.rotationPriority = ROTATION_PRIORITY
            driver.autoTool = autoTool.value
            if (!driver.hasTarget(level, player)) driver.setTarget(next(level, player))
            driver.tick(level, player)
        }

        onEvent<RenderWorldEvent> { event ->
            if (!render.value || event.phase != RenderPhase.AFTER_ENTITIES || queue.isEmpty()) return@onEvent
            val rgb = color.value.rgb
            val alpha = color.value.a / 255f
            event.ctx.draw { for (pos in queue) BoxStyle.draw(this, AABB(pos), rgb, alpha) }
        }
    }

    override fun onDisable() {
        driver.stop()
        queue.clear()
    }

    override fun onReset(reason: ResetReason) {
        driver.reset()
        queue.clear()
    }

    /** Your own dig finished on [pos]: queue the rest of its vein. Called before the block leaves the level. */
    fun onBroken(pos: BlockPos) {
        if (!enabled || pos == driver.target) return
        val level = mc.level ?: return
        val block = level.getBlockState(pos).block
        if (!starts(block)) return

        val family = family(block)
        val seen = HashSet<BlockPos>()
        val frontier = ArrayDeque<BlockPos>()
        seen.add(pos)
        frontier.addLast(pos)
        while (frontier.isNotEmpty() && queue.size < limit.value) {
            val current = frontier.removeFirst()
            for (dx in -1..1) {
                for (dy in -1..1) {
                    for (dz in -1..1) {
                        val steps = (if (dx != 0) 1 else 0) + (if (dy != 0) 1 else 0) + (if (dz != 0) 1 else 0)
                        if (steps == 0 || (steps > 1 && !diagonals.value)) continue
                        val next = current.offset(dx, dy, dz)
                        if (next in seen || family(level.getBlockState(next).block) != family) continue
                        seen.add(next)
                        frontier.addLast(next)
                        if (next !in queue && queue.size < limit.value) queue.addLast(next)
                    }
                }
            }
        }
    }

    /** The nearest queued block still there and in reach; gone or unreachable ones drop out. */
    private fun next(
        level: Level,
        player: LocalPlayer,
    ): BlockPos? {
        queue.removeAll { level.getBlockState(it).isAir }
        val pos = queue.filter { BlockBreaker.canBreak(level, player, it) }.minByOrNull { player.eyePosition.distanceToSqr(Vec3.atCenterOf(it)) } ?: return null
        queue.remove(pos)
        return pos
    }

    private fun starts(block: Block): Boolean {
        val raw = blocks.value
        if (raw != parsedFrom) {
            parsedFrom = raw
            listed =
                raw
                    .split(',', ' ', ';')
                    .map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() }
                    .map { if (':' in it) it else "minecraft:$it" }
                    .toSet()
        }
        val id = BuiltInRegistries.BLOCK.getKey(block).toString()
        return id in listed || id.replace("deepslate_", "") in listed
    }

    /** Deepslate ores and their plain kind count as one block. */
    private fun family(block: Block): String = BuiltInRegistries.BLOCK.getKey(block).path.removePrefix("deepslate_")

    private companion object {
        const val ROTATION_PRIORITY = 3
    }
}
