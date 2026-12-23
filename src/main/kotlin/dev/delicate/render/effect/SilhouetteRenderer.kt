package dev.delicate.render.effect

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.FilterMode
import dev.delicate.module.setting.ModColor
import dev.delicate.render.gpu.GpuFrame
import dev.delicate.render.gpu.PostPipelines
import dev.delicate.render.gpu.ScreenTarget
import dev.delicate.render.gpu.UniformBlock
import dev.delicate.render.gpu.setUniform
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import kotlin.math.ceil
import kotlin.math.max

/** How [SilhouetteRenderer] draws the masked entities. Pixel sizes are in framebuffer pixels. */
class SilhouetteStyle {
    var outlineWidth = 1.5f
    var outlineAlpha = 1f
    var glowRadius = 8f
    var glowStrength = 0.6f

    /** A wide, soft halo beyond the glow, for a bloomier look; 0 leaves it off. */
    var bloomRadius = 0f
    var bloomStrength = 0f
    var fill = Fill.NONE
    var fillAlpha = 0.25f
    var colorMode = ColorMode.STATIC
    var secondary = ModColor(85, 200, 255, 255)
    var speed = 1f
    var innerRadius = 0f
    var innerStrength = 0.6f
    var glint = ModColor(170, 90, 255, 255)

    /** Hide whatever the world hides; off draws the silhouettes through walls. */
    var visibleOnly = false

    /** Order matches the shader's `FILL_*` constants. */
    enum class Fill { NONE, FLAT, GRADIENT, DOTS, STRIPES, GLINT }

    /** Order matches the shader's `COLOR_*` constants. */
    enum class ColorMode { STATIC, RAINBOW, WAVE, PULSE }
}

/** Outline, glow and fill around the silhouettes in [EntityMask]. */
object SilhouetteRenderer {
    /** Past this the transform's cost outgrows the effect for the crisp glow and inner glow. */
    const val MAX_RADIUS = 32

    /** The soft bloom halo may reach further; the distance field only grows this far when bloom is on. */
    const val MAX_BLOOM_RADIUS = 48

    private val DISTANCE_X =
        PostPipelines.fullscreen(
            "silhouette_distance_x",
            "post/silhouette_distance_x",
            samplers = listOf("InSampler"),
            uniforms = listOf("DistanceConfig"),
        )

    private val DISTANCE_Y =
        PostPipelines.fullscreen(
            "silhouette_distance_y",
            "post/silhouette_distance_y",
            samplers = listOf("InSampler"),
            uniforms = listOf("DistanceConfig"),
        )

    private val COMPOSITE =
        PostPipelines.fullscreen(
            "silhouette_composite",
            "post/silhouette_composite",
            samplers = listOf("InSampler", "InnerSampler", "GlintSampler"),
            uniforms = listOf("SilhouetteStyle"),
            blend = PostPipelines.BLEND_PREMULTIPLIED,
        )

    /** Keeps only the masked pixels the scene's depth doesn't cover. */
    private val VISIBLE =
        PostPipelines.fullscreen(
            "silhouette_visible",
            "post/silhouette_visible",
            samplers = listOf("MaskSampler", "TerrainDepthSampler", "SceneDepthSampler"),
            uniforms = emptyList(),
        )

    /** Vanilla's own enchantment shimmer, for the Glint fill. */
    private val GLINT_TEXTURE: Identifier = Identifier.withDefaultNamespace("textures/misc/enchanted_glint_armor.png")

    private val rows = ScreenTarget("Delicate silhouette rows")
    private val field = ScreenTarget("Delicate silhouette field")
    private val innerRows = ScreenTarget("Delicate silhouette inner rows")
    private val innerField = ScreenTarget("Delicate silhouette inner field")
    private val visible = ScreenTarget("Delicate silhouette visible")

    private val distanceBlock =
        UniformBlock("Delicate silhouette distance") {
            it.putVec2().putFloat().putFloat().putInt()
        }

    private val styleBlock =
        UniformBlock("Delicate silhouette style") {
            it
                .putVec4()
                .putVec4()
                .putVec2()
                .putFloat()
                .putFloat()
                .putFloat()
                .putFloat()
                .putFloat()
                .putFloat()
                .putFloat()
                .putInt()
                .putInt()
                .putFloat()
                .putFloat()
                .putFloat()
                .putFloat()
                .putFloat()
        }

    /** False when a pipeline failed to compile; callers fall back to something simpler. */
    val available: Boolean
        get() = PostPipelines.usable(DISTANCE_X) && PostPipelines.usable(DISTANCE_Y) && PostPipelines.usable(COMPOSITE)

    /** Draws [style] around the silhouettes in `mask`: the world's entity mask unless told otherwise. */
    fun composite(
        style: SilhouetteStyle,
        layer: EntityMask.Layer,
    ) {
        if (layer.hasContent) composite(style, layer.target(), layer.bounds)
    }

