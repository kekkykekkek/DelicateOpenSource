package dev.delicate.render

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import dev.delicate.module.setting.ModColor
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.world.phys.AABB
import org.joml.Matrix4f
import kotlin.math.sqrt

/**
 * Fabric's 26.x name for the level render context; 1.21.11's Fabric API calls it WorldRenderContext.
 */
typealias LevelRenderContext = WorldRenderContext

/** 26.x collects draw calls as submissions and renders them later in one pass. [depth] hides what the world covers. */
fun WorldRenderContext.draw(
    depth: Boolean = false,
    block: DrawScope.() -> Unit,
) {
    val camPos = gameRenderer().mainCamera.position()
    val scope = DrawScope.obtain(camPos.x, camPos.y, camPos.z)
    scope.block()
    scope.submit(commandQueue(), matrices(), null, depth)
}

/** As [draw], but with view bob undone. */
fun WorldRenderContext.drawNoBob(block: DrawScope.() -> Unit) {
    val camPos = gameRenderer().mainCamera.position()
    val scope = DrawScope.obtain(camPos.x, camPos.y, camPos.z)
    scope.block()
    scope.submit(commandQueue(), matrices(), BobState.noBobCorrection, depth = false)
}

/** Growable vertex store: camera-relative positions, packed ARGB colour, and optionally normals and line widths. */
private class VertexSink(
    private val withNormals: Boolean,
) {
    private var pos = FloatArray(3 * 256)
    private var nrm = if (withNormals) FloatArray(3 * 256) else FloatArray(0)
    private var col = IntArray(256)
    private var width = if (withNormals) FloatArray(256) else FloatArray(0)
    var size = 0
        private set

    fun clear() {
        size = 0
    }

    private fun grow() {
        if (size < col.size) return
        pos = pos.copyOf(pos.size * 2)
        if (withNormals) {
            nrm = nrm.copyOf(nrm.size * 2)
            width = width.copyOf(width.size * 2)
        }
        col = col.copyOf(col.size * 2)
    }

    fun add(
        x: Float,
        y: Float,
        z: Float,
        argb: Int,
    ) {
        grow()
        val i = size * 3
        pos[i] = x
        pos[i + 1] = y
        pos[i + 2] = z
        col[size] = argb
        size++
    }

    fun add(
        x: Float,
        y: Float,
        z: Float,
        nx: Float,
        ny: Float,
        nz: Float,
        argb: Int,
        lineWidth: Float,
    ) {
        add(x, y, z, argb)
        // After the add above: it is what grows the arrays, and it moved `size` on.
        val v = size - 1
        nrm[v * 3] = nx
        nrm[v * 3 + 1] = ny
        nrm[v * 3 + 2] = nz
        width[v] = lineWidth
    }

    /** Positions are already camera-relative, so no matrix touches them unless [pose] corrects the view. */
    fun emit(
        pose: PoseStack.Pose?,
        vc: VertexConsumer,
    ) {
        for (v in 0 until size) {
            val i = v * 3
            if (pose == null) vc.addVertex(pos[i], pos[i + 1], pos[i + 2]) else vc.addVertex(pose, pos[i], pos[i + 1], pos[i + 2])
            vc.setColor(col[v])
            if (withNormals) {
                if (pose == null) vc.setNormal(nrm[i], nrm[i + 1], nrm[i + 2]) else vc.setNormal(pose, nrm[i], nrm[i + 1], nrm[i + 2])
                vc.setLineWidth(width[v])
            }
        }
    }
}

/** Lines and quads described in world coordinates; where the vertices go is up to the sink. */
abstract class GeometrySink {
    protected abstract fun lineVertex(
        x: Double,
        y: Double,
        z: Double,
        nx: Float,
        ny: Float,
        nz: Float,
        argb: Int,
        width: Float,
    )

    protected abstract fun quadVertex(
        x: Double,
        y: Double,
        z: Double,
        argb: Int,
    )

