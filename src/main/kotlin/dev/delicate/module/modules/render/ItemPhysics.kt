package dev.delicate.module.modules.render

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.math.Axis
import dev.delicate.module.Category
import dev.delicate.module.Module
import dev.delicate.util.input.Keys
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.entity.ItemEntityRenderer
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState
import net.minecraft.util.RandomSource
import kotlin.math.sin

class ItemPhysics :
    Module(
        name = "ItemPhysics",
        description = "Adds realistic 3D physics to dropped items lying on surfaces or falling",
        category = Category.RENDER,
        key = Keys.UNKNOWN,
    ) {
    val rotationSpeed = float("Rotate Speed", "Speed of item tumbling while falling", 1.0f, 0.1f, 3.0f)
    val flatBlocks = bool("Flat Blocks", "Force 3D block items to lay flat instead of upright", false)
    val disableBob = bool("Disable Bobbing", "Disable vanilla floating bobbing animation", true)

    fun renderItem(
        state: ItemEntityRenderState,
        poseStack: PoseStack,
        submitNodeCollector: SubmitNodeCollector,
        random: RandomSource,
    ) {
        poseStack.pushPose()
        val boundingBox = state.item.modelBoundingBox
        val isBlock = boundingBox.zsize > 0.0625
        val onGround = state.getData(ON_GROUND) == true
        val inWater = state.getData(IN_WATER) == true

        if (onGround) {
            val minOffsetY = -boundingBox.minY.toFloat() + 0.02f
            poseStack.translate(0.0f, minOffsetY, 0.0f)
            if (isBlock && !flatBlocks.value) {
                val yaw = ((state.seed % 4) * 90).toFloat()
                poseStack.rotateAround(Axis.YP.rotationDegrees(yaw), 0f, 0f, 0f)
            } else {
                poseStack.rotateAround(Axis.XP.rotationDegrees(90f), 0f, 0f, 0f)
                val angle = ((state.seed % 360) + 360) % 360
                poseStack.rotateAround(Axis.ZP.rotationDegrees(angle.toFloat()), 0f, 0f, 0f)
            }
        } else if (inWater) {
            val minOffsetY = -boundingBox.minY.toFloat() + 0.05f
            val bob = if (disableBob.value) 0.0f else (sin(state.ageInTicks / 10.0 + state.bobOffset) * 0.05 + 0.05).toFloat()
            poseStack.translate(0.0f, minOffsetY + bob, 0.0f)
            val sway = (sin(state.ageInTicks * 0.1) * 12.0).toFloat()
            poseStack.rotateAround(Axis.ZP.rotationDegrees(sway), 0f, 0f, 0f)
            if (isBlock && !flatBlocks.value) {
                poseStack.rotateAround(Axis.YP.rotationDegrees(state.ageInTicks * 2f), 0f, 0f, 0f)
            } else {
                poseStack.rotateAround(Axis.XP.rotationDegrees(90f), 0f, 0f, 0f)
                val angle = ((state.seed % 360) + 360) % 360
                poseStack.rotateAround(Axis.ZP.rotationDegrees(angle.toFloat()), 0f, 0f, 0f)
            }
        } else {
            val minOffsetY = -boundingBox.minY.toFloat() + 0.0625f
            val bob = if (disableBob.value) 0.0f else (sin(state.ageInTicks / 10.0 + state.bobOffset) * 0.1 + 0.1).toFloat()
            poseStack.translate(0.0f, minOffsetY + bob, 0.0f)
            val tumble = state.ageInTicks * rotationSpeed.value * 12f
            poseStack.rotateAround(Axis.XP.rotationDegrees(tumble), 0f, 0f, 0f)
            poseStack.rotateAround(Axis.YP.rotationDegrees(tumble * 0.7f), 0f, 0f, 0f)
            poseStack.rotateAround(Axis.ZP.rotationDegrees(tumble * 0.5f), 0f, 0f, 0f)
        }

        ItemEntityRenderer.submitMultipleFromCount(
            poseStack,
            submitNodeCollector,
            state.lightCoords,
            state,
            random,
            boundingBox,
        )
        poseStack.popPose()
    }

    companion object {
        @JvmField
        val ON_GROUND: RenderStateDataKey<Boolean> = RenderStateDataKey.create { "delicate:item_on_ground" }

        @JvmField
        val IN_WATER: RenderStateDataKey<Boolean> = RenderStateDataKey.create { "delicate:item_in_water" }
    }
}
