package dev.delicate.render.effect

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.gui.Font
import net.minecraft.client.model.Model
import net.minecraft.client.renderer.OrderedSubmitNodeCollector
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.block.MovingBlockRenderState
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.client.renderer.feature.ModelFeatureRenderer
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives
import net.minecraft.client.renderer.item.ItemStackRenderState
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.client.renderer.state.level.QuadParticleRenderState
import net.minecraft.client.renderer.texture.UvMapping
import net.minecraft.client.resources.model.geometry.ItemQuads
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.VoxelShape
import org.joml.Quaternionf

/** Forwards an entity's model submits to the level's collector as chams, and drops the rest. */
class ChamsSubmitCollector :
    ChamsSink(),
    SubmitNodeCollector {
    private var output: SubmitNodeCollector? = null
    private val orders = HashMap<Int, OrderSink>()

    lateinit var look: ChamsLook

    override fun target(): OrderedSubmitNodeCollector? = output

    fun begin(
        output: SubmitNodeCollector,
        style: ChamsStyle,
    ) {
        this.output = output
        begin(style)
        for (sink in orders.values) sink.begin(style)
    }

    fun end() {
        output = null
    }

    override fun order(order: Int): OrderedSubmitNodeCollector {
        val sink = orders.getOrPut(order) { OrderSink(order) }
        sink.begin(currentStyle)
        return sink
    }

    override fun look(): ChamsLook = look

    private inner class OrderSink(
        private val order: Int,
    ) : ChamsSink() {
        override fun target(): OrderedSubmitNodeCollector? = output?.order(order)

        override fun look(): ChamsLook = look
    }
}

/** The rewriting half, shared by the collector and its per-order views. */
abstract class ChamsSink : OrderedSubmitNodeCollector {
    protected var currentStyle = ChamsStyle()
    private var packedA = 0
    private var packedB = 0

    protected abstract fun target(): OrderedSubmitNodeCollector?

    protected abstract fun look(): ChamsLook

    fun begin(style: ChamsStyle) {
        currentStyle = style
        packedA = style.packA()
        packedB = style.packB()
    }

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
        val target = target() ?: return
        val look = look()
        val style = currentStyle

        if (style.throughWalls) {
            val hidden = ChamsRenderer.typeFor(renderType, ChamsRenderer.Depth.HIDDEN, style.cull, style.additive)
            if (hidden != null) {
                if (look.fill) target.submitModel(model, state, poseStack, hidden, packedB, packedA, look.hidden, uvMapping, 0)
                if (look.line) target.submitModel(model, state, poseStack, hidden, packedB or ChamsRenderer.LINE_PASS, packedA, look.lineHidden, uvMapping, 0)
            }
        }

        val visible = ChamsRenderer.typeFor(renderType, ChamsRenderer.Depth.VISIBLE, style.cull, style.additive) ?: return
        if (look.fill) target.submitModel(model, state, poseStack, visible, packedB, packedA, look.visible, uvMapping, 0)
        if (look.line) target.submitModel(model, state, poseStack, visible, packedB or ChamsRenderer.LINE_PASS, packedA, look.lineVisible, uvMapping, 0)
    }

    override fun <S : Any> submitCrumblingOverlay(
        model: Model<in S>,
        state: S,
        poseStack: PoseStack,
        renderType: RenderType,
        lightCoords: Int,
        overlayCoords: Int,
        tintedColor: Int,
        crumblingOverlay: ModelFeatureRenderer.CrumblingOverlay,
    ) {}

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

    override fun submitTextBackground(
        poseStack: PoseStack,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        color: Int,
        displayMode: Font.DisplayMode,
        lightCoords: Int,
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

    override fun submitMovingBlock(
        poseStack: PoseStack,
        movingBlockRenderState: MovingBlockRenderState,
        outlineColor: Int,
    ) {}

    override fun submitBlockModel(
        poseStack: PoseStack,
        renderType: RenderType,
        parts: List<BlockStateModelPart>,
        tintLayers: IntArray,
        lightCoords: Int,
        overlayCoords: Int,
        outlineColor: Int,
    ) {}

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
    ) {}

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
}
