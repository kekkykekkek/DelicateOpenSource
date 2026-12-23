package dev.delicate.render.effect

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.renderpearl.api.pipeline.BlendFunction
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.CompareOp
import com.mojang.renderpearl.api.pipeline.DepthStencilState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import dev.delicate.render.gpu.PostPipelines
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.BindGroupLayouts
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.entity.EntityRenderDispatcher
import net.minecraft.client.renderer.entity.state.EntityRenderState
import net.minecraft.client.renderer.pipeline.RenderPipelines
import net.minecraft.client.renderer.rendertype.LayeringTransform
import net.minecraft.client.renderer.rendertype.RenderSetup
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.client.renderer.state.level.LevelRenderState
import net.minecraft.resources.Identifier

/** One entity's chams: fill and line colours where visible and where hidden behind the world, and which passes draw. */
class ChamsLook(
    val visible: Int,
    val hidden: Int,
    val lineVisible: Int = visible,
    val lineHidden: Int = hidden,
    val fill: Boolean = true,
    val line: Boolean = false,
)

/** A popped player's last pose, drawn rising and fading where the totem went. */
class ChamsGhost(
    val state: EntityRenderState,
    val startMs: Long,
    val look: ChamsLook,
)

/** Frame-wide chams settings, packed into the two 30-bit vertex channels the shader reads. */
class ChamsStyle {
    var base = Base.FLAT
    var throughWalls = true
    var cull = true

    /** Adds light instead of covering what is behind. */
    var additive = false

    /** Line passes: edge width in pixels, 1..4. */
    var lineWidth = 1

    /** 0..1; 0 turns the rim off. */
    var rimStrength = 0.8f

    /** Fresnel exponent, 1..16: higher hugs the silhouette's edge tighter. */
    var rimPower = 3
    var rimColor = 0xFFFFFF

    /** 0..1; 0 turns the shine off. */
    var shineStrength = 0.5f

    /** Sweeps a second, 0..3.1. */
    var shineSpeed = 0.6f

    /** Band half-width as a fraction of its 3-block period, 0.02..0.64. */
    var shineWidth = 0.08f

    var pattern = Pattern.NONE

    /** Breathes the rim and opacity. */
    var pulse = false

    /** Breaths a second, 0.5..7.5. */
    var pulseSpeed = 2f

    /** Cycles the hue over time and height. */
    var rainbow = false

    /** Hue cycles a second, 0..1.5. */
    var rainbowSpeed = 0.3f

    /** Opacity at the middle of a surface facing you, as a fraction; 1 leaves it solid, lower gives a hologram. */
    var core = 1f

    /** Order matches the shader's `BASE_*` constants. */
    enum class Base { FLAT, SHADED, TEXTURED }

    /** Order matches the shader's `PATTERN_*` constants. */
    enum class Pattern { NONE, SCANLINES, GRID, SPARKLE, GLASS }

    /** Travels as the overlay coordinate (UV1): rim colour, then rim, base and pattern flags. */
    fun packA(): Int {
        val r = (rimColor shr 16 and 0xFF) * 31 / 255
        val g = (rimColor shr 8 and 0xFF) * 31 / 255
        val b = (rimColor and 0xFF) * 31 / 255
        val color = (r shl 10) or (g shl 5) or b

        val strength = (rimStrength.coerceIn(0f, 1f) * 15f + 0.5f).toInt()
        val power = (rimPower - 1).coerceIn(0, 15)
        val coreOn = if (core < 0.999f) 1 else 0
        val flags =
            strength or (power shl 4) or (base.ordinal shl 8) or (pattern.ordinal shl 10) or
                ((if (pulse) 1 else 0) shl 13) or ((if (rainbow) 1 else 0) shl 14) or (coreOn shl 15)

        return color or (flags shl 16)
    }

    /** Travels as the light coordinate (UV2): shine strength, speed and width. */
    fun packB(): Int {
        val strength = (shineStrength.coerceIn(0f, 1f) * 31f + 0.5f).toInt()
        val speed = (shineSpeed.coerceIn(0f, 3.1f) * 10f + 0.5f).toInt()
        val width = (shineWidth.coerceIn(0.02f, 0.64f) / 0.02f - 1f + 0.5f).toInt().coerceIn(0, 31)
        val extra =
            ((pulseSpeed.coerceIn(0.5f, 7.5f) * 2f + 0.5f).toInt() and 15) or
                (((core.coerceIn(0f, 1f) * 15f + 0.5f).toInt() and 15) shl 4) or
                (((rainbowSpeed.coerceIn(0f, 1.5f) * 10f + 0.5f).toInt() and 15) shl 8) or
                (((lineWidth - 1).coerceIn(0, 3)) shl 12)
        return strength or (speed shl 5) or (width shl 10) or (extra shl 16)
    }
}

/** Chams drawn inside the level's own frame. */
object ChamsRenderer {
    @JvmField
    val LOOK: RenderStateDataKey<ChamsLook> = RenderStateDataKey.create { "delicate:chams" }

    /** Reverse-Z: nearer is greater, so "not hidden" is greater-or-equal and "hidden" is less. */
    enum class Depth(
        val compare: CompareOp,
    ) {
        VISIBLE(CompareOp.GREATER_THAN_OR_EQUAL),
        HIDDEN(CompareOp.LESS_THAN),
    }

