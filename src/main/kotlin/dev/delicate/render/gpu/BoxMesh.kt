package dev.delicate.render.gpu

import com.mojang.blaze3d.ProjectionType
import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import com.mojang.renderpearl.api.commands.RenderPass
import dev.delicate.DelicateMod
import dev.delicate.module.ModuleManager
import dev.delicate.module.modules.client.RenderStyle
import dev.delicate.render.BoxStyle
import dev.delicate.render.CameraState
import dev.delicate.render.GeometrySink
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.DynamicGpuData
import net.minecraft.client.renderer.ProjectionMatrixBuffer
import net.minecraft.client.renderer.RenderPassLayouts
import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector4f
import java.util.Optional
import java.util.OptionalDouble

/**
 * Lines and fills kept in GPU buffers between frames: rebuilt only when their contents change, with the distance fade
 * and pulse computed on the GPU.
 */
class BoxMesh(
    private val label: String,
) {
    private var lines: GpuBuffer? = null
    private var lineIndices = 0
    private var fills: GpuBuffer? = null
    private var fillIndices = 0

    private var originX = 0
    private var originY = 0
    private var originZ = 0

    private var fadeDistance = 0.0
    private var depthTested = false
    private var breathe = true

    val isEmpty: Boolean get() = lineIndices == 0 && fillIndices == 0

    /** Replaces the mesh with whatever [build] draws, kept relative to the block at [x], [y], [z] for precision. */
    fun rebuild(
        x: Int,
        y: Int,
        z: Int,
        build: GeometrySink.() -> Unit,
    ) {
        close()
        if (failed) return
        originX = x
        originY = y
        originZ = z
        try {
            val lineFormat = EspPipelines.FADE_LINES_NO_DEPTH.getVertexFormatBinding(0)!!
            val fillFormat = EspPipelines.FADE_FILL_NO_DEPTH.getVertexFormatBinding(0)!!
            ByteBufferBuilder(INITIAL_BYTES).use { lineBytes ->
                ByteBufferBuilder(INITIAL_BYTES).use { fillBytes ->
                    val sink =
                        Sink(
                            BufferBuilder(lineBytes, EspPipelines.FADE_LINES_NO_DEPTH.primitiveTopology, lineFormat),
                            BufferBuilder(fillBytes, EspPipelines.FADE_FILL_NO_DEPTH.primitiveTopology, fillFormat),
                            x,
                            y,
                            z,
                        )
                    sink.build()
                    sink.lines.build()?.use { mesh ->
                        lines = RenderSystem.getDevice().createBuffer({ "$label lines" }, GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer())
                        lineIndices = mesh.drawState().indexCount()
                    }
                    sink.fills.build()?.use { mesh ->
                        fills = RenderSystem.getDevice().createBuffer({ "$label fills" }, GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer())
                        fillIndices = mesh.drawState().indexCount()
                    }
                }
            }
        } catch (t: Throwable) {
            fail("building $label", t)
        }
    }

    /** Draws it at the end of this frame's world: nothing past [fadeDistance] (0 for no limit), faded toward it when the client fades boxes. */
    fun queue(
        fadeDistance: Double,
        depthTested: Boolean = false,
        breathe: Boolean = true,
    ) {
        if (isEmpty || failed) return
        this.fadeDistance = fadeDistance
        this.depthTested = depthTested
        this.breathe = breathe
        queued += this
    }

    fun close() {
        lines?.close()
        fills?.close()
        lines = null
        fills = null
        lineIndices = 0
        fillIndices = 0
    }

    /** Writes world positions relative to the mesh's origin block. */
    private class Sink(
        val lines: BufferBuilder,
        val fills: BufferBuilder,
        private val x: Int,
        private val y: Int,
        private val z: Int,
    ) : GeometrySink() {
        override fun lineVertex(
            x: Double,
            y: Double,
            z: Double,
            nx: Float,
            ny: Float,
            nz: Float,
            argb: Int,
            width: Float,
        ) {
            lines
                .addVertex((x - this.x).toFloat(), (y - this.y).toFloat(), (z - this.z).toFloat())
                .setColor(argb)
                .setNormal(nx, ny, nz)
                .setLineWidth(width)
        }

        override fun quadVertex(
            x: Double,
            y: Double,
            z: Double,
            argb: Int,
        ) {
            fills.addVertex((x - this.x).toFloat(), (y - this.y).toFloat(), (z - this.z).toFloat()).setColor(argb)
        }
    }

    companion object {
        private const val INITIAL_BYTES = 64 * 1024

        private val queued = ArrayList<BoxMesh>()

        /** Latched after a GPU-side failure; modules fall back to drawing every frame. */
        var failed = false
            private set

        val available: Boolean
            get() =
                !failed &&
                    PostPipelines.usable(EspPipelines.FADE_LINES_NO_DEPTH) &&
                    PostPipelines.usable(EspPipelines.FADE_FILL_NO_DEPTH) &&
                    PostPipelines.usable(EspPipelines.FADE_LINES_DEPTH) &&
                    PostPipelines.usable(EspPipelines.FADE_FILL_DEPTH)

        private val fadeBlock = UniformBlock("Delicate box fade") { it.putVec4() }
        private var projection: ProjectionMatrixBuffer? = null
        private val modelView = Matrix4f()
        private val modulator = Vector4f()
        private val offset = Vector3f()
        private val identity = Matrix4f()

        private val style: RenderStyle? get() = ModuleManager.get<RenderStyle>()

        private fun fail(
            what: String,
            t: Throwable,
        ) {
            if (failed) return
            failed = true
            DelicateMod.logger.error("GPU box meshes failed while $what; boxes are drawn every frame instead", t)
        }

        /** `LevelRenderer.render` tail: draws every mesh queued this frame over the finished world. */
        fun flush() {
            if (queued.isEmpty()) return
            if (failed || !CameraState.valid) {
                queued.clear()
                return
            }
            val target = Minecraft.getInstance().gameRenderer.mainRenderTarget()
            val color = target.colorTextureView
            val depth = target.depthTextureView
            if (color == null || depth == null) {
                queued.clear()
                return
            }
            val camera = CameraState.cameraPos
            val fading = style?.distanceFade?.value != false
            val fadeStart = style?.fadeStart?.value ?: 0.55f
            val pulse = BoxStyle.pulse()

            try {
                val store = projection ?: ProjectionMatrixBuffer("delicate_box_mesh").also { projection = it }
                RenderSystem.backupProjectionMatrix()
                RenderSystem.setProjectionMatrix(store.getBuffer(CameraState.projectionMatrix), ProjectionType.PERSPECTIVE)
                RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                    { "Delicate box meshes" },
                    RenderPassLayouts.COLOR_DEPTH,
                    color,
                    Optional.empty(),
                    depth,
                    OptionalDouble.empty(),
                ).use { pass ->
                    for (mesh in queued) {
                        offset.set((mesh.originX - camera.x).toFloat(), (mesh.originY - camera.y).toFloat(), (mesh.originZ - camera.z).toFloat())
                        modelView.set(CameraState.viewMatrix).translate(offset)
                        // The offset again on its own, so the fog measures from the camera as vanilla's does.
                        modulator.set(1f, 1f, 1f, if (mesh.breathe) pulse else 1f)
                        val transform = RenderSystem.getDynamicUniforms().writeTransforms(DynamicGpuData.Transform(modelView, modulator, offset, identity))[0]
                        val limit = mesh.fadeDistance
                        val fade = fadeBlock.write { it.putVec4((limit * limit).toFloat(), fadeStart, if (fading) 1f else 0f, 0f) }
                        val fill = if (mesh.depthTested) EspPipelines.FADE_FILL_DEPTH else EspPipelines.FADE_FILL_NO_DEPTH
                        val line = if (mesh.depthTested) EspPipelines.FADE_LINES_DEPTH else EspPipelines.FADE_LINES_NO_DEPTH
                        // Fills first so the outlines stay on top of them.
                        mesh.draw(pass, mesh.fills, mesh.fillIndices, fill, transform, fade)
                        mesh.draw(pass, mesh.lines, mesh.lineIndices, line, transform, fade)
                    }
                }
            } catch (t: Throwable) {
                fail("drawing", t)
            } finally {
                val _ = runCatching { RenderSystem.restoreProjectionMatrix() }
                queued.clear()
            }
        }
    }

    private fun draw(
        pass: RenderPass,
        buffer: GpuBuffer?,
        indices: Int,
        pipeline: RenderPipeline,
        transform: GpuBufferSlice,
        fade: GpuBufferSlice,
    ) {
        if (buffer == null || indices == 0) return
        val compiled = PostPipelines.compiled(pipeline, pass.activeSubpass()) ?: return
        val sequence = RenderSystem.getSequentialBuffer(pipeline.primitiveTopology)
        pass.setPipeline(compiled)
        RenderSystem.bindDefaultUniforms(pass)
        pass.setUniform("DynamicTransforms", transform)
        pass.setUniform("EspFade", fade)
        pass.setIndexBuffer(sequence.getBuffer(indices), sequence.type())
        pass.setVertexBuffer(0, buffer.slice())
        pass.drawIndexed(indices, 1, 0, 0, 0)
    }
}
