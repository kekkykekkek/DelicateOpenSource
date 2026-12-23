package dev.delicate.render.effect

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.gui.Font
import net.minecraft.client.model.Model
import net.minecraft.client.renderer.SubmitNodeCollection
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.SubmitNodeStorage
import net.minecraft.client.renderer.block.MovingBlockRenderState
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.client.renderer.feature.ItemFeatureRenderer
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives
import net.minecraft.client.renderer.item.ItemStackRenderState
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.client.renderer.state.level.QuadParticleRenderState
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.client.renderer.texture.UvMapping
import net.minecraft.client.resources.model.geometry.ItemQuads
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.VoxelShape
import org.joml.Quaternionf

/** A submit collector that keeps only an entity's silhouette. */
class MaskSubmitStorage : SubmitNodeStorage() {
    /** Opaque ARGB the entity being submitted is painted with. */
    var color = OPAQUE_WHITE

    override fun order(order: Int): SubmitNodeCollection {
        val perOrder = submitsPerOrder
        return perOrder.get(order) ?: MaskCollection().also { perOrder.put(order, it) }
    }

    // Never improved transparency: the mask only ever draws the outline phase.
    private inner class MaskCollection : SubmitNodeCollection(false, seeThrough()) {
        override fun submitShadow(
            poseStack: PoseStack,
            radius: Float,
            pieces: List<EntityRenderState.ShadowPiece>,
        ) {}

        override fun submitNameTag(
            poseStack: PoseStack,
            nameTagAttachment: Vec3?,
            offset: Int,
            name: Component,
            seeThrough: Boolean,
            lightCoords: Int,
            camera: CameraRenderState,
        ) {}

        override fun submitText(
            poseStack: PoseStack,
            x: Float,
            y: Float,
            string: FormattedCharSequence,
            dropShadow: Boolean,
            displayMode: Font.DisplayMode,
            lightCoords: Int,
            color: Int,
            backgroundColor: Int,
            outlineColor: Int,
        ) {}

        override fun submitFlame(
            poseStack: PoseStack,
            renderState: EntityRenderState,
            rotation: Quaternionf,
        ) {}

        override fun submitLeash(
            poseStack: PoseStack,
            leashState: EntityRenderState.LeashState,
        ) {}

        override fun <S : Any> submitModel(
            model: Model<in S>,
            state: S,
            poseStack: PoseStack,
            renderType: RenderType,
            lightCoords: Int,
            overlayCoords: Int,
            tintedColor: Int,
            uvMapping: UvMapping?,
            outlineColor: Int,
        ) {
            val outline = outlineType(renderType) ?: return
            super.submitModel(model, state, poseStack, outline, lightCoords, overlayCoords, color, uvMapping, color)
        }

        override fun submitMovingBlock(
            poseStack: PoseStack,
            movingBlockRenderState: MovingBlockRenderState,
            outlineColor: Int,
        ) {}

        override fun submitBlockModel(
            poseStack: PoseStack,
            renderType: RenderType,
            modelParts: List<BlockStateModelPart>,
            tintLayers: IntArray,
            lightCoords: Int,
            overlayCoords: Int,
            outlineColor: Int,
        ) {
            val outline = outlineType(renderType) ?: return
            super.submitBlockModel(poseStack, outline, modelParts, tintLayers, lightCoords, overlayCoords, color)
        }

        override fun submitBreakingBlockModel(
            poseStack: PoseStack,
            parts: List<BlockStateModelPart>,
            progress: Int,
            isBlockTranslucent: Boolean,
        ) {}

        override fun submitShapeOutline(
            poseStack: PoseStack,
            shape: VoxelShape,
            renderType: RenderType,
            color: Int,
            width: Float,
            afterTerrain: Boolean,
        ) {}

        override fun submitItem(
            poseStack: PoseStack,
            displayContext: ItemDisplayContext,
            lightCoords: Int,
            overlayCoords: Int,
            outlineColor: Int,
            tintLayers: IntArray,
            quads: ItemQuads,
            foilType: ItemStackRenderState.FoilType,
        ) {
            // Same submit vanilla files under the outline phase for a glowing item.
            outline.submit(
                ItemFeatureRenderer.Submit(
                    poseStack.last().copy(),
                    displayContext,
                    FULL_BRIGHT,
                    OverlayTexture.NO_OVERLAY,
                    color,
                    ItemStackRenderState.LayerRenderState.EMPTY_TINTS,
                    quads.all(),
                    ItemStackRenderState.FoilType.NONE,
                ),
            )
        }

        override fun submitCustomGeometry(
            poseStack: PoseStack,
            renderType: RenderType,
            customGeometryRenderer: SubmitNodeCollector.CustomGeometryRenderer,
        ) {}

        override fun submitQuadParticleGroup(particles: QuadParticleRenderState) {}

        override fun submitGizmoPrimitives(
            group: DrawableGizmoPrimitives.Group,
            camera: CameraRenderState,
            onTop: Boolean,
        ) {}

        private fun outlineType(renderType: RenderType): RenderType? = if (renderType.isOutline) renderType else renderType.outline().orElse(null)
    }

    private companion object {
        const val OPAQUE_WHITE = -1
        const val FULL_BRIGHT = 0xF000F0
    }
}