    /** One quad; the quad pipelines do not cull, so it shows from both sides. */
    fun quad(
        x1: Double,
        y1: Double,
        z1: Double,
        c1: Int,
        x2: Double,
        y2: Double,
        z2: Double,
        c2: Int,
        x3: Double,
        y3: Double,
        z3: Double,
        c3: Int,
        x4: Double,
        y4: Double,
        z4: Double,
        c4: Int,
    ) {
        quadVertex(x1, y1, z1, c1)
        quadVertex(x2, y2, z2, c2)
        quadVertex(x3, y3, z3, c3)
        quadVertex(x4, y4, z4, c4)
    }

    fun line(
        x1: Double,
        y1: Double,
        z1: Double,
        c1: Int,
        x2: Double,
        y2: Double,
        z2: Double,
        c2: Int,
        width: Float,
    ) {
        val dx = (x2 - x1).toFloat()
        val dy = (y2 - y1).toFloat()
        val dz = (z2 - z1).toFloat()
        val length = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-6f)
        lineVertex(x1, y1, z1, dx / length, dy / length, dz / length, c1, width)
        lineVertex(x2, y2, z2, dx / length, dy / length, dz / length, c2, width)
    }

    fun line(
        x1: Double,
        y1: Double,
        z1: Double,
        x2: Double,
        y2: Double,
        z2: Double,
        color: ModColor,
        width: Float = 1f,
    ) {
        val dx = x2 - x1
        val dy = y2 - y1
        val dz = z2 - z1
        val len = sqrt(dx * dx + dy * dy + dz * dz)
        if (len < 1.0e-5) return
        lineWithNormal(x1, y1, z1, x2, y2, z2, (dx / len).toFloat(), (dy / len).toFloat(), (dz / len).toFloat(), color, width)
    }

    fun lineWithNormal(
        x1: Double,
        y1: Double,
        z1: Double,
        x2: Double,
        y2: Double,
        z2: Double,
        nx: Float,
        ny: Float,
        nz: Float,
        color: ModColor,
        width: Float = 1f,
    ) {
        val argb = color.argb
        lineVertex(x1, y1, z1, nx, ny, nz, argb, width)
        lineVertex(x2, y2, z2, nx, ny, nz, argb, width)
    }

    fun outlineBox(
        box: AABB,
        color: ModColor,
        width: Float = 1f,
    ) {
        val x1 = box.minX
        val y1 = box.minY
        val z1 = box.minZ
        val x2 = box.maxX
        val y2 = box.maxY
        val z2 = box.maxZ
        if (x2 <= x1 || y2 <= y1 || z2 <= z1) return

        lineWithNormal(x1, y1, z1, x2, y1, z1, 1f, 0f, 0f, color, width)
        lineWithNormal(x2, y1, z1, x2, y1, z2, 0f, 0f, 1f, color, width)
        lineWithNormal(x2, y1, z2, x1, y1, z2, 1f, 0f, 0f, color, width)
        lineWithNormal(x1, y1, z2, x1, y1, z1, 0f, 0f, 1f, color, width)
        // Top face
        lineWithNormal(x1, y2, z1, x2, y2, z1, 1f, 0f, 0f, color, width)
        lineWithNormal(x2, y2, z1, x2, y2, z2, 0f, 0f, 1f, color, width)
        lineWithNormal(x2, y2, z2, x1, y2, z2, 1f, 0f, 0f, color, width)
        lineWithNormal(x1, y2, z2, x1, y2, z1, 0f, 0f, 1f, color, width)
        // Vertical edges
        lineWithNormal(x1, y1, z1, x1, y2, z1, 0f, 1f, 0f, color, width)
        lineWithNormal(x2, y1, z1, x2, y2, z1, 0f, 1f, 0f, color, width)
        lineWithNormal(x2, y1, z2, x2, y2, z2, 0f, 1f, 0f, color, width)
        lineWithNormal(x1, y1, z2, x1, y2, z2, 0f, 1f, 0f, color, width)
    }

    fun filledBox(
        box: AABB,
        color: ModColor,
        faces: Int = FACE_ALL,
    ) {
        if (faces == 0) return

        val x1 = box.minX
        val y1 = box.minY
        val z1 = box.minZ
        val x2 = box.maxX
        val y2 = box.maxY
        val z2 = box.maxZ
        val c = color.argb

        if (faces and FACE_DOWN != 0) {
            quadVertex(x1, y1, z1, c)
            quadVertex(x2, y1, z1, c)
            quadVertex(x2, y1, z2, c)
            quadVertex(x1, y1, z2, c)
        }
        if (faces and FACE_UP != 0) {
            quadVertex(x1, y2, z1, c)
            quadVertex(x1, y2, z2, c)
            quadVertex(x2, y2, z2, c)
            quadVertex(x2, y2, z1, c)
        }
        if (faces and FACE_NORTH != 0) {
            quadVertex(x1, y1, z1, c)
            quadVertex(x1, y2, z1, c)
            quadVertex(x2, y2, z1, c)
            quadVertex(x2, y1, z1, c)
        }
        if (faces and FACE_SOUTH != 0) {
            quadVertex(x1, y1, z2, c)
            quadVertex(x2, y1, z2, c)
            quadVertex(x2, y2, z2, c)
            quadVertex(x1, y2, z2, c)
        }
        if (faces and FACE_WEST != 0) {
            quadVertex(x1, y1, z1, c)
            quadVertex(x1, y1, z2, c)
            quadVertex(x1, y2, z2, c)
            quadVertex(x1, y2, z1, c)
        }
        if (faces and FACE_EAST != 0) {
            quadVertex(x2, y1, z1, c)
            quadVertex(x2, y2, z1, c)
            quadVertex(x2, y2, z2, c)
            quadVertex(x2, y1, z2, c)
        }
    }

    /** Fill whose alpha runs from [bottomAlpha] at the base to [topAlpha] at the roof, so a box reads as lit from within. */
    fun gradientBox(
        box: AABB,
        rgb: Int,
        bottomAlpha: Int,
        topAlpha: Int,
    ) {
        val x1 = box.minX
        val y1 = box.minY
        val z1 = box.minZ
        val x2 = box.maxX
        val y2 = box.maxY
        val z2 = box.maxZ
        val lo = (bottomAlpha.coerceIn(0, 255) shl 24) or (rgb and 0xFFFFFF)
        val hi = (topAlpha.coerceIn(0, 255) shl 24) or (rgb and 0xFFFFFF)

        quadVertex(x1, y1, z1, lo)
        quadVertex(x2, y1, z1, lo)
        quadVertex(x2, y1, z2, lo)
        quadVertex(x1, y1, z2, lo)

        quadVertex(x1, y2, z1, hi)
        quadVertex(x1, y2, z2, hi)
        quadVertex(x2, y2, z2, hi)
        quadVertex(x2, y2, z1, hi)

        quadVertex(x1, y1, z1, lo)
        quadVertex(x1, y2, z1, hi)
        quadVertex(x2, y2, z1, hi)
        quadVertex(x2, y1, z1, lo)

        quadVertex(x1, y1, z2, lo)
        quadVertex(x2, y1, z2, lo)
        quadVertex(x2, y2, z2, hi)
        quadVertex(x1, y2, z2, hi)

        quadVertex(x1, y1, z1, lo)
        quadVertex(x1, y1, z2, lo)
        quadVertex(x1, y2, z2, hi)
        quadVertex(x1, y2, z1, hi)

        quadVertex(x2, y1, z1, lo)
        quadVertex(x2, y2, z1, hi)
        quadVertex(x2, y2, z2, hi)
        quadVertex(x2, y1, z2, lo)
    }

    fun box(
        box: AABB,
        outlineColor: ModColor,
        fillColor: ModColor,
    ) {
        filledBox(box, fillColor)
        outlineBox(box, outlineColor)
    }

    companion object {
        const val FACE_DOWN = 0x01
        const val FACE_UP = 0x02
        const val FACE_NORTH = 0x04
        const val FACE_SOUTH = 0x08
        const val FACE_WEST = 0x10
        const val FACE_EAST = 0x20
        const val FACE_ALL = 0x3F
    }
}

