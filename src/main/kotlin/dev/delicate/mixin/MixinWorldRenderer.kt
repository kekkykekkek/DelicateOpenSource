package dev.delicate.mixin

import com.mojang.blaze3d.resource.GraphicsResourceAllocator
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import dev.delicate.module.ModuleManager
import dev.delicate.module.guarded
import dev.delicate.module.modules.combat.KillAura
import dev.delicate.module.modules.render.BlockHighlight
import dev.delicate.module.modules.render.Chams
import dev.delicate.module.modules.render.ESP
import dev.delicate.module.modules.render.ItemGlow
import dev.delicate.module.modules.render.NoRender
import dev.delicate.module.modules.render.Search
import dev.delicate.render.CameraState
import dev.delicate.render.FrustumState
import dev.delicate.render.ShaderCompat
import dev.delicate.render.effect.ChamsRenderer
import dev.delicate.render.effect.EntityMask
import dev.delicate.render.gpu.BoxMesh
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.client.renderer.state.level.LevelRenderState
import org.joml.Vector4f
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(LevelRenderer::class)
abstract class MixinWorldRenderer {
    /**
     * The view matrix comes from the camera state's `viewRotationMatrix`, as vanilla's own passes use.
     */
    @Inject(method = ["render"], at = [At("HEAD")])
    @Suppress("UNUSED", "LongParameterList")
    private fun onRender(
        allocator: GraphicsResourceAllocator,
        renderBlockOutline: Boolean,
        cameraState: CameraRenderState,
        fog: GpuBufferSlice,
        fogColor: Vector4f,
        shouldRenderSky: Boolean,
        consistentDepthRequired: Boolean,
        ci: CallbackInfo,
    ) {
        CameraState.update(cameraState, cameraState.viewRotationMatrix)
        ShaderCompat.beginLevel(fog, fogColor)
        // The frustum vanilla culls with this frame.
        FrustumState.current = cameraState.cullFrustum
    }

    @Inject(method = ["render"], at = [At("RETURN")])
    @Suppress("UNUSED", "LongParameterList")
    private fun onRenderReturn(
        allocator: GraphicsResourceAllocator,
        renderBlockOutline: Boolean,
        cameraState: CameraRenderState,
        fog: GpuBufferSlice,
        fogColor: Vector4f,
        shouldRenderSky: Boolean,
        consistentDepthRequired: Boolean,
        ci: CallbackInfo,
    ) {
        ShaderCompat.flush()
        BoxMesh.flush()
        ModuleManager.get<Search>()?.guarded { it.drawBuffered() }
        ModuleManager.get<ESP>()?.guarded { it.compositeShader() }
        ModuleManager.get<Chams>()?.guarded { it.compositeShader() }
        ModuleManager.get<ItemGlow>()?.guarded { it.composite() }
        ModuleManager.get<KillAura>()?.guarded { it.compositeTarget() }
    }

    /** Entities have been submitted and vanilla has not prepared its frame yet. */
    @Inject(method = ["submitEntities"], at = [At("TAIL")])
    @Suppress("UNUSED")
    private fun onSubmitEntities(
        poseStack: PoseStack,
        levelRenderState: LevelRenderState,
        output: SubmitNodeCollector,
        ci: CallbackInfo,
    ) {
        EntityMask.capture(levelRenderState)
        ChamsRenderer.submit(levelRenderState, ShaderCompat.collector(output))
    }

    /** BlockHighlight draws its own outline, so vanilla's hairline is dropped rather than drawn underneath it. */
    @Inject(method = ["submitBlockOutline"], at = [At("HEAD")], cancellable = true)
    @Suppress("UNUSED")
    private fun onSubmitBlockOutline(
        poseStack: PoseStack,
        collector: SubmitNodeCollector,
        levelRenderState: LevelRenderState,
        ci: CallbackInfo,
    ) {
        if (ModuleManager.get<BlockHighlight>()?.guarded { it.hidesVanillaOutline() } == true) ci.cancel()
    }
}
