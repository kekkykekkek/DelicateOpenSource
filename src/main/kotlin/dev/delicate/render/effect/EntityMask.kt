package dev.delicate.render.effect

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import dev.delicate.render.CameraState
import dev.delicate.render.gpu.ScreenTarget
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.OutlineBufferSource
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.state.LevelRenderState

/**
 * Renders chosen entities as flat-coloured silhouettes into an offscreen mask, once a frame, for
 * the fullscreen entity effects to read.
 */
object EntityMask {
    /** A mask of its own, so each effect can draw its silhouettes in its own style. */
    class Layer(
        name: String,
    ) {
        val key: RenderStateDataKey<Int> = RenderStateDataKey.create { "delicate:mask_$name" }

        internal val screen = ScreenTarget("Delicate $name mask", useDepth = true)

        var hasContent = false
            internal set

        var bounds: IntArray? = null
            internal set
        internal val boundsStore = IntArray(4)

        fun target(): RenderTarget = screen.ensure()
    }

    @JvmField
    val MAIN = Layer("entity")

    @JvmField
    val CHAMS = Layer("chams")

    @JvmField
    val CRYSTALS = Layer("crystals")

    @JvmField
    val ITEMS = Layer("items")

    @JvmField
    val TARGET = Layer("target")

    private val layers = listOf(MAIN, CHAMS, CRYSTALS, ITEMS, TARGET)

    @JvmField
    val COLOR: RenderStateDataKey<Int> = MAIN.key

    private val mc get() = Minecraft.getInstance()

    private val handTarget = ScreenTarget("Delicate hand mask", useDepth = true)
    private val storage = MaskSubmitStorage()
    private val poseStack = PoseStack()

    private var dispatcher: FeatureRenderDispatcher? = null

    val hasContent get() = MAIN.hasContent

    /**
     * The level's depth after opaque terrain and before entities, for Visible Only: where the final depth still equals
     * it, no entity was drawn in front.
     */
    private val terrainDepth = ScreenTarget("Delicate terrain depth", useDepth = true)

    private val terrainDepthWanted = HashSet<Layer>(3)

    fun wantTerrainDepth(
        layer: Layer,
        want: Boolean,
    ) {
        if (want) terrainDepthWanted += layer else terrainDepthWanted -= layer
    }

    /** Armed by [capture], fired by the level's first solid-feature pass. */
    private var terrainDepthPending = false

    /** Whether [terrainDepth] holds this frame's copy. */
    var hasTerrainDepth = false
        private set

    fun terrainDepthTarget(): RenderTarget = terrainDepth.ensure()

    /** Whether this frame's hand mask holds anything; [takeHand] hands it out once. */
    private var handHasContent = false

    /** Just before the level draws its solid features (entities among them): keep the terrain's depth. */
    fun beforeSolidFeatures() {
        if (!terrainDepthPending) return
        terrainDepthPending = false
        terrainDepth.ensure().copyDepthFrom(mc.mainRenderTarget)
        hasTerrainDepth = true
    }

    fun maskTarget(): RenderTarget = MAIN.target()

    /** This frame's hand mask, once, or null when the hand wasn't captured. */
    fun takeHand(): RenderTarget? {
        if (!handHasContent) return null
        handHasContent = false
        return handTarget.ensure()
    }

    /**
     * Masks the first-person hand and held item in [color]. [submit] runs vanilla's hand submit; call it while
     * vanilla's hand matrices are still set.
     */
    fun captureHand(
        color: Int,
        submit: (MaskSubmitStorage) -> Unit,
    ) {
        handHasContent = false
        storage.color = color or OPAQUE
        try {
            submit(storage)
            handHasContent = draw(handTarget)
        } finally {
            storage.submitsPerOrder.clear()
        }
    }

    val bounds: IntArray? get() = MAIN.bounds
    private val projected = FloatArray(2)

    fun capture(levelState: LevelRenderState) {
        hasTerrainDepth = false
        terrainDepthPending = false
        var any = false
        for (layer in layers) {
            capture(levelState, layer)
            any = any || layer.hasContent
        }
        terrainDepthPending = any && terrainDepthWanted.isNotEmpty()
    }