    fun composite(
        style: SilhouetteStyle,
        mask: RenderTarget = EntityMask.maskTarget(),
        maskBounds: IntArray? = if (mask === EntityMask.maskTarget()) EntityMask.bounds else null,
    ) {
        if (!available) return

        // Without its pass (a driver that rejected it), Visible Only falls back to through walls.
        val source = if (style.visibleOnly) visibleOnly(mask) ?: mask else mask

        val outline = style.outlineWidth.coerceAtLeast(0f)
        val glow = style.glowRadius.coerceAtLeast(0f)
        val bloom = if (style.bloomStrength > 0f) style.bloomRadius.coerceAtLeast(0f) else 0f
        val inner = style.innerRadius.coerceAtLeast(0f)
        val reach = maxOf(outline + maxOf(glow, bloom), inner)
        // The field only grows past the crisp cap when bloom asks for it, so a plain glow is unchanged.
        val cap = if (bloom > 0f) MAX_BLOOM_RADIUS else MAX_RADIUS
        val radius = ceil(reach + 1f).toInt().coerceIn(0, cap)
        val maxDistance = radius + 1f

        // Only the pixels a glow can reach from the silhouettes are shaded; the world's mask knows where they are.
        val bounds = maskBounds
        val fieldArea = bounds?.let { grow(it, radius * 2, fieldScissor) }
        val drawArea = bounds?.let { grow(it, radius, drawScissor) }

        // Outside the silhouettes: how far each pixel is from one.
        val fieldTarget = distanceField(source, rows, field, radius, maxDistance, invert = false, fieldArea) ?: return
        // Inside them: how far each covered pixel is from the edge, for the inner glow.
        val innerTarget =
            if (inner > 0f) distanceField(source, innerRows, innerField, radius, maxDistance, invert = true, fieldArea) ?: return else fieldTarget

        val mc = Minecraft.getInstance()
        val main = mc.mainRenderTarget
        val secondary = style.secondary
        val glint = style.glint
        val glintView = mc.textureManager.getTexture(GLINT_TEXTURE).textureView

        val uniforms =
            styleBlock.write {
                it
                    .putVec4(secondary.r / 255f, secondary.g / 255f, secondary.b / 255f, 1f)
                    .putVec4(glint.r / 255f, glint.g / 255f, glint.b / 255f, glint.a / 255f)
                    .putVec2(main.width.toFloat(), main.height.toFloat())
                    .putFloat(GpuFrame.seconds())
                    .putFloat(maxDistance)
                    .putFloat(outline)
                    .putFloat(style.outlineAlpha.coerceIn(0f, 1f))
                    .putFloat(glow)
                    .putFloat(max(style.glowStrength, 0f))
                    .putFloat(style.fillAlpha.coerceIn(0f, 1f))
                    .putInt(style.fill.ordinal)
                    .putInt(style.colorMode.ordinal)
                    .putFloat(style.speed)
                    .putFloat(inner)
                    .putFloat(if (inner > 0f) max(style.innerStrength, 0f) else 0f)
                    .putFloat(bloom)
                    .putFloat(if (bloom > 0f) max(style.bloomStrength, 0f) else 0f)
            }

        PostPipelines.draw("Delicate silhouette composite", COMPOSITE, main, clear = false, drawArea) { pass ->
            pass.setUniform("InSampler", fieldTarget.getColorTextureView(), PostPipelines.nearest())
            pass.setUniform("InnerSampler", innerTarget.getColorTextureView(), PostPipelines.nearest())
            pass.setUniform("GlintSampler", glintView, RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR))
            pass.setUniform("SilhouetteStyle", uniforms)
        }
    }

    /** The two-pass distance transform of [source] into [fieldScreen]; null when a pass couldn't run. */
    private fun distanceField(
        source: RenderTarget,
        rowScreen: ScreenTarget,
        fieldScreen: ScreenTarget,
        radius: Int,
        maxDistance: Float,
        invert: Boolean,
        area: IntArray?,
    ): RenderTarget? {
        val rowTarget = rowScreen.ensure()
        val fieldTarget = fieldScreen.ensure()

        val distance =
            distanceBlock.write {
                it
                    .putVec2(1f / source.width, 1f / source.height)
                    .putFloat(radius.toFloat())
                    .putFloat(maxDistance)
                    .putInt(if (invert) 1 else 0)
            }

        // Each pass writes every pixel the next one reads, so neither intermediate needs a clear.
        val rowsDrawn =
            PostPipelines.draw("Delicate silhouette distance x", DISTANCE_X, rowTarget, clear = false, area) { pass ->
                pass.setUniform("InSampler", source.getColorTextureView(), PostPipelines.nearest())
                pass.setUniform("DistanceConfig", distance)
            }
        if (!rowsDrawn) return null

        val fieldDrawn =
            PostPipelines.draw("Delicate silhouette distance y", DISTANCE_Y, fieldTarget, clear = false, area) { pass ->
                pass.setUniform("InSampler", rowTarget.getColorTextureView(), PostPipelines.nearest())
                pass.setUniform("DistanceConfig", distance)
            }
        return if (fieldDrawn) fieldTarget else null
    }

    private val fieldScissor = IntArray(4)
    private val drawScissor = IntArray(4)

    private fun grow(
        bounds: IntArray,
        by: Int,
        out: IntArray,
    ): IntArray {
        out[0] = bounds[0] - by
        out[1] = bounds[1] - by
        out[2] = bounds[2] + by
        out[3] = bounds[3] + by
        return out
    }

    /** [mask] with the pixels the world stands in front of taken out; null if the pass couldn't run. */
    private fun visibleOnly(mask: RenderTarget): RenderTarget? {
        if (!EntityMask.hasTerrainDepth) return null
        val terrainDepth = EntityMask.terrainDepthTarget().getDepthTextureView() ?: return null
        val sceneDepth = Minecraft.getInstance().mainRenderTarget.getDepthTextureView() ?: return null
        val out = visible.ensure()
        val drawn =
            PostPipelines.draw("Delicate silhouette visible", VISIBLE, out, clear = false) { pass ->
                pass.setUniform("MaskSampler", mask.getColorTextureView(), PostPipelines.nearest())
                pass.setUniform("TerrainDepthSampler", terrainDepth, PostPipelines.nearest())
                pass.setUniform("SceneDepthSampler", sceneDepth, PostPipelines.nearest())
            }
        return if (drawn) out else null
    }
}
