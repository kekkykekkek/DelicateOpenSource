package dev.delicate.module.modules.render

import dev.delicate.event.events.RenderHudEvent
import dev.delicate.gui.font.drawFontShadow
import dev.delicate.gui.font.fontWidth
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.module.setting.ModColor
import dev.delicate.render.CameraState
import net.minecraft.world.entity.OwnableEntity
import java.util.UUID

/** Shows who owns a tamed animal, over its head. */
class MobOwner :
    Module(
        name = "MobOwner",
        description = "Shows the owner's name over tamed animals",
        category = Category.RENDER,
    ) {
    private val range = float("Range", "How far away to label animals", 32f, 4f, 128f)
    private val color = color("Color", default = ModColor(255, 220, 120, 255))

    private val projected = FloatArray(2)

    override fun onEnable() {
        onEvent<RenderHudEvent> { event ->
            if (!CameraState.valid) return@onEvent
            val self = mc.player ?: return@onEvent
            val level = mc.level ?: return@onEvent
            val cam = CameraState.cameraPos
            val screenW = mc.window.guiScaledWidth
            val screenH = mc.window.guiScaledHeight
            val rangeSq = range.value * range.value.toDouble()
            val font = mc.font

            for (entity in level.entitiesForRendering()) {
                if (entity !is OwnableEntity) continue
                val owner = entity.ownerReference ?: continue
                if (self.distanceToSqr(entity) > rangeSq) continue
                val x = (entity.x - cam.x).toFloat()
                val y = (entity.y + entity.bbHeight + LABEL_LIFT - cam.y).toFloat()
                val z = (entity.z - cam.z).toFloat()
                if (!CameraState.project(x, y, z, screenW, screenH, projected)) continue

                val label = nameOf(owner.uuid)
                event.context.drawFontShadow(font, label, (projected[0] - font.fontWidth(label) / 2f).toInt(), projected[1].toInt(), color.value.argb)
            }
        }
    }

    private fun nameOf(id: UUID): String = mc.connection?.getPlayerInfo(id)?.profile?.name ?: id.toString().substring(0, 8)

    private companion object {
        /** Above the vanilla name tag, if the animal has one. */
        const val LABEL_LIFT = 0.8
    }
}
