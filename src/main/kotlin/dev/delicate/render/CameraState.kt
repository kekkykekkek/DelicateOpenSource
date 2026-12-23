package dev.delicate.render

import dev.delicate.event.ResetReason
import dev.delicate.event.Resettable
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector4f
import kotlin.math.abs
import kotlin.math.max

object CameraState : Resettable {
    private val viewProjection = Matrix4f()

    /** The chain a vertex drawn through [drawNoBob] goes through, built from the same pieces in the same order. */
    private val noBobViewProjection = Matrix4f()

    val viewMatrix = Matrix4f()

    val projectionMatrix = Matrix4f()
    private val scratch = Vector4f()

    var cameraPos: Vec3 = Vec3.ZERO
        private set

    var tickDelta: Float = 0f
        private set

    private var hasFrame = false

    /** Only a frame rendered for the current level counts. */
    val valid: Boolean
        get() = hasFrame && Minecraft.getInstance().level != null

    fun update(
        cameraState: CameraRenderState,
        view: Matrix4fc,
    ) {
        projectionMatrix.set(cameraState.projectionMatrix)
        viewMatrix.set(view)
        viewProjection.set(projectionMatrix).mul(viewMatrix)
        noBobViewProjection
            .set(projectionMatrix)
            .mul(BobState.bobPose)
            .mul(viewMatrix)
            .mul(BobState.noBobCorrection)
        cameraPos = cameraState.pos
        tickDelta = Minecraft.getInstance().deltaTracker.getGameTimeDeltaPartialTick(true)
        hasFrame = true
    }

    fun invalidate() {
        hasFrame = false
    }

    override fun onReset(reason: ResetReason) = invalidate()

    /** As [project], but a point behind the camera is mirrored instead of rejected. */
    fun projectDirectional(
        x: Float,
        y: Float,
        z: Float,
        screenW: Int,
        screenH: Int,
        out: FloatArray,
        stable: Boolean = false,
    ): Boolean {
        if (!valid) return false

        scratch.set(x, y, z, 1f)
        (if (stable) noBobViewProjection else viewProjection).transform(scratch)

        val behind = scratch.w <= 0f
        val inv = 1f / max(abs(scratch.w), 1.0e-4f)
        val sx = scratch.x * inv
        val sy = scratch.y * inv

        out[0] = (1f + if (behind) -sx else sx) * 0.5f * screenW
        out[1] = (1f - if (behind) -sy else sy) * 0.5f * screenH
        return !behind
    }

    fun project(
        x: Float,
        y: Float,
        z: Float,
        screenW: Int,
        screenH: Int,
        out: FloatArray,
        stable: Boolean = false,
    ): Boolean {
        if (!valid) return false

        scratch.set(x, y, z, 1f)
        (if (stable) noBobViewProjection else viewProjection).transform(scratch)
        if (scratch.w <= 0f) return false

        val inv = 1f / scratch.w
        out[0] = (1f + scratch.x * inv) * 0.5f * screenW
        out[1] = (1f - scratch.y * inv) * 0.5f * screenH
        return true
    }
}