    private val SHADER: Identifier = Identifier.fromNamespaceAndPath("delicate", "core/chams")

    /** Set in the light coordinate of a line pass: the shader keeps only the model's edges. */
    const val LINE_PASS = 1 shl (16 + 14)

    private data class PipelineKey(
        val depth: Depth,
        val cull: Boolean,
        val additive: Boolean,
    )

    private data class TypeKey(
        val texture: Identifier,
        val depth: Depth,
        val cull: Boolean,
        val additive: Boolean,
    )

    private val pipelines = HashMap<PipelineKey, RenderPipeline>()
    private val types = HashMap<TypeKey, RenderType>()

    private val collector = ChamsSubmitCollector()
    private val poseStack = PoseStack()

    val style = ChamsStyle()

    val ghosts = ArrayList<ChamsGhost>()

    /** How long a pop ghost lasts, and how far it rises in that time. */
    var ghostMs = 1500L
    private const val GHOST_RISE = 1.2

    val available: Boolean
        get() = PostPipelines.usable(pipeline(Depth.VISIBLE, true, false))

    fun submit(
        levelState: LevelRenderState,
        output: SubmitNodeCollector,
    ) {
        if (!available) return

        val camera = levelState.cameraRenderState
        val cameraPos = camera.pos
        val dispatcher = Minecraft.getInstance().entityRenderDispatcher

        collector.begin(output, style)
        for (state in levelState.entityRenderStates) {
            val look = state.getData(LOOK) ?: continue
            collector.look = look
            dispatcher.submit(state, camera, state.x - cameraPos.x, state.y - cameraPos.y, state.z - cameraPos.z, poseStack, collector)
        }
        submitGhosts(camera, dispatcher)
        collector.end()
    }

    private fun submitGhosts(
        camera: CameraRenderState,
        dispatcher: EntityRenderDispatcher,
    ) {
        if (ghosts.isEmpty()) return
        val now = System.currentTimeMillis()
        ghosts.removeIf { now - it.startMs >= ghostMs }
        val cameraPos = camera.pos
        for (ghost in ghosts) {
            val t = (now - ghost.startMs).toFloat() / ghostMs
            val left = 1f - t
            val look = ghost.look
            collector.look =
                ChamsLook(fade(look.visible, left), fade(look.hidden, left), fade(look.lineVisible, left), fade(look.lineHidden, left), look.fill, look.line)
            val state = ghost.state
            dispatcher.submit(state, camera, state.x - cameraPos.x, state.y + t * GHOST_RISE - cameraPos.y, state.z - cameraPos.z, poseStack, collector)
        }
    }

    private fun fade(
        argb: Int,
        left: Float,
    ): Int = (((argb ushr 24) * left).toInt() shl 24) or (argb and 0xFFFFFF)

    /** The chams render type standing in for [original], or null when it cannot. */
    fun typeFor(
        original: RenderType,
        depth: Depth,
        cull: Boolean,
        additive: Boolean,
    ): RenderType? {
        if (original.format() != DefaultVertexFormat.ENTITY) return null
        val texture = original.state.textures["Sampler0"]?.location() ?: return null

        return types.getOrPut(TypeKey(texture, depth, cull, additive)) {
            val blend = if (additive) "add" else "mix"
            val name = "delicate_chams_${depth.name.lowercase()}_${if (cull) "cull" else "nocull"}_${blend}_${texture.namespace}_${texture.path.replace('/', '_')}"
            RenderType.create(
                name,
                RenderSetup
                    .nonOitBuilder(pipeline(depth, cull, additive))
                    .withTexture("Sampler0", texture)
                    .useLightmap()
                    .useOverlay()
                    .setLayeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING)
                    .sortOnUpload()
                    .createRenderSetup(),
            )
        }
    }

    private fun pipeline(
        depth: Depth,
        cull: Boolean,
        additive: Boolean,
    ): RenderPipeline = pipelines.getOrPut(PipelineKey(depth, cull, additive)) {
        val blend = if (additive) "add" else "mix"
        PostPipelines.track(
            RenderPipeline
                // Vanilla's lit entity bindings around our shader.
                .builder(RenderPipelines.MATRICES_FOG_SNIPPET)
                .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                .withBindGroupLayout(BindGroupLayouts.LIGHTING)
                .withBindGroupLayout(BindGroupLayouts.SAMPLER2)
                .withVertexBinding(0, DefaultVertexFormat.ENTITY)
                .withPrimitiveTopology(PrimitiveTopology.QUADS)
                .withLocation(Identifier.fromNamespaceAndPath("delicate", "pipeline/chams_${depth.name.lowercase()}_${if (cull) "cull" else "nocull"}_$blend"))
                .withVertexShader(SHADER)
                .withFragmentShader(SHADER)
                .withBindGroupLayout(BindGroupLayouts.SAMPLER1)
                // LIGHTNING adds src * alpha, so opacity and soft edges still shape the light; ADDITIVE ignores alpha.
                .withColorTargetState(ColorTargetState(if (additive) BlendFunction.LIGHTNING else BlendFunction.TRANSLUCENT))
                .withDepthStencilState(DepthStencilState(depth.compare, false))
                .withCull(cull)
                .build(),
        )
    }
}
