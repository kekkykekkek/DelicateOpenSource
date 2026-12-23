package dev.delicate.render.effect

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.gui.Font
import net.minecraft.client.model.Model
import net.minecraft.client.model.geom.ModelPart
import net.minecraft.client.renderer.SubmitNodeCollection
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.SubmitNodeStorage
import net.minecraft.client.renderer.block.MovingBlockRenderState
import net.minecraft.client.renderer.block.model.BakedQuad
import net.minecraft.client.renderer.block.model.BlockStateModel
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.client.renderer.feature.ModelFeatureRenderer
import net.minecraft.client.renderer.item.ItemStackRenderState
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.state.CameraRenderState
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.client.renderer.texture.TextureAtlasSprite
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf

/**
 * A submit collector that keeps only an entity's silhouette. On 1.21.11 the silhouette is vanilla's outline
 * (glowing) submit with the mask colour as the outline colour; [EntityMask] draws only the outline buffers.
 */
class MaskSubmitStorage : SubmitNodeStorage() {
    /** Opaque ARGB the entity being submitted is painted with. */
    var color = OPAQUE_WHITE

    private val collections = HashMap<Int, MaskCollection>()

    override fun order(order: Int): SubmitNodeCollection {
        val perOrder = submitsPerOrder
        return perOrder.get(order) ?: collections.getOrPut(order) { MaskCollection() }.also { perOrder.put(order, it) }
    }

    private inner class MaskCollection : SubmitNodeCollection(this@MaskSubmitStorage) {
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
            distanceToCameraSq: Double,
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
            sprite: TextureAtlasSprite?,
            outlineColor: Int,
            crumblingOverlay: ModelFeatureRenderer.CrumblingOverlay?,
        ) {
            if (crumblingOverlay != null || !hasOutline(renderType)) return
            super.submitModel(model, state, poseStack, renderType, lightCoords, overlayCoords, tintedColor, sprite, color, null)
        }

        override fun submitModelPart(
            modelPart: ModelPart,
            poseStack: PoseStack,
            renderType: RenderType,
            lightCoords: Int,
            overlayCoords: Int,
            sprite: TextureAtlasSprite?,
            sheeted: Boolean,
            hasFoil: Boolean,
            tintedColor: Int,
            crumblingOverlay: ModelFeatureRenderer.CrumblingOverlay?,
            outlineColor: Int,
        ) {
            if (crumblingOverlay != null || !hasOutline(renderType)) return
            super.submitModelPart(modelPart, poseStack, renderType, lightCoords, overlayCoords, sprite, sheeted, false, tintedColor, null, color)
        }

        override fun submitBlock(
            poseStack: PoseStack,
            blockState: BlockState,
            lightCoords: Int,
            overlayCoords: Int,
            outlineColor: Int,
        ) {
            super.submitBlock(poseStack, blockState, lightCoords, overlayCoords, color)
        }

        override fun submitMovingBlock(
            poseStack: PoseStack,
            movingBlockRenderState: MovingBlockRenderState,
        ) {}

        override fun submitBlockModel(
            poseStack: PoseStack,
            renderType: RenderType,
            model: BlockStateModel,
            r: Float,
            g: Float,
            b: Float,
            lightCoords: Int,
            overlayCoords: Int,
            outlineColor: Int,
        ) {
            if (!hasOutline(renderType)) return
            super.submitBlockModel(poseStack, renderType, model, r, g, b, lightCoords, overlayCoords, color)
        }

        override fun submitItem(
            poseStack: PoseStack,
            displayContext: ItemDisplayContext,
            lightCoords: Int,
            overlayCoords: Int,
            outlineColor: Int,
            tintLayers: IntArray,
            quads: List<BakedQuad>,
            renderType: RenderType,
            foilType: ItemStackRenderState.FoilType,
        ) {
            if (!hasOutline(renderType)) return
            // Same submit vanilla files for a glowing item, in the mask colour.
            super.submitItem(
                poseStack,
                displayContext,
                FULL_BRIGHT,
                OverlayTexture.NO_OVERLAY,
                color,
                tintLayers,
                quads,
                renderType,
                ItemStackRenderState.FoilType.NONE,
            )
        }

        override fun submitCustomGeometry(
            poseStack: PoseStack,
            renderType: RenderType,
            customGeometryRenderer: SubmitNodeCollector.CustomGeometryRenderer,
        ) {}

        override fun submitParticleGroup(particleGroupRenderer: SubmitNodeCollector.ParticleGroupRenderer) {}

        private fun hasOutline(renderType: RenderType): Boolean = renderType.isOutline || renderType.outline().isPresent
    }

    private companion object {
        const val OPAQUE_WHITE = -1
        const val FULL_BRIGHT = 0xF000F0
    }
}
