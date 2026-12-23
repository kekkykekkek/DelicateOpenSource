package dev.delicate.render

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Pose
import org.joml.Quaternionf
import org.joml.Vector3f
import kotlin.math.PI
import kotlin.math.atan

/**
 * Vanilla's inventory player preview, turned toward a point of our choosing. Vanilla's
 * `EntityPortraitWidget.extractEntityInInventoryFollowsMouse` always looks at the mouse.
 */
internal object EntityPortrait {
    /** How far off the centre the point has to be to turn the model fully; vanilla's 0.025. */
    private const val ROTATION_SCALE = 0.025f

    @Suppress("LongParameterList")
    fun draw(
        context: GuiGraphicsExtractor,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        size: Float,
        offsetY: Float,
        lookX: Float,
        lookY: Float,
        entity: LivingEntity,
    ) {
        val state = renderState(entity)
        val translateY = state.boundingBoxHeight / 2f + offsetY
        val centerX = (x0 + x1) / 2f
        val centerY = (y0 + y1) / 2f + (translateY - state.eyeHeight) * size
        val xAngle = atan((centerX - lookX) * ROTATION_SCALE)
        val yAngle = atan((centerY - lookY) * ROTATION_SCALE)
        val rotation = Quaternionf().rotateZ(PI.toFloat())
        val xRotation = Quaternionf().rotateX(yAngle * 20f * (PI / 180.0).toFloat())
        rotation.mul(xRotation)
        if (state is LivingEntityRenderState) {
            state.bodyRot = 180f + xAngle * 20f
            state.yRot = xAngle * 20f
            state.xRot = if (state.pose != Pose.FALL_FLYING) -yAngle * 20f else 0f
        }
        context.entity(state, size, Vector3f(0f, translateY, 0f), rotation, xRotation, x0, y0, x1, y1)
    }

    private fun renderState(entity: LivingEntity): EntityRenderState {
        val state = Minecraft.getInstance().entityRenderDispatcher.getRenderer(entity).createRenderState(entity, 1f)
        state.shadowPieces.clear()
        state.outlineColor = 0
        if (state is LivingEntityRenderState) {
            state.boundingBoxWidth /= state.scale
            state.boundingBoxHeight /= state.scale
            state.eyeHeight /= state.scale
            state.scale = 1f
        }
        return state
    }
}
