package dev.delicate.module.modules.render

import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.friend.FriendManager
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.render.BoxStyle
import dev.delicate.render.FrustumState
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import dev.delicate.util.entity.BotDetector
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB

/** Marks the blocks of an enemy's surround that you could mine out and crystal into. */
class CityESP :
    Module(
        name = "CityESP",
        description = "Highlights the surround blocks you could mine and crystal an enemy through",
        category = Category.RENDER,
    ) {
    private val range = float("Range", "How far away an enemy may be", 12f, 4f, 24f)
    private val color = color("Color", default = ModColor(255, 90, 90, 255))
    private val shapeOverride = enum("Shape", BoxStyle.SHAPE_OPTIONS, 0, "Shape for these boxes, or the client's own")

    override fun onEnable() {
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent
            val self = mc.player ?: return@onEvent
            val level = mc.level ?: return@onEvent
            val rangeSq = range.value * range.value.toDouble()
            val rgb = color.value.rgb
            val alpha = color.value.a / 255f
            val shape = BoxStyle.shapeFor(shapeOverride.value)

            event.ctx.draw {
                for (other in level.players()) {
                    if (other === self || !other.isAlive || other.isSpectator) continue
                    if (FriendManager.isFriend(other.uuid) || BotDetector.isBot(other)) continue
                    if (self.distanceToSqr(other) > rangeSq) continue
                    val base = BlockPos.containing(other.x, other.y + 0.2, other.z)
                    for (side in arrayOf(base.north(), base.south(), base.east(), base.west())) {
                        if (!citiable(level, side)) continue
                        val box = AABB(side)
                        if (!FrustumState.isVisible(box)) continue
                        BoxStyle.draw(this, box, rgb, alpha, shape)
                    }
                }
            }
        }
    }

    private fun citiable(
        level: Level,
        pos: BlockPos,
    ): Boolean {
        if (!isSurroundBlock(level.getBlockState(pos))) return false
        val floor = level.getBlockState(pos.below())
        if (!floor.`is`(Blocks.OBSIDIAN) && !floor.`is`(Blocks.BEDROCK)) return false
        return level.getBlockState(pos.above()).isAir
    }

    private fun isSurroundBlock(state: BlockState): Boolean = state.`is`(Blocks.OBSIDIAN) ||
        state.`is`(Blocks.ENDER_CHEST) ||
        state.`is`(Blocks.CRYING_OBSIDIAN) ||
        state.`is`(Blocks.RESPAWN_ANCHOR)
}