/** A frame's lines and quads, kept relative to the camera in double precision so nothing wobbles far from spawn. */
class DrawScope private constructor() : GeometrySink() {
    private val lines = VertexSink(withNormals = true)
    private val quads = VertexSink(withNormals = false)

    private var cameraX = 0.0
    private var cameraY = 0.0
    private var cameraZ = 0.0

    override fun lineVertex(
        x: Double,
        y: Double,
        z: Double,
        nx: Float,
        ny: Float,
        nz: Float,
        argb: Int,
        width: Float,
    ) = lines.add((x - cameraX).toFloat(), (y - cameraY).toFloat(), (z - cameraZ).toFloat(), nx, ny, nz, argb, width)

    override fun quadVertex(
        x: Double,
        y: Double,
        z: Double,
        argb: Int,
    ) = quads.add((x - cameraX).toFloat(), (y - cameraY).toFloat(), (z - cameraZ).toFloat(), argb)

    internal fun submit(
        collector: SubmitNodeCollector,
        poseStack: PoseStack,
        correction: Matrix4f?,
        depth: Boolean,
    ) {
        if (lines.size == 0 && quads.size == 0) return
        if (correction != null) {
            poseStack.pushPose()
            poseStack.mulPose(correction)
        }
        val ordered = collector.order(0)
        val corrected = correction != null
        // Fills first so outlines stay visible on top of them.
        if (quads.size > 0) {
            ordered.submitCustomGeometry(poseStack, if (depth) ESPRenderLayer.QUADS_DEPTH else ESPRenderLayer.QUADS_NO_DEPTH) { pose, vc ->
                quads.emit(if (corrected) pose else null, vc)
            }
        }
        if (lines.size > 0) {
            ordered.submitCustomGeometry(poseStack, if (depth) ESPRenderLayer.LINES_DEPTH else ESPRenderLayer.LINES_NO_DEPTH) { pose, vc ->
                lines.emit(if (corrected) pose else null, vc)
            }
        }
        if (correction != null) poseStack.popPose()
    }

