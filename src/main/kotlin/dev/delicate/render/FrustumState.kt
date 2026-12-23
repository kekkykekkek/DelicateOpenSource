package dev.delicate.render

import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.world.phys.AABB

/**
 * The frustum vanilla built for this frame, captured from `WorldRenderer.setupFrustum` in
 * [dev.delicate.mixin.MixinWorldRenderer].
 */
object FrustumState {
    var current: Frustum? = null

    fun isVisible(box: AABB): Boolean = current?.isVisible(box) ?: true
}
