package dev.delicate.render

import dev.delicate.module.modules.render.XRay
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin
import net.fabricmc.fabric.api.client.model.loading.v1.ModelModifier
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadTransform
import net.fabricmc.fabric.api.util.TriState
import net.minecraft.client.renderer.block.BlockAndTintGetter
import net.minecraft.client.renderer.block.dispatch.BlockStateModel
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart
import net.minecraft.client.resources.model.sprite.Material
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.util.RandomSource
import net.minecraft.world.level.block.state.BlockState
import java.util.function.Predicate

// Wraps every block model; while XRay is on, listed blocks keep every face and, with Glow, emit emissive, unshaded quads.
class XRayGlowModel(
    private val delegate: BlockStateModel,
) : BlockStateModel {
    override fun collectParts(
        random: RandomSource,
        parts: MutableList<BlockStateModelPart>,
    ) = delegate.collectParts(random, parts)

    override fun particleMaterial(): Material.Baked = delegate.particleMaterial()

    override fun materialFlags(): Int = delegate.materialFlags()

    override fun emitQuads(
        emitter: QuadEmitter,
        level: BlockAndTintGetter,
        pos: BlockPos,
        state: BlockState,
        random: RandomSource,
        cullTest: Predicate<Direction?>,
    ) {
        // Exposed Only: a listed block shut in on every side may be anti-xray's fake, so it is not drawn at all.
        if (XRay.instance?.hides(level, pos, state) == true) return
        val xray = XRay.instance
        if (xray == null || !xray.enabled || !xray.isTarget(state.block)) return delegate.emitQuads(emitter, level, pos, state, random, cullTest)
        // Every face, past any renderer's culling: the hidden neighbours keep their full shapes, and Sodium culls by shape.
        emitter.pushTransform(if (xray.glow.value) GLOW else KEEP_FACES)
        delegate.emitQuads(emitter, level, pos, state, random, NEVER_CULLED)
        emitter.popTransform()
    }

    override fun createGeometryKey(
        level: BlockAndTintGetter,
        pos: BlockPos,
        state: BlockState,
        random: RandomSource,
    ): Any? = delegate.createGeometryKey(level, pos, state, random)

    override fun particleMaterial(
        level: BlockAndTintGetter,
        pos: BlockPos,
        state: BlockState,
    ): Material.Baked = delegate.particleMaterial(level, pos, state)

    override fun materialFlags(
        level: BlockAndTintGetter,
        pos: BlockPos,
        state: BlockState,
        random: RandomSource,
    ): Int = delegate.materialFlags(level, pos, state, random)

    companion object {
        private val NEVER_CULLED = Predicate<Direction?> { false }

        private val KEEP_FACES =
            QuadTransform { quad ->
                quad.cullFace(null)
                true
            }

        private val GLOW =
            QuadTransform { quad ->
                quad.cullFace(null)
                quad.emissive(true)
                quad.ambientOcclusion(TriState.FALSE)
                true
            }

        fun register() {
            ModelLoadingPlugin.register { ctx ->
                ctx.modifyBlockModelAfterBake().register(ModelModifier.AfterBakeBlock { model, _ -> XRayGlowModel(model) })
            }
        }
    }
}