    private fun capture(
        levelState: LevelRenderState,
        layer: Layer,
    ) {
        layer.hasContent = false

        val camera = levelState.cameraRenderState
        val cameraPos = camera.pos
        val entityRenderer = mc.entityRenderDispatcher
        val main = mc.mainRenderTarget
        val boundsStore = layer.boundsStore
        boundsStore[0] = Int.MAX_VALUE
        boundsStore[1] = Int.MAX_VALUE
        boundsStore[2] = Int.MIN_VALUE
        boundsStore[3] = Int.MIN_VALUE
        var everywhere = false

        var submitted = false
        for (state in levelState.entityRenderStates) {
            val color = state.getData(layer.key) ?: continue

            storage.color = color or OPAQUE
            val x = state.x - cameraPos.x
            val y = state.y - cameraPos.y
            val z = state.z - cameraPos.z
            entityRenderer.submit(state, camera, x, y, z, poseStack, storage)
            submitted = true
            if (!everywhere) {
                everywhere = !include(boundsStore, x, y, z, state.boundingBoxWidth / 2.0, state.boundingBoxHeight.toDouble(), main.width, main.height)
            }
        }
        layer.bounds = if (everywhere || boundsStore[0] > boundsStore[2]) null else boundsStore

        if (!submitted) return

        try {
            layer.hasContent = draw(layer.screen)
        } finally {
            storage.submitsPerOrder.clear()
        }
    }

    /** Grows [bounds] by an entity's box at [x], [y], [z] from the camera; false when part of it is behind the camera. */
    private fun include(
        boundsStore: IntArray,
        x: Double,
        y: Double,
        z: Double,
        half: Double,
        height: Double,
        width: Int,
        screenHeight: Int,
    ): Boolean {
        // Held items, capes and nametags reach past the box; a little slack covers them.
        val pad = half * BOX_SLACK + BOX_SLACK_BLOCKS
        for (corner in 0 until 8) {
            val cx = (x + if (corner and 1 == 0) -pad else pad).toFloat()
            val cy = (y + if (corner and 2 == 0) -BOX_SLACK_BLOCKS else height + BOX_SLACK_BLOCKS).toFloat()
            val cz = (z + if (corner and 4 == 0) -pad else pad).toFloat()
            if (!CameraState.project(cx, cy, cz, width, screenHeight, projected)) return false
            val px = projected[0].toInt()
            val py = projected[1].toInt()
            if (px < boundsStore[0]) boundsStore[0] = px
            if (py < boundsStore[1]) boundsStore[1] = py
            if (px > boundsStore[2]) boundsStore[2] = px
            if (py > boundsStore[3]) boundsStore[3] = py
        }
        return true
    }

    /**
     * Draws what [storage] holds into [screen]: our own dispatcher renders the submits with the ordinary geometry thrown
     * away and the outline geometry, in the mask colours, drawn through the output override.
     */
    private fun draw(screen: ScreenTarget): Boolean {
        screen.clear()
        val mask = screen.ensure()
        val colorView = mask.getColorTextureView() ?: return false
        val dispatcher = featureDispatcher()
        val savedColor = RenderSystem.outputColorTextureOverride
        val savedDepth = RenderSystem.outputDepthTextureOverride
        RenderSystem.outputColorTextureOverride = colorView
        RenderSystem.outputDepthTextureOverride = mask.getDepthTextureView()
        try {
            dispatcher.renderAllFeatures()
            outlines.endOutlineBatch()
        } finally {
            RenderSystem.outputColorTextureOverride = savedColor
            RenderSystem.outputDepthTextureOverride = savedDepth
        }
        return true
    }

    private val outlines = OutlineBufferSource()

    /** A dispatcher of our own, because vanilla's is mid-frame. */
    private fun featureDispatcher(): FeatureRenderDispatcher {
        dispatcher?.let { return it }
        return FeatureRenderDispatcher(
            storage,
            mc.blockRenderer,
            Discard,
            mc.atlasManager,
            outlines,
            Discard,
            mc.font,
        ).also { dispatcher = it }
    }

    /** Takes the ordinary (non-outline) geometry the mask has no use for and draws none of it. */
    private object Discard : MultiBufferSource.BufferSource(ByteBufferBuilder(256), LinkedHashMap()) {
        override fun getBuffer(renderType: RenderType): VertexConsumer = NullConsumer

        override fun endLastBatch() {}

        override fun endBatch() {}

        override fun endBatch(renderType: RenderType) {}
    }

    private object NullConsumer : VertexConsumer {
        override fun addVertex(
            x: Float,
            y: Float,
            z: Float,
        ): VertexConsumer = this

        override fun setColor(
            r: Int,
            g: Int,
            b: Int,
            a: Int,
        ): VertexConsumer = this

        override fun setColor(argb: Int): VertexConsumer = this

        override fun setUv(
            u: Float,
            v: Float,
        ): VertexConsumer = this

        override fun setUv1(
            u: Int,
            v: Int,
        ): VertexConsumer = this

        override fun setUv2(
            u: Int,
            v: Int,
        ): VertexConsumer = this

        override fun setNormal(
            x: Float,
            y: Float,
            z: Float,
        ): VertexConsumer = this

        override fun setLineWidth(width: Float): VertexConsumer = this
    }

    private const val OPAQUE = 0xFF shl 24

    /** How much wider than its hitbox a model is allowed to be, as a share of the half width, plus a fixed margin. */
    private const val BOX_SLACK = 1.6
    private const val BOX_SLACK_BLOCKS = 0.6
}
