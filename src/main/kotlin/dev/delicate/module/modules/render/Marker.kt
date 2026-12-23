package dev.delicate.module.modules.render

import dev.delicate.command.CommandManager
import dev.delicate.event.events.RenderWorldEvent
import dev.delicate.event.events.TickEvent
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.KeybindSetting
import dev.delicate.module.setting.ModColor
import dev.delicate.module.setting.StringSetting
import dev.delicate.module.setting.visibleWhen
import dev.delicate.render.BoxStyle
import dev.delicate.render.FrustumState
import dev.delicate.render.RenderPhase
import dev.delicate.render.draw
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import kotlin.math.abs
import kotlin.math.sqrt

/** Marks out an area to build or dig: a box between two corners, or a circle round one. */
class Marker :
    Module(
        name = "Marker",
        description = "Outlines a box between two corners, or a circle round a centre, for planning builds and digs",
        category = Category.RENDER,
    ) {
    private val shape = enum("Shape", listOf(SHAPE_BOX, SHAPE_CIRCLE), 0, "Box spans corner A to corner B; Circle rings corner A")
    private val radius = int("Radius", "Circle radius in blocks", 16, 1, 128).visibleWhen { shape.current == SHAPE_CIRCLE }
    private val cornerAKey = keybind("Corner A Key", "Press to set corner A to the block you look at, or your feet")
    private val cornerBKey = keybind("Corner B Key", "Press to set corner B the same way").visibleWhen { shape.current == SHAPE_BOX }
    private val cornerA = text("Corner A", "x,y,z of corner A, or the circle's centre", "", 48)
    private val cornerB = text("Corner B", "x,y,z of corner B", "", 48).visibleWhen { shape.current == SHAPE_BOX }
    private val color = color("Color", default = ModColor(90, 200, 255, 150))

    private val held = HashSet<KeybindSetting>()

    override fun onEnable() {
        held.clear()
        onEvent<TickEvent> {
            poll(cornerAKey, cornerA)
            poll(cornerBKey, cornerB)
        }
        onEvent<RenderWorldEvent> { event ->
            if (event.phase != RenderPhase.AFTER_ENTITIES) return@onEvent
            val a = parse(cornerA.value) ?: return@onEvent
            val rgb = color.value.argb and RGB
            val strength = color.value.a / ALPHA_MAX
            event.ctx.draw {
                if (shape.current == SHAPE_BOX) {
                    val b = parse(cornerB.value) ?: a
                    BoxStyle.draw(this, AABB.encapsulatingFullBlocks(a, b), rgb, strength, BoxStyle.Shape.OUTLINE)
                } else {
                    for (pos in ring(a)) {
                        val box = AABB(pos).setMaxY(pos.y + RING_HEIGHT)
                        if (FrustumState.isVisible(box)) BoxStyle.draw(this, box, rgb, strength, BoxStyle.Shape.BOTH)
                    }
                }
            }
        }
    }

    private fun poll(
        key: KeybindSetting,
        corner: StringSetting,
    ) {
        val down = mc.gui.screen() == null && key.isDown()
        if (!down) {
            held.remove(key)
            return
        }
        if (!held.add(key)) return
        val player = mc.player ?: return
        val hit = mc.hitResult
        val pos = if (hit is BlockHitResult && hit.type == HitResult.Type.BLOCK) hit.blockPos else player.blockPosition()
        corner.value = "${pos.x},${pos.y},${pos.z}"
        CommandManager.chat("§dMarker §7${corner.name.lowercase()} set to §f${pos.x} ${pos.y} ${pos.z}${size()}")
    }

    private fun size(): String {
        val a = parse(cornerA.value) ?: return ""
        if (shape.current == SHAPE_CIRCLE) return " §7(${ring(a).size} blocks round)"
        val b = parse(cornerB.value) ?: return ""
        val w = abs(a.x - b.x) + 1
        val h = abs(a.y - b.y) + 1
        val d = abs(a.z - b.z) + 1
        return " §7($w x $h x $d, ${w.toLong() * h * d} blocks)"
    }

    /** The blocks a circle of [radius] passes through on the centre's layer. */
    private fun ring(center: BlockPos): List<BlockPos> {
        val r = radius.value
        val out = ArrayList<BlockPos>()
        for (dx in -r..r) {
            for (dz in -r..r) {
                if (abs(sqrt((dx * dx + dz * dz).toDouble()) - r) < RING_WIDTH) out.add(center.offset(dx, 0, dz))
            }
        }
        return out
    }

    private fun parse(text: String): BlockPos? {
        val parts = text.split(',').map { it.trim().toIntOrNull() }
        if (parts.size != 3 || parts.any { it == null }) return null
        return BlockPos(parts[0]!!, parts[1]!!, parts[2]!!)
    }

    private companion object {
        const val SHAPE_BOX = "Box"
        const val SHAPE_CIRCLE = "Circle"
        const val RGB = 0xFFFFFF
        const val ALPHA_MAX = 255f
        const val RING_WIDTH = 0.5
        const val RING_HEIGHT = 0.1
    }
}
