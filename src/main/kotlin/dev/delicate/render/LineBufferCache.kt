package dev.delicate.render

import com.mojang.blaze3d.ProjectionType
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.renderpearl.api.buffers.GpuBuffer
import dev.delicate.DelicateMod
import dev.delicate.module.setting.ModColor
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.DynamicGpuData
import net.minecraft.client.renderer.ProjectionMatrixBuffer
import net.minecraft.client.renderer.RenderPassLayouts
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector4f
import org.joml.Vector4fc
import java.util.Optional
import java.util.OptionalDouble

object LineBufferCache {
    private class Entry(
        val buffer: GpuBuffer,
        val indexCount: Int,
        val lineCount: Int,
        val originX: Int,
        val originZ: Int,
    )

    private val entries = Long2ObjectOpenHashMap<Entry>()

    var failed = false
        private set

    private val white = Vector4f(1f, 1f, 1f, 1f)

    private var projectionStore: ProjectionMatrixBuffer? = null
    private val identity = Matrix4f()
    private val zeroOffset = Vector3f()

    /**
     * Per-chunk model-view matrices and the uniform records wrapping them, grown to the largest
     * draw seen and reused.
     */
    private val matrixPool = ArrayList<Matrix4f>(256)
    private val transformPool = ArrayList<DynamicGpuData.Transform>(256)

    /** Latches the cache off after a GPU-side failure. */
    private fun fail(
        what: String,
        t: Throwable,
    ) {
        if (!failed) {
            failed = true
            DelicateMod.logger.error(
                "Buffered line rendering failed during $what; falling back to per-frame rendering",
                t,
            )
        }
        clear()
    }

    fun upload(
        key: Long,
        originX: Int,
        originZ: Int,
        segments: IntArray,
        segCount: Int,
        color: ModColor,
    ) {
        if (failed) return
        free(key)
        if (segCount == 0) return

        try {
            val pipeline = ESPRenderLayer.LINES_PIPELINE
            val format = pipeline.getVertexFormatBinding(0)!!
            ByteBufferBuilder(segCount * 4 * format.vertexSize + 1024).use { allocator ->
                val builder = BufferBuilder(allocator, pipeline.primitiveTopology, format)

                val r = color.r
                val g = color.g
                val b = color.b
                val a = color.a

                var i = 0
                while (i < segCount * 4) {
                    val sx = segments[i]
                    val sy = segments[i + 1]
                    val sz = segments[i + 2]
                    val packed = segments[i + 3]
                    i += 4

                    val axis = packed ushr 24
                    val len = (packed and 0xFFFFFF).toFloat()

                    val lx = (sx - originX).toFloat()
                    val ly = sy.toFloat()
                    val lz = (sz - originZ).toFloat()

                    val ex = if (axis == 0) lx + len else lx
                    val ey = if (axis == 1) ly + len else ly
                    val ez = if (axis == 2) lz + len else lz

                    val nx = if (axis == 0) 1f else 0f
                    val ny = if (axis == 1) 1f else 0f
                    val nz = if (axis == 2) 1f else 0f

                    builder.addVertex(lx, ly, lz).setColor(r, g, b, a).setNormal(nx, ny, nz).setLineWidth(1.0f)
                    builder.addVertex(ex, ey, ez).setColor(r, g, b, a).setNormal(nx, ny, nz).setLineWidth(1.0f)
                }

                val built = builder.build() ?: return
                built.use { mesh ->
                    val params = mesh.drawState()
                    val buffer =
                        RenderSystem.getDevice().createBuffer(
                            { "delicate_search_lines" },
                            GpuBuffer.USAGE_VERTEX,
                            mesh.vertexBuffer(),
                        )
                    entries.put(
                        key,
                        Entry(
                            buffer,
                            params.indexCount(),
                            segCount,
                            originX,
                            originZ,
                        ),
                    )
                }
            }
        } catch (t: Throwable) {
            fail("vertex upload", t)
        }
    }

    fun free(key: Long) {
        entries.remove(key)?.let {
            val _ = runCatching { it.buffer.close() }
        }
    }

    fun clear() {
        for (entry in entries.values) {
            val _ = runCatching { entry.buffer.close() }
        }
        entries.clear()
    }

    fun has(key: Long): Boolean = entries.containsKey(key)

    private val selected = ArrayList<Entry>(256)

    fun draw(
        keys: LongArrayList,
        camPos: Vec3,
        maxLines: Int,
    ): Boolean {
        if (failed) return false
        if (keys.isEmpty) return true

        selected.clear()
        var lines = 0
        for (i in 0 until keys.size) {
            if (lines >= maxLines) break
            val e = entries.get(keys.getLong(i)) ?: continue
            selected.add(e)
            lines += e.lineCount
        }
        return drawEntries(selected, camPos)
    }

    private fun transformsFor(
        list: List<Entry>,
        modelView: Matrix4f,
        camPos: Vec3,
    ): Array<DynamicGpuData.Transform> {
        while (matrixPool.size < list.size) {
            val matrix = Matrix4f()
            matrixPool.add(matrix)
            transformPool.add(DynamicGpuData.Transform(matrix, white, zeroOffset, identity))
        }

        return Array(list.size) { i ->
            val e = list[i]
            val dx = (e.originX - camPos.x).toFloat()
            val dy = (-camPos.y).toFloat()
            val dz = (e.originZ - camPos.z).toFloat()
            matrixPool[i].set(modelView).translate(dx, dy, dz)
            transformPool[i]
        }
    }

    private fun drawEntries(
        list: List<Entry>,
        camPos: Vec3,
    ): Boolean {
        var maxIndices = 0
        for (e in list) {
            if (e.indexCount > maxIndices) maxIndices = e.indexCount
        }
        if (list.isEmpty() || maxIndices == 0) return true

        try {
            val pipeline = ESPRenderLayer.LINES_PIPELINE
            val mode = pipeline.primitiveTopology
            val shape = RenderSystem.getSequentialBuffer(mode)
            val indexBuffer = shape.getBuffer(maxIndices)
            val framebuffer = Minecraft.getInstance().gameRenderer.mainRenderTarget()
            val modelView = CameraState.viewMatrix

            val store = projectionStore ?: ProjectionMatrixBuffer("delicate_search_proj").also { projectionStore = it }
            RenderSystem.backupProjectionMatrix()
            RenderSystem.setProjectionMatrix(store.getBuffer(CameraState.projectionMatrix), ProjectionType.PERSPECTIVE)

            val transforms = transformsFor(list, modelView, camPos)
            val slices = RenderSystem.getDynamicUniforms().writeTransforms(*transforms)

            RenderSystem
                .getDevice()
                .createCommandEncoder()
                .createRenderPass(
                    { "delicate_search_lines" },
                    RenderPassLayouts.COLOR_DEPTH,
                    framebuffer.getColorTextureView()!!,
                    Optional.empty<Vector4fc>(),
                    framebuffer.getDepthTextureView()!!,
                    OptionalDouble.empty(),
                ).use { pass ->
                    pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()))
                    RenderSystem.bindDefaultUniforms(pass)
                    pass.setIndexBuffer(indexBuffer, shape.type())

                    for (i in list.indices) {
                        val e = list[i]
                        pass.setUniform("DynamicTransforms", slices[i])
                        pass.setVertexBuffer(0, e.buffer.slice())
                        pass.drawIndexed(e.indexCount, 1, 0, 0, 0)
                    }
                }
            RenderSystem.restoreProjectionMatrix()
            return true
        } catch (t: Throwable) {
            val _ = runCatching { RenderSystem.restoreProjectionMatrix() }
            fail("render pass", t)
            return false
        }
    }
}
