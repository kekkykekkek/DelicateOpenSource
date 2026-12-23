package dev.delicate.render.effect

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.gui.Font
import net.minecraft.client.model.Model
import net.minecraft.client.model.geom.ModelPart
import net.minecraft.client.renderer.OrderedSubmitNodeCollector
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.block.MovingBlockRenderState
import net.minecraft.client.renderer.block.model.BakedQuad
import net.minecraft.client.renderer.block.model.BlockStateModel
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.client.renderer.feature.ModelFeatureRenderer
import net.minecraft.client.renderer.item.ItemStackRenderState
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.state.CameraRenderState
import net.minecraft.client.renderer.texture.TextureAtlasSprite
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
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
        sprite: TextureAtlasSprite?,
        outlineColor: Int,
        crumblingOverlay: ModelFeatureRenderer.CrumblingOverlay?,
    ) {
        // A crumbling overlay submit is the block-breaking pass, which chams never drew.
        if (crumblingOverlay != null) return
        val target = target() ?: return
        val look = look()
        val style = currentStyle

        if (style.throughWalls) {
            val hidden = ChamsRenderer.typeFor(renderType, ChamsRenderer.Depth.HIDDEN, style.cull, style.additive)
            if (hidden != null) {
                if (look.fill) target.submitModel(model, state, poseStack, hidden, packedB, packedA, look.hidden, sprite, 0, null)
                if (look.line) target.submitModel(model, state, poseStack, hidden, packedB or ChamsRenderer.LINE_PASS, packedA, look.lineHidden, sprite, 0, null)
            }
        }

        val visible = ChamsRenderer.typeFor(renderType, ChamsRenderer.Depth.VISIBLE, style.cull, style.additive) ?: return
        if (look.fill) target.submitModel(model, state, poseStack, visible, packedB, packedA, look.visible, sprite, 0, null)
        if (look.line) target.submitModel(model, state, poseStack, visible, packedB or ChamsRenderer.LINE_PASS, packedA, look.lineVisible, sprite, 0, null)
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
        if (crumblingOverlay != null) return
        val target = target() ?: return
        val look = look()
        val style = currentStyle

        if (style.throughWalls) {
            val hidden = ChamsRenderer.typeFor(renderType, ChamsRenderer.Depth.HIDDEN, style.cull, style.additive)
            if (hidden != null) {
                if (look.fill) target.submitModelPart(modelPart, poseStack, hidden, packedB, packedA, sprite, false, false, look.hidden, null, 0)
                if (look.line) {
                    target.submitModelPart(modelPart, poseStack, hidden, packedB or ChamsRenderer.LINE_PASS, packedA, sprite, false, false, look.lineHidden, null, 0)
                }
            }
        }

        val visible = ChamsRenderer.typeFor(renderType, ChamsRenderer.Depth.VISIBLE, style.cull, style.additive) ?: return
        if (look.fill) target.submitModelPart(modelPart, poseStack, visible, packedB, packedA, sprite, false, false, look.visible, null, 0)
        if (look.line) target.submitModelPart(modelPart, poseStack, visible, packedB or ChamsRenderer.LINE_PASS, packedA, sprite, false, false, look.lineVisible, null, 0)
    }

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

    override fun submitBlock(
        poseStack: PoseStack,
        blockState: BlockState,
        lightCoords: Int,
        overlayCoords: Int,
        outlineColor: Int,
    ) {}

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
    ) {}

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
    ) {}

    override fun submitCustomGeometry(
        poseStack: PoseStack,
        renderType: RenderType,
        customGeometryRenderer: SubmitNodeCollector.CustomGeometryRenderer,
    ) {}

    override fun submitParticleGroup(particleGroupRenderer: SubmitNodeCollector.ParticleGroupRenderer) {}
}