    companion object {
        /** Scopes are reused frame to frame: last frame's have all been drawn by the time a new frame collects. */
        private val pool = ArrayList<DrawScope>()
        private var used = 0

        /** The most a frame keeps for reuse; a frame needing more just allocates. */
        private const val POOL_LIMIT = 256

        fun beginFrame() {
            used = 0
        }

        internal fun obtain(
            cameraX: Double,
            cameraY: Double,
            cameraZ: Double,
        ): DrawScope {
            val scope =
                when {
                    used < pool.size -> pool[used]
                    pool.size < POOL_LIMIT -> DrawScope().also { pool.add(it) }
                    else -> DrawScope()
                }
            used++
            scope.lines.clear()
            scope.quads.clear()
            scope.cameraX = cameraX
            scope.cameraY = cameraY
            scope.cameraZ = cameraZ
            return scope
        }

        const val FACE_DOWN = GeometrySink.FACE_DOWN
        const val FACE_UP = GeometrySink.FACE_UP
        const val FACE_NORTH = GeometrySink.FACE_NORTH
        const val FACE_SOUTH = GeometrySink.FACE_SOUTH
        const val FACE_WEST = GeometrySink.FACE_WEST
        const val FACE_EAST = GeometrySink.FACE_EAST
        const val FACE_ALL = GeometrySink.FACE_ALL
    }
}
