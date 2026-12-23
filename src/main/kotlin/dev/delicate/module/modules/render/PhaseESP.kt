package dev.delicate.module.modules.render

import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.BoxStyle
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB

/** Shows how well the blocks around you hold. */
class PhaseESP :
    Module(
        name = "PhaseESP",
        description = "Colours the blocks at your sides by how safe they are while you are phased",
        category = Category.RENDER,
    ) {
    private val onlyPhased = bool("Only Phased", "Only draw while your body is inside a block", true)
    private val diagonals = bool("Diagonals", "Also the four corner blocks", false)
    private val height = float("Height", "How tall to draw each side. 0 is a flat plate", 0.05f, 0f, 1f)
    private val shapeOverride = enum("Shape", BoxStyle.SHAPE_OPTIONS, 0, "Shape for these boxes, or the client's own")
    private val safeColor = color("Safe", "Bedrock: cannot be broken", ModColor(70, 230, 110, 200))
    private val hardColor = color("Breakable", "Obsidian and other blast-proof blocks: can be mined", ModColor(255, 200, 60, 200))
    private val openColor = color("Open", "Anything else, or nothing: a way in", ModColor(255, 70, 70, 200))
    private val showOpen = bool("Show Open", "Draw the open sides too", true)
    private val openOnlyEmpty = bool("Only Empty", "Count only empty sides as open, not soft blocks such as dirt", false).visibleWhen { showOpen.value }

    override fun onEnable() {
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent
            val player = mc.player ?: return@onEvent
            val level = mc.level ?: return@onEvent
            if (onlyPhased.value && !isPhased(player, level)) return@onEvent

            val feet = BlockPos.containing(player.x, player.y + FEET_EPSILON, player.z)
            val shape = BoxStyle.shapeFor(shapeOverride.value)
            val tall = height.value.toDouble()

            event.ctx.draw {
                for ((dx, dz) in if (diagonals.value) AROUND_WITH_CORNERS else AROUND) {
                    val pos = feet.offset(dx, 0, dz)
                    val color = colorFor(level, pos) ?: continue
                    val box = AABB(pos.x.toDouble(), feet.y.toDouble(), pos.z.toDouble(), pos.x + 1.0, feet.y + tall, pos.z + 1.0)
                    BoxStyle.draw(this, box, color.rgb, color.a / 255f, shape)
                }
            }
        }
    }

    private fun colorFor(
        level: Level,
        pos: BlockPos,
    ): ModColor? {
        val state = level.getBlockState(pos)
        return when {
            state.`is`(Blocks.BEDROCK) -> safeColor.value

            // Crystal explosions are power 6; anything that shrugs that off counts as a wall.
            !state.isAir && state.block.explosionResistance >= BLAST_PROOF -> hardColor.value

            !showOpen.value -> null

            openOnlyEmpty.value && !state.isAir -> null

            else -> openColor.value
        }
    }

    /** True while the player's box overlaps a block they could not stand in. */
    private fun isPhased(
        player: LocalPlayer,
        level: Level,
    ): Boolean {
        val box = player.boundingBox.deflate(PHASE_MARGIN)
        return BlockPos.betweenClosedStream(box).anyMatch { pos ->
            val shape = level.getBlockState(pos).getCollisionShape(level, pos)
            !shape.isEmpty && shape.bounds().move(pos).intersects(box)
        }
    }

    private companion object {
        const val FEET_EPSILON = 0.2
        const val PHASE_MARGIN = 1.0e-3
        const val BLAST_PROOF = 600f

        val AROUND = Direction.Plane.HORIZONTAL.map { it.stepX to it.stepZ }
        val AROUND_WITH_CORNERS = AROUND + listOf(1 to 1, 1 to -1, -1 to 1, -1 to -1)
    }
}
